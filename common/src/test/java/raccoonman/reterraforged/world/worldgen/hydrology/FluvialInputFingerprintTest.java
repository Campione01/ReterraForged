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
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class FluvialInputFingerprintTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void inputIdentityCoversClimateAndModeButNotSpawnFiltersOrLegacyRivers() {
		var preset = TestContexts.legacyTerrain(Presets.makeRTFDefault(), 16);
		preset.fluvialErosion().runoffProfile = FluvialRunoffProfile.LEGACY;
		var baseline = FluvialInputFingerprint.from(preset);
		// The RTF default writes shoreDepth 16 since the shore slope; at 0 (absent) it keeps the identity it had before.
		assertEquals("3dd43cd5e64942d822a2e797725fc8b42491428840d7acb45fb65251f8ecf874", baseline.value());
		var withoutShore = preset.copy();
		withoutShore.world().properties.shoreDepth = 0;
		assertEquals("46445064d8bc63561aeaebf5ab6b39b4b46ac522bb50dd9ddc66723d15d8cf59", FluvialInputFingerprint.from(withoutShore).value());
		// The production model adds the non-legacy strata and bank settings and the river rules to the identity.
		assertEquals("4a5864c3a60f97c3233e6e6c343541e71aa620642b9bcb08ee652c6d185b8157", FluvialInputFingerprint.settings(preset.fluvialErosion()).value());
		var climate = preset.copy();
		climate.climate().moisture.seedOffset += 1;
		assertEquals("83478fba1858b13c7ac00a69a42faafdd54bf1e89c58e3109e8b2cbd381bed64", FluvialInputFingerprint.from(climate).value());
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
