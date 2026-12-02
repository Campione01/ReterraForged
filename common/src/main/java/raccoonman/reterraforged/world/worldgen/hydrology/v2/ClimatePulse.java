package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Q5d-4. Rain scales routed discharge. The threshold acts on incision and the same test in capture. */
final class ClimatePulse {
    record Step(double rain, ErosionParameters erosion) {}

    private final Step flat;
    private final Step dry;
    private final Step wet;

    ClimatePulse(ErosionParameters p) {
        double strength = p.climatePulse;
        flat = new Step(1.0, p);
        dry = new Step(1.0 - 0.3 * strength, withThreshold(p, 1.0 + 0.3 * strength));
        wet = new Step(1.0 + 0.4 * strength, withThreshold(p, 1.0 - 0.2 * strength));
    }

    /** One-based step of the run, including preceding levels of a lattice schedule. */
    Step at(int step) {
        if (step < 16 || step > 27) return flat;
        return step <= 22 ? dry : wet;
    }

    private static ErosionParameters withThreshold(ErosionParameters p, double multiplier) {
        return p.toBuilder().set("streamPowerThreshold", Double.toString(p.streamPowerThreshold * multiplier)).build();
    }
}
