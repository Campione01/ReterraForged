package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;

/** Interior cells need no coarse window. At a shore the exact lookups still share coarse samples. */
class StoredCoarseWindowTest {
	private static final long SEED = 42L;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theCoarseSamplesOfOne256BlockCellAreReadOnce(@TempDir Path directory) throws Exception {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 400 && Math.abs(z) <= 400;
		var identity = FluvialRepository.Identity.of(preset, SEED);
		Files.createDirectories(directory);
		LandmassStore.create(directory, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		var store = LandmassStore.open(directory, identity, ignored -> {});
		store.saveSettings(store.settings().withWorkers(2, 2));
		var source = new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, land, new AtomicInteger()),
			CanonicalWorldFixture.preparation(preset, SEED, () -> 2L << 30, land, new AtomicInteger()));
		try (var world = new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(), FluvialQuality.DRAFT, 4,
			ignored -> {}, ignored -> {})) {
			assertTrue(world.overlay().owns(0, 0), "the island is computed and its geometry published");
			String owner = source.locate(0, 0).getFirst().id();
			long before = source.storedCoarseSamples();
			for (int cz = 0; cz < 16; cz++) for (int cx = 0; cx < 16; cx++) {
				var found = source.discoverCell(cx, cz, 0);
				assertEquals(1, found.plans().size());
				assertEquals(owner, found.plans().getFirst().id());
			}
			assertEquals(0, source.storedCoarseSamples() - before, "the inner cells need only the surrounding nodes");
			for (int cz = 0; cz < 16; cz++) for (int cx = 16; cx < 32; cx++) {
				var found = source.discoverCell(cx, cz, 0);
				assertEquals(1, found.plans().size());
				assertEquals(owner, found.plans().getFirst().id());
			}
			long asked = source.storedCoarseSamples() - before;
			assertTrue(asked > 0 && asked <= 81, "the coarse samples within reach of one 256-block cell, read once: " + asked);
		}
	}
}
