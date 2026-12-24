package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;

/**
 * Manual: writes the explored store of StaleStoreFixtureTest's two islands (seed 42, DRAFT, 2 workers) with whatever build is on
 * the class path, for a stale-store fixture of that build. Usage: StaleStoreWriter <fresh store root>
 */
public final class StaleStoreWriter {
	private StaleStoreWriter() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length != 1) throw new IllegalArgumentException("Usage: StaleStoreWriter <fresh store root>");
		Path root = Files.createDirectory(Path.of(args[0]).toAbsolutePath().normalize());
		TestContexts.bootstrapMinecraft();
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var identity = FluvialRepository.Identity.of(preset, StaleStoreFixtureTest.SEED);
		LandmassStore.create(root, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		LandmassStore created = LandmassStore.open(root, identity, ignored -> {});
		created.saveSettings(created.settings().withWorkers(2, 2));
		AtomicInteger computes = new AtomicInteger();
		LandmassStore store = LandmassStore.open(root, identity, ignored -> {});
		var source = new CanonicalLandmassSource(preset, StaleStoreFixtureTest.SEED, CanonicalWorldFixture.context(preset, StaleStoreFixtureTest.SEED,
			StaleStoreFixtureTest.LAND, new AtomicInteger()), CanonicalWorldFixture.preparation(preset, StaleStoreFixtureTest.SEED, () -> 2L << 30,
			StaleStoreFixtureTest.LAND, computes), () -> 2L << 30);
		try (var world = new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(), FluvialQuality.DRAFT, 4,
			ignored -> {}, ignored -> {})) {
			if (!world.overlay().owns(100, 0)) throw new IllegalStateException("island A is not owned");
		}
		for (var listed : LandmassStore.open(root, identity, ignored -> {}).explored()) {
			var stored = listed.entry().storedForm();
			System.out.println("STALE_STORE_WRITER " + listed.entry().domainId() + " stored form " + stored.storedFormVersion() + " algorithm "
				+ stored.prodAlgorithmVersion() + " hash " + stored.storedFormHash().value() + " raster " + stored.raster().fileName() + " computes " + computes.get());
		}
	}
}
