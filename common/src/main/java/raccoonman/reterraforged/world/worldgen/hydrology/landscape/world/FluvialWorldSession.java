package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;

/** The committed hydrology data and effective policy of a persistent REALISTIC level. */
public interface FluvialWorldSession extends AutoCloseable {
	LandmassStore store();
	HydrologyDatapackExport exportService();

	default FluvialWorldPolicy policy() {
		var seal = this.store().world().seal();
		return seal == null ? FluvialWorldPolicy.FOLLOWS_EXPLORATION : seal.identity().policy();
	}

	static HydrologyDatapackExport exports(LandmassStore store, FluvialOverlayRequest request) {
		return new HydrologyDatapackExport(request.worldRoot(), request.preset(), selection -> WorldExportSnapshots.capture(store, selection),
			java.util.concurrent.ForkJoinPool.commonPool());
	}
}
