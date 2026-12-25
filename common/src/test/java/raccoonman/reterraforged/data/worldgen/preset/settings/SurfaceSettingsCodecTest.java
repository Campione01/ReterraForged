package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;

class SurfaceSettingsCodecTest {
	@Test
	void screeThresholdRoundTripsThroughThePresetSettingAndCopy() {
		SurfaceSettings.Erosion original = new SurfaceSettings.Erosion(30, 140, 40, 95, 0.65F, 0.475F, 0.4F, 0.82F);
		var encoded = SurfaceSettings.Erosion.CODEC.encodeStart(JsonOps.INSTANCE, original).getOrThrow();
		SurfaceSettings.Erosion decoded = SurfaceSettings.Erosion.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();

		assertEquals(0.82F, decoded.screeValue);
		assertEquals(0.82F, decoded.copy().screeValue);
		assertNotSame(original, decoded, "Erosion settings are mutable values, not records");
	}

	@Test
	void anOmittedScreeThresholdUsesTheDefinedDefault() {
		JsonObject existingSettings = new JsonObject();
		existingSettings.addProperty("rockVariance", 30);
		existingSettings.addProperty("rockMin", 140);
		existingSettings.addProperty("dirtVariance", 40);
		existingSettings.addProperty("dirtMin", 95);
		existingSettings.addProperty("rockSteepness", 0.65F);
		existingSettings.addProperty("dirtSteepness", 0.475F);
		existingSettings.addProperty("screeSteepness", 0.4F);

		SurfaceSettings.Erosion decoded = SurfaceSettings.Erosion.CODEC.parse(JsonOps.INSTANCE, existingSettings).getOrThrow();
		assertEquals(SurfaceSettings.DEFAULT_SCREE_VALUE, decoded.screeValue);
	}

	@Test
	void legacyMaterialHeightControlsMapToTheSignedTerrainRange() {
		assertEquals(-1.0F, SurfaceSettings.Erosion.toSignedThreshold(0));
		assertEquals(2.0F * 128.0F / 255.0F - 1.0F, SurfaceSettings.Erosion.toSignedThreshold(128));
		assertEquals(1.0F, SurfaceSettings.Erosion.toSignedThreshold(255));
	}

	@Test
	void screeThresholdMustStayWithinTheSignedPhacelleDepositRange() {
		SurfaceSettings.Erosion erosion = new SurfaceSettings.Erosion(30, 140, 40, 95, 0.65F, 0.475F, 0.4F, 1.01F);
		var result = SurfaceSettings.Erosion.CODEC.encodeStart(JsonOps.INSTANCE, erosion);
		assertTrue(result.error().isPresent());
	}
}
