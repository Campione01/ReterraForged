package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HexFormat;
import java.util.Set;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings.Round6Values;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Key;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CanonicalLandmassSource;

class EffectiveFluvialSettingsTest {
	private static final long SEED = 0x1020_3040_5060_7080L;

	@Test
	void defaultAndEditedRequestsResolveIdenticallyAtTheCommonPreparationEntries() {
		TestContexts.bootstrapMinecraft();
		for (boolean edited : new boolean[] {false, true}) {
			var preset = TestContexts.preset();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			var settings = preset.fluvialErosion();
			if (edited) {
				editRound6(settings);
				settings.erosionStrength = 0.75;
				settings.evolutionSeed = -17;
			}
			var noise = TestContexts.noise(preset);
			var editor = new FluvialPreparationRequest(preset, noise, SEED);
			try (var live = new CanonicalLandmassSource(preset, noise, SEED)) {
				// Both snapshots are the inputs to their production preparation paths.
				int budget = settings.quality.nodeBudget();
				var snapshot = editor.effectiveSettings();
				var expected = edited ? new Round6Values(45, 125, 125, 75, 125) : new Round6Values(30, 100, 100, 100, 100);
				assertEquals(snapshot, live.effectiveSettings(budget));
				assertEquals(expected, snapshot.requested());
				assertEquals(expected, snapshot.effective().round6());
				assertEquals(edited ? 0.75 : 1.0, snapshot.effective().erosionStrength());
				assertEquals(edited ? -17 : 0, snapshot.effective().evolutionSeed());
				for (Key key : FluvialSettingCatalog.ROUND6_FIELDS) {
					assertEquals(new FluvialSettingCatalog.Active(), snapshot.status(key), key.name());
				}
				settings.landscapeAge = 60;
				assertEquals(snapshot, editor.effectiveSettings());
				assertEquals(snapshot, live.effectiveSettings(budget));
			}
		}
	}

	@Test
	void onlyAppliedValuesParticipateInEffectiveEquality() {
		var defaults = FluvialErosionSettings.makeDefault();
		var edited = defaults.copy();
		editRound6(edited);
		var productionDefault = EffectiveFluvialSettings.resolve(defaults);
		var productionEdited = EffectiveFluvialSettings.resolve(edited);
		assertFalse(productionDefault.sameEffectiveTuple(productionEdited));

		var ageOnly = defaults.copy();
		ageOnly.landscapeAge = edited.landscapeAge;
		var active = Set.of(Key.LANDSCAPE_AGE);
		int budget = defaults.quality.nodeBudget();
		var partialDefault = EffectiveFluvialSettings.resolve(defaults, budget, active);
		var partialAgeOnly = EffectiveFluvialSettings.resolve(ageOnly, budget, active);
		var partialEdited = EffectiveFluvialSettings.resolve(edited, budget, active);
		assertNotEquals(partialAgeOnly.requested(), partialEdited.requested());
		assertTrue(partialAgeOnly.sameEffectiveTuple(partialEdited));
		assertFalse(partialDefault.sameEffectiveTuple(partialEdited));
		assertEquals(new Round6Values(45, 100, 100, 100, 100), partialEdited.effective().round6());
		assertEquals(new FluvialSettingCatalog.Active(), partialEdited.status(Key.LANDSCAPE_AGE));
		assertEquals(new FluvialSettingCatalog.Pending(12), partialEdited.status(Key.DENSITY));
		assertFalse(productionDefault.sameEffectiveTuple(partialDefault));
	}

	@Test
	void worldShapingIsIndependentOfQualityAndExecutionOptions() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var settings = preset.fluvialErosion();
		settings.quality = FluvialQuality.BALANCED;
		var noise = TestContexts.noise(preset);
		var standard = new FluvialPreparationRequest(preset, noise, SEED);
		var timed = new FluvialPreparationRequest(preset, noise, SEED, null, new FluvialPreparationOptions(120));
		assertTrue(standard.effectiveSettings().sameEffectiveTuple(timed.effectiveSettings()));
		assertEquals(standard.settingsFingerprint(), timed.settingsFingerprint());

		var world = LandmassWorldSettings.defaults();
		var throttled = world.withPaused(true).withStartAheadBlocks(4096).withWorkers(1, 2);
		var withOverride = throttled.withQuality(FluvialQuality.DETAILED);
		try (var live = new CanonicalLandmassSource(preset, noise, SEED)) {
			var idle = live.effectiveSettings(world.nodeBudget(settings.quality));
			var busy = live.effectiveSettings(throttled.nodeBudget(settings.quality));
			var detailed = live.effectiveSettings(withOverride.nodeBudget(settings.quality));
			assertTrue(idle.sameEffectiveTuple(busy));
			assertNotEquals(idle.effective(), detailed.effective());
			assertEquals(FluvialQuality.DETAILED, detailed.effective().namedQuality().orElseThrow());
			assertEquals(idle.worldShaping(), detailed.worldShaping());
			assertEquals(3, detailed.worldShaping().mappingVersion());
		}
	}

	@Test
	void appliedValuesPreserveTheFrozenDerivedRules() {
		var settings = FluvialErosionSettings.makeDefault();
		editRound6(settings);
		int[] ages = {15, 30, 45, 60};
		int[] returnEpochs = {10, 20, 30, 40};
		for (int i = 0; i < ages.length; i++) {
			settings.landscapeAge = ages[i];
			var applied = EffectiveFluvialSettings.resolve(settings, settings.quality.nodeBudget(),
				FluvialSettingCatalog.ROUND6_FIELDS).effective().round6();
			assertEquals(returnEpochs[i], applied.b85ReturnEpochs());
			assertEquals(1.25, applied.sediment());
			assertEquals(1.25, applied.meander());
			assertEquals(0.75, applied.history());
			assertEquals(7, applied.terraceAbandonmentEpochs());
			assertEquals(320_000.0, applied.channelAreaThreshold());
		}
	}

	@Test
	void commonShapingProjectionMatchesTheProposedM1GoldenCases() {
		var settings = FluvialErosionSettings.makeDefault();
		var enabled = EffectiveFluvialSettings.resolve(settings);
		settings.runoffProfile = FluvialRunoffProfile.LEGACY;
		var active = FluvialSettingCatalog.ROUND6_FIELDS;
		var editor = EffectiveFluvialSettings.resolve(settings, FluvialQuality.BALANCED.nodeBudget(), active);
		assertNotEquals(editor.worldShaping(), enabled.worldShaping());
		assertShapingPreimage(editor,
			"000000030000001e00000064000000640000006400000064"
				+ "3ff00000000000003ff00000000000003ff000000000000000000000",
			"5be6522660678751ad33f2c5c284319f06ffac25a18d0a825cccb53462d52ff6");

		editRound6(settings);
		var spawn = EffectiveFluvialSettings.resolve(settings, FluvialQuality.BALANCED.nodeBudget(), active);
		var explored = spawn.withNodeBudget(FluvialQuality.FAST.nodeBudget());
		assertEquals(12_582_912, spawn.effective().nodeBudget());
		assertEquals(6_291_456, explored.effective().nodeBudget());
		assertNotEquals(spawn.effective(), explored.effective());
		assertEquals(spawn.worldShaping(), explored.worldShaping());
		assertShapingPreimage(explored,
			"000000030000002d0000007d0000007d0000004b0000007d"
				+ "3ff00000000000003ff00000000000003ff000000000000000000000",
			"1b393691d26499e26e426f607395fe0d5b31f72ae686f1147d800cf6706a13fc");
	}

	private static void assertShapingPreimage(EffectiveFluvialSettings settings, String expectedBytes, String expectedHash) {
		byte[] preimage = settings.worldShaping().canonicalPreimage();
		assertEquals(52, preimage.length);
		assertEquals(expectedBytes, HexFormat.of().formatHex(preimage));
		assertEquals(expectedHash, ArtifactFingerprint.hash(preimage).value());
	}

	private static void editRound6(FluvialErosionSettings settings) {
		settings.landscapeAge = 45;
		settings.sedimentTicks = 125;
		settings.meanderTicks = 125;
		settings.historyTicks = 75;
		settings.densityTicks = 125;
	}
}
