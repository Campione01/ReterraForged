package raccoonman.reterraforged.world.worldgen.hydrology;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;

class FluvialInputFingerprintTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theCoverRuleKeepsTheTerrainAndRainOfTheExistingWorld() {
		var current = Presets.makeRTFDefault().forNewWorld();
		assertEquals(WorldRules.BAR_FRONT, current.rulesVersion());
		for (int rules : new int[] {WorldRules.EXTRA_AIR, WorldRules.RIVER_FACE_COVER}) {
			var existing = TestContexts.withRules(current, rules);
			assertEquals(FluvialInputFingerprint.from(existing), FluvialInputFingerprint.from(current));
			assertEquals(FluvialInputFingerprint.climateRunoff(existing), FluvialInputFingerprint.climateRunoff(current));
			assertEquals(IslandDomainFingerprint.from(existing), IslandDomainFingerprint.from(current));
		}
	}

	@Test
	void preparedPlacementTracksTheSelectedFilterWithoutChangingRawRunoff() {
		var p = Presets.makeRTFDefault();
		p.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var droplets = FluvialInputFingerprint.from(p);
		var runoff = FluvialInputFingerprint.climateRunoff(p);
		p.filters().erosion.phacelle = new raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Phacelle();
		var first = FluvialInputFingerprint.from(p);
		assertNotEquals(droplets, first);
		p.filters().erosion.phacelle.gain = 0.6F;
		assertNotEquals(first, FluvialInputFingerprint.from(p));
		assertEquals(runoff, FluvialInputFingerprint.climateRunoff(p));
		p.filters().erosion.phacelle = null;
		assertEquals(droplets, FluvialInputFingerprint.from(p));
	}

	// The input and switch-free shaping bytes pinned here are the ones already in producer 28 worlds.
	private static String compact(Preset preset) {
		var strata = FluvialInputFingerprint.strata(preset, 0L, ignored -> {});
		return FluvialInputFingerprint.forProducer(preset, strata, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION).value();
	}

	@Test
	@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
	void inputIdentityCoversClimateAndModeButNotSpawnFiltersOrLegacyRivers() {
		var preset = TestContexts.legacyTerrain(Presets.makeRTFDefault(), 16);
		preset.fluvialErosion().runoffProfile = FluvialRunoffProfile.LEGACY;
		var baseline = FluvialInputFingerprint.from(preset);
		// The RTF default writes shoreDepth 16 since the shore slope; at 0 (absent) it keeps the identity it had before.
		assertEquals("3dd43cd5e64942d822a2e797725fc8b42491428840d7acb45fb65251f8ecf874", compact(preset));
		assertNotEquals(compact(preset), baseline.value());
		var withoutShore = preset.copy();
		withoutShore.world().properties.shoreDepth = 0;
		assertEquals("46445064d8bc63561aeaebf5ab6b39b4b46ac522bb50dd9ddc66723d15d8cf59", compact(withoutShore));
		assertNotEquals(baseline, FluvialInputFingerprint.from(withoutShore));
		// The production model adds the non-legacy strata and bank settings and the river rules to the identity.
		assertEquals("fc285273c03a98b3f7297f27d7febdb5f1129d5ace3fb3c5167632fc6648ac26",FluvialInputFingerprint.settings(preset.fluvialErosion()).value());
		var climate = preset.copy();
		climate.climate().moisture.seedOffset += 1;
		assertEquals("83478fba1858b13c7ac00a69a42faafdd54bf1e89c58e3109e8b2cbd381bed64", compact(climate));
		assertNotEquals(baseline, FluvialInputFingerprint.from(climate));
		assertEquals(FluvialInputFingerprint.settings(preset.fluvialErosion()),
			FluvialInputFingerprint.settings(climate.fluvialErosion()));
		List<Consumer<Preset>> excluded = List.of(
			p -> { p.world().properties.spawnType = SpawnType.USER_SELECTED; p.world().properties.spawnX = 123; p.world().properties.spawnZ = -456; },
			p -> p.filters().erosion.dropletsPerChunk++,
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
	void newInputsCoverEffectiveTerrainAndRetainTheExactPredecessorProjection() {
		var preset = Presets.makeRTFDefault();
		var input = FluvialInputFingerprint.from(preset);
		var predecessor = FluvialInputFingerprint.legacyFrom(preset, IslandGenerationMode.LEGACY);
		assertNotEquals(predecessor, input);
		assertEquals("46445064d8bc63561aeaebf5ab6b39b4b46ac522bb50dd9ddc66723d15d8cf59", predecessor.value());
		var variations = preset.copy();
		var world = variations.world().properties;
		world.shoreDepth = 16;
		assertEquals(input, FluvialInputFingerprint.from(variations));
		assertEquals("3dd43cd5e64942d822a2e797725fc8b42491428840d7acb45fb65251f8ecf874",
			FluvialInputFingerprint.legacyFrom(variations, IslandGenerationMode.LEGACY).value());
		world.worldDepth += 8;
		assertNotEquals(input, FluvialInputFingerprint.from(variations));
		assertEquals(IslandDomainFingerprint.from(preset), IslandDomainFingerprint.from(variations));
		world.shoreProfile = ShoreProfileMode.LEGACY_DEPTH;
		var ramp = FluvialInputFingerprint.from(variations);
		world.shoreDepth += 8;
		assertNotEquals(ramp, FluvialInputFingerprint.from(variations));
		world.shoreProfile = ShoreProfileMode.OFF;
		assertNotEquals(ramp, FluvialInputFingerprint.from(variations));
		world.seabedMode = SeabedMode.LEGACY_ZERO;
		var legacy = FluvialInputFingerprint.from(variations);
		world.worldDepth += 8;
		assertEquals(legacy, FluvialInputFingerprint.from(variations));
	}

	@Test
	void theSeaOfANewWorldIsIdentifiedByTheDepthItIsMadeWith() {
		List<Function<Preset, Object>> fingerprints = List.of(FluvialInputFingerprint::from, FluvialInputFingerprint::climateRunoff, IslandDomainFingerprint::from);
		for (var fingerprint : fingerprints) {
			var roomy = fingerprint.apply(sea(WorldRules.CURRENT, 64, 100));
			assertNotEquals(roomy, fingerprint.apply(sea(WorldRules.CURRENT, 0, 100)), "100 blocks of sea, and 53");
			assertEquals(roomy, fingerprint.apply(sea(WorldRules.CURRENT, 128, 100)), "100 blocks both");
			assertEquals(fingerprint.apply(sea(WorldRules.CURRENT, 0, 53)), fingerprint.apply(sea(WorldRules.CURRENT, 0, 100)), "53 blocks both");

			int room = 63 + 64 - 10, floor = WorldSettings.Properties.DEFAULT_OCEAN_DEPTH - (63 - 10);
			assertEquals(fingerprint.apply(sea(WorldRules.CURRENT, floor, WorldSettings.Properties.DEFAULT_OCEAN_DEPTH)),
				fingerprint.apply(sea(WorldRules.CURRENT, floor, room)), "the default depth both");

			int older = WorldRules.OCEAN_DEPTH - 1;
			assertEquals(fingerprint.apply(sea(older, 64, 100)), fingerprint.apply(sea(older, 0, 100)), "an older world has its 100 blocks in both");
			assertNotEquals(fingerprint.apply(sea(older, 0, 53)), fingerprint.apply(sea(older, 0, 100)));
		}
	}

	private static Preset sea(int rules, int worldDepth, int oceanDepth) {
		var preset = TestContexts.withRules(Presets.makeRTFDefault(), rules);
		var properties = preset.world().properties;
		properties.seabedMode = SeabedMode.LEGACY_ZERO;
		properties.seaLevel = 63;
		properties.worldDepth = worldDepth;
		properties.oceanDepth = oceanDepth;
		return preset;
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void theProducerSelectsTheRockInputsEvenWhenKindsAreSwitchedOn() {
		var preset = Presets.makeRTFDefault();
		var strata = FluvialInputFingerprint.strata(preset, 42L, ignored -> {});
		int compact = StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION;
		int kinds = StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION;
		List<Consumer<Preset>> rocks = List.of(
			p -> p.miscellaneous().strataDecorator ^= true,
			p -> p.miscellaneous().oreCompatibleStoneOnly ^= true,
			p -> p.miscellaneous().strataRegionSize += 100
		);
		var unnamed = FluvialInputFingerprint.forProducer(preset, strata, compact);
		var extended = FluvialInputFingerprint.forProducer(preset, strata, kinds);
		var current = FluvialInputFingerprint.from(preset);
		assertEquals(extended, current);
		String property = "rtf.fluvial." + RiverPieces.TYPES.key(), given = System.setProperty(property, "true");
		try {
			assertEquals(current, FluvialInputFingerprint.from(preset));
			assertEquals(current, FluvialInputFingerprint.forProducer(preset, strata, StoredFormFiles.PROD_ALGORITHM_VERSION));
			assertEquals(extended, FluvialInputFingerprint.forProducer(preset, strata, kinds));
			var named = new HashSet<>(List.of(unnamed, extended));
			assertEquals(2, named.size());
			for (var edit : rocks) {
				var variation = preset.copy();
				edit.accept(variation);
				// Keep the sampled layers fixed to isolate the extra surface settings.
				assertEquals(unnamed, FluvialInputFingerprint.forProducer(variation, strata, compact));
				var rockKey = FluvialInputFingerprint.forProducer(variation, strata, kinds);
				assertTrue(named.add(rockKey));
				assertEquals(rockKey, FluvialInputFingerprint.forProducer(variation, strata, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION));
				assertEquals(rockKey, FluvialInputFingerprint.forProducer(variation, strata, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION));
				assertEquals(rockKey, FluvialInputFingerprint.forProducer(variation, strata, StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION));
				assertEquals(rockKey, FluvialInputFingerprint.forProducer(variation, strata, StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION));
			}
			var changed = NativeStrata.Input.defaults(strata.seed(), strata.scale() + 1);
			assertNotEquals(unnamed, FluvialInputFingerprint.forProducer(preset, changed, compact));
			assertNotEquals(extended, FluvialInputFingerprint.forProducer(preset, changed, kinds));
		} finally {
			if (given == null) System.clearProperty(property);
			else System.setProperty(property, given);
		}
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
