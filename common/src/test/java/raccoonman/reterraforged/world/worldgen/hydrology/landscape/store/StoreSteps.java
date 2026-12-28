package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.util.function.Consumer;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;

/** Lets a test outside this package watch how a landmass is stored. */
public final class StoreSteps {
	private StoreSteps() {}

	public static int checkMark(LandmassStore store, int latest) throws IOException, FluvialOverlayUnavailableException {
		return NewerLandmassMark.requireReadable(store.directory(), store.directory().toString(), latest);
	}

	public static void watch(LandmassStore store, Consumer<String> step) {
		store.probe((at, id) -> step.accept(at.name()));
	}
}
