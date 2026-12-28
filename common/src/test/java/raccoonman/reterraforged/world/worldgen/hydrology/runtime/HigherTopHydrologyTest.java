package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.CanonicalRepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldSession;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleExporter;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;

class HigherTopHydrologyTest {
	private static final long SEED = 42L;

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_HEIGHT_1216", matches = ".+")
	void bothOwnerFilesKeepTheSameRiverKeys() throws IOException {
		var original = TestContexts.withRules(readPreset("RTF_OWNER_PRESET"), WorldRules.LARGE_LANDMASSES);
		var higher = withAir(readPreset("RTF_HEIGHT_1216"));
		assertEquals(1024, WorldHeight.get(original.world().properties));
		assertEquals(1216, WorldHeight.get(higher.world().properties));
		assertSameKeys(original, higher);

		// The original file predates the choice of hydrology. Also compare what Start prepares with Realistic selected.
		var before = original.copy();
		var after = higher.copy();
		before.rivers().hydrologyMode = after.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		assertSameKeys(before, after);
		var first = FluvialPreparationRequest.forEditor(before, TestContexts.noise(before), SEED);
		var second = FluvialPreparationRequest.forEditor(after, TestContexts.noise(after), SEED);
		assertEquals(first.inputFingerprint(), second.inputFingerprint());
		assertEquals(first.settingsFingerprint(), second.settingsFingerprint());
		var scaled = after.copy();
		scaled.world().properties.heightReference = 1024;
		scaled.world().properties.worldHeight = 1536;
		scaled.world().properties.airSections = 16;
		assertNotEquals(first.inputFingerprint(), FluvialPreparationRequest.forEditor(scaled, TestContexts.noise(scaled), SEED).inputFingerprint());
	}

	private static Preset readPreset(String variable) throws IOException {
		var file = JsonParser.parseString(Files.readString(Path.of(System.getenv(variable))));
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, file).getOrThrow();
	}

	private static void assertSameKeys(Preset original, Preset other) throws IOException {
		assertEquals(FluvialTransportIdentities.active(request(null, original)), FluvialTransportIdentities.active(request(null, other)));
		assertEquals(PresetFingerprints.whole(original), PresetFingerprints.whole(other));
		assertEquals(PresetFingerprints.forAdmission(original), PresetFingerprints.forAdmission(other));
		assertEquals(IslandDomainFingerprint.from(original), IslandDomainFingerprint.from(other));
		assertEquals(IslandDomainFingerprint.legacyFrom(original), IslandDomainFingerprint.legacyFrom(other));
		assertEquals(FluvialInputFingerprint.legacyFrom(original), FluvialInputFingerprint.legacyFrom(other));
		assertEquals(FluvialInputFingerprint.climateRunoff(original), FluvialInputFingerprint.climateRunoff(other));
	}

	@Test
	void extraAirChangesRiverKeysOnlyAtTheHardRegionalLimit() throws IOException {
		var ground = TestContexts.withRules(preset(FluvialRunoffProfile.LEGACY), WorldRules.EXTRA_AIR);
		ground.terrain().general.regionalMountainVariation = 1.0F;
		ground.terrain().general.extendedRelief = false;
		var higher = withAir(ground);
		assertNotEquals(IslandDomainFingerprint.from(ground), IslandDomainFingerprint.from(higher));
		assertNotEquals(FluvialInputFingerprint.climateRunoff(ground), FluvialInputFingerprint.climateRunoff(higher));
		assertNotEquals(FluvialTransportIdentities.active(request(null, ground)), FluvialTransportIdentities.active(request(null, higher)));

		ground.terrain().general.extendedRelief = true;
		assertSameKeys(ground, withAir(ground));
	}

	@ParameterizedTest
	@EnumSource(FluvialRunoffProfile.class)
	void withoutRegionalVariationOnlyTallerGroundChangesRiverKeys(FluvialRunoffProfile runoff) throws IOException {
		var original = preset(runoff);
		var identity = FluvialTransportIdentities.active(request(null, original));
		var current = TestContexts.withRules(original.copy(), WorldRules.EXTRA_AIR);
		assertSameKeys(original, current);
		assertSameKeys(original, withAir(original));

		var tallerGround = current.copy();
		tallerGround.world().properties.worldHeight = 1216;
		var dragged = current.copy();
		dragged.world().properties.heightReference = 1024;
		dragged.world().properties.worldHeight = 1216;
		assertNotEquals(IslandDomainFingerprint.from(tallerGround), IslandDomainFingerprint.from(dragged));
		assertNotEquals(FluvialInputFingerprint.climateRunoff(tallerGround), FluvialInputFingerprint.climateRunoff(dragged));
		for (var different : List.of(tallerGround, TestContexts.withRules(original, WorldRules.SLOPE_COVER))) {
			var changed = FluvialTransportIdentities.active(request(null, different));
			assertNotEquals(identity.terrain(), changed.terrain());
			assertNotEquals(identity.preset(), changed.preset());
			assertNotEquals(IslandDomainFingerprint.from(original), IslandDomainFingerprint.from(different));
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void fullAndQuickBundlesAndTheirSealedLandmassesFitTheHigherTop(boolean quick, @TempDir Path directory) throws Exception {
		var original = preset(quick ? FluvialRunoffProfile.LEGACY : FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1);
		original.fluvialErosion().fastMode = quick;
		var profile = quick ? ComputationProfile.FAST : ComputationProfile.STANDARD;
		var before = request(directory.resolve("world"), original);
		var higher = request(before.worldRoot(), withAir(original));
		var files = export(directory, before, profile);
		Path bundle = directory.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		var importer = new WorldFluvialRepositoryLoader(ignored -> name -> Files.newInputStream(bundle.resolve(name)), 2, ignored -> {}, ignored -> {});
		importer.verifyBundle(higher);
		importer.verify(before);

		var restart = new WorldFluvialRepositoryLoader(ignored -> fail("A sealed world must not import again"), 2, ignored -> {}, ignored -> {});
		var loaded = restart.open(higher);
		try (var session = assertInstanceOf(FluvialWorldSession.class, loaded.session())) {
			var store = session.store();
			assertEquals(FluvialTransportIdentities.active(before), store.world().seal().identity());
			var entry = store.seeded().getFirst();
			assertEquals(profile, entry.profile());
			assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, entry.storedForm().prodAlgorithmVersion());
			assertEquals(files.storedFormHash(), entry.storedForm().storedFormHash());
			assertEquals(files.raster(), entry.storedForm().raster());
			assertEquals(files.vectors(), entry.storedForm().vectors());
			for (var key : List.of(files.raster(), files.vectors())) {
				assertArrayEquals(Files.readAllBytes(bundle.resolve(key.fileName())), Files.readAllBytes(store.directory().resolve(key.fileName())));
			}
			assertTrue(loaded.overlay().owns(0, 0));
		}
	}

	private static Preset preset(FluvialRunoffProfile runoff) {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.LARGE_LANDMASSES);
		preset.world().properties.worldHeight = 1024;
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().runoffProfile = runoff;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		return preset;
	}

	private static Preset withAir(Preset preset) {
		var higher = TestContexts.withRules(preset.copy(), WorldRules.EXTRA_AIR);
		higher.world().properties.airSections = 12;
		assertEquals(12, higher.world().properties.airSections);
		return higher;
	}

	private static FluvialOverlayRequest request(Path world, Preset preset) {
		return new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, SEED, preset);
	}

	// A one-tile island isolates transport and sealed reads from the solver.
	private static StoredFormFiles.Written export(Path directory, FluvialOverlayRequest request, ComputationProfile profile) throws IOException {
		var identity = FluvialTransportIdentities.active(request);
		int radius = 64;
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(SEED, IslandDomainFingerprint.from(request.preset()),
			0, 0, (x, z, sample) -> {
				int land = Math.abs(x) <= radius && Math.abs(z) <= radius ? 1 : 0;
				sample.set(land, land, 0.5F, 0.5F, 0, 0);
			}));
		var descriptor = scope.resolveContaining(0, 0).orElseThrow();
		var geometry = new CanonicalRepositoryFiles.Geometry(descriptor, scope.ownershipForDescriptor(descriptor));
		var preview = new HydrologyArtifactStore(directory.resolve("preview"), ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		String id = descriptor.id().value();
		int budget = request.preset().fluvialErosion().quality.nodeBudget();
		var prepared = new CanonicalLandmassFile.Prepared(descriptor, budget, CanonicalRepositoryFiles.writeGeometry(preview, geometry), profile);
		var form = new SyntheticLandmasses.Land(0, SyntheticLandmasses.nodes(0, 0), -radius, -radius, radius, radius, 0).stored().withCurrentVersion();
		var files = StoredFormFiles.write(preview, SEED, identity.terrain(), identity.shaping(), id, identity.unitsPerNormalized(),
			ArtifactFingerprint.hashUtf8("higher top fixture"), form, ArtifactFingerprint.parse(ContentHash.of(form)), HydrologyParallelism.direct(), () -> false, profile);
		var h = form.header;
		var box = RealisticFluvialOverlay.ownedBox(form);
		var island = new WorldFluvialManifestV4.Island(id, new LandmassEntry.Lattice((int) h.originX, (int) h.originZ, h.width, h.height, (int) h.spacing),
			new LandmassEntry.OwnedBox(box[0], box[1], box[2], box[3]), true, List.of(), budget, files.storedFormHash(),
			WorldFluvialManifestV4.EnvelopeRef.of(preview.verifyRequired(files.raster(), null)),
			WorldFluvialManifestV4.EnvelopeRef.of(preview.verifyRequired(files.vectors(), null)));
		WorldFluvialBundleExporter.exportV4(directory, preview, identity, WorldFluvialManifestV4.Source.EDITOR, 1, List.of(island), Map.of(id, prepared));
		return files;
	}
}
