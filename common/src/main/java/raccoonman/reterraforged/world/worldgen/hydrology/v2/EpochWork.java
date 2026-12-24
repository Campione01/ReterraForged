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

    /** Heap bytes that the kernels keep from one step to the next, beside the columns that they share. */
    long heldBytes(HeapRegions regions) {
        long bytes = lakes.heldBytes(regions);
        if (planation != null) bytes += planation.retainedOutputBytes();
        if (diffusion != null) bytes += diffusion.heldBytes(regions);
        if (valley != null) bytes += valley.retainedFaceBytes();
        if (sediment != null) bytes += sediment.retainedTransportScratchBytes();
        return capture == null ? bytes : bytes + capture.heldBytes(regions);
    }

    /** Tells the owner of the heap about the lists that grow with the terrain. */
    void lease(java.util.function.LongConsumer owner) {
        planation.lists = owner;
        if (valley != null) valley.lists = owner;
    }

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
