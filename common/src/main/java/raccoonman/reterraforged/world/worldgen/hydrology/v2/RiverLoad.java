package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The sediment of the rivers: what the ground above a node has lost, less what lakes and plains on the way have kept. */
public final class RiverLoad {
    /** Final ground less raw ground of a node, blocks. Workers ask at any time. */
    @FunctionalInterface
    interface Change {
        float at(int node);
    }

    private RiverLoad() {}

    /**
     * Sums the load down the drainage. To be called while the solve still has it.
     *
     * @param load one value a node, overwritten: blocks missing from the catchment. Below 0 where a lake or a plain has kept more than came to it
     */
    static void sum(ErosionState state, FlowRouting routing, Change change, float[] load, RowParallel rows) {
        int width = state.lattice.width;
        rows.forRows(state.lattice.height, (from, to) -> {
            for (int i = from * width, end = to * width; i < end; i++) load[i] = lost(state, change.at(i), i);
        });
        passOn(routing, load, rows);
    }

    /** Adds what every node has to all nodes below it. One that has less than nothing, like a plain that has kept more than came, passes nothing on. */
    public static void passOn(FlowRouting routing, float[] values, RowParallel rows) {
        int[] stack = routing.stack, receiver = routing.receiver;
        routing.cuts.upstreamFirst(routing, rows, (chunk, from, to) -> {
            for (int k = to - 1; k >= from; k--) {
                int i = stack[k];
                if (receiver[i] >= 0 && values[i] > 0f) values[receiver[i]] += values[i];
            }
        });
    }

    /** Blocks by which a node has been lowered. Filling a hollow is no sediment, but what rivers and lakes have kept is. */
    public static float lost(ErosionState state, float change, int node) {
        if (!state.active(node)) return 0f;
        if (change <= 0f || (state.flags[node] & NodeFlags.LAKE) != 0) return -change;
        // Quick keeps no book of its deposits. What it raises without filling a hollow is one.
        if (state.deposited == null) return (state.flags[node] & NodeFlags.FILLED) != 0 ? 0f : -change;
        return -Math.min(change, state.deposited.get(node));
    }
}
