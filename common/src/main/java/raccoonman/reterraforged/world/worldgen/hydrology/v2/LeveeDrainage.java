package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** At the time of a write the receiver is final and every donor still has its entering height. */
final class LeveeDrainage {
    private LeveeDrainage() {}

    static float fit(ErosionState state, FlowRouting flow, int node, float target, float water) {
        int receiver = flow.receiver[node];
        float before = state.z[node];
        if (receiver < 0) return before;
        float floor = state.z[receiver];
        // Keep the last representable step on a falling link. An already level link may stay level.
        if (before > floor) floor = Math.nextUp(floor);
        floor = Math.max(floor, water);
        float ceiling = Float.POSITIVE_INFINITY;
        for (int offset : state.lattice.offset) {
            int donor = node + offset;
            if (flow.receiver[donor] != node) continue;
            float top = state.z[donor];
            ceiling = Math.min(ceiling, top > before ? Math.nextDown(top) : top);
        }
        if (floor > ceiling || floor > Math.max(before, target) || ceiling < Math.min(before, target)) return before;
        return Math.clamp(target, floor, ceiling);
    }
}
