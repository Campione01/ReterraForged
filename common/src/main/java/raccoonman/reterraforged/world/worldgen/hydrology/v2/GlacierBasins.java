package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import it.unimi.dsi.fastutil.ints.IntSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Valley;

/** A bed before conditioning, a set of possible springs after routing. Neither changes discharge. */
public final class GlacierBasins {
    private static final String PART = "glacier-bed";
    private final GlacierPlan.Domain grid;
    private final GlacierPlan.Settings ice;
    private final List<Valley> valleys;
    private final int[] covered, portals;
    private final long bytes;

    GlacierBasins(GlacierPlan.Domain grid, GlacierPlan.Settings ice, List<Valley> valleys, long bytes) {
        this.grid = grid;
        this.ice = ice;
        this.valleys = valleys;
        this.bytes = bytes;
        int count = 0;
        for (var valley : valleys) {
            for (int p = 0; p < valley.bed().length; ++p) if (under(valley, p)) count++;
        }
        covered = new int[count];
        portals = new int[valleys.size()];
        int i = 0, j = 0;
        for (var v : valleys) {
            for (int p = 0; p < v.bed().length; ++p) if (under(v, p)) covered[i++] = node(v, p);
            int[] axis = v.axis();
            int p = axis.length - 1;
            while (p > 0 && !under(v, axis[p])) --p;
            portals[j++] = node(v, axis[p]);
        }
        Arrays.sort(covered);
    }

    private static boolean under(Valley v, int p) { return v.roof()[p] - v.bed()[p] >= 2; }

    public static void bind(HydrologyInput input, GlacierPlan.Domain grid, GlacierPlan.Ground ground,
                            GlacierPlan.Settings settings) {
        if (!input.read.glaciers) return;
        var lease = input.control.riverLease();
        int side = 1 + 2 * (int) Math.ceil((1540 + 600 * settings.reach()) / grid.step());
        long scratch = 512 * 1024 + 96L * side * side;
        lease.reserveRequired(PART, scratch);
        try {
            List<Valley> plans = GlacierPlan.choose(grid, ground, settings, input.craters, input.control);
            if (plans.isEmpty()) return;
            long bytes = 512;
            for (var valley : plans) bytes += 256 + 16L * valley.bed().length + 4L * valley.axis().length;
            lease.reserveRequired(PART, bytes);
            input.network.glaciers = new GlacierBasins(grid, settings, plans, bytes);
            lease.allocated(PART, bytes);
        } finally {
            lease.releaseReserved(PART, scratch);
        }
    }

    public static void release(HydrologyInput in) {
        if (in.network.glaciers != null) in.control.riverLease().retire(PART, in.network.glaciers.bytes);
    }

    public static void attach(HydrologyInput in, ErosionState state) {
        var basins = in.network.glaciers;
        if (basins != null && basins.grid.step() == in.spacing) state.glaciers = basins;
    }

    private int node(Valley v, int i) {
        return (v.worldZ(i) - grid.z()) / grid.step() * grid.width() + (v.worldX(i) - grid.x()) / grid.step();
    }

    /** Keep z0 and the borrowed elevation array intact. Only retained lake nodes need a private substrate after the flood. */
    HydrologicalConditioner.Report condition(ErosionState state, ErosionParameters erosion, SolveControl control,
                                              RowParallel rows) {
        float[] previous = state.initialSurface;
        var lease = control.riverLease();
        long charge = state.regions.bytes(state.z0);
        lease.reserveRequired(PART, charge);
        try {
            float[] cut = (previous == null ? state.z0 : previous).clone();
            for (var v : valleys) {
                control.check();
                for (int p = 0; p < v.bed().length; p++) {
                    if (v.rock()[p] > v.bed()[p]) lower(state, cut, node(v, p), v.bed()[p]);
                }
            }
            state.initialSurface = cut;
            var report = HydrologicalConditioner.condition(state, erosion, control, rows, SpillLevels.BLOCK_SIDE, FloodParts.PARTS);
            state.initialSurface = previous;
            if (state.lakeCount > 0) {
                for (int i = state.lakeId.next(0); i < cut.length; i = state.lakeId.next(i + 1)) {
                    if (cut[i] != state.bedAt(i)) state.preserveSubmergedBed(i, cut[i], 0);
                }
            }
            return report;
        } finally {
            state.initialSurface = previous;
            lease.releaseReserved(PART, charge);
        }
    }

    private static void lower(ErosionState state, float[] cut, int node, float floor) {
        // Both solvers have made the crater reserve inactive here.
        if (!state.active(node)) return;
        float y = ErosionSolver.baseAt(floor, state.seaLevel, state.iceScale);
        if (y < cut[node]) {
            cut[node] = y;
            state.admitDrainageWrite(node);
        }
    }

    public static GlacierBasins of(HydrologyInput input) { return input.network.glaciers; }

    @FunctionalInterface
    public interface Floor {
        /** Fill requested columns in blocks. Refused floors receive NaN unless marked as lake water. */
        void read(int x, int z, int width, byte[] wanted, double[] ground);

        byte LAKE = -1;
        byte FRINGE = -2, CHANNEL = -3, SEAL = -4;

        /** Return a lake number and block level in the slot that would otherwise hold its rejected floor. */
        static void lake(byte[] wanted, double[] ground, int i, int id, double level) {
            wanted[i] = LAKE;
            ground[i] = (int) Math.floor((float) level) << 16 | (id + 1);
        }
    }

    @FunctionalInterface
    public interface Survey extends Floor {
        /** Save the filtered bases in inputs, replay them for the selected banks, or read the fringe without inputs. */
        void survey(int x, int z, int width, byte[] wanted, double[] ground, long[] inputs, IntSet banks);

        @Override default void read(int x, int z, int width, byte[] wanted, double[] ground) {
            survey(x, z, width, wanted, ground, null, null);
        }
    }

    /** A private view of the same terrain, with the original water contact but without the ordinary bank profile. */
    public static FluvialReader beforeBanks(StoredForm form, SolveControl control) {
        var h = form.header;
        var read = h.read.copy();
        read.iceShores = false;
        var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        return FluvialReader.open(new StoredForm(header, form.tiles, form.vectors, form.captures, form.adaptiveFacts()),
            control.riverLease());
    }

    public static int bankLake(BlockSample point, int x, int z) {
        return point.outline != null && point.outline.at(x, z) ? point.outline.lake : -1;
    }

    public HydrologyResult publish(HydrologyResult solved, Floor floor, int minY, int maxYExclusive, SolveControl control) {
        var lease = control.riverLease();
        long workspace = 0;
        for (var v : valleys) {
            long area = (long) (v.width() - 1) * (v.height() - 1) * v.step() * v.step();
            workspace = Math.max(workspace, area * 32);
        }
        try (var rows = new GlacierIce.Builder(lease)) {
            // Only the runs survive a survey. The packed copy never overlaps the valley planes.
            lease.reserveRequired("ice-scratch", workspace);
            try {
                int surveyed = 0;
                for (var v : valleys) {
                    new IceTongue(v, ice, grid.seed()).survey(rows, floor, minY, maxYExclusive, control,
                        solved.stored.header.read.iceShores);
                    PublicationProgress.report(control, PublicationProgress.Step.GLACIERS, ++surveyed, valleys.size());
                }
            } finally {
                lease.releaseReserved("ice-scratch", workspace);
            }
            GlacierIce cover = rows.build(grid.seed());
            if (cover == null) return solved;
            StoredForm f = solved.stored;
            var stored = new StoredForm(f.header, f.tiles, f.vectors.withGlaciers(cover), f.captures, f.adaptiveFacts());
            return new HydrologyResult(false, null, stored, solved.statistics, solved.excludedNodes)
                .withDiagnostic("glaciers", valleys.size()).withDiagnostic("iceColumns", cover.size());
        }
    }

    boolean underneath(int node) { return Arrays.binarySearch(covered, node) >= 0; }

    /** Exposed donors retain their route under the glacier. Only an internal spring waits for daylight. */
    void emerge(ErosionState state, FlowRouting flow, BitSet marked) {
        if (!ice.meltwater()) return;
        for (int i : portals) {
            while (i >= 0 && !NodeFlags.fixed(state.flags[i]) && underneath(i)) i = flow.receiver[i];
            if (i >= 0 && !NodeFlags.fixed(state.flags[i]) && flow.receiver[i] >= 0) marked.set(i);
        }
    }
}
