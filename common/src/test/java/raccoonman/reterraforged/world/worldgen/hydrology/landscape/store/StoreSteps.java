package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.util.function.Consumer;

/** Lets a test outside this package watch how a landmass is stored. */
public final class StoreSteps {
	private StoreSteps() {}

	public static void watch(LandmassStore store, Consumer<String> step) {
		store.probe((at, id) -> step.accept(at.name()));
	}
}
