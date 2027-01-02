package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.IntSupplier;

/**
 * Optional callbacks for completed units of a solve, between the stages that {@link SolveControl#progress} names. Only the thread
 * that coordinates the solve calls them, from loops that it has anyway. A consumer ignores what does not belong to its stage.
 */
public interface PublicationProgress {
    enum Step {
        /** The stages of all epochs, one after the other. */
        EPOCH,
        /** From the last epoch to the network. */
        PITS, RETREAT, FANS, CHANNELS, COURSES, GORGES, LEVEES,
        /** Packing the form. */
        SWEEP, DISCOVER, GROUPS, RELIEF, PANELS, PANELS_WIDE, PANELS_FAR, TILES,
        /** From the packed form to the end of the solve. */
        JOIN_BUILD, JOIN_RECOVER, VALLEYS, TERRACES, GENERATE, MEASURE, RESOLVE, COMPOSE, SAFETY,
        TREADS, JOINT, RELICTS, DRY_MATERIAL, MATERIAL, SETTLE, DELTAS, RILLS, GLACIERS
    }

    void publication(Step step, int completed, int total);

    /**
     * Names the count of completed units of a batch that the workers have, or takes it away with a null supplier. Until then the
     * coordinator may ask it at each checkpoint, so it has to be safe beside the workers and must not wait for them.
     */
    default void follow(Step step, IntSupplier completed, int total) {}

    /** The packed candidate has been released. The new solve will reuse the sampled inputs. */
    default void recalculating() {}

    static void report(SolveControl control, Step step, int completed, int total) {
        if (control instanceof PublicationProgress target && total > 0) target.publication(step, completed, total);
    }

    /** Runs a batch from the coordinating thread while the control may {@link #follow} it, for a batch without a loop to report from. */
    static void following(SolveControl control, Step step, IntSupplier completed, int total, Runnable batch) {
        if (!(control instanceof PublicationProgress target) || total <= 0) {
            batch.run();
            return;
        }
        target.follow(step, completed, total);
        try {
            batch.run();
        } finally {
            target.follow(step, null, total);
        }
    }
}
