package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.ThreadFactory;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;

/** The row batches of a real solve, for tests of the solver's own package. */
public final class SolveBatches {
	private SolveBatches() {}

	/** The shared workers behind the native census wrapper, as {@link SolveBackends} hands them to a solve that reports its progress. */
	public static ThreadFactory of(LiveSolveControl control) {
		var progress = new NativeCensusProgress(SharedRowBatches.factory(control, null), control, new PreparationLattice(0, 0, 16, 64, 64, true));
		progress.begin();
		return progress;
	}
}
