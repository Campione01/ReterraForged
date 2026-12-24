package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;

/** Optional parallel access to a completed, immutable coverage census. Source callbacks remain on the owner. */
public interface AdaptiveSamplingRows {
    RowParallel samplingRows();

    /** Leaf allocation and speculative work retain this horizon until more visits are necessary. */
    default int initialSamplingLimit(int nodeLimit) { return nodeLimit; }

    @FunctionalInterface
    interface RunVisitor { void accept(int z, int x0, int x1, Kind kind); }

    /** Called by a worker. Emit every clipped run in signed row-major order and cover the complete root. */
    void samplingRuns(Bounds root, RunVisitor visitor);

    /** Upper bound for one staged root, its private evaluator and all as-yet-unmerged proofs. */
    default long ownedRootBytes(Profile profile) { return 0; }

    /** Owner only, after the census certified the whole root as owned. Null retains scalar decisions. */
    default OwnedRoot stageOwnedRoot(Bounds root, Profile profile) { return null; }

    interface OwnedRoot {
        /** Worker only. Read stable inputs and write private results. */
        void evaluate();

        /** Owner only, in original depth-first order. Commit this node's proof and return null to split. */
        Site visit(Bounds bounds, int level);
    }
}
