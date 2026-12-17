package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Optional coordinator callbacks for completed units of an exact publication. */
public interface PublicationProgress {
    enum Step {
        JOIN_BUILD, JOIN_RECOVER, SHORE, GENERATE, MEASURE, RESOLVE, COMPOSE, SAFETY,
        TREADS, JOINT, RELICTS, DRY_MATERIAL, MATERIAL, SETTLE
    }

    void publication(Step step, int completed, int total);

    /** The packed candidate has been released. The new solve will reuse the sampled inputs. */
    default void recalculating() {}

    static void report(SolveControl control, Step step, int completed, int total) {
        if (control instanceof PublicationProgress target && total > 0) target.publication(step, completed, total);
    }
}
