package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Final verification: local pits on z and a plain Priority-Flood over z that must raise no active node. */
public final class PitCheck {
    public static final class Report {
        /** Active nodes with no strictly lower neighbour. */
        public int localPits;
        /** Active nodes a pure Priority-Flood would raise (closed depressions, including flat ones). */
        public int floodRaised;
        public double maxFloodRaise;
    }

    private static final int INITIAL_HEAP = 1 << 16;

    // Each node enters the flood once. At a doubling one old column overlaps both new columns.
    static long workspace(int nodes) { return workspace(nodes, nodes, HeapRegions.NONE); }

    /** The same when the flood starts at the fixed nodes beside active ones and all of these are {@code reach} nodes. */
    static long workspace(int nodes, int reach, HeapRegions regions) {
        long capacity = reach <= INITIAL_HEAP ? INITIAL_HEAP : 2L * Integer.highestOneBit(reach - 1);
        long copy = capacity == INITIAL_HEAP ? 0L : regions.array(2L * capacity);
        return regions.array(nodes) + regions.array(4L * nodes) + 2L * regions.array(4L * capacity) + copy;
    }

    private PitCheck() {
    }

    public static Report check(ErosionState st) {
        return check(st, SolveControl.NONE);
    }

    /**
     * The same report. The flood runs only when a local pit exists: otherwise every active node descends strictly to a
     * base node, each is first reached from a lower level, and nothing is raised. Null workers scan on the caller.
     */
    static Report check(ErosionState st, SolveControl control, RowParallel workers) {
        control.check();
        int w = st.lattice.width;
        int[] off = st.lattice.offset;
        float[] z = st.z;
        byte[] flags = st.flags;
        var pits = new java.util.concurrent.atomic.AtomicInteger();
        RowParallel.RowTask scan = (from, to) -> {
            int count = 0;
            for (int i = from * w; i < to * w; i++) {
                if ((flags[i] & NodeFlags.BASE) != 0) continue;
                boolean lower = false;
                for (int k = 0; k < 8 && !lower; k++) lower = z[i + off[k]] < z[i];
                if (!lower) count++;
            }
            if (count != 0) pits.addAndGet(count);
        };
        if (workers == null) scan.run(0, st.lattice.height);
        else workers.forRows(st.lattice.height, scan);
        return pits.get() == 0 ? new Report() : check(st, control);
    }

    public static Report check(ErosionState st, SolveControl control) {
        Lattice lat = st.lattice;
        int n = lat.size;
        int w = lat.width;
        int h = lat.height;
        float[] z = st.z;
        byte[] flags = st.flags;
        Report r = new Report();
        for (int i = 0; i < n; i++) {
            if ((flags[i] & NodeFlags.BASE) != 0) continue;
            boolean lower = false;
            for (int k = 0; k < 8 && !lower; k++) lower = z[i + lat.offset[k]] < z[i];
            if (!lower) r.localPits++;
        }
        byte[] closed = new byte[n];
        float[] level = new float[n];
        NodeHeap heap = new NodeHeap(INITIAL_HEAP);
        for (int i = 0; i < n; i++) {
            if ((flags[i] & NodeFlags.BASE) == 0) continue;
            closed[i] = 1;
            level[i] = z[i];
            int x = i % w;
            int zz = i / w;
            for (int k = 0; k < 8; k++) {
                int nx = x + Lattice.DX[k];
                int nz = zz + Lattice.DZ[k];
                if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                if ((flags[nz * w + nx] & NodeFlags.BASE) == 0) {
                    heap.push(z[i], i);
                    break;
                }
            }
        }
        try {
            flood(st, control, r, closed, level, heap);
        } finally {
            control.liveWorkspace(null);
        }
        return r;
    }

    private static void flood(ErosionState st, SolveControl control, Report r, byte[] closed, float[] level, NodeHeap heap) {
        int w = st.lattice.width, h = st.lattice.height;
        float[] z = st.z;
        int visited = 0;
        while (!heap.isEmpty()) {
            if ((++visited & 0xFFFF) == 0) {
                // Only the scheduler checkpoint borrows these columns. Drop its references
                // before a push can grow the heap, so each copy overlaps just one old column.
                try {
                    heap.reportFloodWorkspace(control, closed, level);
                    control.check();
                } finally {
                    control.liveWorkspace(null);
                }
            }
            int c = heap.pop();
            int cx = c % w;
            int cz = c / w;
            for (int k = 0; k < 8; k++) {
                int nx = cx + Lattice.DX[k];
                int nz = cz + Lattice.DZ[k];
                if (nx < 0 || nz < 0 || nx >= w || nz >= h) continue;
                int j = nz * w + nx;
                if (closed[j] != 0) continue;
                closed[j] = 1;
                if (z[j] <= level[c]) {
                    level[j] = level[c];
                    r.floodRaised++;
                    r.maxFloodRaise = Math.max(r.maxFloodRaise, level[c] - z[j]);
                } else {
                    level[j] = z[j];
                }
                heap.push(level[j], j);
            }
        }
    }
}
