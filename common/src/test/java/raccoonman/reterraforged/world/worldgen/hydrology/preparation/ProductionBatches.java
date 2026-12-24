package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.ThreadFactory;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** The pool of a native solve for tests in other packages: the shared workers behind the census progress wrapper. */
public final class ProductionBatches {
	private ProductionBatches() {
	}

	public static ThreadFactory of(SolveControl control) {
		var wrapper = new NativeCensusProgress(SharedRowBatches.factory(control, null), control, new PreparationLattice(-128, -128, 16, 33, 33, true));
		wrapper.begin();
		return wrapper;
	}
}
