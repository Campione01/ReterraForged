package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Source;

/**
 * Asks whether a lattice link touches only owned columns of its two leaves. The solving thread puts the question to the exact
 * source. A worker has the census and a probe of that source instead. Where they do not settle a column the answer stays open,
 * and the solving thread asks again: only the source may refuse a column, and the first port to meet one has to be the one that
 * reports it. One thread at a time.
 */
final class LinkColumns implements AdaptiveSamplingRows.RunVisitor {
    /**
     * Answers under one source. It is immutable, so a link that has been answered can neither be refused nor get another owner
     * later in the solve. Links share slots: an overwritten one is only asked for again. Every slot is one word that is true by
     * itself, so any thread may read and add.
     */
    static final class Known {
        private static final int SLOT_BITS = 16, NOT_OWNED = Integer.MIN_VALUE;
        static final long PAYLOAD_BYTES = (long) Integer.BYTES << SLOT_BITS;
        // Donors are interior nodes, so no key is zero.
        private final int[] keys = new int[1 << SLOT_BITS];

        private static int slot(int key) { return key * 0x9e3779b9 >>> Integer.SIZE - SLOT_BITS; }

        private int get(int key) {
            int found = keys[slot(key)];
            return (found & ~NOT_OWNED) == key ? found : 0;
        }

        private void add(int key, boolean owned) { keys[slot(key)] = owned ? key : key | NOT_OWNED; }
    }

    private final Source source;
    private final AdaptiveSamplingRows census;
    private final CoverageProbes.Probe probe;
    private final Known known;
    private Kind kind;
    private boolean open;

    private LinkColumns(Source source, AdaptiveSamplingRows census, CoverageProbes.Probe probe, Known known) {
        this.source = source;
        this.census = census;
        this.probe = probe;
        this.known = known;
    }

    /** Solving thread only. {@code known} belongs to this source and one lattice, null asks for every link. */
    static LinkColumns exact(Source source, Known known) { return new LinkColumns(source, null, null, known); }

    /** For one worker at a time. */
    static LinkColumns probing(AdaptiveSamplingRows census, CoverageProbes probes, Known known) {
        return new LinkColumns(null, census, probes.open(), known);
    }

    /** Whether an answer since the last call has been left to the solving thread. */
    boolean leftOpen() {
        boolean was = open;
        open = false;
        return was;
    }

    /** The link of node {@code donor} in direction {@code dir} runs from block a to block b. False also stands for an open answer. */
    boolean owned(int donor, int dir, Bounds from, Bounds to, double ax, double az, double bx, double bz) {
        if (ax != Math.rint(ax) || az != Math.rint(az) || bx != Math.rint(bx) || bz != Math.rint(bz)) return false;
        int x = (int) ax, z = (int) az, endX = (int) bx, endZ = (int) bz;
        int dx = Integer.compare(endX, x), dz = Integer.compare(endZ, z);
        if (dx != 0 && dz != 0 && Math.abs((long) endX - x) != Math.abs((long) endZ - z)) return false;
        int key = donor << 3 | dir, answer = known == null ? 0 : known.get(key);
        if (answer < 0) return false;
        for (;;) {
            // The leaves can differ from epoch to epoch.
            if (!from.contains(x, z) && !to.contains(x, z)) return false;
            if (answer == 0 && !owned(x, z)) {
                if (known != null && !open) known.add(key, false);
                return false;
            }
            if (x == endX && z == endZ) break;
            x += dx;
            z += dz;
        }
        if (answer == 0 && known != null) known.add(key, true);
        return true;
    }

    private boolean owned(int x, int z) {
        if (source != null) {
            var site = source.exactSample(x, z);
            return site != null && site.kind() == Kind.OWNED;
        }
        kind = null;
        census.samplingRuns(new Bounds(x, z, x + 1, z + 1), this);
        if (kind != null && probe.plain(x, z, kind)) return kind == Kind.OWNED;
        open = true;
        return false;
    }

    @Override public void accept(int z, int x0, int x1, Kind kind) { this.kind = kind; }
}
