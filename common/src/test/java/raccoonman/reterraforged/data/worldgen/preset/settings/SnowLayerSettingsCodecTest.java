package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * miscellaneous.snowLayers: absent means off at the default values, and the defaults are never written, so older presets save unchanged.
 * The old smoothLayerDecorator, true in presets people have, does not switch it on.
 */
class SnowLayerSettingsCodecTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void absentMeansOffAndTheDefaultsAreNotWritten() {
		for (Preset preset : List.of(Presets.makeRTFDefault(), Presets.makeLegacyDefault(), Presets.makeLegacyVanillaish(), Presets.makeLegacyBeautiful(), Presets.makeLegacyLite(), Presets.makeLegacyHugeBiomes())) {
			preset.miscellaneous().smoothLayerDecorator = true;
			JsonObject json = encode(preset);
			assertFalse(miscellaneous(json).has(SnowLayerSettings.KEY));
			assertSnow(decode(json), false, 8, 3, 24, 50);
			assertSavedUnchanged(json);
			miscellaneous(json).add(SnowLayerSettings.KEY, JsonParser.parseString("{\"enabled\":false,\"maxLayers\":8,\"waveHeightLayers\":3,\"waveWidthBlocks\":24,\"maxSlopeDegrees\":50}"));
			assertFalse(miscellaneous(encode(decode(json))).has(SnowLayerSettings.KEY), "written defaults are left out again");
		}
	}

	@Test
	void theOwnerPresetSavesUnchanged() throws Exception {
		String file = System.getenv("RTF_OWNER_PRESET");
		assumeTrue(file != null && !file.isBlank(), "RTF_OWNER_PRESET is not set");
		Preset owner = decode(JsonParser.parseString(Files.readString(Path.of(file), StandardCharsets.UTF_8)));
		assertTrue(owner.miscellaneous().smoothLayerDecorator);
		assertSnow(owner, false, 8, 3, 24, 50);
		assertSavedUnchanged(encode(owner));
	}

	@Test
	void changedValuesAreKeptAlsoWhileOffAndCopiesAreTheirOwn() {
		for (boolean enabled : new boolean[] { true, false }) {
			Preset preset = Presets.makeRTFDefault();
			preset.miscellaneous().snowLayers = new SnowLayerSettings(enabled, 2, 0, 64, 90);
			JsonObject json = encode(preset);
			assertEquals(JsonParser.parseString("{\"enabled\":" + enabled + ",\"maxLayers\":2,\"waveHeightLayers\":0,\"waveWidthBlocks\":64,\"maxSlopeDegrees\":90}"), miscellaneous(json).get(SnowLayerSettings.KEY));
			assertSnow(decode(json), enabled, 2, 0, 64, 90);
			Preset copy = preset.copy();
			preset.miscellaneous().snowLayers.maxLayers = 5;
			assertSnow(copy, enabled, 2, 0, 64, 90);
		}
		Preset one = Presets.makeRTFDefault();
		one.miscellaneous().snowLayers.enabled = true;
		assertFalse(Presets.makeRTFDefault().miscellaneous().snowLayers.enabled);
		JsonObject none = encode(Presets.makeRTFDefault());
		decode(none).miscellaneous().snowLayers.enabled = true;
		assertFalse(decode(none).miscellaneous().snowLayers.enabled, "presets without the group share no settings");
	}

	@Test
	void missingValuesAreDefaultsAndWrongOnesAreRefused() {
		assertSnow(decode(withSnow("{\"enabled\":true}")), true, 8, 3, 24, 50);
		assertSnow(decode(withSnow("{\"maxSlopeDegrees\":10}")), false, 8, 3, 24, 10);
		for (String wrong : List.of("null", "true", "{\"enabled\":1}", "{\"enabled\":null}", "{\"maxLayers\":1}", "{\"maxLayers\":9}", "{\"waveHeightLayers\":-1}", "{\"waveHeightLayers\":9}",
				"{\"waveWidthBlocks\":7}", "{\"waveWidthBlocks\":65}", "{\"maxSlopeDegrees\":9}", "{\"maxSlopeDegrees\":91}", "{\"maxLayers\":\"8\"}")) {
			assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, withSnow(wrong)).isError(), wrong);
		}
	}

	private static JsonObject withSnow(String group) {
		JsonObject json = encode(Presets.makeRTFDefault());
		miscellaneous(json).add(SnowLayerSettings.KEY, JsonParser.parseString(group));
		return json;
	}

	private static void assertSnow(Preset preset, boolean enabled, int maxLayers, int waveHeightLayers, int waveWidthBlocks, int maxSlopeDegrees) {
		SnowLayerSettings snow = preset.miscellaneous().snowLayers;
		assertEquals(List.of(enabled, maxLayers, waveHeightLayers, waveWidthBlocks, maxSlopeDegrees),
			List.of(snow.enabled, snow.maxLayers, snow.waveHeightLayers, snow.waveWidthBlocks, snow.maxSlopeDegrees));
	}

	private static void assertSavedUnchanged(JsonObject json) {
		assertFalse(miscellaneous(json).has(SnowLayerSettings.KEY));
		assertEquals(json.toString(), encode(decode(json)).toString());
	}

	private static JsonObject miscellaneous(JsonObject preset) {
		return preset.getAsJsonObject("miscellaneous");
	}

	private static JsonObject encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
	}

	private static Preset decode(JsonElement json) {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}
}
