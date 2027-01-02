package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * A filled basin without a lake stays a hollow: the reader lays little more than a quarter of a cell on its floor. Where a river
 * with water runs through such a basin at the height of its fill, the river's plain lies there at full height. A piece of the floor
 * that this plain holds in is a back swamp long silted up, and not a pit beside the water.
 */
final class PlainHollows {
    private static final String PART = "plain-hollows";
    /** Nodes of one basin stand on one level but for the slope that the routing needs, in blocks. */
    private static final float SAME_LEVEL = 0.2f;

    private final ErosionState state;
    private final Lattice grid;
    private final SolveControl control;
    private final byte[] kind;
    private final double deep;
    private final BlockCompositionAssembly.Lease lease;
    private long reserved;
    private int[] queue;

    private PlainHollows(HydrologyInput in, ErosionState state) {
        this.state = state;
        grid = state.lattice;
        control = in.control;
        lease = control.riverLease();
        kind = in.nodeKind;
        deep = in.spacing * 0.25;
    }

    /**
     * Gives those pieces the floodplain mark. Call it once the plains of the rivers are marked, before the first pack.
     *
     * @param dry the dry segments of each river, or null where no river is dry
     * @return the nodes marked; 0 without a write mask, where the reader lays every fill at its full height
     */
    static int mark(HydrologyInput in, ErosionState state, ChannelNetwork net, BitSet[] dry) {
        if (state.epochWriteMask == null) return 0;
        var rule = new PlainHollows(in, state);
        int initial = 256;
        rule.reserved = 4L * (32 + AdaptiveLeaves.arrayBytes(Math.ceilDiv(state.lattice.size, Long.SIZE) * 8L))
            + AdaptiveLeaves.arrayBytes(4L * initial);
        rule.lease.reserveRequired(PART, rule.reserved);
        try {
            rule.queue = new int[initial];
            return rule.mark(rule.crossed(in, net, dry));
        } finally {
            rule.lease.releaseReserved(PART, rule.reserved);
        }
    }

    private boolean filled(int node) {
        return state.active(node) && (state.flags[node] & (NodeFlags.FILLED | NodeFlags.LAKE)) == NodeFlags.FILLED;
    }

    private boolean plain(int node) {
        return state.active(node) && StoredForm.keepsFloor(state.flags[node], grid, i -> kind[i] == HydrologyInput.OCEAN, node);
    }

    private void push(int at, int node) {
        if (at == queue.length) {
            int capacity = Math.min(grid.size, 2 * at);
            long old = AdaptiveLeaves.arrayBytes(4L * at), next = AdaptiveLeaves.arrayBytes(4L * capacity);
            lease.reserveRequired(PART, next);
            reserved += next;
            queue = Arrays.copyOf(queue, capacity);
            lease.releaseReserved(PART, old);
            reserved -= old;
        }
        queue[at] = node;
    }

    /** Every node of the filled basins that a river with water crosses. */
    private BitSet crossed(HydrologyInput in, ChannelNetwork net, BitSet[] dry) {
        var basin = new BitSet(grid.size);
        for (int s = 0; s < net.streams.size(); s++) {
            control.check();
            var river = net.streams.get(s);
            BitSet segments = dry == null ? null : dry[s];
            for (int q = 0; q <= river.mouthVertex; q++) {
                boolean before = q > 0 && (segments == null || !segments.get(q - 1));
                boolean after = q < river.mouthVertex && (segments == null || !segments.get(q));
                if (!before && !after) continue;
                int x = (int) Math.round((river.x[q] - in.originX) / in.spacing), z = (int) Math.round((river.z[q] - in.originZ) / in.spacing);
                if (x < 1 || z < 1 || x + 1 >= grid.width || z + 1 >= grid.height) continue;
                int first = z * grid.width + x, tail = 0;
                if (basin.get(first) || !filled(first)) continue;
                basin.set(first);
                push(tail++, first);
                for (int head = 0; head < tail; head++) {
                    for (int offset : grid.offset) {
                        int to = queue[head] + offset;
                        if (!filled(to) || basin.get(to) || Math.abs(state.z[to] - state.z[queue[head]]) >= SAME_LEVEL) continue;
                        basin.set(to);
                        push(tail++, to);
                    }
                }
            }
        }
        return basin;
    }

    private int mark(BitSet basin) {
        BitSet seen = new BitSet(grid.size), edge = new BitSet(grid.size), silted = new BitSet(grid.size);
        for (int first = basin.nextSetBit(0); first >= 0; first = basin.nextSetBit(first + 1)) {
            if (seen.get(first) || !hollow(basin, first)) continue;
            int tail = 0, around = 0, plain = 0;
            seen.set(first);
            push(tail++, first);
            for (int head = 0; head < tail; head++) {
                for (int offset : grid.offset) {
                    int to = queue[head] + offset;
                    if (seen.get(to) || edge.get(to)) continue;
                    if (hollow(basin, to)) {
                        seen.set(to);
                        push(tail++, to);
                    } else {
                        edge.set(to);
                        around++;
                        if (plain(to)) plain++;
                    }
                }
            }
            // A strip between the plain and the foot of the basin always has less than half of its edge at the plain.
            boolean heldIn = 2 * plain >= around;
            for (int i = 0; i < tail; i++) {
                for (int offset : grid.offset) edge.clear(queue[i] + offset);
                if (heldIn) silted.set(queue[i]);
            }
        }
        // No piece may count another one as plain, whichever comes first.
        for (int node = silted.nextSetBit(0); node >= 0; node = silted.nextSetBit(node + 1)) state.flags[node] |= NodeFlags.FLOODPLAIN;
        return silted.cardinality();
    }

    private boolean hollow(BitSet basin, int node) {
        return basin.get(node) && state.z[node] - state.z0[node] > deep && !plain(node);
    }
}
