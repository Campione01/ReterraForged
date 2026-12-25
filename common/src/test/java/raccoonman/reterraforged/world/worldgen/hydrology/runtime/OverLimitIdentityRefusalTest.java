package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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

/**
 * Review B B1 through the real world wiring (canonical source, explored landscape, lazy overlay), on reviewer B's land: strip S
 * (x 0..1040) joined through a detour to strip B (x 1264..170,000) into one 16-grid region whose extent exceeds the fixed limit,
 * a small island N 500 blocks north of the strip and a far island F. Over-limit land is a world refusal that keeps RTF's own
 * rivers: no lookup throws, the failed flood is remembered in memory and in the world's store, and ordinary land still owns.
 */
class OverLimitIdentityRefusalTest {
	private static final long SEED = 42L;
	private static final AtomicLong SAMPLES = new AtomicLong();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	static boolean strips(int x, int z) {
		SAMPLES.incrementAndGet();
		if (Math.abs(z) <= 7 && (x >= 0 && x <= 1040 || x >= 1264 && x <= 170_000)) return true;
		if ((Math.abs(x - 1040) <= 7 || Math.abs(x - 1264) <= 7) && z >= -1600 && z <= 0) return true;
		if (Math.abs(z + 1600) <= 7 && x >= 1040 && x <= 1264) return true;
		if (Math.abs(x - 5000) <= 120 && Math.abs(z - 600) <= 120) return true;
		return Math.abs(x + 20000) <= 160 && Math.abs(z) <= 160;
	}

	/** No aligned 16-grid LAND at all: a raw islet of 435,157 blocks, at least the 400,000-block threshold. */
	static boolean rawIslet(int x, int z) {
		SAMPLES.incrementAndGet();
		if (Math.abs(x - 3000) <= 330 && Math.abs(z) <= 330) return x % 16 != 0 || z % 16 != 0;
		return Math.abs(x + 20000) <= 160 && Math.abs(z) <= 160;
	}

	@Test
	void overLimitLandRefusesWithoutThrowingAndItsFloodIsNeverRepeated(@TempDir Path directory) throws Exception {
		Preset preset = preset();
		var identity = FluvialRepository.Identity.of(preset, SEED);
		Files.createDirectories(directory);
		LandmassStore.create(directory, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		long firstTouch;
		String refusedId;
		var source = source(preset, OverLimitIdentityRefusalTest::strips);
		refusedId = source.refusedPlan().id();
		try (var world = world(preset, directory, source)) {
			var overlay = world.overlay();
			long before = SAMPLES.get();
			assertFalse(assertDoesNotThrow(() -> overlay.owns(100_000, 0)), "B: over the extent limit");
			firstTouch = SAMPLES.get() - before;
			before = SAMPLES.get();
			assertFalse(assertDoesNotThrow(() -> overlay.owns(100_032, 0)), "B again, another cell of the same land");
			long again = SAMPLES.get() - before;
			System.out.printf("B1 strip: first touch %d samples, another cell of the same land %d%n", firstTouch, again);
			assertTrue(firstTouch > 10_000, "the first touch floods the strip: " + firstTouch);
			assertTrue(again * 10 < firstTouch, "the failed flood is remembered: " + again + " samples after " + firstTouch);
			assertFalse(assertDoesNotThrow(() -> overlay.owns(512, 0)), "S: the same over-limit region");
			assertFalse(assertDoesNotThrow(() -> overlay.owns(100_000, 400)), "sea beside B");
			assertFalse(assertDoesNotThrow(() -> overlay.owns(30, 300)), "sea beside S");
			assertFalse(assertDoesNotThrow(() -> overlay.intersects(100_000 - 8, -8, 100_000 + 8, 8)));
			assertTrue(assertDoesNotThrow(() -> overlay.owns(5000, 600)), "N, an ordinary island 500 blocks from the strip, still computes");
			assertDoesNotThrow(() -> overlay.owns(5000, 760));
			assertTrue(assertDoesNotThrow(() -> overlay.intersects(5000 - 8, 600 - 8, 5000 + 8, 600 + 8)));
			assertTrue(assertDoesNotThrow(() -> overlay.owns(-20000, 0)), "the far island F");
			var refused = overlay.status().landmasses().stream().filter(item -> refusedId.equals(item.id())).findFirst().orElseThrow();
			assertEquals(ExplorationStatus.State.LEGACY_RIVERS, refused.state(), "the over-limit land keeps RTF's own rivers");
		}
		try (var reopened = world(preset, directory, source(preset, OverLimitIdentityRefusalTest::strips))) {
			// 120,000 lies in the land S's failed flood reached; 168,000 lies beyond it, where only B's refused coarse sites
			// stop a new flood at its first source layer.
			for (int x : new int[] {120_000, 168_000}) {
				long before = SAMPLES.get();
				assertFalse(assertDoesNotThrow(() -> reopened.overlay().owns(x, 0)));
				long recalled = SAMPLES.get() - before;
				System.out.printf("B1 strip: reopened world, new cell at %d: %d samples%n", x, recalled);
				assertTrue(recalled * 10 < firstTouch, "the store remembers the refusal across sessions: " + recalled + " samples at " + x);
			}
		}
	}

	@Test
	void aRawIsletWithoutFixedAnchorTakesTheSamePath(@TempDir Path directory) throws Exception {
		Preset preset = preset();
		var identity = FluvialRepository.Identity.of(preset, SEED);
		Files.createDirectories(directory);
		LandmassStore.create(directory, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		try (var world = world(preset, directory, source(preset, OverLimitIdentityRefusalTest::rawIslet))) {
			var overlay = world.overlay();
			long before = SAMPLES.get();
			assertFalse(assertDoesNotThrow(() -> overlay.owns(3001, 1)));
			long firstTouch = SAMPLES.get() - before;
			before = SAMPLES.get();
			assertFalse(assertDoesNotThrow(() -> overlay.owns(3201, 201)));
			long again = SAMPLES.get() - before;
			System.out.printf("B1 raw islet: first touch %d samples, another cell %d%n", firstTouch, again);
			assertTrue(firstTouch > 400_000, "the first touch closes the raw islet: " + firstTouch);
			assertTrue(again * 10 < firstTouch, "the closure is remembered: " + again + " samples after " + firstTouch);
			assertTrue(assertDoesNotThrow(() -> overlay.owns(-20000, 0)), "the far island F");
		}
	}

	private static Preset preset() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		return preset;
	}

	// Ample heap for the discovery admission too: the shared test JVM's garbage is no part of what this test pins.
	private static CanonicalLandmassSource source(Preset preset, CanonicalWorldFixture.Land land) {
		return new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, land, new AtomicInteger()),
			CanonicalWorldFixture.preparation(preset, SEED, () -> 2L << 30, land, new AtomicInteger()), () -> 2L << 30);
	}

	/**
	 * The world's wiring without the overlay's look-ahead workers: what they sample ahead of a flood, and when, depends on the
	 * scheduler, and their samples would fall into the counts this test compares (review 2, minor 4). Every sample is then the
	 * asking thread's own, so the counts are the same in every run.
	 */
	private static ExploredLandscape world(Preset preset, Path directory, CanonicalLandmassSource source) throws Exception {
		var store = LandmassStore.open(directory, FluvialRepository.Identity.of(preset, SEED), ignored -> {});
		store.saveSettings(store.settings().withWorkers(2, 2));
		var world = new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(), FluvialQuality.DRAFT, 4,
			ignored -> {}, ignored -> {});
		source.samplingWorkers(0);
		return world;
	}
}
