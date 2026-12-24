package raccoonman.reterraforged.world.worldgen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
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
