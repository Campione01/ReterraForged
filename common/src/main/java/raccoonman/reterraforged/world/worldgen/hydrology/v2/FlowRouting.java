package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Stage 1. Steepest-descent receivers with a fixed per-node dither between the steepest link and its steeper 45-degree
 * neighbour (against the 8-direction bias), the downstream-first stack and rain-weighted area.
 * <p>
 * The stack is a depth-first walk from every outlet (base node with donors) in index order, so each outlet's basin is one
 * contiguous range. Outlets are grouped into a fixed number of chunks; chunks are independent drainage basins, so the
 * sequential passes (area, incision, repair) can run one chunk per task and still give the same bytes for any thread count.
 * Donors are found by scanning the 8 neighbours for a receiver pointing back, so no donor lists are built.
 */
public final class FlowRouting {
    /** Fixed number of outlet chunks; independent of the thread count by design. */
    public static final int CHUNKS = 1024;

    private final Lattice lattice;
    public final int[] receiver;
    /** Direction index of the receiver link, -1 for base nodes. */
    public final byte[] direction;
    /** Nodes in downstream-to-upstream order: every node comes after its receiver. */
    public final int[] stack;
    public int stackSize;
    public final float[] area;
    /** Stack range of chunk c is [chunkStart[c], chunkStart[c + 1]). */
    public final int[] chunkStart = new int[CHUNKS + 1];
    public int chunkCount;
    /** Number of outlets (base nodes with donors); every other stack entry is an active node. */
    public int outletCount;

    private final byte[] outlet;
    private int[] roots = new int[1024];
    /** Index bands in which the outlets are collected in parallel (any number gives the same order). */
    private static final int ROOT_BANDS = 64;
    private final int[][] bandRoots = new int[ROOT_BANDS][];
    private final int[] bandLength = new int[ROOT_BANDS];
    private final int[][] chunkNodes = new int[CHUNKS][];
    private final int[] chunkLength = new int[CHUNKS];
    private final int[][] chunkPending = new int[CHUNKS][];

    public FlowRouting(Lattice lattice) {
        this.lattice = lattice;
        int n = lattice.size;
        receiver = new int[n];
        direction = new byte[n];
        stack = new int[n];
        area = new float[n];
        outlet = new byte[n];
    }

    /** Uniform hash in [0, 1) that depends only on (seed, node). */
    static double ditherHash(int seed, int node) {
        int h = seed * 0x9E3779B1 + node * 0x85EBCA6B;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        h ^= h >>> 15;
        h *= 0x846CA68B;
        h ^= h >>> 16;
        return (h >>> 8) * (1.0 / 16777216.0);
    }

    /**
     * Receivers for rows [rowFrom, rowTo). A pure function of z and the previous area, so rows may be computed in any order or
     * in parallel. {@code previousArea} may be null (no node is stable yet).
     */
    public void computeReceivers(ErosionState st, ErosionParameters p, float[] previousArea, int rowFrom, int rowTo) {
        float[] z = st.z;
        byte[] flags = st.flags;
        int[] off = lattice.offset;
        double[] inv = lattice.inverseDistance;
        double dither = p.dither;
        double areaStable = p.areaStable;
        int from = rowFrom * lattice.width;
        int to = rowTo * lattice.width;
        for (int i = from; i < to; i++) {
            if ((flags[i] & NodeFlags.BASE) != 0) {
                receiver[i] = -1;
                direction[i] = -1;
                continue;
            }
            float zi = z[i];
            int best = -1;
            double bestSlope = 0.0;
            for (int k = 0; k < 8; k++) {
                double s = (zi - z[i + off[k]]) * inv[k];
                if (s > bestSlope) {
                    bestSlope = s;
                    best = k;
                }
            }
            if (best < 0) throw new IllegalStateException("node " + i + " has no lower neighbour (pit)");
            if (dither > 0.0 && (previousArea == null || previousArea[i] < areaStable)) {
                int left = (best + 7) & 7;
                int right = (best + 1) & 7;
                double sl = (zi - z[i + off[left]]) * inv[left];
                double sr = (zi - z[i + off[right]]) * inv[right];
                int side = sl >= sr ? left : right;
                double sideSlope = Math.max(sl, sr);
                if (sideSlope > 0.0) {
                    double pSide = sideSlope / (bestSlope + sideSlope);
                    if (ditherHash(p.seed, i) < pSide * dither) best = side;
                }
            }
            receiver[i] = i + off[best];
            direction[i] = (byte) best;
        }
    }

    /** Builds the stack: outlets in index order, depth-first per outlet, chunks walked in parallel and concatenated in order. */
    public void buildStack(ErosionState st, RowParallel parallel) {
        int w = lattice.width;
        int rows = lattice.height;
        parallel.forRows(rows, (a, b) -> java.util.Arrays.fill(outlet, a * w, b * w, (byte) 0));
        // Only the value 1 is ever written, so concurrent writes to one outlet are harmless.
        parallel.forRows(rows, (a, b) -> {
            for (int i = a * w, e = b * w; i < e; i++) {
                int r = receiver[i];
                if (r >= 0 && receiver[r] < 0) outlet[r] = 1;
            }
        });
        int count;
        if (parallel.threads() <= 1) {
            count = 0;
            for (int i = 0; i < lattice.size; i++) {
                if (outlet[i] == 0) continue;
                if (count == roots.length) roots = java.util.Arrays.copyOf(roots, count * 2);
                roots[count++] = i;
            }
        } else {
            parallel.forTasks(ROOT_BANDS, this::collectRootBand);
            count = 0;
            for (int b = 0; b < ROOT_BANDS; b++) count += bandLength[b];
            if (count > roots.length) roots = java.util.Arrays.copyOf(roots, Math.max(count, roots.length * 2));
            // Contiguous bands scanned upward concatenate in band order into the serial scan's index order.
            int at = 0;
            for (int b = 0; b < ROOT_BANDS; b++) {
                System.arraycopy(bandRoots[b], 0, roots, at, bandLength[b]);
                at += bandLength[b];
            }
        }
        int rootCount = count;
        outletCount = count;
        int chunks = Math.max(1, Math.min(CHUNKS, rootCount));
        chunkCount = chunks;
        parallel.forTasks(chunks, c -> walkChunk(c, (int) ((long) rootCount * c / chunks), (int) ((long) rootCount * (c + 1) / chunks)));
        int offset = 0;
        for (int c = 0; c < chunks; c++) {
            chunkStart[c] = offset;
            offset += chunkLength[c];
        }
        chunkStart[chunks] = offset;
        stackSize = offset;
        parallel.forTasks(chunks, c -> System.arraycopy(chunkNodes[c], 0, stack, chunkStart[c], chunkLength[c]));
    }

    /** Outlets of the index band b of ROOT_BANDS equal bands, in index order. */
    private void collectRootBand(int b) {
        int from = (int) ((long) lattice.size * b / ROOT_BANDS);
        int to = (int) ((long) lattice.size * (b + 1) / ROOT_BANDS);
        int[] nodes = bandRoots[b] == null ? new int[64] : bandRoots[b];
        int len = 0;
        for (int i = from; i < to; i++) {
            if (outlet[i] == 0) continue;
            if (len == nodes.length) nodes = java.util.Arrays.copyOf(nodes, len * 2);
            nodes[len++] = i;
        }
        bandRoots[b] = nodes;
        bandLength[b] = len;
    }

    private void walkChunk(int c, int rootFrom, int rootTo) {
        int[] out = chunkNodes[c] == null ? new int[256] : chunkNodes[c];
        int[] pending = chunkPending[c] == null ? new int[64] : chunkPending[c];
        int len = 0;
        int[] off = lattice.offset;
        int w = lattice.width;
        int h = lattice.height;
        for (int q = rootFrom; q < rootTo; q++) {
            int top = 0;
            pending[top++] = roots[q];
            while (top > 0) {
                int node = pending[--top];
                if (len == out.length) out = java.util.Arrays.copyOf(out, len * 2);
                out[len++] = node;
                if (top + 8 > pending.length) pending = java.util.Arrays.copyOf(pending, pending.length * 2);
                boolean edge = receiver[node] < 0 && lattice.onBorder(node);
                int x = node % w;
                int zz = node / w;
                // Push in reverse direction order so donors come off the pending stack in direction order.
                for (int k = 7; k >= 0; k--) {
                    if (edge) {
                        int nx = x + Lattice.DX[k];
                        int nz = zz + Lattice.DZ[k];
                        if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                    }
                    int j = node + off[k];
                    if (receiver[j] == node) pending[top++] = j;
                }
            }
        }
        chunkNodes[c] = out;
        chunkPending[c] = pending;
        chunkLength[c] = len;
    }

    /** Rain-weighted drainage area in blocks^2, accumulated upstream-first within each chunk. */
    public void accumulateArea(ErosionState st, RowParallel parallel) {
        accumulateArea(st, parallel, 1.0);
    }

    void accumulateArea(ErosionState st, RowParallel parallel, double rainMultiplier) {
        double cell = lattice.cellArea() * rainMultiplier;
        float[] rain = st.rain;
        byte[] flags = st.flags;
        int w = lattice.width;
        parallel.forRows(lattice.height, (a, b) -> {
            for (int i = a * w, e = b * w; i < e; i++) {
                area[i] = (flags[i] & NodeFlags.BASE) != 0 ? 0f : (float) (cell * rain[i]);
            }
        });
        parallel.forTasks(chunkCount, c -> {
            for (int k = chunkStart[c + 1] - 1, e = chunkStart[c]; k >= e; k--) {
                int i = stack[k];
                int r = receiver[i];
                if (r >= 0) area[r] += area[i];
            }
        });
    }

    /** Number of stack entries that are active nodes; must equal the active count when every node drains. */
    public int activeInStack(ErosionState st) {
        int c = 0;
        for (int k = 0; k < stackSize; k++) if (st.active(stack[k])) c++;
        return c;
    }
}
