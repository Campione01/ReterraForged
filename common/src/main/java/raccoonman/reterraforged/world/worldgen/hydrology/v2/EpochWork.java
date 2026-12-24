package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The kernels of the erosion steps with their node columns. The solver's outer frame lives as long as the solve, so it holds
 * this instead of the kernels: they have to go when the last step has committed, before the terrain is finished.
 */
final class EpochWork {
    LakeEvolution lakes;
    LateralPlanation planation;
    /** Null with paired slopes, which use {@link #valley}. */
    CorrectionDiffusion diffusion;
    EpochSlopeRelaxation valley;
    /** Null without sediment transport. */
    SedimentTransport sediment;
    /** Null without a capture budget. */
    RiverCapture capture;

    /** Drops every kernel but the lakes, whose scratch columns the slope transition of the finished terrain still uses. */
    LakeEvolution retireSteps() {
        planation = null;
        diffusion = null;
        valley = null;
        sediment = null;
        capture = null;
        return lakes;
    }
}
