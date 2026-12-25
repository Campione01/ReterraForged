package raccoonman.reterraforged.world.worldgen.hydrology;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class FluvialInputFingerprintTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void oldPresetsKeepOriginalReliefAndOptInInvalidatesBothCaches() {
		var preset = Presets.makeRTFDefault();
		var codec = raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings.General.CODEC;
		var ops = com.mojang.serialization.JsonOps.INSTANCE;
		var old = codec.encodeStart(ops, preset.terrain().general).getOrThrow().getAsJsonObject();
		assertFalse(old.has("extendedRelief"));
		assertFalse(codec.parse(ops, old).getOrThrow().extendedRelief);
		var changed = preset.copy();
		changed.terrain().general.extendedRelief = true;
		var encoded = codec.encodeStart(ops, changed.copy().terrain().general).getOrThrow();
		assertTrue(codec.parse(ops, encoded).getOrThrow().extendedRelief);
		assertNotEquals(FluvialInputFingerprint.from(preset), FluvialInputFingerprint.from(changed));
		assertNotEquals(IslandDomainFingerprint.from(preset), IslandDomainFingerprint.from(changed));
	}

	@Test
	void inputIdentityCoversClimateModeAndFiltersButNotSpawnOrLegacyRivers() {
		var preset = TestContexts.legacyTerrain(Presets.makeRTFDefault(), 16);
		assertEquals(4, FluvialInputFingerprint.INPUT_VERSION);
		assertEquals(3, IslandDomainFingerprint.VERSION);
		assertEquals(2, PresetFingerprints.FILTER_ALGORITHM_VERSION);
		var baseline = FluvialInputFingerprint.from(preset);
		// The RTF default writes shoreDepth 16 since the shore slope; at 0 (absent) it keeps the identity it had before.
		var withoutShore = preset.copy();
		withoutShore.world().properties.shoreDepth = 0;
		assertNotEquals(baseline, FluvialInputFingerprint.from(withoutShore));
		assertNotEquals(baseline, FluvialInputFingerprint.legacyFrom(preset, IslandGenerationMode.LEGACY));
		assertNotEquals(IslandDomainFingerprint.from(preset), IslandDomainFingerprint.legacyFrom(preset, IslandGenerationMode.LEGACY));
		var climate = preset.copy();
		climate.climate().moisture.seedOffset += 1;
		assertNotEquals(baseline, FluvialInputFingerprint.from(climate));
		assertEquals(FluvialInputFingerprint.settings(preset.fluvialErosion()),
			FluvialInputFingerprint.settings(climate.fluvialErosion()));
		List<Consumer<Preset>> excluded = List.of(
			p -> { p.world().properties.spawnType = SpawnType.USER_SELECTED; p.world().properties.spawnX = 123; p.world().properties.spawnZ = -456; },
			p -> p.rivers().riverCount++
		);
		for (var edit : excluded) {
			var variation = preset.copy();
			edit.accept(variation);
			assertEquals(baseline, FluvialInputFingerprint.from(variation));
			assertEquals(FluvialInputFingerprint.settings(preset.fluvialErosion()),
				FluvialInputFingerprint.settings(variation.fluvialErosion()));
		}
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		assertNotEquals(baseline, FluvialInputFingerprint.from(preset));
	}

	@Test
	void filterAlgorithmAndCompleteFilterSettingsChangeBothHydrologyIdentities() {
		var preset = Presets.makeRTFDefault();
		var input = FluvialInputFingerprint.from(preset);
		var domain = IslandDomainFingerprint.from(preset);

		List<Consumer<Preset>> edits = List.of(
			p -> p.filters().erosion.scale = 0.75F,
			p -> p.filters().erosion.phacelleScale = 2.25F,
			p -> p.filters().smoothing.smoothingRate = 0.5F
		);
		for (var edit : edits) {
			var changed = preset.copy();
			edit.accept(changed);
			assertNotEquals(input, FluvialInputFingerprint.from(changed));
			assertNotEquals(domain, IslandDomainFingerprint.from(changed));
			assertNotEquals(PresetFingerprints.whole(preset), PresetFingerprints.whole(changed));
			assertEquals(FluvialInputFingerprint.settings(preset.fluvialErosion()), FluvialInputFingerprint.settings(changed.fluvialErosion()));
			assertEquals(FluvialInputFingerprint.legacyFrom(preset), FluvialInputFingerprint.legacyFrom(changed));
			assertEquals(IslandDomainFingerprint.legacyFrom(preset), IslandDomainFingerprint.legacyFrom(changed));
		}
	}

	@Test
	void everyTerrainRegionParameterAndThePhacelleFiltersInvalidateAllTerrainIdentities() {
		var preset = Presets.makeRTFDefault();
		var input = FluvialInputFingerprint.from(preset);
		var domain = IslandDomainFingerprint.from(preset);
		var whole = PresetFingerprints.whole(preset);
		List<Consumer<Preset>> edits = List.of(
			p -> p.terrain().general.terrainSeedOffset++,
			p -> p.terrain().general.terrainRegionSize++,
			p -> p.terrain().general.globalVerticalScale += 0.01F,
			p -> p.terrain().general.globalHorizontalScale += 0.01F,
			p -> p.terrain().general.fancyMountains = !p.terrain().general.fancyMountains,
			p -> p.terrain().general.legacyMountainScaling = !p.terrain().general.legacyMountainScaling,
			p -> p.terrain().general.crossFadeRegionBorders = !p.terrain().general.crossFadeRegionBorders,
			p -> p.terrain().general.regionalMountainVariation += 0.01F,
			p -> p.terrain().steppe.weight += 0.01F, p -> p.terrain().steppe.baseScale += 0.01F, p -> p.terrain().steppe.verticalScale += 0.01F, p -> p.terrain().steppe.horizontalScale += 0.01F,
			p -> p.terrain().plains.weight += 0.01F, p -> p.terrain().plains.baseScale += 0.01F, p -> p.terrain().plains.verticalScale += 0.01F, p -> p.terrain().plains.horizontalScale += 0.01F,
			p -> p.terrain().hills.weight += 0.01F, p -> p.terrain().hills.baseScale += 0.01F, p -> p.terrain().hills.verticalScale += 0.01F, p -> p.terrain().hills.horizontalScale += 0.01F,
			p -> p.terrain().dales.weight += 0.01F, p -> p.terrain().dales.baseScale += 0.01F, p -> p.terrain().dales.verticalScale += 0.01F, p -> p.terrain().dales.horizontalScale += 0.01F,
			p -> p.terrain().plateau.weight += 0.01F, p -> p.terrain().plateau.baseScale += 0.01F, p -> p.terrain().plateau.verticalScale += 0.01F, p -> p.terrain().plateau.horizontalScale += 0.01F,
			p -> p.terrain().badlands.weight += 0.01F, p -> p.terrain().badlands.baseScale += 0.01F, p -> p.terrain().badlands.verticalScale += 0.01F, p -> p.terrain().badlands.horizontalScale += 0.01F,
			p -> p.terrain().torridonian.weight += 0.01F, p -> p.terrain().torridonian.baseScale += 0.01F, p -> p.terrain().torridonian.verticalScale += 0.01F, p -> p.terrain().torridonian.horizontalScale += 0.01F,
			p -> p.terrain().mountains.weight += 0.01F, p -> p.terrain().mountains.baseScale += 0.01F, p -> p.terrain().mountains.verticalScale += 0.01F, p -> p.terrain().mountains.horizontalScale += 0.01F,
			p -> p.terrain().volcano.weight += 0.01F, p -> p.terrain().volcano.baseScale += 0.01F, p -> p.terrain().volcano.verticalScale += 0.01F, p -> p.terrain().volcano.horizontalScale += 0.01F,
			p -> p.filters().erosion.scale += 0.01F, p -> p.filters().erosion.strengthMultiplier += 0.01F,
			p -> p.filters().erosion.gullySharpness -= 0.01F, p -> p.filters().erosion.octaves--,
			p -> p.filters().erosion.lacunarity += 0.01F, p -> p.filters().erosion.gain -= 0.01F,
			p -> p.filters().erosion.phacelleScale += 0.01F, p -> p.filters().erosion.phacelleOffset += 0.01F,
			p -> p.filters().erosion.phacelleNormalization += 0.01F, p -> p.filters().erosion.slopeOnset += 0.01F,
			p -> p.filters().erosion.slopeOnsetLength += 0.01F, p -> p.filters().erosion.slopeOnsetPower += 0.01F,
			p -> p.filters().erosion.roundingMin -= 0.01F, p -> p.filters().erosion.roundingMax -= 0.01F,
			p -> p.filters().smoothing.iterations++, p -> p.filters().smoothing.smoothingRadius += 0.01F,
			p -> p.filters().smoothing.smoothingRate -= 0.01F
		);
		for (var edit : edits) {
			var changed = preset.copy();
			edit.accept(changed);
			assertNotEquals(input, FluvialInputFingerprint.from(changed));
			assertNotEquals(domain, IslandDomainFingerprint.from(changed));
			assertNotEquals(whole, PresetFingerprints.whole(changed));
		}
	}

	@Test
	void everyEffectiveWorldTerrainParameterInvalidatesTerrainIdentities() {
		var preset = Presets.makeRTFDefault();
		var input = FluvialInputFingerprint.from(preset);
		var domain = IslandDomainFingerprint.from(preset);
		var whole = PresetFingerprints.whole(preset);
		List<Consumer<Preset>> edits = List.of(
			p -> p.world().continent.continentType = ContinentType.SINGLE,
			p -> p.world().continent.continentShape = raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction.MANHATTAN,
			p -> p.world().continent.continentScale++,
			p -> p.world().continent.continentJitter += 0.01F,
			p -> p.world().continent.continentSkipping += 0.01F,
			p -> p.world().continent.continentSizeVariance += 0.01F,
			p -> p.world().continent.continentNoiseOctaves--,
			p -> p.world().continent.continentNoiseGain += 0.01F,
			p -> p.world().continent.continentNoiseLacunarity += 0.01F,
			p -> p.world().controlPoints.islandInland += 0.01F,
			p -> p.world().controlPoints.islandCoast += 0.01F,
			p -> p.world().controlPoints.deepOcean += 0.01F,
			p -> p.world().controlPoints.shallowOcean += 0.01F,
			p -> p.world().controlPoints.beach += 0.01F,
			p -> p.world().controlPoints.coast += 0.01F,
			p -> p.world().controlPoints.inland += 0.01F,
			p -> p.world().properties.worldHeight += 16,
			p -> p.world().properties.seaLevel++,
			p -> p.world().properties.oceanDepth++,
			p -> p.world().properties.seabedMode = SeabedMode.LEGACY_ZERO,
			p -> p.world().properties.shoreProfile = ShoreProfileMode.OFF
		);
		for (var edit : edits) {
			var changed = preset.copy();
			edit.accept(changed);
			assertNotEquals(input, FluvialInputFingerprint.from(changed));
			assertNotEquals(domain, IslandDomainFingerprint.from(changed));
			assertNotEquals(whole, PresetFingerprints.whole(changed));
		}
	}

	@Test
	void pureMaterialControlsDoNotAffectHydrologyOrTransportIdentity() {
		var preset = Presets.makeRTFDefault();
		var input = FluvialInputFingerprint.from(preset);
		var domain = IslandDomainFingerprint.from(preset);
		var whole = PresetFingerprints.whole(preset);
		List<Consumer<Preset>> edits = List.of(
			p -> p.surface().erosion().rockVariance++, p -> p.surface().erosion().rockMin++,
			p -> p.surface().erosion().dirtVariance++, p -> p.surface().erosion().dirtMin++,
			p -> p.surface().erosion().rockSteepness += 0.01F, p -> p.surface().erosion().dirtSteepness += 0.01F,
			p -> p.surface().erosion().screeSteepness += 0.01F, p -> p.surface().erosion().screeValue += 0.01F,
			p -> p.miscellaneous().strataRegionSize++,
			p -> p.miscellaneous().strataDecorator = !p.miscellaneous().strataDecorator,
			p -> p.miscellaneous().oreCompatibleStoneOnly = !p.miscellaneous().oreCompatibleStoneOnly,
			p -> p.miscellaneous().erosionDecorator = !p.miscellaneous().erosionDecorator,
			p -> p.miscellaneous().plainStoneErosion = !p.miscellaneous().plainStoneErosion
		);
		for (var edit : edits) {
			var changed = preset.copy();
			edit.accept(changed);
			assertEquals(input, FluvialInputFingerprint.from(changed));
			assertEquals(domain, IslandDomainFingerprint.from(changed));
			assertEquals(whole, PresetFingerprints.whole(changed));
		}
	}

	@Test
	void newInputsCoverEffectiveTerrainAndKeepTheFilterScopedPredecessorSeparate() {
		var preset = Presets.makeRTFDefault();
		var input = FluvialInputFingerprint.from(preset);
		var predecessor = FluvialInputFingerprint.legacyFrom(preset, IslandGenerationMode.LEGACY);
		assertNotEquals(predecessor, input);
		var variations = preset.copy();
		var world = variations.world().properties;
		world.shoreDepth = 16;
		assertEquals(input, FluvialInputFingerprint.from(variations));
		assertNotEquals(predecessor, FluvialInputFingerprint.legacyFrom(variations, IslandGenerationMode.LEGACY),
			"the historical projection retains the shore-depth field even when the current coastal profile ignores it");
		world.worldDepth += 16;
		assertNotEquals(input, FluvialInputFingerprint.from(variations));
		assertNotEquals(IslandDomainFingerprint.from(preset), IslandDomainFingerprint.from(variations));
		world.shoreProfile = ShoreProfileMode.LEGACY_DEPTH;
		var ramp = FluvialInputFingerprint.from(variations);
		var rampDomain = IslandDomainFingerprint.from(variations);
		world.shoreDepth += 8;
		assertNotEquals(rampDomain, IslandDomainFingerprint.from(variations));
		assertNotEquals(ramp, FluvialInputFingerprint.from(variations));
		world.shoreProfile = ShoreProfileMode.OFF;
		assertNotEquals(ramp, FluvialInputFingerprint.from(variations));
		world.seabedMode = SeabedMode.LEGACY_ZERO;
		var legacy = FluvialInputFingerprint.from(variations);
		world.worldDepth += 16;
		assertEquals(legacy, FluvialInputFingerprint.from(variations));
	}

	@Test
	void eachPublicSettingAffectsOnlyTheSettingsFingerprint() {
		var preset = Presets.makeRTFDefault();
		var input = FluvialInputFingerprint.from(preset);
		var settings = FluvialInputFingerprint.settings(preset.fluvialErosion());
		List<Consumer<Preset>> variations = List.of(
			p -> p.fluvialErosion().quality = FluvialQuality.DETAILED,
			p -> p.fluvialErosion().erosionStrength = 0.5,
			p -> p.fluvialErosion().valleyWidth = 1.5,
			p -> p.fluvialErosion().lakeAmount = 2,
			p -> p.fluvialErosion().evolutionSeed = -7
		);
		for (var edit : variations) {
			var variation = preset.copy();
			edit.accept(variation);
			assertEquals(input, FluvialInputFingerprint.from(variation));
			assertNotEquals(settings, FluvialInputFingerprint.settings(variation.fluvialErosion()));
		}
		// How many islands are computed before the world starts is not part of what the landscape is: a landmass computed on first
		// touch and one seeded from the editor belong to the same world.
		for (int islands = 1; islands <= 5; islands++) {
			var variation = preset.copy();
			variation.fluvialErosion().maximumComputedIslands = islands;
			assertEquals(input, FluvialInputFingerprint.from(variation));
			assertEquals(settings, FluvialInputFingerprint.settings(variation.fluvialErosion()));
		}
		assertNotEquals(FluvialInputFingerprint.solverSeed(42L, -7),
			FluvialInputFingerprint.solverSeed(42L + (1L << 32), -7));
	}
}
