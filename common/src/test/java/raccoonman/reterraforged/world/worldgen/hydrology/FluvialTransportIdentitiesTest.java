package raccoonman.reterraforged.world.worldgen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;

class FluvialTransportIdentitiesTest {
	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void onlyTheFutureFastPreferenceIsExcludedFromAdmission() throws IOException {
		var standard = Presets.makeRTFDefault();
		standard.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		standard.fluvialErosion().runoffProfile = FluvialRunoffProfile.LEGACY;
		assertFastPreferenceExcluded(standard);

		var legacyHash = PresetFingerprints.forAdmission(standard);
		standard.fluvialErosion().quality = FluvialQuality.DETAILED;
		assertNotEquals(legacyHash, PresetFingerprints.forAdmission(standard));
		assertFastPreferenceExcluded(standard);
	}

	@Test
	void worldAndTransportAgreeOnEachProducersTerrain() throws Exception {
		var preset = Presets.makeRTFDefault().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.miscellaneous().strataRegionSize = 713;
		var active = active(preset);
		var strata = FluvialInputFingerprint.strata(preset, active.seed(), ignored -> {});
		var compact = FluvialInputFingerprint.forProducer(preset, strata, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION);
		int kinds = StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION;
		var extended = FluvialTransportIdentities.World.forProducer(preset, active, kinds);
		var pools = FluvialTransportIdentities.World.forProducer(preset, active, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION);
		assertEquals(active, FluvialTransportIdentities.World.forProducer(preset, active, StoredFormFiles.PROD_ALGORITHM_VERSION).transport());
		var plan = FluvialTransportIdentities.World.forProducer(preset, active, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION);
		var previous = FluvialInputFingerprint.forProducer(preset, strata, StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION);
		assertNotEquals(previous, active.terrain());
		assertEquals(previous, plan.transport().terrain());
		assertNotEquals(plan.transport().shaping(), active.shaping());
		assertNotEquals(plan.transport().shaping(), pools.transport().shaping());
		assertEquals(plan, FluvialTransportIdentities.World.forProducer(preset, plan.transport(), StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION));
		assertEquals(previous, pools.transport().terrain());
		assertNotEquals(active.shaping(), pools.transport().shaping());
		assertEquals(pools, FluvialTransportIdentities.World.forProducer(preset, pools.transport(), StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION));
		assertEquals(extended.transport().terrain(), pools.transport().terrain());
		assertNotEquals(extended.transport().shaping(), pools.transport().shaping());
		assertEquals(extended, FluvialTransportIdentities.World.forProducer(preset, pools.transport(), kinds));
		assertNotEquals(compact, extended.transport().terrain());
		assertEquals(FluvialInputFingerprint.forProducer(preset, strata, kinds), extended.repository().inputFingerprint());
		assertEquals(extended.repository().inputFingerprint(), extended.transport().terrain());
		for (int producer : List.of(StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION, StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION,
			StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION)) {
			var world = FluvialTransportIdentities.World.forProducer(preset, extended.transport(), producer);
			assertEquals(FluvialRepository.Identity.ofWorld(preset, active.seed(), producer), world.repository());
			assertEquals(compact, world.repository().inputFingerprint());
			assertEquals(compact, world.transport().terrain());
			assertEquals(world.repository().settingsFingerprint(), world.transport().shaping());
			assertEquals(extended, FluvialTransportIdentities.World.forProducer(preset, world.transport(), kinds));
			var wrong = extended.transport().withShaping(world.transport().shaping());
			for (var pair : List.of(List.of(wrong, world.transport()), List.of(world.transport(), wrong))) {
				var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> FluvialTransportIdentities.requireMatch(pair.get(0), pair.get(1)));
				assertEquals(FluvialOverlayUnavailableException.BindingMismatch.Field.PRESET, failure.bindingMismatch());
			}
		}
	}

	@Test
	void aRulesEightSealRejectsWideLatticesWithEveryFeatureOff() throws IOException {
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().runoffProfile = FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		preset.terrain().general.globalHorizontalScale = 0.005F;
		preset.terrain().stratovolcano.enabled = false;
		preset.terrain().subOctaveDetail = false;
		preset.rivers().waterfalls.enabled = false;
		preset.glaciers().enabled = false;
		var previous = active(TestContexts.withRules(preset, WorldRules.BEACH_TURF));
		var current = active(TestContexts.withRules(preset, WorldRules.WIDE_LATTICES));
		assertEquals(previous.noiseRegistry(), current.noiseRegistry());
		assertEquals(previous.shaping(), current.shaping());
		assertNotEquals(previous.preset(), current.preset());
		assertNotEquals(previous.terrain(), current.terrain());
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> FluvialTransportIdentities.requireMatch(previous, current));
		assertEquals(FluvialOverlayUnavailableException.BindingMismatch.Field.PRESET, failure.bindingMismatch());
	}

	@Test
	void climateRunoffTransportUsesTheTerrainProjection() throws IOException {
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().runoffProfile = FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var original = active(preset);
		assertEquals(FluvialInputFingerprint.climateRunoff(preset), original.preset());
		assertNotEquals(PresetFingerprints.forAdmission(preset), original.preset().value());

		var edited = preset.copy();
		edited.world().properties.spawnType = SpawnType.USER_SELECTED;
		edited.world().properties.spawnX = 32;
		edited.fluvialErosion().maximumComputedIslands++;
		edited.rivers().rillsEnabled = !edited.rivers().rillsEnabled;
		edited.fluvialErosion().fastMode = true;
		assertEquals(original, active(edited));

		edited.climate().moisture.scale++;
		var changedClimate = active(edited);
		assertNotEquals(original.preset(), changedClimate.preset());
		assertNotEquals(original.terrain(), changedClimate.terrain());
	}

	@ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
	void aSealRejectsAnotherSurveyFloorEvenWithTheSameRain(boolean ice) throws IOException {
		var preset = Presets.makeRTFDefault().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().runoffProfile = FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		preset.glaciers().enabled = ice;
		preset.filters().smoothing.iterations = 0;
		var original = active(preset);
		var edited = preset.copy();
		edited.filters().smoothing.iterations = 5;
		edited.filters().smoothing.smoothingRadius = 3;
		edited.filters().smoothing.smoothingRate = 1;
		var changed = active(edited);
		assertEquals(original.preset(), changed.preset());
		assertEquals(original.shaping(), changed.shaping());
		assertNotEquals(original.terrain(), changed.terrain());
		for (int producer : new int[] { StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION, StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION }) {
			var before = FluvialTransportIdentities.World.forProducer(preset, original, producer).transport();
			var after = FluvialTransportIdentities.World.forProducer(edited, changed, producer).transport();
			if (producer == StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION) {
				assertEquals(before, after);
			} else {
				var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> FluvialTransportIdentities.requireMatch(before, after));
				assertEquals(FluvialOverlayUnavailableException.BindingMismatch.Field.PRESET, failure.bindingMismatch());
			}
		}
	}

	@Test
	void snowLayersBelongToNoIdentity() throws IOException {
		for (var profile : FluvialRunoffProfile.values()) {
			var preset = Presets.makeRTFDefault();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().runoffProfile = profile;
			var snow = preset.copy();
			snow.miscellaneous().snowLayers = new SnowLayerSettings(true, 4, 8, 64, 30);
			assertTrue(Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, snow).getOrThrow().getAsJsonObject().getAsJsonObject("miscellaneous").has(SnowLayerSettings.KEY));
			assertEquals(active(preset), active(snow), profile + " stored landscape");
			assertEquals(PresetFingerprints.forAdmission(preset), PresetFingerprints.forAdmission(snow), profile + " admission");
			assertEquals(FluvialInputFingerprint.climateRunoff(preset), FluvialInputFingerprint.climateRunoff(snow), profile + " runoff");
			for (var fingerprint : IslandModeFingerprintTest.FINGERPRINTS) {
				assertEquals(fingerprint.apply(preset), fingerprint.apply(snow), profile + " preset");
			}
		}
	}

	/** The same settings make other land by other rules. What a preset without the number hashes to is pinned in IslandModeFingerprintTest. */
	@Test
	void newRulesMakeAnotherLandscape() throws IOException {
		for (var profile : FluvialRunoffProfile.values()) {
			var preset = Presets.makeRTFDefault();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().runoffProfile = profile;
			var made = preset.forNewWorld();
			assertNotEquals(active(preset).preset(), active(made).preset(), profile + " settings");
			assertNotEquals(active(preset).terrain(), active(made).terrain(), profile + " terrain");
			assertNotEquals(IslandDomainFingerprint.from(preset), IslandDomainFingerprint.from(made), profile + " islands");
		}
	}

	/**
	 * What the worlds of 0.0.11 with Realistic Hydrology were made from: one that hashes to something else is refused. When this turns red, never
	 * renew the hashes. A new rule or field gets a number of its own in {@link WorldRules}, and a preset with a lower one is encoded without it.
	 * Where only a default of the built-in preset has changed, set the value of 0.0.11 here, as {@link IslandModeFingerprintTest} does.
	 */
	@ParameterizedTest
	@CsvSource({
		"LEGACY, 27e0c13ace53495142c05c65889e6f5145f3259482181f244fe6d1ec6a09b3e0, b58a2e8901bf2abfc539bec0f882d2a175a417bc48590668894a8cc4e5f1b720,"
			+ "1fa1eb2d6e199bf0c4c8c2b81a96637baecb410e474acbd6f247a8ae08fc59d6, acd041480e32f07533d26c1d61b9fb331232e6234cd3ed3f75235e7cafdc0b4b",
		"CLIMATE_REDISTRIBUTED_V1, f4c2b4fa805fa926aaa7b86e0b8393d3fef52bf049685c74aaecd36d262e6886, 16cf3456351d0d033cafd08b3ff43c82904f0e181afaa5bf5a72cb326e01438b,"
			+ "1fa1eb2d6e199bf0c4c8c2b81a96637baecb410e474acbd6f247a8ae08fc59d6, acd041480e32f07533d26c1d61b9fb331232e6234cd3ed3f75235e7cafdc0b4b"})
	void aWorldWithRulesNumberOneKeepsItsIdentity(FluvialRunoffProfile profile, String preset, String terrain, String islands, String noises) throws IOException {
		var settings = IslandModeFingerprintTest.withPinnedSurface(Presets.makeRTFDefault());
		settings.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		settings.fluvialErosion().runoffProfile = profile;
		settings.miscellaneous().mountainBiomeUsage = 0.4F;
		var file = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, settings).getOrThrow().getAsJsonObject();
		file.addProperty("rulesVersion", 1);
		var world = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, file).getOrThrow();
		var identity = FluvialTransportIdentities.World.forProducer(world, active(world), StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION).transport();
		assertEquals(List.of(preset, terrain, islands, noises), List.of(identity.preset().value(), identity.terrain().value(),
			IslandDomainFingerprint.from(world).value(), identity.noiseRegistry().value()));
	}

	/** Where the settings apply, the climate and with it the landscape follows the size and nothing else of them. */
	@Test
	void theBiomeManagementCountsOnlyWhileItIsOnAndOnlyByItsSize() throws IOException {
		var changedMod = Map.of("minecraft", new BiomeSettings.ModSettings(false, 300, Set.of()));
		for (var profile : FluvialRunoffProfile.values()) {
			var old = Presets.makeRTFDefault();
			old.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			old.fluvialErosion().runoffProfile = profile;
			for (var world : List.of(old, TestContexts.withRules(old, WorldRules.BIOME_MANAGEMENT - 1))) {
				String rules = profile + " rules " + world.rulesVersion();
				var off = world.withBiomes(new BiomeSettings(false, 100, Map.of()));
				var ignored = world.withBiomes(new BiomeSettings(true, 200, changedMod));
				assertEquals(active(world), active(off), rules);
				assertEquals(active(world), active(ignored), rules);
				assertEquals(PresetFingerprints.forAdmission(world), PresetFingerprints.forAdmission(ignored), rules);
			}

			var on = TestContexts.withRules(old, WorldRules.BIOME_MANAGEMENT);
			var off = on.withBiomes(new BiomeSettings(false, 100, Map.of()));
			assertNotEquals(active(on).terrain(), active(off).terrain(), profile + " off");
			assertNotEquals(active(on).preset(), active(off).preset(), profile + " off");
			assertEquals(IslandDomainFingerprint.from(on), IslandDomainFingerprint.from(off), profile + " islands know no climate");
			assertEquals(active(off), active(on.withBiomes(new BiomeSettings(false, 200, changedMod))), profile + " off with other settings");
			assertEquals(active(on), active(on.withBiomes(new BiomeSettings(true, 100, changedMod))), profile + " mods");
			assertNotEquals(active(on).terrain(), active(on.withBiomes(new BiomeSettings(true, 150, Map.of()))).terrain(), profile + " size");
			var otherBelts = on.copy();
			otherBelts.climate().temperature.seedOffset++;
			assertNotEquals(active(on).terrain(), active(otherBelts).terrain(), profile + " belts");
			var otherRain = on.copy();
			otherRain.climate().moisture.seedOffset++;
			assertNotEquals(active(on).terrain(), active(otherRain).terrain(), profile + " rain");
			var otherCaves = on.copy();
			otherCaves.climate().biomeShape.undergroundBiomeSize = 777;
			otherCaves.climate().biomeShape.undergroundBiomeVerticalSize = 33;
			otherCaves.climate().biomeShape.undergroundBiomeCoverage = 1;
			otherCaves.climate().biomeShape.undergroundBiomeClimateInfluence = 0;
			otherCaves.climate().biomeShape.undergroundBiomeBanding = false;
			assertEquals(active(on), active(otherCaves), profile + " biomes of the caves");
			assertEquals(PresetFingerprints.forAdmission(on), PresetFingerprints.forAdmission(otherCaves), profile + " biomes of the caves");
		}
	}

	private static void assertFastPreferenceExcluded(Preset standard) throws IOException {
		var fast = standard.copy();
		fast.fluvialErosion().fastMode = true;
		var legacyWholePresetHash = PresetFingerprints.whole(standard);
		var fastWholePresetHash = PresetFingerprints.whole(fast);
		assertNotEquals(legacyWholePresetHash, fastWholePresetHash, "encoding the unnormalized preset changes the admission hash");
		var admitted = active(standard);
		assertEquals(legacyWholePresetHash, admitted.preset().value());
		assertEquals(admitted, active(fast));
		assertEquals(IslandDomainFingerprint.from(standard), IslandDomainFingerprint.from(fast));
		assertTrue(fast.fluvialErosion().fastMode);
		assertEquals(fastWholePresetHash, PresetFingerprints.whole(fast));
	}

	private static FluvialTransportIdentity active(Preset preset) throws IOException {
		return FluvialTransportIdentities.active(new FluvialOverlayRequest(null, null, WorldFluvialBinding.DIMENSION_ID, 42L, preset));
	}
}
