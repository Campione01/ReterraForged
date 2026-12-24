package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The route search before the lanes searched ahead, unchanged. */
final class LegacyPaths {
    private ValleySection section;
    private TerraceDrainage.HeightSource source;
    private final SolveControl control;
    private final int pitch, h, width;
    private final int[] receivers;
    private final long[] stack, visited, cached;
    private final float[] peak, limit;
    private final byte[] directions;
    private final int[] stamp;
    private int serial, length, used;

    LegacyPaths(ValleySection section, TerraceDrainage.HeightSource source,
                ValleyGradeProjection.Inputs in, ValleyGradeProjection.Workspace workspace) {
        this.section = section;
        this.source = source;
        this.control = in.control();
        h = (int) in.state().lattice.spacing;
        width = in.state().lattice.width;
        pitch = Math.max(1, h / 4);
        receivers = in.flow().receiver;
        int n = capacity(receivers.length);
        workspace.claim(bytes(n));
        stack = new long[n];
        peak = new float[n];
        directions = new byte[n];
        visited = new long[n * 2];
        stamp = new int[n * 2];
        cached = new long[n * 8];
        limit = new float[n * 8];
    }

    static int capacity(int nodes) {
        return Integer.highestOneBit(Math.clamp(nodes, 1024, 65536));
    }

    static long bytes(int n) { return 1024L + (13L + 24L + 96L) * n; }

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
            long k = stack[p];
            int j = hash(k) & (cached.length - 1);
            float top = Math.max(barrier, (float) section.survey((int) k, (int) (k >> 32), source));
            if (cached[j] != k || limit[j] > top) {
                cached[j] = k;
                limit[j] = top;
            }
            barrier = Math.max(top, peak[p]);
        }
        return true;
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
        return drainsAt(descend(low, h, section, source), allowance, section, source);
    }

    // Descent reads only frozen samples. The DFS, including memo collisions and
    // the order of successful suffix writes, runs in site order, on one lane at a time.
    boolean drainsAt(long low, double allowance, ValleySection samples, TerraceDrainage.HeightSource terrain) {
        section = samples;
        source = terrain;
        int lx = (int) low, lz = (int) (low >> 32);
        float start = (float) section.survey(lx, lz, source);
        double ceiling = start + allowance;
        serial++;
        length = used = 0;
        visit(low, slot(low), start);
        while (length > 0) {
            if ((used & 4095) == 0) control.check();
            int top = length - 1;
            long k = stack[top];
            int x = (int) k, z = (int) (k >> 32);
            int j = hash(k) & (cached.length - 1);
            if (cached[j] == k && limit[j] <= ceiling) return finish(limit[j]);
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
                float value = (float) section.survey(x + d * sx, z + d * sz, source);
                if (value > ceiling) break;
                if (!Float.isFinite(value)) return finish(max);
                max = Math.max(value, max);
                if (d == pitch) visit(next, slot, max);
            }
        }
        return false;
    }
}
