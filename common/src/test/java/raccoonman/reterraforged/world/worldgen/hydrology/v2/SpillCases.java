package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;

/** Synthetic surfaces for the stitched spill fixtures, with an independent whole-rectangle oracle. */
final class SpillCases {
    static final byte MISSING = 0, WET = 1, DRY = 2;

    private SpillCases() {}

    @FunctionalInterface
    interface World {
        /** Writes ground to cell[0] and water to cell[1], and returns the type. */
        byte at(int x, int z, float[] cell);
    }

    static final class Terrain implements RegionalSpill.Source {
        final RegionalSpill.Grid grid;
        final float[] ground, water;
        final byte[] type;

        Terrain(RegionalSpill.Grid grid, float background) {
            this.grid = grid;
            int n = grid.width() * grid.height();
            ground = new float[n];
            water = new float[n];
            type = new byte[n];
            Arrays.fill(ground, background);
            Arrays.fill(water, Float.NaN);
            Arrays.fill(type, DRY);
        }

        private Terrain(Terrain other) {
            grid = other.grid;
            ground = other.ground.clone();
            water = other.water.clone();
            type = other.type.clone();
        }

        /** The world rectangle [0, width) x [0, height) in a grid aligned to the origin. Columns outside it are missing. */
        static Terrain of(World world, int width, int height, int originX, int originZ, int stride) {
            int tx0 = Math.floorDiv(-1 - originX, stride), tz0 = Math.floorDiv(-1 - originZ, stride);
            int tx1 = Math.floorDiv(width + 1 - originX, stride), tz1 = Math.floorDiv(height + 1 - originZ, stride);
            var grid = new RegionalSpill.Grid(originX + tx0 * stride, originZ + tz0 * stride, stride,
                tx1 - tx0 + 1, tz1 - tz0 + 1);
            var t = new Terrain(grid, Float.NaN);
            var cell = new float[2];
            for (int z = 0, p = 0; z < grid.height(); z++) {
                for (int x = 0; x < grid.width(); x++, p++) {
                    int wx = grid.x0() + x, wz = grid.z0() + z;
                    t.type[p] = MISSING;
                    if (wx < 0 || wz < 0 || wx >= width || wz >= height) continue;
                    cell[1] = Float.NaN;
                    t.type[p] = world.at(wx, wz, cell);
                    t.ground[p] = cell[0];
                    t.water[p] = t.type[p] == WET ? cell[1] : Float.NaN;
                }
            }
            return t;
        }

        Terrain copy() {
            return new Terrain(this);
        }

        /** Index of a column given relative to the grid origin. */
        int at(int x, int z) {
            return z * grid.width() + x;
        }

        int world(int x, int z) {
            return at(x - grid.x0(), z - grid.z0());
        }

        void dry(int p, float height) {
            type[p] = DRY;
            ground[p] = height;
            water[p] = Float.NaN;
        }

        void wet(int p, float bed, float level) {
            type[p] = WET;
            ground[p] = bed;
            water[p] = level;
        }

        void missing(int p) {
            type[p] = MISSING;
            ground[p] = Float.NaN;
            water[p] = Float.NaN;
        }

        @Override
        public void read(int x0, int z0, int edge, float[] ground, float[] water, byte[] type) {
            int x = x0 - grid.x0(), z = z0 - grid.z0();
            for (int j = 0; j < edge; j++) {
                int from = at(x, z + j), to = j * edge;
                System.arraycopy(this.ground, from, ground, to, edge);
                System.arraycopy(this.water, from, water, to, edge);
                System.arraycopy(this.type, from, type, to, edge);
            }
        }

        Terrain with(Map<Long, Double> heights) {
            Terrain out = copy();
            for (var entry : heights.entrySet()) {
                long column = entry.getKey();
                int p = world((int) column, (int) (column >> 32));
                if (type[p] != DRY) throw new AssertionError("fill must be dry");
                out.ground[p] = entry.getValue().floatValue();
            }
            return out;
        }
    }

    private record Node(int position, float level) implements Comparable<Node> {
        public int compareTo(Node b) {
            return Float.compare(level, b.level);
        }
    }

    /** Whole-rectangle minimax levels, without panels or separators. */
    static float[] oracle(Terrain t) {
        int w = t.grid.width(), h = t.grid.height();
        var level = new float[w * h];
        Arrays.fill(level, Float.POSITIVE_INFINITY);
        var queue = new PriorityQueue<Node>();
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int p = t.at(x, z);
                if (t.type[p] == MISSING) level[p] = Float.NEGATIVE_INFINITY;
                else if (t.type[p] == WET) level[p] = t.water[p];
                else if (x == 0 || z == 0 || x == w - 1 || z == h - 1) level[p] = t.ground[p];
                else continue;
                queue.add(new Node(p, level[p]));
            }
        }
        while (!queue.isEmpty()) {
            var node = queue.remove();
            int p = node.position, x = p % w, z = p / w;
            if (node.level != level[p]) continue;
            if (x > 0) relax(t, level, queue, p - 1, node.level);
            if (x < w - 1) relax(t, level, queue, p + 1, node.level);
            if (z > 0) relax(t, level, queue, p - w, node.level);
            if (z < h - 1) relax(t, level, queue, p + w, node.level);
        }
        return level;
    }

    private static void relax(Terrain t, float[] level, PriorityQueue<Node> queue, int q, float incoming) {
        if (t.type[q] != DRY) return;
        float crest = Math.max(incoming, t.ground[q]);
        if (crest >= level[q]) return;
        level[q] = crest;
        queue.add(new Node(q, crest));
    }

    static boolean closed(Terrain t, float[] level, int p) {
        return t.type[p] == DRY && level[p] - t.ground[p] > 0.5f;
    }

    static Map<Long, Double> expected(Terrain old, float[] before, Terrain formed, float[] after, int[] deepened) {
        return expected(old, before, formed, after, deepened, null, null);
    }

    /**
     * The fills the oracle asks for. New closures fill to their spill level, and so do their margins: the
     * dry columns up to half a block below their spill level that are connected to a new closure through
     * such columns. A connected group of old hollows that deepen by more than half a block fills to the
     * level where it touches a new closure or a margin, and otherwise rises to the height that keeps its
     * old depth. Ground that these fills enclose and leave below their level rises to it, unless a column of
     * it lies more than four blocks below.
     */
    static Map<Long, Double> expected(Terrain old, float[] before, Terrain formed, float[] after, int[] deepened,
                                      int[] margins, int[] enclosed) {
        var out = new HashMap<Long, Double>();
        int w = formed.grid.width(), h = formed.grid.height();
        byte[] kind = new byte[after.length];
        for (int p = 0; p < after.length; p++) {
            if (formed.type[p] == DRY && after[p] - formed.ground[p] > 0f && after[p] - formed.ground[p] <= 0.5f) kind[p] = 4;
            if (!closed(formed, after, p)) continue;
            boolean earlier = closed(old, before, p);
            boolean deeper = earlier && (after[p] - formed.ground[p]) - (before[p] - old.ground[p]) > 0.5f;
            if (earlier && !deeper) continue;
            kind[p] = (byte) (deeper ? 2 : 1);
            if (deeper && deepened != null) deepened[0]++;
            if (!deeper) out.put(DrainageJoins.key(formed.grid.x0() + p % w, formed.grid.z0() + p / w), (double) after[p]);
        }
        int[] stack = new int[after.length], group = new int[after.length];
        // Margins: shallow columns reached from a new closure through shallow columns. They become kind 1.
        boolean[] reached = new boolean[after.length];
        for (int start = 0; start < after.length; start++) {
            if (kind[start] != 1 || reached[start]) continue;
            int top = 0;
            stack[top++] = start;
            reached[start] = true;
            while (top != 0) {
                int p = stack[--top], x = p % w, z = p / w;
                for (int k = 0; k < 4; k++) {
                    int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
                    if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                    int n = nz * w + nx;
                    if (reached[n] || kind[n] != 1 && kind[n] != 4) continue;
                    reached[n] = true;
                    stack[top++] = n;
                }
            }
        }
        for (int p = 0; p < after.length; p++) {
            if (kind[p] != 4 || !reached[p]) continue;
            kind[p] = 1;
            if (margins != null) margins[0]++;
            out.put(DrainageJoins.key(formed.grid.x0() + p % w, formed.grid.z0() + p / w), (double) after[p]);
        }
        for (int start = 0; start < after.length; start++) {
            if (kind[start] != 2) continue;
            int top = 0, size = 0;
            boolean beside = false;
            stack[top++] = start;
            kind[start] = 3;
            while (top != 0) {
                int p = stack[--top], x = p % w, z = p / w;
                group[size++] = p;
                for (int k = 0; k < 4; k++) {
                    int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
                    if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                    int n = nz * w + nx;
                    if (kind[n] == 1) beside = true;
                    else if (kind[n] == 2) {
                        kind[n] = 3;
                        stack[top++] = n;
                    }
                }
            }
            for (int i = 0; i < size; i++) {
                int p = group[i];
                float to = beside ? after[p] : after[p] - (before[p] - old.ground[p]);
                // Kind 5: a hollow that rose by its growth only, and still lies below its level.
                if (!beside) kind[p] = 5;
                out.put(DrainageJoins.key(formed.grid.x0() + p % w, formed.grid.z0() + p / w), (double) to);
            }
        }
        // The statement of the rule, not the plan's way to it: a connected component of the columns that are
        // not filled to their level, none of them on the edge of the grid, all of them dry ground below the
        // one level of the filled columns around the component, and none more than four blocks below it.
        boolean[] seen = new boolean[after.length];
        for (int start = 0; start < after.length; start++) {
            if (kind[start] == 1 || kind[start] == 3 || seen[start]) continue;
            int top = 0, size = 0;
            boolean inside = true;
            float lowest = Float.POSITIVE_INFINITY, highest = Float.NEGATIVE_INFINITY;
            stack[top++] = start;
            seen[start] = true;
            while (top != 0) {
                int p = stack[--top], x = p % w, z = p / w;
                group[size++] = p;
                if (x == 0 || z == 0 || x == w - 1 || z == h - 1) inside = false;
                for (int k = 0; k < 4; k++) {
                    int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
                    if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                    int n = nz * w + nx;
                    if (kind[n] == 1 || kind[n] == 3) {
                        lowest = Math.min(lowest, after[n]);
                        highest = Math.max(highest, after[n]);
                    } else if (!seen[n]) {
                        seen[n] = true;
                        stack[top++] = n;
                    }
                }
            }
            if (!inside || lowest > highest) continue;
            boolean below = true;
            for (int i = 0; i < size && below; i++) {
                int p = group[i];
                float ground = kind[p] == 5 ? after[p] - (before[p] - old.ground[p]) : formed.ground[p];
                below = formed.type[p] == DRY && ground < lowest && lowest - formed.ground[p] <= 4f;
            }
            if (!below) continue;
            if (lowest != highest) throw new AssertionError("the fills around an enclosed hollow stand at two levels");
            for (int i = 0; i < size; i++) {
                int p = group[i];
                if (kind[p] != 5 && enclosed != null) enclosed[0]++;
                out.put(DrainageJoins.key(formed.grid.x0() + p % w, formed.grid.z0() + p / w), (double) lowest);
            }
        }
        return out;
    }

    /** Closed columns of the joined surface that the old surface did not have, and old ones that deepened. */
    static int[] residual(Terrain old, float[] before, Terrain joined) {
        float[] after = oracle(joined);
        int added = 0, deeper = 0;
        for (int p = 0; p < after.length; p++) {
            if (!closed(joined, after, p)) continue;
            if (!closed(old, before, p)) added++;
            else if ((after[p] - joined.ground[p]) - (before[p] - old.ground[p]) > 0.5f) deeper++;
        }
        return new int[]{added, deeper};
    }

    /** Exactly the panels in which a sample differs. */
    static boolean[] changed(Terrain old, Terrain formed) {
        var grid = old.grid;
        var out = new boolean[grid.panels()];
        for (int tz = 0; tz < grid.tilesZ(); tz++) {
            for (int tx = 0; tx < grid.tilesX(); tx++) {
                boolean differs = false;
                for (int z = tz * grid.stride(); z <= (tz + 1) * grid.stride() && !differs; z++) {
                    for (int x = tx * grid.stride(); x <= (tx + 1) * grid.stride(); x++) {
                        int p = old.at(x, z);
                        if (old.type[p] != formed.type[p]
                                || Float.floatToRawIntBits(old.ground[p]) != Float.floatToRawIntBits(formed.ground[p])
                                || Float.floatToRawIntBits(old.water[p]) != Float.floatToRawIntBits(formed.water[p])) {
                            differs = true;
                            break;
                        }
                    }
                }
                out[tz * grid.tilesX() + tx] = differs;
            }
        }
        return out;
    }

    static RegionalSpill spill(Terrain old, Terrain formed, boolean[] changed, RowParallel pool) {
        return RegionalSpill.measure(old.grid, RegionalSpill.Surface.of(old), RegionalSpill.Surface.of(formed), changed,
            new RegionalSpill.Workers(pool, null, SolveControl.NONE));
    }

    static StitchedFillPlan.Plan plan(Terrain old, Terrain formed, boolean[] changed, int threads) {
        return plan(old, formed, changed, threads, null);
    }

    static StitchedFillPlan.Plan plan(Terrain old, Terrain formed, boolean[] changed, int threads,
                                      RegionalSpill.Cache cache) {
        try (var pool = new RowParallel(threads, null, SolveControl.NONE)) {
            return StitchedFillPlan.measure(old.grid, RegionalSpill.Surface.of(old), RegionalSpill.Surface.of(formed),
                changed, new RegionalSpill.Workers(pool, null, SolveControl.NONE), cache);
        }
    }

    static StitchedRaiseCaps.Result caps(Terrain old, Terrain formed, boolean[] changed, float depth) {
        return caps(old, formed, changed, depth, null, false);
    }

    static StitchedRaiseCaps.Result caps(Terrain old, Terrain formed, boolean[] changed, float depth,
                                         RegionalSpill.Cache cache, boolean earlierIsBase) {
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            return StitchedRaiseCaps.measure(old.grid, RegionalSpill.Surface.of(old), RegionalSpill.Surface.of(formed),
                changed, depth, new RegionalSpill.Workers(pool, null, SolveControl.NONE), cache, earlierIsBase);
        }
    }

    static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
