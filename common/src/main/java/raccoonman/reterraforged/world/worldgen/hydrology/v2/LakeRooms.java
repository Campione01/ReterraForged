package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Per lake: its nodes, its unfilled volume and its fill (node heights), its cap and its delta length (blocks). */
final class LakeRooms {
    private static final int LAKES_PER_TASK = 32;

    private final Lattice lattice;
    int[] nodes = {};
    double[] volume = {}, filled = {}, capacity = {}, length = {};

    LakeRooms(Lattice lattice) { this.lattice = lattice; }

    long heldBytes() {
        return SolverColumns.bytes(nodes) + SolverColumns.bytes(volume) + SolverColumns.bytes(filled) + SolverColumns.bytes(capacity)
            + SolverColumns.bytes(length);
    }

    /** Measures every lake after lakes changed. Without workers or a free node column it goes over the lattice alone. */
    void measure(ErosionState st, ErosionParameters p, FlowRouting routing, RowParallel parallel) {
        int lakes = st.lakeCount;
        if (nodes.length < lakes) {
            int size = Math.max(lakes, 2 * nodes.length);
            nodes = new int[size];
            volume = new double[size];
            filled = new double[size];
            capacity = new double[size];
            length = new double[size];
        }
        Arrays.fill(nodes, 0, lakes, 0);
        Arrays.fill(volume, 0, lakes, 0.0);
        Arrays.fill(filled, 0, lakes, 0.0);
        if (parallel != null && routing != null && routing.exitScratch != null && routing.exitScratch.length == lattice.size) {
            measureRuns(st, p, routing.exitScratch, parallel);
        } else {
            for (int i = 0; i < lattice.size; i++) {
                int lake = lakeAt(st, i);
                if (lake >= 0) add(st, lake, i);
            }
            for (int lake = 0; lake < lakes; lake++) close(p, lake);
        }
        st.lakesChanged = false;
    }

    /** What the fill of a lake may still grow by, node heights. */
    boolean open(int lake) { return capacity[lake] > filled[lake]; }

    private static int lakeAt(ErosionState st, int node) { return (st.flags[node] & NodeFlags.LAKE) == 0 ? -1 : st.lakeId.get(node); }

    private void add(ErosionState st, int lake, int node) {
        nodes[lake]++;
        volume[lake] += Math.max(0.0, (double) st.lakeLevel[lake] - st.bedAt(node));
        filled[lake] += st.lakeBedFill.get(node);
    }

    private void close(ErosionParameters p, int lake) {
        capacity[lake] = SedimentTransport.lakeCap(p, nodes[lake], volume[lake]);
        length[lake] = p.lakeDeltaLength * Math.sqrt(nodes[lake] * lattice.cellArea());
    }

    // A lake is a chain of runs of consecutive nodes, linked at their first nodes. This keeps the order of the sums.
    private void measureRuns(ErosionState st, ErosionParameters p, int[] next, RowParallel parallel) {
        int size = lattice.size, bands = LakeEvolution.bands(size);
        int[] runs = new int[bands], first = new int[st.lakeCount];
        parallel.forTasks(bands, b -> {
            int from = LakeEvolution.edge(size, b, bands), to = LakeEvolution.edge(size, b + 1, bands);
            int count = 0, before = from == 0 ? -1 : lakeAt(st, from - 1);
            for (int i = from; i < to; i++) {
                int lake = lakeAt(st, i);
                if (lake >= 0 && lake != before) next[from + count++] = i;
                before = lake;
            }
            runs[b] = count;
        });
        Arrays.fill(first, -1);
        // No run begins before its place in the list, so the links may overwrite the list from its end.
        for (int b = bands - 1; b >= 0; b--) {
            for (int from = LakeEvolution.edge(size, b, bands), q = from + runs[b] - 1; q >= from; q--) {
                int run = next[q], lake = st.lakeId.get(run);
                next[run] = first[lake];
                first[lake] = run;
            }
        }
        parallel.forTasks(Math.ceilDiv(first.length, LAKES_PER_TASK), task -> {
            for (int lake = task * LAKES_PER_TASK, end = Math.min(first.length, lake + LAKES_PER_TASK); lake < end; lake++) {
                for (int run = first[lake]; run >= 0; run = next[run]) {
                    for (int i = run; i < size && lakeAt(st, i) == lake; i++) add(st, lake, i);
                }
                close(p, lake);
            }
        });
    }
}
