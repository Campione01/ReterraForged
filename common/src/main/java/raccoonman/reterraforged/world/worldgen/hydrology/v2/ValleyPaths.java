package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Follow a dry survey across panel boundaries. Only a real outlet or a
 * previously certified suffix closes a path. A full stack, hash collision
 * in the memo, or a failed stride cannot establish drainage.
 */
final class ValleyPaths {
    // Columns with a route to an outlet, each with the highest ground behind it. A search stands on a column only when
    // that one is below its limit, so the column itself does not count.
    private interface Known {
        /** Infinite without a route. */
        float limit(long column);

        void add(long column, float limit);
    }

    private ValleySection section;
    private TerraceDrainage.HeightSource source;
    private final SolveControl control;
    private final int pitch, h, width;
    private final int[] receivers;
    private final long[] stack, visited;
    private final float[] peak;
    private final byte[] directions;
    private final int[] stamp;
    private final Known known;
    private int serial, length, used;
    // The heights the present search reads first, left by a search ahead of it.
    private float[] tape;
    private int at, end;
    // The heights sampled here, in their order, if anyone wants them.
    private final float[] kept;
    private long sampled;

    ValleyPaths(ValleySection section, TerraceDrainage.HeightSource source,
                ValleyGradeProjection.Inputs in, ValleyGradeProjection.Workspace workspace) {
        this(in, capacity(in.flow().receiver.length), new Memo(workspace, capacity(in.flow().receiver.length)), null);
        this.section = section;
        this.source = source;
    }

    private ValleyPaths(ValleyGradeProjection.Inputs in, int n, Known known, float[] kept) {
        this.known = known;
        this.kept = kept;
        control = in.control();
        h = (int) in.state().lattice.spacing;
        width = in.state().lattice.width;
        pitch = Math.max(1, h / 4);
        receivers = in.flow().receiver;
        stack = new long[n];
        peak = new float[n];
        directions = new byte[n];
        visited = new long[n * 2];
        stamp = new int[n * 2];
    }

    static int capacity(int nodes) {
        return Integer.highestOneBit(Math.clamp(nodes, 1024, 65536));
    }

    static long bytes(int n) { return searchBytes(n) + 96L * n; }

    private static long searchBytes(int n) { return 1024L + (13L + 24L) * n; }

    /** Heights this one has sampled itself so far. */
    long sampled() { return sampled; }

    private static final class Memo implements Known {
        private final long[] cached;
        private final float[] limit;

        Memo(ValleyGradeProjection.Workspace workspace, int n) {
            workspace.claim(bytes(n));
            cached = new long[n * 8];
            limit = new float[n * 8];
        }

        @Override public float limit(long k) {
            int j = hash(k) & (cached.length - 1);
            return cached[j] == k ? limit[j] : Float.POSITIVE_INFINITY;
        }

        @Override public void add(long k, float top) {
            int j = hash(k) & (cached.length - 1);
            if (cached[j] != k || limit[j] > top) {
                cached[j] = k;
                limit[j] = top;
            }
        }
    }

    /**
     * Runs ahead of the search that decides, one for each lane of a survey. Until one of the two ends, both take the same
     * steps, so the heights one reads are a prefix of what the other reads. The scout decides nothing. Even when it
     * finds no outlet the other one may, as a link between two visited nodes is never read, and the memo can know a
     * route that leaves there. The caller has claimed {@link #bytes} and once for all lanes {@link #hintBytes}.
     */
    static final class Scout {
        private final ValleyPaths paths;
        private final Hints hints;
        /** The heights of the last search in the order it has read them, {@link #size} of them. */
        final float[] heights;
        int size;

        static long bytes(int nodes, int heights) { return 64 + searchBytes(nodes) + 4L * heights; }

        static long hintBytes(int nodes) { return 64 + 32L * nodes; }

        /** What the scouts of a survey share. The number of nodes is a power of two, as in {@link #capacity}. */
        static AtomicLongArray hints(int nodes) { return new AtomicLongArray(4 * nodes); }

        Scout(ValleyGradeProjection.Inputs in, int nodes, int heights, AtomicLongArray hints) {
            this.hints = new Hints(hints);
            this.heights = new float[heights];
            paths = new ValleyPaths(in, nodes, this.hints, this.heights);
        }

        void search(int site, long low, double allowance, ValleySection samples, TerraceDrainage.HeightSource terrain) {
            hints.site = site;
            paths.sampled = 0;
            paths.drainsAt(low, allowance, samples, terrain, null, 0, 0);
            size = (int) Math.min(paths.sampled, heights.length);
        }
    }

    // Routes the scouts have found, each with its site. The lanes share the array without any order, so an entry can be
    // stale or mixed from two others. It only ends a search ahead, and the one that decides goes on from there.
    private static final class Hints implements Known {
        private final AtomicLongArray routes;
        private int site;

        Hints(AtomicLongArray routes) { this.routes = routes; }

        private int slot(long k) { return hash(k) & (routes.length() / 2 - 1) << 1; }

        // The search that decides comes here before a later site has left its route.
        @Override public float limit(long k) {
            int j = slot(k);
            long route = routes.getOpaque(j + 1);
            return routes.getOpaque(j) == k + 1 && (int) (route >> 32) < site ? Float.intBitsToFloat((int) route) : Float.POSITIVE_INFINITY;
        }

        @Override public void add(long k, float top) {
            if (limit(k) <= top) return;
            int j = slot(k);
            routes.setOpaque(j + 1, (long) site << 32 | Integer.toUnsignedLong(Float.floatToRawIntBits(top)));
            routes.setOpaque(j, k + 1);
        }
    }

    private static int hash(long key) {
        long a = key * 0x9e3779b97f4a7c15L;
        return (int) (a ^ (a >>> 32));
    }

    private static long key(int x, int z) { return ((long) z << 32) | Integer.toUnsignedLong(x); }

    private int slot(long k) {
        int i = hash(k) & (stamp.length - 1);
        while (stamp[i] == serial && visited[i] != k) i = (i + 1) & (stamp.length - 1);
        return i;
    }

    private void visit(long k, int i, float edge) {
        stamp[i] = serial;
        visited[i] = k;
        used++;
        stack[length] = k;
        peak[length] = edge;
        directions[length++] = 0;
    }

    private boolean finish(float barrier) {
        while (length > 0) {
            int p = --length;
            if ((p & 4095) == 0) control.check();
            known.add(stack[p], barrier);
            barrier = Math.max(barrier, peak[p]);
        }
        return true;
    }

    private float read(int x, int z) {
        if (at < end) return tape[at++];
        float ground = (float) section.survey(x, z, source);
        if (kept != null && sampled < kept.length) kept[(int) sampled] = ground;
        sampled++;
        return ground;
    }

    // Try the direction of the receiver first, but require block-level
    // evidence on each link, including both halves of a diagonal turn.
    static long descend(long low, int h, ValleySection section, TerraceDrainage.HeightSource source) {
        int x = (int) low, z = (int) (low >> 32);
        double value = section.survey(x, z, source);
        // The coarse trough may be on the edge of its search cell. Follow
        // the connected fall into the adjacent half-cell before setting
        // the path ceiling, staying in the span tested by the panel.
        for (int step = 0; step < h / 2; step++) {
            int nx = x, nz = z;
            for (int direction = 0; direction < 4; direction++) {
                int px = x + (direction == 1 ? -1 : direction == 2 ? 1 : 0);
                int pz = z + (direction == 0 ? -1 : direction == 3 ? 1 : 0);
                double next = section.survey(px, pz, source);
                if (Double.isFinite(next) && next < value) {
                    value = next;
                    nx = px;
                    nz = pz;
                }
            }
            if (x == nx && z == nz) break;
            x = nx;
            z = nz;
        }
        return key(x, z);
    }

    boolean drains(long low, double allowance) {
        return drainsAt(descend(low, h, section, source), allowance, section, source, null, 0, 0);
    }

    /**
     * Descent reads only frozen samples. The DFS, including memo collisions and
     * the order of successful suffix writes, runs in site order, on one lane at a time.
     * The tape between the two bounds holds the first heights it reads, left by a
     * {@link Scout} that has started at the same low. It samples the others itself.
     */
    boolean drainsAt(long low, double allowance, ValleySection samples, TerraceDrainage.HeightSource terrain,
                     float[] tape, int from, int to) {
        section = samples;
        source = terrain;
        this.tape = tape;
        at = from;
        end = to;
        float start = read((int) low, (int) (low >> 32));
        double ceiling = start + allowance;
        serial++;
        length = used = 0;
        visit(low, slot(low), start);
        while (length > 0) {
            if ((used & 4095) == 0) control.check();
            int top = length - 1;
            long k = stack[top];
            int x = (int) k, z = (int) (k >> 32);
            float limit = known.limit(k);
            if (limit <= ceiling) return finish(limit);
            if (directions[top] == 4) {
                length--;
                continue;
            }
            if (used >= stack.length) return false;
            int a = (x + h / 2) / h, b = (z + h / 2) / h;
            int r = receivers[b * width + a];
            int dx = r < 0 ? 0 : (r % width) * h - x;
            int dz = r < 0 ? 0 : (r / width) * h - z;
            int direction = directions[top]++;
            boolean horizontal = (Math.abs(dx) >= Math.abs(dz)) == (direction == 0 || direction == 3);
            int sign = (horizontal ? dx : dz) < 0 ? -1 : 1;
            if (direction >= 2) sign = -sign;
            int sx = horizontal ? sign : 0, sz = horizontal ? 0 : sign;
            long next = key(x + pitch * sx, z + pitch * sz);
            int slot = slot(next);
            if (stamp[slot] == serial) continue;
            float max = Float.NEGATIVE_INFINITY;
            for (int d = 1; d <= pitch; d++) {
                float value = read(x + d * sx, z + d * sz);
                if (value > ceiling) break;
                if (!Float.isFinite(value)) return finish(max);
                max = Math.max(value, max);
                if (d == pitch) visit(next, slot, max);
            }
        }
        return false;
    }
}
