package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/** Join crossing channels at the downstream corner of the larger one. */
final class ChannelCrossings {
    private ChannelCrossings() {}

    static boolean join(ErosionState state, FlowRouting flow, BitSet channels, SolveControl control) {
        int width = state.lattice.width;
        boolean changed = false;
        // Each cell has just one NW-SE link. Its other diagonal can flow in either direction.
        for (int i = channels.nextSetBit(0); i >= 0; i = channels.nextSetBit(i + 1)) {
            int direction = flow.direction[i];
            if (direction != 1 && direction != 5) continue;
            int northWest = direction == 1 ? i : flow.receiver[i];
            int east = northWest + 1, west = northWest + width;
            int other;
            if (channels.get(east) && flow.receiver[east] == west) other = east;
            else if (channels.get(west) && flow.receiver[west] == east) other = west;
            else continue;

            control.check();
            // The western source wins a tie. The two sources always differ in x.
            boolean first = flow.area[i] > flow.area[other]
                || flow.area[i] == flow.area[other] && i % width < other % width;
            int main = first ? i : other, branch = first ? other : i;
            // A single winding channel may meet itself. Keep its downstream exit.
            if (reaches(flow, flow.receiver[main], branch)) redirect(flow, main, flow.receiver[branch], width);
            else redirect(flow, branch, flow.receiver[main], width);
            changed = true;
        }
        if (changed) {
            // Rebuild the downstream-first order and the chunk boundaries before the next gathering pass.
            try (var rows = new RowParallel(1, null, control)) {
                flow.buildStack(state, rows);
            }
        }
        return changed;
    }

    private static boolean reaches(FlowRouting flow, int node, int target) {
        for (; node >= 0; node = flow.receiver[node]) if (node == target) return true;
        return false;
    }

    private static int length(FlowRouting flow, int node) {
        int n = 0;
        for (; node >= 0; node = flow.receiver[node]) n++;
        return n;
    }

    private static void redirect(FlowRouting flow, int source, int target, int width) {
        int old = flow.receiver[source], next = target;
        int left = length(flow, old), right = length(flow, next);
        float discharge = flow.area[source];
        // Preserve the settled discharge below the common outlet, including its exact float rounding.
        while (old != next) {
            int step = Integer.compare(left, right);
            if (step >= 0) {
                flow.area[old] = Math.max(0f, flow.area[old] - discharge);
                old = flow.receiver[old];
                left--;
            }
            if (step <= 0) {
                flow.area[next] += discharge;
                next = flow.receiver[next];
                right--;
            }
        }
        flow.receiver[source] = target;
        int offset = target - source;
        flow.direction[source] = (byte) (offset == 1 ? 0 : offset == width ? 2 : offset == -1 ? 4 : 6);
    }
}
