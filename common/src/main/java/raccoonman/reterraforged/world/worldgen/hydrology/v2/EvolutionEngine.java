package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.IntToLongFunction;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Snapshot;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Surface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;

/** One solve's routing state from conditioning through the optional post-belt reroute.
 * An engine owns spatial resolution and flow scratch. Material, lake and event
 * transactions, epoch order and publication stay with the common solver.
 */
public abstract class EvolutionEngine {
    EvolutionEngine() {}

    /** Shared by the solve and the editor's preflight. Runoff and routing are independent choices. */
    public static boolean regularSelected() {
        String choice = System.getProperty("rtf.fluvial.evolutionEngine", "regular");
        return switch (choice) {
            case "native" -> false;
            case "regular" -> true;
            default -> throw new IllegalArgumentException("Unknown evolution engine " + choice);
        };
    }

    static EvolutionEngine open(AdaptiveEpochInput input, AdaptiveBootstrapProgress progress, long material,
                                ErosionSolver.RetryGraph retry, ErosionState state, EpochDrainage topology,
                                float[] original, RowParallel rows, SolveControl control) {
        state.regularEvolution = regularSelected();
        if (state.regularEvolution) {
            return new RegularDrainage(input, material, state, topology, original, rows, control);
        }
        return retry == null ? new AdaptiveDrainage(input.domain(), progress, material)
            : retry.acquire(input.domain(), progress, material, state.q4Placement != null);
    }

    abstract boolean staged();
    abstract EpochPlanformCorridor.Workspace corridor(boolean needed, int[] prefix);
    abstract void resumeCoarse(long material, Snapshot base, Snapshot last);
    abstract Snapshot solveBase(EpochKey key, RowParallel rows, long extraMaterial);

    /** Digest of a flow that {@link #solveBase} just returned: its own fingerprint, for any number of workers. */
    String baseFingerprint(Snapshot base, RowParallel rows, SolveControl control) { return base.fingerprint(control); }

    abstract Snapshot solve(EpochKey key, Surface surface, RowParallel rows, long extraMaterial, Snapshot... retained);
    abstract Snapshot solveTransaction(EpochKey key, Surface surface, RowParallel rows, long extraMaterial,
                                       long atResume, IntToLongFunction untilCommit, EpochPlanformCorridor.Workspace index,
                                       Snapshot... retained);

    // Native geometry is immutable. Other layouts may keep a speculative refinement frontier.
    void begin() {}
    void commit() {}
    void abort() {}
}
