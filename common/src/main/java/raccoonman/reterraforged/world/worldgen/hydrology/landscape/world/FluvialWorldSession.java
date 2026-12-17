package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;

/** The committed hydrology data and effective policy of a persistent REALISTIC level. */
public interface FluvialWorldSession extends AutoCloseable {
	LandmassStore store();
	HydrologyDatapackExport exportService();
	default @Nullable FluvialPreparationDispatch preparationDispatch() { return null; }
	default boolean neighborDiscoveryComplete() {
		var dispatch = this.preparationDispatch();
		return dispatch == null || dispatch.neighborDiscoveryComplete();
	}

	default FluvialWorldPolicy policy() {
		var seal = this.store().world().seal();
		return seal == null ? FluvialWorldPolicy.FOLLOWS_EXPLORATION : seal.identity().policy();
	}

	static HydrologyDatapackExport exports(LandmassStore store, FluvialOverlayRequest request) {
		return new HydrologyDatapackExport(request.worldRoot(), request.preset(), selection -> WorldExportSnapshots.capture(store, selection),
			java.util.concurrent.ForkJoinPool.commonPool());
	}
}
