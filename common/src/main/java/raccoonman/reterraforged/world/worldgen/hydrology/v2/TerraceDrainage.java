package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.ThreadFactory;

/** Optional world-column limits on the terrace lift, certified against the block base used by the reader. */
public final class TerraceDrainage {
    private static final int TILE = 512;
    /** From this measure on a softening takes the whole tread from its limits, so the rounds must end. */
    private static final int ROUNDS = 8;
    /** At this measure all treads go. */
    private static final int BOUND = 64;
    private static final TerraceDrainage UNCHECKED = new TerraceDrainage(null, null);

    @FunctionalInterface
    public interface HeightSource {
        float height(int x, int z);

        /** Optionally prepare exact frames before this coordinator's first reads. */
        default void prefillFrames(int x0, int z0, int stride, int tilesX, int tilesZ) {}

        /**
         * Fills the caller-owned array with the exact {@link #height(int, int)} samples for this square.
         * Samples are written in row-major order at {@code destination[z * edge + x]}, with x and z
         * relative to the supplied origin. Implementations must never retain the array.
         */
        default void loadFrame(int x0, int z0, int edge, float[] destination) {
            for (int z = 0, p = 0; z < edge; z++) {
                for (int x = 0; x < edge; x++, p++) {
                    destination[p] = height(x0 + x, z0 + z);
                }
            }
        }
    }

    /** A worker owns its point sampler and never enters the coordinator's frame cache. */
    public interface ParallelHeightSource extends HeightSource {
        HeightSource pointSampler();
        default void traceSeams(SeamDemand trace) {}
    }

    /** The same pre-overlay block elevations the reader will compose. NaN means the base has no sample. */
    public record BlockBase(int originX, int originZ, HeightSource source) {
        public BlockBase {
            Objects.requireNonNull(source, "source");
        }
    }

    private final long[] columns;
    private final byte[] keep;

    private TerraceDrainage(long[] columns, byte[] keep) {
        this.columns = columns;
        this.keep = keep;
    }

    public int adjustedColumns() {
        return columns == null ? 0 : columns.length;
    }

    public long bytes() {
        return 9L * adjustedColumns();
    }

    double strength(int x, int z) {
        if (columns == null) return 0.0;
        int q = Arrays.binarySearch(columns, DrainageJoins.key(x, z));
        return q < 0 ? 1.0 : (keep[q] & 255) / 255.0;
    }

    static double blend(double ground, double target, double strength) {
        return strength == 1.0 ? target : ground + strength * (target - ground);
    }

    void hash(MessageDigest digest) {
        ByteBuffer b = ByteBuffer.allocate(Long.BYTES);
        digest.update((byte) 't');
        digest.update((byte) (columns == null ? 0 : 1));
        if (columns == null) return;
        digest.update(b.putLong(columns.length).array());
        for (long column : columns) {
            b.clear();
            digest.update(b.putLong(column).array());
        }
        digest.update(keep);
    }

    static StoredForm certify(StoredForm form, BlockBase base, SolveControl control) {
        return certify(form, base, 1, null, control, null, null);
    }

    static StoredForm certify(StoredForm form, BlockBase base, int threads, ThreadFactory factory, SolveControl control,
                              StageTimer timer, StitchedJoinInputs.Carry carry) {
        return certify(form, base, threads, factory, control, timer, carry, null);
    }

    /** With a report, the rounds of the stage are booked there. */
    static StoredForm certify(StoredForm form, BlockBase base, int threads, ThreadFactory factory, SolveControl control,
                              StageTimer timer, StitchedJoinInputs.Carry carry, Map<String, Object> report) {
        if (base == null) return with(form, UNCHECKED);
        return measure(form, base, threads, factory, control, timer, carry, report);
    }

    private static StoredForm with(StoredForm form, TerraceDrainage drainage) {
        StoredForm.Header h = form.header;
        var header = h.withTerraceDrainage(drainage);
        return new StoredForm(header, form.tiles, form.vectors, form.captures);
    }

    /** Frames whose reads can differ with and without the treads, keyed relative to the block base origin. */
    private static TreeSet<Long> affected(StoredForm form, BlockBase base) {
        var frames = new TreeSet<Long>();
        StoredForm.Header h = form.header;
        // Include the floor support and the shared row and column of adjacent frames.
        int support = (int) Math.ceil(3 * h.spacing);
        for (StoredForm.Tile tile : form.tiles) {
            if (tile == null || tile.flags2 == null) continue;
            for (int q = 0; q < tile.flags2.length; q++) {
                if ((tile.flags2[q] & StoredForm.TERRACE_MASK) == 0) continue;
                int nodeX = tile.tx * StoredForm.TILE + q % StoredForm.EDGE - StoredForm.APRON_LO;
                int nodeZ = tile.tz * StoredForm.TILE + q / StoredForm.EDGE - StoredForm.APRON_LO;
                int x = (int) Math.round(h.originX + nodeX * h.spacing) - base.originX;
                int z = (int) Math.round(h.originZ + nodeZ * h.spacing) - base.originZ;
                int loX = Math.floorDiv(x - support - 1, TILE), hiX = Math.floorDiv(x + support, TILE);
                int loZ = Math.floorDiv(z - support - 1, TILE), hiZ = Math.floorDiv(z + support, TILE);
                for (int j = loZ; j <= hiZ; j++) for (int i = loX; i <= hiX; i++) frames.add(DrainageJoins.key(i, j));
            }
        }
        return frames;
    }

    /**
     * A tread must not close a hollow that drained before. The treads are softened on the old drainage
     * routes and measured again until a measure finds no such hollow, because a softened riser also lowers
     * the ground beside the route.
     */
    private static StoredForm measure(StoredForm form, BlockBase base, int threads, ThreadFactory factory,
                                      SolveControl control, StageTimer timer, StitchedJoinInputs.Carry carry,
                                      Map<String, Object> report) {
        var frames = affected(form, base);
        if (frames.isEmpty()) return form;
        control.progress("terrace drainage", 0.0);
        var grid = StitchedJoinInputs.grid(form.header, form.header, base);
        if (carry != null) carry.rebase(form, grid, base);
        boolean[] selected = StitchedJoinInputs.panels(grid, base, frames);
        Treads treads;
        StitchedRaiseCaps.Outcome outcome;
        try (var pool = new RowParallel(threads, factory, control)) {
            var workers = new RegionalSpill.Workers(pool, base.source, control, timer, "terraceDrainage");
            var rounds = new StitchedRaiseCaps.Rounds(grid, new StitchedJoinInputs.ReaderSurface(form, false), selected,
                SpillClosure.CLOSED_DEPTH, workers, carry == null ? null : carry.cache, false);
            treads = new Treads(form, base, grid, selected, workers);
            outcome = rounds.run(treads, ROUNDS, BOUND);
        }
        control.progress("terrace drainage", 1.0);
        if (report != null) {
            report.put("rounds", outcome.rounds());
            report.put("routes", outcome.routes());
            report.put("unresolved", outcome.unresolved());
            report.put("wholeRounds", outcome.whole());
            report.put("removedFor", outcome.removedFor());
            report.put("treadsCleared", outcome.cleared());
            report.put("left", outcome.left());
            report.put("adjustedColumns", treads.changes.size());
        }
        if (outcome.left() != 0) {
            control.violation("Terrace drainage: " + outcome.left() + " columns stay closed by treads after all treads"
                + " were taken back (" + outcome.rounds() + " measures)");
        }
        return treads.result();
    }

    /** The treads as the rounds soften them. */
    private static final class Treads implements StitchedRaiseCaps.Lift {
        private final StoredForm form;
        private final BlockBase base;
        private final RegionalSpill.Grid grid;
        private final boolean[] selected;
        private final RegionalSpill.Workers workers;
        private final int radius;
        /** The strength each softened column keeps, of 255. */
        final HashMap<Long, Integer> changes = new HashMap<>();
        /** Panels that read differently since the formed surface was last asked for. */
        private final boolean[] since;
        private StoredForm current;
        private StitchedJoinInputs.ReaderSurface formed;
        private boolean cleared;

        Treads(StoredForm form, BlockBase base, RegionalSpill.Grid grid, boolean[] selected, RegionalSpill.Workers workers) {
            this.form = form;
            this.base = base;
            this.grid = grid;
            this.selected = selected;
            this.workers = workers;
            radius = Math.max(1, Math.min(TILE, (int) Math.ceil(form.header.read.riserWidth)));
            since = new boolean[grid.panels()];
            current = form;
            formed = new StitchedJoinInputs.ReaderSurface(form);
        }

        StoredForm result() {
            return cleared || !changes.isEmpty() ? current : form;
        }

        @Override
        public RegionalSpill.Surface formed() {
            Arrays.fill(since, false);
            return formed;
        }

        @Override
        public boolean[] retract(Map<Long, Float> limits, boolean whole) {
            workers.phase("soften");
            var lift = new Lift(formed.reader.reader(), base.source);
            // The strengths the formed surface was read with.
            var begun = new HashMap<>(changes);
            for (var limit : limits.entrySet()) {
                long at = limit.getKey();
                int x = (int) at, z = (int) (at >> 32);
                if (!lift.sample(x, z)) throw new IllegalStateException("Unowned or wet terrace outlet limit");
                if ((float) lift.raised.height <= limit.getValue()) continue;
                double permitted = Math.max(0.0, limit.getValue() - lift.original.height);
                double gain = lift.raised.height - lift.original.height;
                if (!(gain > 0.0)) throw new IllegalStateException("Terrace limit would cut unraised terrain");
                // The gain is what the column kept when the surface was read, so the new strength scales
                // the strength of that moment, whatever this round has set on the column since.
                int now = begun.getOrDefault(at, 255);
                int strength = whole ? 0 : Math.min(Math.min(254, now), (int) Math.floor(now * permitted / gain));
                keep(at, strength);
                // The riser returns to its full height over its own width, so the outlet is no slot.
                for (int j = -radius; j <= radius; j++) {
                    for (int i = -radius; i <= radius; i++) {
                        double d = Math.hypot(i, j) / radius;
                        if (d >= 1.0 || i == 0 && j == 0) continue;
                        int amount = strength + (int) Math.round((255 - strength) * d * d * (3 - 2 * d));
                        if (amount >= 255 || !lift.sample(x + i, z + j) || !(lift.raised.height > lift.original.height)) continue;
                        keep(DrainageJoins.key(x + i, z + j), amount);
                    }
                }
            }
            if (!changes.isEmpty()) {
                // The quantized strength is used by both tread and terrace-only floor blending.
                // Check the realized reader so an exclusive floor never leaves a higher rim.
                var read = new FluvialReader(with(form, fromChanges(changes)).header, form.source(), form.vectors);
                var raised = new BlockSample();
                for (var limit : limits.entrySet()) {
                    long at = limit.getKey();
                    if (!changes.containsKey(at)) continue;
                    int x = (int) at, z = (int) (at >> 32);
                    read.sampleForSpill(x, z, base.source.height(x, z), raised);
                    if ((float) raised.height > limit.getValue()) keep(at, 0);
                }
            }
            return softened();
        }

        @Override
        public boolean[] remove(Collection<Long> columns) {
            workers.phase("soften");
            var lift = new Lift(formed.reader.reader(), base.source);
            int reach = Math.max(radius, (int) Math.ceil(4 * form.header.spacing));
            var seen = new HashSet<Long>();
            for (long column : columns) {
                int x = (int) column, z = (int) (column >> 32);
                for (int j = -reach; j <= reach; j++) {
                    for (int i = -reach; i <= reach; i++) {
                        long at = DrainageJoins.key(x + i, z + j);
                        if (seen.add(at) && lift.sample(x + i, z + j) && lift.raised.height > lift.original.height) keep(at, 0);
                    }
                }
            }
            return softened();
        }

        @Override
        public boolean[] clear() {
            workers.phase("soften");
            cleared = true;
            current = withoutTreads(form);
            formed = new StitchedJoinInputs.ReaderSurface(current);
            for (int p = 0; p < since.length; p++) since[p] |= selected[p];
            workers.phase(null);
            return since.clone();
        }

        private boolean[] softened() {
            if (!changes.isEmpty()) {
                current = with(form, fromChanges(changes));
                formed = new StitchedJoinInputs.ReaderSurface(current);
            }
            workers.phase(null);
            return since.clone();
        }

        /** A column only loses strength. */
        private void keep(long at, int strength) {
            Integer before = changes.get(at);
            if (before != null && before <= strength) return;
            changes.put(at, strength);
            // A column on a shared row or column of the grid reads in both panels.
            int dx = (int) at - grid.x0(), dz = (int) (at >> 32) - grid.z0(), stride = grid.stride();
            if (dx < 0 || dz < 0 || dx >= grid.width() || dz >= grid.height()) return;
            for (int tz = Math.max(0, (dz - 1) / stride); tz <= Math.min(grid.tilesZ() - 1, dz / stride); tz++) {
                for (int tx = Math.max(0, (dx - 1) / stride); tx <= Math.min(grid.tilesX() - 1, dx / stride); tx++) {
                    since[tz * grid.tilesX() + tx] = true;
                }
            }
        }
    }

    /** The same form without any tread. It reads as the form does without its terraces. */
    static StoredForm withoutTreads(StoredForm form) {
        var tiles = form.tiles.clone();
        for (int i = 0; i < tiles.length; i++) {
            StoredForm.Tile t = tiles[i];
            if (t == null || t.flags2 == null) continue;
            byte[] flags2 = null;
            for (int q = 0; q < t.flags2.length; q++) {
                if ((t.flags2[q] & StoredForm.TERRACE_MASK) == 0) continue;
                if (flags2 == null) flags2 = t.flags2.clone();
                flags2[q] = (byte) (flags2[q] & ~StoredForm.TERRACE_MASK);
            }
            if (flags2 != null) {
                tiles[i] = new StoredForm.Tile(t.tx, t.tz, t.dz, t.zFinal, t.flags, t.lake, t.rock, t.alluvium, flags2,
                    t.landLaid, t.beltCorrection);
            }
        }
        return new StoredForm(form.header, tiles, form.vectors, form.captures);
    }

    /** The dry ground of one column with and without the treads. */
    private static final class Lift {
        final FluvialReader reader;
        final HeightSource base;
        final BlockSample original = new BlockSample(), raised = new BlockSample();

        Lift(FluvialReader reader, HeightSource base) {
            this.reader = reader;
            this.base = base;
        }

        boolean sample(int x, int z) {
            float raw = base.height(x, z);
            if (!Float.isFinite(raw)) return false;
            reader.sampleWithoutTerraces(x, z, raw, original);
            reader.sampleForSpill(x, z, raw, raised);
            return original.owned && raised.owned && Double.isNaN(original.water) && Double.isNaN(raised.water);
        }
    }

    private static TerraceDrainage fromChanges(Map<Long, Integer> changes) {
        long[] positions = changes.keySet().stream().mapToLong(Long::longValue).sorted().toArray();
        byte[] keep = new byte[positions.length];
        for (int i = 0; i < keep.length; i++) keep[i] = (byte) (int) changes.get(positions[i]);
        return new TerraceDrainage(positions, keep);
    }
}
