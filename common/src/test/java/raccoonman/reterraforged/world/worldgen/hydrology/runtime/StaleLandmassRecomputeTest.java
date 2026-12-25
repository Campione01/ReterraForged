package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.OlderBuildFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Decision 19 through the world: a landmass an older build computed, or an editor seed it prepared, is computed again by the world
 * from its own settings, and the result is the landmass a fresh world computes. The count is logged when the world opens.
 */
class StaleLandmassRecomputeTest {
	private static final long SEED = 42L;
	private static final int OLDER = StoredFormFiles.PROD_ALGORITHM_VERSION - 1;
	private static final CanonicalWorldFixture.Land LAND = (x, z) -> Math.abs(x) <= 400 && Math.abs(z) <= 400;
	@TempDir
	static Path temp;
	static Preset preset;
	static FluvialRepository.Identity identity;
	static LandmassEntry fresh;
	static StoredForm form;
	static RasterContainer.Header freshHeader;

	@BeforeAll
	static void computeFresh() throws Exception {
		TestContexts.bootstrapMinecraft();
		preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		identity = FluvialRepository.Identity.of(preset, SEED);
		Path root = create(temp.resolve("fresh"));
		AtomicInteger computes = new AtomicInteger();
		LandmassStore store = LandmassStore.open(root, identity, ignored -> {});
		try (var world = landscape(store, computes, new ArrayList<>())) {
			assertTrue(world.overlay().owns(0, 0));
		}
		assertEquals(1, computes.get());
		var listed = LandmassStore.open(root, identity, ignored -> {}).explored();
		assertEquals(1, listed.size());
		fresh = listed.getFirst().entry();
		var artifacts = HydrologyArtifactStore.at(store.directory(), LandmassStore.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE,
			HydrologyArtifactStore.Mode.WORLD);
		form = StoredFormFiles.read(artifacts, LandmassStore.LIMITS, fresh.storedForm().raster(), fresh.storedForm().vectors());
		freshHeader = RasterContainer.peekHeader(store.directory().resolve(fresh.storedForm().raster().fileName()), fresh.storedForm().raster(), LandmassStore.LIMITS);
	}

	private static Path create(Path root) throws Exception {
		Files.createDirectories(root);
		LandmassStore.create(root, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		LandmassStore store = LandmassStore.open(root, identity, ignored -> {});
		store.saveSettings(store.settings().withWorkers(2, 2));
		return root;
	}

	private static ExploredLandscape landscape(LandmassStore store, AtomicInteger computes, List<String> info) throws Exception {
		var source = new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, LAND, new AtomicInteger()),
			CanonicalWorldFixture.preparation(preset, SEED, () -> 2L << 30, LAND, computes), () -> 2L << 30);
		return new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(), FluvialQuality.DRAFT, 4, info::add, ignored -> {});
	}

	private static LandmassEntry recomputed(Path root, int expectedComputes, List<String> info) throws Exception {
		AtomicInteger computes = new AtomicInteger();
		LandmassStore store = LandmassStore.open(root, identity, ignored -> {});
		try (var world = landscape(store, computes, info)) {
			assertTrue(world.overlay().owns(0, 0));
		}
		assertEquals(expectedComputes, computes.get());
		LandmassEntry entry = LandmassStore.open(root, identity, ignored -> {}).lookup(fresh.domainId()).entry();
		assertEquals(LandmassEntry.Origin.EXPLORED, entry.origin());
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, entry.storedForm().prodAlgorithmVersion());
		assertEquals(fresh.storedForm(), entry.storedForm(), "the landmass a fresh world computes, file for file");
		assertEquals(fresh.nodeBudget(), entry.nodeBudget(), "computed with the world's own settings");
		return entry;
	}

	@Test
	void anExploredLandmassOfAnOlderBuildIsComputedAgainAsAFreshWorldComputesIt() throws Exception {
		Path root = create(temp.resolve("explored"));
		Path directory = LandmassStore.directory(root);
		var files = OlderBuildFiles.write(directory, identity, fresh.domainId(), freshHeader.inputContentHash(), form, OLDER);
		OlderBuildFiles.explore(directory, LandmassStore.open(root, identity, ignored -> {}).world().identityKey(), fresh.domainId(), files, fresh.nodeBudget(),
			fresh.coarseLand(), fresh.enclosed(), fresh.riverContinents(), fresh.descriptor());
		List<String> info = new ArrayList<>();
		recomputed(root, 1, info);
		assertTrue(info.stream().anyMatch(line -> line.contains("1 landmass(es) of this world were computed by an older build")), info.toString());
		assertFalse(Files.exists(directory.resolve(files.keys().raster().fileName())), "the older raster is removed");
		assertFalse(Files.exists(directory.resolve(files.keys().vectors().fileName())), "the older vectors are removed");
		List<String> again = new ArrayList<>();
		recomputed(root, 0, again);
		assertTrue(again.stream().noneMatch(line -> line.contains("older build")), again.toString());
	}

	@Test
	void aSeedOfAnOlderBuildIsComputedInTheWorldFromItsOwnSettings() throws Exception {
		Path root = temp.resolve("seeded");
		Files.createDirectories(root);
		LandmassStore.Creation creation = LandmassStore.create(root, identity, FluvialQuality.DRAFT.nodeBudget());
		var files = OlderBuildFiles.write(creation.directory(), identity, fresh.domainId(), freshHeader.inputContentHash(), form, OLDER);
		creation.seed(OlderBuildFiles.island(0, fresh.domainId(), files, fresh.enclosed(), fresh.riverContinents()), 12 << 20, fresh.coarseLand(), fresh.descriptor());
		creation.finish();
		LandmassStore opened = LandmassStore.open(root, identity, ignored -> {});
		assertTrue(opened.seeded().isEmpty(), "the world opens without the older seed");
		opened.saveSettings(opened.settings().withWorkers(2, 2));
		recomputed(root, 1, new ArrayList<>());
		assertFalse(Files.exists(LandmassStore.directory(root).resolve(files.keys().raster().fileName())), "the older seed's raster is removed");
	}
}
