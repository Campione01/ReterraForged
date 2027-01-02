package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.function.IntConsumer;

import it.unimi.dsi.fastutil.ints.IntArrayList;

/**
 * Cutting a sill can lower a line of flood parents through an already filled basin. A cut still above its
 * bed is submerged ground, not a new rim. Flood just those basins again from their real exits, without
 * breaching. A saddle that rises out of the water can separate the two lakes. A row of fill cannot.
 */
final class BreachRims {
    private BreachRims() {}

    static void seed(ErosionState st, float[] bed, float[] fill, IntArrayList cuts, BitSet open, IntArrayList nodes, RegularPoll poll) {
        for (int k = 0; k < cuts.size(); k++) {
            if ((k & 0xffff) == 0) poll.check();
            int cut = cuts.getInt(k);
            for (int offset : st.lattice.offset) {
                int i = cut + offset;
                if (fill[i] > fill[cut] && st.active(i) && fill[i] > bed[i] && !open.get(i)) {
                    open.set(i);
                    nodes.add(i);
                }
            }
        }
    }

    static void settle(ErosionState st, float[] bed, float[] fill, int[] parent, BitSet open, IntArrayList nodes,
                       boolean epoch, SolveControl control, IntConsumer touched) {
        var poll = new RegularPoll(control);
        int[] offsets = st.lattice.offset;
        // Reuse classification's bit set and queue. Until a node is flooded its parent holds its best dry exit.
        int exits = 0;
        for (int q = 0; q < nodes.size(); q++) {
            if ((q & 0xffff) == 0) poll.check();
            int i = nodes.getInt(q), exit = -1;
            for (int offset : offsets) {
                int j = i + offset;
                if (open.get(j) || st.wall(j) || epoch && !st.active(j) && st.terminal(j) == Round6Contracts.Terminal.NONE) continue;
                if (st.active(j) && fill[j] > bed[j]) {
                    nodes.add(j);
                    open.set(j);
                } else if (exit < 0 || st.z[j] < st.z[exit] || st.z[j] == st.z[exit] && j < exit) {
                    exit = j;
                }
            }
            touched.accept(i);
            parent[i] = exit;
            if (exit >= 0) exits++;
        }
        // At most one dry exit and one exposed saddle per visited node. Charge both heap columns before allocation.
        int capacity = Math.max(16, exits + nodes.size());
        long bytes = 2L * st.regions.array(4L * capacity);
        var lease = control.riverLease();
        lease.reserveRequired("breach-rims", bytes);
        try {
            var rim = new NodeHeap(capacity);
            for (int k = 0; k < nodes.size(); k++) {
                if ((k & 0xffff) == 0) poll.check();
                int exit = parent[nodes.getInt(k)];
                if (exit >= 0) rim.push(st.z[exit], exit);
            }
            spread(st, bed, fill, parent, open, nodes, rim, poll);
        } finally {
            lease.releaseReserved("breach-rims", bytes);
        }
    }

    private static void spread(ErosionState st, float[] bed, float[] fill, int[] parent, BitSet open, IntArrayList nodes,
                               NodeHeap rim, RegularPoll poll) {
        int[] offsets = st.lattice.offset;
        nodes.clear();
        int visits = 0;
        while (!rim.isEmpty()) {
            float level = rim.firstKey();
            nodes.add(rim.pop());
            for (int head = 0; head < nodes.size(); head++) {
                if ((visits++ & 0xffff) == 0) poll.check();
                int i = nodes.getInt(head);
                for (int offset : offsets) {
                    int j = i + offset;
                    if (j < 0 || !open.get(j)) continue;
                    open.clear(j);
                    parent[j] = i;
                    fill[j] = Math.max(level, bed[j]);
                    // Keep a lower existing descent on a long flat. Never raise a rim's downstream path.
                    st.z[j] = Math.min(st.z[j], Math.max(bed[j], Math.nextUp(st.z[i])));
                    if (bed[j] <= level) nodes.add(j);
                    else rim.push(bed[j], j);
                }
            }
            nodes.clear();
        }
    }
}
