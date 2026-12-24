package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * A set of nodes that numbers its members in ascending order. It takes twelve bytes for 64 nodes where a column of positions
 * takes four for each. One thread adds, numbers and clears. Between those calls any thread may look nodes up.
 */
final class NodeRanks {
    private final long[] members;
    // Members in all earlier words.
    private final int[] before;

    NodeRanks(int nodes) {
        members = new long[Math.ceilDiv(nodes, Long.SIZE)];
        before = new int[members.length];
    }

    /** Payload of a set over this many nodes. */
    static long bytes(int nodes) { return (long) (Long.BYTES + Integer.BYTES) * Math.ceilDiv(nodes, Long.SIZE); }

    void add(int node) { members[node >>> 6] |= 1L << node; }

    /** Numbers all members added since {@link #clear} and returns how many there are. */
    int number() {
        int count = 0;
        for (int i = 0; i < members.length; i++) {
            before[i] = count;
            count += Long.bitCount(members[i]);
        }
        return count;
    }

    /** One plus the number of smaller members, or zero for a node outside the set. */
    int at(int node) {
        long word = members[node >>> 6], bit = 1L << node;
        return (word & bit) == 0 ? 0 : before[node >>> 6] + Long.bitCount(word & bit - 1) + 1;
    }

    void clear() { Arrays.fill(members, 0L); }
}
