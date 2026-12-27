package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Receivers of the epochs on ground without a lake, by the rule of {@link EpochDrainage}. The levels are infinite wherever nothing
 * may drain to. So a lower neighbour may always take the node here, and nothing but the levels has to be asked for.
 */
final class DryDescent {
    /** The directions in the order of the nodes they lead to, four bits each. */
    private static final int BY_NODE = 0x12304765;

    private DryDescent() {}

    /** Whether no node from {@code from} to {@code to} lies in a lake or beside one. */
    static boolean covers(ErosionState state, int from, int to) {
        int width = state.lattice.width;
        return free(state, from - width - 1, to - width + 1) && free(state, from - 1, to + 1) && free(state, from + width - 1, to + width + 1);
    }

    private static boolean free(ErosionState state, int from, int to) {
        int end = Math.min(to, state.lattice.size);
        return state.lakeId.next(Math.max(from, 0), end) >= end;
    }

    /** Direction in which an active node drains, or -1 without a lower neighbour. Null for the steepest one alone. */
    static int downhill(ErosionParameters spreading, Lattice lattice, float[] level, int i) {
        int width = lattice.width;
        double own = level[i], straight = lattice.inverseDistance[0], diagonal = lattice.inverseDistance[1];
        // The bits of a fall per block have the order of the falls while it goes down, and are not above zero else.
        long a = fall(own, level[i - width - 1], diagonal), b = fall(own, level[i - width], straight);
        long c = fall(own, level[i - width + 1], diagonal), d = fall(own, level[i - 1], straight);
        long e = fall(own, level[i + 1], straight), f = fall(own, level[i + width - 1], diagonal);
        long g = fall(own, level[i + width], straight), h = fall(own, level[i + width + 1], diagonal);
        long most = Math.max(Math.max(Math.max(a, b), Math.max(c, d)), Math.max(Math.max(e, f), Math.max(g, h)));
        if (most <= 0) return -1;
        // Of equal falls the one to the first node counts.
        int equal = (a == most ? 1 : 0) | (b == most ? 2 : 0) | (c == most ? 4 : 0) | (d == most ? 8 : 0)
            | (e == most ? 16 : 0) | (f == most ? 32 : 0) | (g == most ? 64 : 0) | (h == most ? 128 : 0);
        int best = BY_NODE >>> 4 * Integer.numberOfTrailingZeros(equal) & 7;
        return spreading == null ? best : FlowRouting.spread(spreading, i, best, Double.longBitsToDouble(most),
            sideFall(lattice, level, i, best, best + 7 & 7), sideFall(lattice, level, i, best, best + 1 & 7));
    }

    private static long fall(double own, float other, double inverseDistance) {
        return Double.doubleToRawLongBits((own - other) * inverseDistance);
    }

    private static double sideFall(Lattice lattice, float[] level, int i, int best, int direction) {
        return FlowRouting.sideFall(best, level[i], level[i + lattice.offset[best]], level[i + lattice.offset[direction]],
            lattice.inverseDistance[direction]);
    }
}
