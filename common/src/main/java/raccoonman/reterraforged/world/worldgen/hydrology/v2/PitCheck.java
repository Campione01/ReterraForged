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

    private PitCheck() {
    }

    public static Report check(ErosionState st) {
        return check(st, SolveControl.NONE);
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
        NodeHeap heap = new NodeHeap(1 << 16);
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
        int visited = 0;
        while (!heap.isEmpty()) {
            if ((++visited & 0xFFFF) == 0) control.check();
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
        return r;
    }
}
