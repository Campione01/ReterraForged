package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CanonicalLandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Actual editor preparation, bundle resources, and the world factory with the real noise registry. */
@ExtendWith(TestDeadlines.class)
@Timeout(value = TestDeadlines.WATCHDOG_MULTIPLIER * 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalEditorAdoptionTest {
	private static final long SEED = 0;
	private static final String DIMENSION = WorldFluvialBinding.DIMENSION_ID;
	private static final FluvialQuality PREPARED = FluvialQuality.DETAILED;
	private static final FluvialQuality EXPLORATION = FluvialQuality.BALANCED;
	private static final String COMPLETE = "adoption.complete";
	@TempDir Path temp;

	@Test
	void realDetailedEditorBundleIsAdoptedByTheBalancedWorldAndRecalledAfterReopen() throws Exception {
		// Exercise the production memory check without charging it for unrelated fixtures in the shared test JVM.
		Path scratch = this.temp.toAbsolutePath();
		Path log = scratch.resolve("adoption-child.log");
		// The child inherits the guarded test JVM's Windows priority class and CPU affinity.
		// At 768 MiB the live evolution projection can refuse this island before export.
		// Keep real admission enabled and leave room for the detailed solve to reach the adoption checks.
		Process child = new ProcessBuilder(TestJvm.fixedBudget("editor-adoption", 1024, "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + scratch, "-XX:-UsePerfData",
			"-cp", System.getProperty("java.class.path"), AdoptionChild.class.getName(), scratch.toString()))
			.directory(scratch.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		boolean exited;
		try {
			exited = TestDeadlines.await(child, 100, TimeUnit.SECONDS);
		} finally {
			if (child.isAlive()) {
				child.destroyForcibly();
				assertTrue(TestDeadlines.await(child, 10, TimeUnit.SECONDS), "the stopped adoption child did not exit");
			}
		}
		String output = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
		assertTrue(exited, () -> "the adoption child timed out; " + TestDeadlines.load() + "\n" + output);
		assertEquals(0, child.exitValue(), () -> "the adoption child failed:\n" + output);
		assertTrue(Files.isRegularFile(scratch.resolve(COMPLETE)), () -> "the adoption child did not finish its assertions:\n" + output);
	}

	public static final class AdoptionChild {
		public static void main(String[] args) throws Exception {
			Path scratch = Path.of(args[0]);
			FluvialTransportTestBootstrap.bootstrap();
			assertAdoption(scratch);
			Files.createFile(scratch.resolve(COMPLETE));
		}
	}

	private static void assertAdoption(Path scratch) throws Exception {
		Preset editor = TestContexts.preset();
		editor.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		editor.fluvialErosion().quality = PREPARED;
		editor.fluvialErosion().maximumComputedIslands = 1;
		BlockPos selected;
		GeneratorContext scout = context(editor, TestContexts.noise(editor));
		try {
			selected = selectLand(scout.generator.getHeightmap());
		} finally {
			scout.close();
		}
		editor.world().properties.spawnType = SpawnType.USER_SELECTED;
		editor.world().properties.spawnX = selected.getX();
		editor.world().properties.spawnZ = selected.getZ();
		var service = new FluvialPreparationService(scratch.resolve("editor-preview"), 2);
		var prepared = service.prepare(new FluvialPreparationRequest(editor, TestContexts.noise(editor), SEED, selected), () -> false, ignored -> {});
		assertEquals(1, prepared.islands().size());
		var report = prepared.islands().getFirst();
		assertTrue(report.lattice().nodes() < 250_000, "the fixture must stay on the small island");
		assertEquals(0, report.excludedNodes());
		assertEquals(1, prepared.canonicalLandmasses().size());
		var canonical = prepared.canonicalLandmasses().get(report.domainId());
		assertNotNull(canonical);
		assertEquals(LandmassKind.COARSE, canonical.descriptor().canonicalKind().orElseThrow());
		assertEquals(6, canonical.descriptor().algorithmVersion(), "D11 coarse identity uses geodesic ownership");
		assertEquals(SEED, canonical.descriptor().seed());
		assertEquals(PREPARED.nodeBudget(), canonical.nodeBudget());
		assertFalse(canonical.geometryKeys().isEmpty(), "editor preparation must publish the complete ownership");

		Preset world = editor.copy();
		world.fluvialErosion().quality = EXPLORATION;
		var noises = TestContexts.noise(world);
		assertEquals(FluvialRepository.Identity.of(editor, SEED), FluvialRepository.Identity.of(world, SEED));
		Path pack = scratch.resolve("pack");
		var identityRequest = new FluvialOverlayRequest(scratch, null, DIMENSION, SEED, world, noises);
		var artifactStore = HydrologyArtifactStore.at(prepared.storeDirectory(), FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		assertTrue(Files.isRegularFile(artifactStore.directory().resolve(prepared.manifestKey().fileName())),
			"the versioned preview store must contain the prepared manifest");
		var binding = WorldFluvialBundleExporter.exportPreparedV4(pack, artifactStore, prepared.manifest(), prepared.canonicalLandmasses(),
			FluvialTransportIdentities.active(identityRequest));
		Path bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		for (var key : canonical.geometryKeys()) assertTrue(Files.isRegularFile(bundle.resolve(key.fileName())), key.fileName());
		Path metadata = bundle.resolve(CanonicalLandmassFile.FILE_NAME);
		try (var header = new DataInputStream(Files.newInputStream(metadata))) {
			header.readInt();
			assertEquals(CanonicalLandmassFile.VERSION_V4, header.readInt(), "the exported editor result carries v4 geometry metadata");
		}
		var transported = WorldFluvialBundleVerifier.readV4(null, binding, name -> Files.newInputStream(bundle.resolve(name)),
			HydrologyArtifactCodecs.production(), FluvialRepository.LIMITS).canonical().prepared().get(report.domainId());
		assertEquals(canonical.nodeBudget(), transported.nodeBudget());
		assertEquals(canonical.geometryKeys(), transported.geometryKeys());
		assertDescriptor(canonical, transported.descriptor());

		Path save = Files.createDirectory(scratch.resolve("world"));
		GeneratorContext base = context(world, noises);
		try (var preview = FluvialRepository.open(prepared.storeRoot(), prepared.manifestKey(), FluvialRepository.Identity.of(editor, SEED), 8)) {
			assertTrue(preview.overlay().owns(selected.getX(), selected.getZ()));
			try (var resources = resources(pack)) {
				var request = new FluvialOverlayRequest(save, resources, DIMENSION, SEED, world, noises);
				assertAdopted(request, prepared, canonical, preview.overlay(), base.generator.getHeightmap(), selected);
			}
			Map<Path, String> before = tree(save);
			try (var noDatapack = new MultiPackResourceManager(PackType.SERVER_DATA, List.of())) {
				var request = new FluvialOverlayRequest(save, noDatapack, DIMENSION, SEED, world, noises);
				assertAdopted(request, prepared, canonical, preview.overlay(), base.generator.getHeightmap(), selected);
			}
			assertEquals(before, tree(save), "reading the adopted result in a later session must not rewrite the world store");
		} finally {
			base.close();
		}
		assertFullSeedBinding(scratch, pack, world, noises);
	}

	@Test
	void legacyIdentityTwoTransportIsTypedOlderWithoutChangingTheWorldOrDatapack() throws Exception {
		FluvialTransportTestBootstrap.bootstrap();
		var fixture = RealIslandFixture.get();
		Path pack = this.temp.resolve("legacy-pack");
		writeLegacyPack(pack, fixture);
		assertFalse(Files.exists(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY).resolve(CanonicalLandmassFile.FILE_NAME)));
		Path save = Files.createDirectory(this.temp.resolve("untouched-world"));
		Files.writeString(save.resolve("fixture-marker"), "existing world data");
		Map<Path, String> worldBefore = tree(save), packBefore = tree(pack);
		try (var resources = resources(pack)) {
			var request = new FluvialOverlayRequest(save, resources, DIMENSION, SEED, fixture.preset, fixture.noise);
			var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> WorldFluvialRepositoryLoader.standard().open(request));
			assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason(), failure::getMessage);
			assertEquals(VersionDirection.OLDER, failure.versionDirection());
			assertTrue(failure.getMessage().contains("binding"), "must refuse the legacy transport before reading it: " + failure.getMessage());
		}
		assertEquals(worldBefore, tree(save));
		assertEquals(packBefore, tree(pack));
	}

	private static void assertAdopted(FluvialOverlayRequest request, FluvialPreparationResult prepared, CanonicalLandmassFile.Prepared canonical,
		FluvialOverlay preview, Heightmap heightmap, BlockPos point) throws Exception {
		var loaded = WorldFluvialRepositoryLoader.standard().open(request);
		try (var session = assertInstanceOf(ExploredLandscape.class, loaded.session())) {
			var overlay = session.overlay();
			assertEquals(overlay, loaded.overlay());
			assertEquals(EXPLORATION, overlay.status().quality());
			assertEquals(EXPLORATION.nodeBudget(), session.store().world().initialNodeBudget());
			assertEquals(WorldRecord.CANONICAL_WORLD_RULE_VERSION, session.store().world().canonicalWorldRuleVersion());
			assertEquals(WorldRecord.CANONICAL_WORLD_RULE_VERSION, session.store().world().canonicalWorldRuleVersion());
			String id = canonical.descriptor().id().value();
			var lookup = session.store().lookup(id);
			assertEquals(LandmassStore.State.COMMITTED, lookup.state());
			var entry = lookup.entry();
			assertEquals(LandmassEntry.Origin.SEEDED, entry.origin());
			assertEquals(List.of(id), session.store().seeded().stream().map(LandmassEntry::domainId).toList());
			assertEquals(PREPARED.nodeBudget(), entry.nodeBudget());
			assertEquals(prepared.islands().getFirst().storedFormHash(), entry.storedForm().storedFormHash());
			var island = prepared.manifest().island(0);
			assertEquals(island.rasterKey(), entry.storedForm().raster());
			assertEquals(island.vectorsKey(), entry.storedForm().vectors());
			assertDescriptor(canonical, entry.descriptor());
			for (var key : canonical.geometryKeys()) {
				assertTrue(Files.isRegularFile(session.store().directory().resolve(key.fileName())), key.fileName());
			}

			assertTrue(overlay.owns(point.getX(), point.getZ()), "the real world-side discovery must find the seeded island");
			var planned = overlay.landmasses().stream().filter(landmass -> id.equals(landmass.id())).findFirst().orElseThrow();
			assertDescriptor(canonical, planned.plan().identity());
			assertTrue(planned.kept().recalled());
			assertEquals(PREPARED.nodeBudget(), planned.kept().nodeBudget());
			compareCellWindow(preview, overlay, heightmap, point);
			var source = LazyFluvialOverlay.class.getDeclaredField("source");
			source.setAccessible(true);
			var worldSource = assertInstanceOf(CanonicalLandmassSource.class, source.get(overlay));
			assertEquals(0L, worldSource.geodesicBuilds(), "the saved landmass must be looked up without recomputing its ownership from terrain");
			assertEquals(id, worldSource.seededSpawnLandmass(), "a seeded world spawns on the landmass its record seeded first");
			assertEquals(0, overlay.stats().maxComputing(), "a query of the seeded terrain must not enter the computation lane");
			assertFalse(overlay.stats().flights().isEmpty());
			assertTrue(overlay.stats().flights().stream().allMatch(flight -> flight.result().equals("RECALLED")), overlay.stats().flights().toString());
			assertTrue(session.store().explored().isEmpty(), "no duplicate explored entry was created beside the seeded identity");
		}
	}

	private static void compareCellWindow(FluvialOverlay preview, FluvialOverlay world, Heightmap base, BlockPos point) {
		// Stay in the anchor's cell to keep the sample independent of discovery in neighboring, unseeded landmasses.
		int originX = Math.floorDiv(point.getX(), 256) * 256, originZ = Math.floorDiv(point.getZ(), 256) * 256;
		Cell raw = new Cell(), expected = new Cell(), actual = new Cell();
		Object previewScratch = preview.newScratch(), worldScratch = world.newScratch();
		int owned = 0;
		for (int z = originZ + 7; z < originZ + 256; z += 16) {
			for (int x = originX + 7; x < originX + 256; x += 16) {
				boolean owns = preview.owns(x, z);
				assertEquals(owns, world.owns(x, z), "ownership at " + x + "," + z);
				if (!owns) continue;
				owned++;
				base.applyTerrain(raw.reset(), x, z);
				expected.copyFrom(raw);
				actual.copyFrom(raw);
				preview.mark(expected, x, z, previewScratch);
				world.mark(actual, x, z, worldScratch);
				assertEquals(preview.compose(expected, x, z, previewScratch), world.compose(actual, x, z, worldScratch));
				assertEquals(Float.floatToRawIntBits(expected.height), Float.floatToRawIntBits(actual.height), "height at " + x + "," + z);
				assertEquals(Float.floatToRawIntBits(expected.fluvialWaterLevel), Float.floatToRawIntBits(actual.fluvialWaterLevel), "water at " + x + "," + z);
				assertEquals(Float.floatToRawIntBits(expected.riverMask), Float.floatToRawIntBits(actual.riverMask));
				assertEquals(expected.fluvialLandform, actual.fluvialLandform);
				assertEquals(expected.erosionMask, actual.erosionMask);
				assertEquals(expected.terrain.getName(), actual.terrain.getName());
			}
		}
		assertTrue(owned >= 16, "comparison must include a nontrivial owned sample");
	}

	private static void assertFullSeedBinding(Path scratch, Path pack, Preset world, HolderGetter<Noise> noises) throws Exception {
		Path save = Files.createDirectory(scratch.resolve("wrong-high-seed-bits"));
		long wrong = SEED ^ (1L << 40);
		try (var resources = resources(pack)) {
			var request = new FluvialOverlayRequest(save, resources, DIMENSION, wrong, world, noises);
			var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> WorldFluvialRepositoryLoader.standard().open(request));
			assertEquals(Reason.BOUND_ELSEWHERE, failure.reason());
			assertEquals(new BindingMismatch.Seed(SEED, wrong), failure.bindingMismatch());
		}
		assertEquals(Map.of(), tree(save));
	}

	private void writeLegacyPack(Path pack, RealIslandFixture fixture) throws Exception {
		BlockPos point = selectLand(fixture.heightmap);
		var domainRequest = new IslandDomainResolver.Request(SEED, IslandDomainFingerprint.from(fixture.preset), point.getX(), point.getZ(),
			TerrainSurfaceSampler.heightmap(fixture.heightmap), () -> false, ignored -> {});
		var old = new IslandDomainResolver(IslandDomainResolver.Config.production(fixture.preset.fluvialErosion().quality.nodeBudget())).resolve(domainRequest);
		assertEquals(2, old.algorithmVersion());
		String id = old.id().value();
		var input = FluvialInputFingerprint.from(fixture.preset);
		var settings = FluvialInputFingerprint.settings(fixture.preset.fluvialErosion());
		var store = new HydrologyArtifactStore(this.temp.resolve("legacy-preview"), FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		var written = StoredFormFiles.write(store, SEED, input, settings, id, fixture.levels.worldHeight,
			ArtifactFingerprint.hashUtf8("legacy identity-2 loader fixture"), fixture.result.stored.withCurrentVersion());
		var island = new WorldFluvialManifest.IslandEntryV3(0, id, written.raster().fingerprint(), written.vectors().fingerprint(), written.storedFormHash(),
			fixture.originX, fixture.originZ, fixture.width, fixture.height, fixture.spacing, fixture.box[0], fixture.box[1], fixture.box[2], fixture.box[3],
			true, fixture.riverContinents);
		var manifest = WorldFluvialManifest.V3.create(SEED, input, settings, new WorldFluvialManifest.IslandEntryV3[] {island});
		store.write(manifest.key(), manifest, new WorldFluvialManifestSerializer.V3(manifest.key(), SEED, input, settings));
		WorldFluvialBundleExporter.export(pack, store, manifest, Map.of(id, CoarseLand.of(old.coarseSpacing(), old.coarseLandMask())));
	}

	private static GeneratorContext context(Preset preset, HolderGetter<Noise> noises) {
		return GeneratorContext.makeUncached(preset, noises, (int) SEED, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, null);
	}

	private static BlockPos selectLand(Heightmap heightmap) {
		// The documented real small island lies in [-3968,-2304] x [22720,24000]. Pick its highest exact coarse LAND sample.
		var sampler = TerrainSurfaceSampler.heightmap(heightmap);
		var sample = new TerrainSurfaceSampler.Sample();
		BlockPos best = null;
		float height = Float.NEGATIVE_INFINITY;
		for (int z = 22784; z <= 24000; z += 256) {
			for (int x = -3840; x <= -2304; x += 256) {
				sampler.sample(x, z, sample);
				if (sample.land() && sample.height() > height) {
					best = new BlockPos(x, 0, z);
					height = sample.height();
				}
			}
		}
		assertNotNull(best, "seed zero's small real island must contain coarse LAND");
		return best;
	}

	private static MultiPackResourceManager resources(Path pack) {
		var location = new PackLocationInfo("editor-result", Component.literal("Editor result"), PackSource.WORLD, Optional.empty());
		return new MultiPackResourceManager(PackType.SERVER_DATA, List.of(new PathPackResources(location, pack)));
	}

	private static void assertDescriptor(CanonicalLandmassFile.Prepared expected,
		raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor actual) throws IOException {
		assertNotNull(actual);
		var serializer = new DomainArtifactSerializer();
		assertArrayEquals(serializer.serialize(expected.descriptor()), serializer.serialize(actual));
	}

	private static Map<Path, String> tree(Path root) throws IOException {
		Map<Path, String> entries = new TreeMap<>();
		try (var paths = Files.walk(root)) {
			for (Path path : paths.filter(path -> !path.equals(root)).toList()) {
				entries.put(root.relativize(path), Files.isDirectory(path) ? "directory" : ArtifactFingerprint.hash(Files.readAllBytes(path)).value());
			}
		}
		return entries;
	}
}
