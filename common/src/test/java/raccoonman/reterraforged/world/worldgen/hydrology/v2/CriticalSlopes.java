package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Gives a synthetic state the critical slopes a test asks for, by the rule and the rock that a solve takes them from. */
final class CriticalSlopes {
    private CriticalSlopes() {}

    /** Every active node stands at {@code slope}, whatever its rock. */
    static void hold(ErosionState state, double slope) { rule(state, slope, slope, slope); }

    /** Rock up to 0.3 stands at {@code hard}, rock 1 at {@code normal} and rock from 3 on at {@code soft}, linear in between. */
    static void rule(ErosionState state, double hard, double normal, double soft) {
        state.initSlopeLimits(ErosionParameters.builder().set("criticalSlopeHard", Double.toString(hard))
            .set("criticalSlope", Double.toString(normal)).set("criticalSlopeSoft", Double.toString(soft)).build());
    }
}
