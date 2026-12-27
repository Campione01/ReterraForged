package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/** Tests a proposed fan against the settled receiver forest before the coordinator writes any ground. */
final class FanReceivers {
    interface Ground {
        float at(int node);
    }

    private final int[] directions = {0, 1, 2, 3, 4, 5, 6, 7};
    private final ErosionState state;
    private final FlowRouting flow;
    private final ErosionParameters p;
    private final Ground ground;
    private final BitSet taken;
    private final boolean full;
    private final float[] heights = new float[8];

    FanReceivers(ErosionState state, FlowRouting flow, ErosionParameters p, Ground ground, BitSet taken, boolean full) {
        this.state = state;
        this.flow = flow;
        this.p = p;
        this.ground = ground;
        this.taken = taken;
        this.full = full;
    }

    private boolean raised(int node) {
        return taken.get(node) || ground.at(node) > state.z[node];
    }

    boolean affected(int node) {
        if (NodeFlags.fixed(state.flags[node])) return false;
        if (raised(node)) return true;
        if (!full && !flow.canRouteFan(state, node)) return false;
        if (!full && p.dither == 0) return raised(flow.receiver[node]);
        for (int offset : state.lattice.offset) if (raised(node + offset)) return true;
        return false;
    }

    RiverFans.Refusal check(int node) {
        int old = flow.receiver[node], proposed = next(node);
        if (proposed < 0) return RiverFans.Refusal.HOLLOW;
        if (old < 0 || !sameBasin(old, proposed)) return RiverFans.Refusal.CHANGED_RECEIVER;
        return null;
    }

    // Labels from the old forest suffice: if every new downhill link keeps its label, so does the entire path.
    private boolean sameBasin(int a, int b) {
        while (a != b) {
            boolean endA = flow.receiver[a] < 0 || state.lakeId.get(a) >= 0;
            boolean endB = flow.receiver[b] < 0 || state.lakeId.get(b) >= 0;
            if (endA && endB) {
                int lake = state.lakeId.get(a);
                if (lake >= 0) return lake == state.lakeId.get(b);
                return sea(a) && sea(b);
            }
            if (endB || !endA && state.z[a] >= state.z[b]) a = flow.receiver[a];
            else b = flow.receiver[b];
        }
        return true;
    }

    private boolean sea(int node) {
        return !state.active(node) && (state.terminal(node) == Round6Contracts.Terminal.SEA || state.z[node] <= state.seaLevel);
    }

    int next(int node) {
        if (!full && !flow.canRouteFan(state, node)) return flow.receiver[node];
        var grid = state.lattice;
        for (int k = 0; k < 8; k++) {
            int other = node + grid.offset[k];
            int lake = state.lakeId.get(other);
            heights[k] = full && p.epochFlow && lake >= 0 ? state.lakeLevel[lake] : ground.at(other);
        }
        float height = ground.at(node);
        int best = full && p.epochFlow ? epoch(node, height) : FlowRouting.downhill(p, node, height, heights, 0,
            directions, grid.inverseDistance, p.dither > 0 && (!full || flow.area[node] < p.areaStable));
        return best < 0 ? -1 : node + grid.offset[best];
    }

    // Epoch routing compares double falls and breaks ties by node, with the same diagonal exclusions as EpochDrainage.
    private int epoch(int node, float height) {
        var grid = state.lattice;
        int best = -1, beside = -1;
        double steepest = 0, clear = 0;
        for (int k = 0; k < 8; k++) {
            if (heights[k] >= height) continue;
            double slope = ((double) height - heights[k]) * grid.inverseDistance[k];
            if (slope > steepest || slope == steepest && grid.offset[k] < grid.offset[best]) {
                best = k;
                steepest = slope;
            }
            if (p.naturalReceivers && !crossesLake(node, k) && (slope > clear || slope == clear && grid.offset[k] < grid.offset[beside])) {
                beside = k;
                clear = slope;
            }
        }
        if (best < 0 || !p.naturalReceivers) return best;
        if (beside >= 0) {
            best = beside;
            steepest = clear;
        }
        return FlowRouting.spread(p, node, best, steepest, side(node, height, best, best + 7 & 7), side(node, height, best, best + 1 & 7));
    }

    private double side(int node, float height, int best, int k) {
        return crossesLake(node, k) ? 0 : FlowRouting.sideFall(best, height, heights[best], heights[k], state.lattice.inverseDistance[k]);
    }

    private boolean crossesLake(int node, int k) {
        if ((k & 1) == 0) return false;
        int left = node + state.lattice.offset[k - 1], right = node + state.lattice.offset[k + 1 & 7];
        int a = state.lakeId.get(left), b = state.lakeId.get(right);
        return a >= 0 && (a == b || state.lakeOutlet[a] == right) || b >= 0 && state.lakeOutlet[b] == left;
    }
}
