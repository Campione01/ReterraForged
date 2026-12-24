package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/** Node counts of a partitioned solve lattice, by rows on the solve's workers. */
final class PartitionCensus {
    /** Bits of {@link #drainage}: what a node's water reaches. */
    static final int FOREIGN = 1, EDGE = 2, UNOWNED = 4;
    private static final int OUTLETS = FOREIGN | EDGE | UNOWNED;
    /** The bits of a node are those of the outlet it drains to. */
    private static final int PASSED = 8;
    private static final int STACK_NODES = 1 << 16;

    private final byte[] drainage;
    final int foreign, excluded, frozenOwned, edgeLand, frozenEdgeOwned, frozenBothOwned, unownedLand;

    private enum Count { FOREIGN, EXCLUDED, FROZEN_OWNED, EDGE_LAND, FROZEN_EDGE_OWNED, FROZEN_BOTH_OWNED, UNOWNED_LAND }

    /**
     * @param edgeFrozen null when the lattice border divides nothing
     * @param reach nodes around a node of foreign land in which a pipeline looks for its owner
     */
    PartitionCensus(HydrologyInput in, byte[] kind, BitSet foreignFrozen, BitSet edgeFrozen, int reach, RowParallel workers) {
        int width = in.width, height = in.height;
        byte[] drainage = new byte[kind.length];
        int[][] rows = new int[height][];
        workers.forRows(height, (from, to) -> {
            for (int z = from; z < to; z++) {
                int[] count = rows[z] = new int[Count.values().length];
                for (int x = 0, i = z * width; x < width; x++, i++) {
                    boolean border = x == 0 || z == 0 || x == width - 1 || z == height - 1;
                    int bits = 0;
                    if (kind[i] == HydrologyInput.FOREIGN_LAND || foreignFrozen.get(i)) bits |= FOREIGN;
                    if (edgeFrozen != null && (edgeFrozen.get(i) || border)) bits |= EDGE;
                    if (kind[i] == HydrologyInput.UNOWNED_LAND) {
                        bits |= UNOWNED;
                        count[Count.UNOWNED_LAND.ordinal()]++;
                    }
                    drainage[i] = (byte) bits;
                    if (kind[i] == HydrologyInput.FOREIGN_LAND && near(kind, HydrologyInput.LAND, width, height, x, z, reach)) count[Count.FOREIGN.ordinal()]++;
                    if (edgeFrozen != null && border && kind[i] == HydrologyInput.LAND) count[Count.EDGE_LAND.ordinal()]++;
                    if (in.nodeKind[i] != HydrologyInput.LAND || in.owned[i] == 0) continue;
                    if (kind[i] == HydrologyInput.OUTSIDE) count[Count.EXCLUDED.ordinal()]++;
                    if (foreignFrozen.get(i)) count[Count.FROZEN_OWNED.ordinal()]++;
                    if (edgeFrozen != null && edgeFrozen.get(i)) {
                        count[Count.FROZEN_EDGE_OWNED.ordinal()]++;
                        if (foreignFrozen.get(i)) count[Count.FROZEN_BOTH_OWNED.ordinal()]++;
                    }
                }
            }
        });
        this.drainage = drainage;
        foreign = sum(rows, Count.FOREIGN);
        excluded = sum(rows, Count.EXCLUDED);
        frozenOwned = sum(rows, Count.FROZEN_OWNED);
        edgeLand = sum(rows, Count.EDGE_LAND);
        frozenEdgeOwned = sum(rows, Count.FROZEN_EDGE_OWNED);
        frozenBothOwned = sum(rows, Count.FROZEN_BOTH_OWNED);
        unownedLand = sum(rows, Count.UNOWNED_LAND);
    }

    /** Active owned nodes by the kind of outlet they drain to; {@code both} are in {@code foreign} and in {@code edge}. */
    record Active(int foreign, int edge, int both, int unowned) {}

    /** The outlet bits of a node: its own, or after {@link #passUpstream} those of the outlet it drains to. */
    int outlets(int node) {
        return drainage[node] & OUTLETS;
    }

    /** Gives every node of the routing's stack the bits of its outlet and counts the active owned nodes. */
    Active passUpstream(ErosionState st, FlowRouting routing, byte[] owned, RowParallel workers) {
        int[] receiver = routing.receiver;
        var parts = new Active[Math.ceilDiv(routing.stackSize, STACK_NODES)];
        workers.forTasks(parts.length, part -> {
            int foreign = 0, edge = 0, both = 0, unowned = 0;
            int from = part * STACK_NODES, to = from + Math.min(STACK_NODES, routing.stackSize - from);
            for (int q = from; q < to; q++) {
                int node = routing.stack[q];
                int bits = pass(node, receiver);
                if (bits == 0 || !st.active(node) || owned[node] == 0) continue;
                if ((bits & FOREIGN) != 0) foreign++;
                if ((bits & EDGE) != 0) edge++;
                if ((bits & FOREIGN) != 0 && (bits & EDGE) != 0) both++;
                if ((bits & UNOWNED) != 0) unowned++;
            }
            parts[part] = new Active(foreign, edge, both, unowned);
        });
        int foreign = 0, edge = 0, both = 0, unowned = 0;
        for (var part : parts) {
            foreign += part.foreign;
            edge += part.edge;
            both += part.both;
            unowned += part.unowned;
        }
        return new Active(foreign, edge, both, unowned);
    }

    /** Workers can walk the same river at once. Each writes the same bits, and one that still sees an old byte only walks on. */
    private int pass(int node, int[] receiver) {
        int end = node;
        byte last = drainage[end];
        while ((last & PASSED) == 0 && receiver[end] >= 0) {
            end = receiver[end];
            last = drainage[end];
        }
        int bits = last & OUTLETS;
        for (int i = node; i != end; i = receiver[i]) drainage[i] = (byte) (bits | PASSED);
        return bits;
    }

    /** LAND within {@code reach} nodes (Chebyshev) of foreign land that is not in {@code band}. */
    static int foreignReachOutside(Lattice lattice, byte[] kind, BitSet band, int reach, RowParallel workers) {
        int width = lattice.width, height = lattice.height;
        boolean[] any = new boolean[height];
        workers.forRows(height, (from, to) -> {
            for (int z = from; z < to; z++) {
                for (int i = z * width, end = i + width; i < end && !any[z]; i++) any[z] = kind[i] == HydrologyInput.FOREIGN_LAND;
            }
        });
        int[] found = new int[height];
        workers.forRows(height, (from, to) -> {
            // The columns of the rows within reach that hold foreign land.
            boolean[] column = new boolean[width];
            for (int z = from; z < to; z++) {
                Arrays.fill(column, false);
                boolean foreign = false;
                for (int row = Math.max(0, z - reach); row <= Math.min(height - 1, z + reach); row++) {
                    if (!any[row]) continue;
                    foreign = true;
                    for (int x = 0, i = row * width; x < width; x++, i++) if (kind[i] == HydrologyInput.FOREIGN_LAND) column[x] = true;
                }
                if (!foreign) continue;
                for (int x = 0, i = z * width; x < width; x++, i++) {
                    if (kind[i] != HydrologyInput.LAND || band.get(i)) continue;
                    for (int near = Math.max(0, x - reach); near <= Math.min(width - 1, x + reach); near++) {
                        if (!column[near]) continue;
                        found[z]++;
                        break;
                    }
                }
            }
        });
        return Arrays.stream(found).sum();
    }

    private static int sum(int[][] rows, Count count) {
        int sum = 0;
        for (int[] row : rows) sum += row[count.ordinal()];
        return sum;
    }

    private static boolean near(byte[] kind, byte wanted, int width, int height, int x, int z, int reach) {
        for (int row = Math.max(0, z - reach); row <= Math.min(height - 1, z + reach); row++) {
            for (int column = Math.max(0, x - reach); column <= Math.min(width - 1, x + reach); column++) {
                if (kind[row * width + column] == wanted) return true;
            }
        }
        return false;
    }
}
