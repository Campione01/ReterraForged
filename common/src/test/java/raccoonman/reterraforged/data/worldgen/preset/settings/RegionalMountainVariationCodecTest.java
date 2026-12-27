package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

class RegionalMountainVariationCodecTest {
	private static final String FIELD = "regionalMountainVariation";

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void absentSettingDefaultsToZeroAndIsNotWritten() {
		TerrainSettings.General legacy = new TerrainSettings.General(0, 1200, 0.98F, 1.0F, true, true);
		assertEquals(0.0F, legacy.regionalMountainVariation);
		assertEquals(0.0F, legacy.copy().regionalMountainVariation);

		JsonObject encoded = TerrainSettings.General.CODEC.encodeStart(JsonOps.INSTANCE, legacy).getOrThrow().getAsJsonObject();
		assertEquals(TerrainSettings.General.BASE_CODEC.codec().encodeStart(JsonOps.INSTANCE, legacy).getOrThrow().toString(), encoded.toString());
		assertFalse(encoded.has(FIELD));
		assertFalse(encoded.has("extendedRelief"));
		assertFalse(TerrainSettings.General.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow().extendedRelief);
		assertEquals(0.0F, TerrainSettings.General.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow().regionalMountainVariation);
	}

	@Test
	void settingRoundTripsThroughPresetCodecAndCopy() {
		Preset preset = Presets.makeRTFDefault();
		preset.terrain().general.regionalMountainVariation = 0.75F;
		preset.terrain().general.extendedRelief = true;
		assertTrue(preset.copy().terrain().general.extendedRelief);
		assertEquals(0.75F, preset.copy().terrain().general.regionalMountainVariation);

		JsonObject encoded = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
		assertEquals(0.75F, encoded.getAsJsonObject("terrain").getAsJsonObject("general").get(FIELD).getAsFloat());
		Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
		assertTrue(decoded.terrain().general.extendedRelief);
		assertEquals(0.75F, decoded.terrain().general.regionalMountainVariation);
	}

	@Test
	void settingChangesTheTerrainAndIslandHydrologyIdentities() {
		Preset baseline = Presets.makeRTFDefault();
		Preset varied = baseline.copy();
		varied.terrain().general.regionalMountainVariation = 0.5F;

		assertNotEquals(FluvialInputFingerprint.from(baseline), FluvialInputFingerprint.from(varied));
		assertNotEquals(IslandDomainFingerprint.from(baseline), IslandDomainFingerprint.from(varied));
	}

	@Test
	void outOfRangeValuesAreRejectedByTheCodec() {
		JsonObject encoded = TerrainSettings.General.CODEC.encodeStart(JsonOps.INSTANCE,
			new TerrainSettings.General(0, 1200, 0.98F, 1.0F, true, true)).getOrThrow().getAsJsonObject();
		encoded.addProperty(FIELD, 1.01F);
		assertTrue(TerrainSettings.General.CODEC.parse(JsonOps.INSTANCE, encoded).error().isPresent());
	}
}
