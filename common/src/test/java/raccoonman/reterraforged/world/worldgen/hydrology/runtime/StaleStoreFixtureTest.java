package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredFormReaders;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;

/**
 * Four archived layout-v4 stores cover two islands separated by a 16-block strait. The decision-17 and d1f1258 builds used
 * stored form 4. The round-1 store and its delta used stored form 5 with algorithms 9 and 10.
 * The fixtures retain the filenames, bytes and preset of their original builds. The current world layout refuses all four.
 */
class StaleStoreFixtureTest {
	static final long SEED = 42;
	private static final String ID = "68c54194f687215070ca26b310cee4b4";
	private static final String D17 = "/fluvial/stale-store-d17/";
	private static final String D17_RASTER = "v4/13b1a24d178f8d8107d2915cb792701724bfd93b9023edd73b6c5836f69ad62c.raster.zst";
	private static final String D17_VECTORS = "v4/1ebf464326fdef056bb6a9955ba2ce73fcc3a5a30bcdb73d7848022f2490194b.vectors.zst";
	private static final String D1F1258 = "/fluvial/stale-store-d1f1258/";
	private static final String D1F1258_RASTER = "v4/e201c392ac4c05f87ec44c365d461ac2523826e36ccead4cb477a0ac5ca70123.raster.zst";
	private static final String D1F1258_VECTORS = "v4/79a4d07a7cae5971dfd72b143e3c0953519638d6d116e0d18994432c8243c07e.vectors.zst";
	private static final String ALGORITHM_9 = "/fluvial/stale-store-5-9/";
	private static final String ALGORITHM_9_RASTER = "v4/50b107fcd4368d645a7f71abc10088bf7a3c44dc646a09338ba5aee87bd3f4bd.raster.zst";
	private static final String ALGORITHM_9_VECTORS = "v4/32e2e3fb945c83304c68e0783a2813070ad3799be2d7e31542589b4caf3d25b7.vectors.zst";
	private static final String ALGORITHM_10 = "/fluvial/stale-store-5-10/";
	private static final String ALGORITHM_10_RASTER = "v4/778b83fe0e1ada133c17221ae1ac6157e6d24fc6a45a05879777391abfd106a4.raster.zst";
	private static final String ALGORITHM_10_VECTORS = "v4/3aadf4fb2bd32a4cbf99c84f452e0512d247eb543f781b0a9914aa71fbd8ed0c.vectors.zst";
	private static final List<String> COMMON = List.of("v4/1c7225da95a37ef9b22482210069331bd86800e4be8f7fb6228b61039fb7e06f.domain.zst",
		"v4/57d7233d76407f019eedf243608c0a3a48e475a6bec1f787260ea21fdd6cc224.domain.zst",
		"v4/" + ID + ".landmass", "v4/exploration.settings", "v4/world.bin", "v4/geodesic-index-v1/catalog.bin",
		"v4/geodesic-index-v1/owners/a709fc40709c2b12ce36f15c0da77122858d926374207ceef698b1801bc93026.owner",
		"v4/geodesic-index-v1/owners/dc4799cee07e5c48e71bae9c0d5c2d1f3b79cf845455ec598bd52b15e3708c6d.owner",
		"v4/geodesic-index-v1/pages/-1_-1.page", "v4/geodesic-index-v1/pages/-1_0.page", "v4/geodesic-index-v1/pages/0_-1.page",
		"v4/geodesic-index-v1/pages/0_0.page");
	static final CanonicalWorldFixture.Land LAND = (x, z) -> Math.abs(x) <= 124 && Math.abs(z) <= 124 || x >= 140 && x <= 420 && Math.abs(z) <= 120;
	private static FluvialRepository.Identity archivedIdentity;

	@TempDir
	Path temp;

	@BeforeAll
	static void bootstrap() throws IOException {
		TestContexts.bootstrapMinecraft();
		archivedIdentity = FluvialRepository.Identity.of(TestContexts.legacyTerrain(savedPreset(), 16), SEED);
	}

	/** The RTF Default as the stores' worlds saved it: a7f24b2 encoded it with REALISTIC hydrology at DRAFT quality. */
	static Preset savedPreset() throws IOException {
		try (InputStream input = StaleStoreFixtureTest.class.getResourceAsStream("/fluvial/stale-store-preset.json")) {
			if (input == null) throw new FileNotFoundException("/fluvial/stale-store-preset.json");
			try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
				return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
			}
		}
	}

	private static void copy(String root, Path store, String oldRaster, String oldVectors) throws IOException {
		List<String> files = new ArrayList<>(COMMON);
		files.add(oldRaster);
		files.add(oldVectors);
		for (String name : files) {
			Path target = store.resolve(name);
			Files.createDirectories(target.getParent());
			try (InputStream input = StaleStoreFixtureTest.class.getResourceAsStream(root + name)) {
				if (input == null) throw new FileNotFoundException(root + name);
				Files.copy(input, target);
			}
		}
	}

	private static Map<String, String> snapshot(Path root) throws IOException {
		Map<String, String> hashes = new TreeMap<>();
		try (var walk = Files.walk(root)) {
			for (Path path : walk.toList()) {
				String name = root.relativize(path).toString().replace('\\', '/');
				hashes.put(name, Files.isDirectory(path) ? "/" : ArtifactFingerprint.hash(Files.readAllBytes(path)).value());
			}
		}
		return hashes;
	}

	private static WorldFluvialRepositoryLoader loader() {
		return new WorldFluvialRepositoryLoader(request -> {
			throw new AssertionError("the refused world accessed its datapack");
		}, 8, message -> {}, message -> {});
	}

	private static FluvialOverlayRequest opening(Path world, Preset preset) {
		return new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, SEED, preset);
	}

	@Test
	void aStoreOfTheDecisionSeventeenBuildIsRefusedWithoutWrites() throws IOException, StoredLandmassException {
		refusesArchivedStore(D17, D17_RASTER, D17_VECTORS, 4, 4);
	}

	@Test
	void aStoreOfTheD1f1258BuildIsRefusedWithoutWrites() throws IOException, StoredLandmassException {
		refusesArchivedStore(D1F1258, D1F1258_RASTER, D1F1258_VECTORS, 4, 5);
	}

	@Test
	void anAlgorithmNineStoreIsRefusedWithoutWrites() throws IOException, StoredLandmassException {
		refusesArchivedStore(ALGORITHM_9, ALGORITHM_9_RASTER, ALGORITHM_9_VECTORS, 5, 9);
	}

	@Test
	void anAlgorithmTenStoreIsRefusedWithoutWrites() throws IOException, StoredLandmassException {
		refusesArchivedStore(ALGORITHM_10, ALGORITHM_10_RASTER, ALGORITHM_10_VECTORS, 5, 10);
	}

	@Test
	void theWorldOfTheDecisionSeventeenBuildIsRefusedBeforeAccessingItsBundle() throws IOException {
		refusesArchivedWorld(D17, D17_RASTER, D17_VECTORS);
	}

	@Test
	void theWorldOfTheD1f1258BuildIsRefusedBeforeAccessingItsBundle() throws IOException {
		refusesArchivedWorld(D1F1258, D1F1258_RASTER, D1F1258_VECTORS);
	}

	@Test
	void theWorldOfTheAlgorithmNineBuildIsRefusedBeforeAccessingItsBundle() throws IOException {
		refusesArchivedWorld(ALGORITHM_9, ALGORITHM_9_RASTER, ALGORITHM_9_VECTORS);
	}

	@Test
	void theWorldOfTheAlgorithmTenBuildIsRefusedBeforeAccessingItsBundle() throws IOException {
		refusesArchivedWorld(ALGORITHM_10, ALGORITHM_10_RASTER, ALGORITHM_10_VECTORS);
	}

	private void refusesArchivedStore(String root, String oldRaster, String oldVectors, int storedForm, int algorithm)
		throws IOException, StoredLandmassException {
		Path stale = this.temp.resolve("stale");
		copy(root, stale, oldRaster, oldVectors);
		LandmassEntry old = LandmassEntry.parse(Files.readAllBytes(stale.resolve("v4/" + ID + ".landmass")), ID);
		assertEquals(storedForm, old.storedForm().storedFormVersion(), "the fixture's entry names its build's stored form");
		assertEquals(algorithm, old.storedForm().prodAlgorithmVersion(), "the fixture's entry names its build's algorithm");
		assertFalse(StoredFormReaders.reads(storedForm, algorithm), "this build has no reader for the fixture's versions");
		assertFalse(StoredFormReaders.newer(storedForm, algorithm), "the fixture's versions are older than this build's");
		var before = snapshot(stale);
		var failure = assertThrowsExactly(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.open(stale, archivedIdentity, ignored -> {}));
		assertOlderLayout(failure, "uses store layout 4 (this build reads 5)");
		assertEquals(before, snapshot(stale), "the archived store is untouched");
	}

	private void refusesArchivedWorld(String root, String oldRaster, String oldVectors) throws IOException {
		Preset saved = savedPreset();
		var properties = saved.world().properties;
		assertEquals(SeabedMode.UNCLAMPED, properties.seabedMode, "a preset saved without the selectors has the unclamped floor");
		assertEquals(ShoreProfileMode.COASTAL, properties.shoreProfile, "and the coastal profile");
		assertEquals(16, properties.shoreDepth, "and keeps its legacy shore depth, dormant");
		FluvialRepository.Identity current = FluvialRepository.Identity.of(saved, SEED);
		assertNotEquals(archivedIdentity.inputFingerprint(), current.inputFingerprint(), "the saved preset generates the new terrain");
		Path world = this.temp.resolve("world");
		Path store = WorldFluvialRepositoryLoader.storeRoot(world, WorldFluvialBinding.DIMENSION_ID);
		copy(root, store, oldRaster, oldVectors);
		var before = snapshot(world);

		Preset other = savedPreset();
		other.terrain().general.terrainSeedOffset++;
		var loader = loader();
		for (var failure : List.of(
			assertThrowsExactly(FluvialOverlayUnavailableException.class, () -> loader.verify(opening(world, other))),
			assertThrowsExactly(FluvialOverlayUnavailableException.class, () -> loader.verify(opening(world, saved))),
			assertThrowsExactly(FluvialOverlayUnavailableException.class, () -> loader.load(opening(world, saved))))) {
			assertOlderLayout(failure, "has store version 4 (this build reads 5)");
		}
		assertEquals(before, snapshot(world), "the archived world is untouched");
	}

	private static void assertOlderLayout(FluvialOverlayUnavailableException failure, String detail) {
		assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason(), failure.getMessage());
		assertEquals(VersionDirection.OLDER, failure.versionDirection(), failure.getMessage());
		assertTrue(failure.getMessage().contains(detail), failure.getMessage());
	}
}
