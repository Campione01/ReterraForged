package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings.ModSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The group biomes: on in every new world and in no older one, and written only where something was changed. */
class BiomeSettingsCodecTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void untouchedSettingsAreNotWrittenAndAreOnInNewWorldsOnly() {
		Preset old = Presets.makeRTFDefault();
		old.biomes().mods.put("minecraft", new ModSettings());
		assertFalse(encode(old).has(BiomeSettings.KEY));
		assertFalse(decode(encode(old)).managesBiomes());

		Preset made = old.forNewWorld();
		assertFalse(encode(made).has(BiomeSettings.KEY));
		assertTrue(decode(encode(made)).managesBiomes());

		JsonObject before = encode(made);
		before.addProperty(WorldRules.KEY, WorldRules.BIOME_MANAGEMENT - 1);
		assertFalse(decode(before).managesBiomes(), "a world made by the rules before");
	}

	@Test
	void switchedOffStaysOff() {
		Preset made = Presets.makeRTFDefault().forNewWorld();
		made.biomes().enabled = false;
		JsonObject json = encode(made);
		assertEquals("{\"enabled\":false}", json.get(BiomeSettings.KEY).toString());
		Preset read = decode(json);
		assertFalse(read.managesBiomes());
		assertFalse(read.forNewWorld().managesBiomes(), "a saved preset with it off makes a world with it off");
		assertEquals(100, read.biomes().sizePercent);
	}

	@Test
	void changedValuesSurviveSavingAndOtherChangesOfThePreset() {
		var climates = EnumSet.complementOf(EnumSet.of(BiomeClimate.SNOW, BiomeClimate.HOT_AND_DRY));
		Preset preset = Presets.makeRTFDefault().withBiomes(new BiomeSettings(true, 150, Map.of("natures_spirit", new ModSettings(true, 40, climates), "not_installed", new ModSettings(false, 100, EnumSet.allOf(BiomeClimate.class)))));
		JsonElement expected = JsonParser.parseString("""
			{"sizePercent":150,"mods":{"natures_spirit":{"sharePercent":40,"climates":{"snow":false,"hot_and_dry":false}},"not_installed":{"enabled":false}}}""");
		assertEquals(expected, encode(preset).get(BiomeSettings.KEY));
		assertEquals(expected, encode(decode(encode(preset))).get(BiomeSettings.KEY));
		assertEquals(expected, encode(preset.withFluvialErosion(preset.fluvialErosion()).withOverworldTerrainOverrides(Map.of())).get(BiomeSettings.KEY));

		Preset copy = preset.copy();
		preset.biomes().enabled = false;
		preset.biomes().mods.get("natures_spirit").climates.clear();
		preset.biomes().mods.remove("not_installed");
		assertEquals(expected, encode(copy).get(BiomeSettings.KEY));
	}

	@Test
	void wrongValuesAreRefused() {
		for (String wrong : List.of("null", "true", "{\"enabled\":1}", "{\"sizePercent\":49}", "{\"sizePercent\":201}", "{\"mods\":[]}", "{\"mods\":{\"Not A Mod\":{}}}", "{\"mods\":{\"\":{}}}",
				"{\"mods\":{\"minecraft\":{\"sharePercent\":9}}}", "{\"mods\":{\"minecraft\":{\"sharePercent\":301}}}", "{\"mods\":{\"minecraft\":{\"climates\":{\"lukewarm\":false}}}}")) {
			JsonObject json = encode(Presets.makeRTFDefault());
			json.add(BiomeSettings.KEY, JsonParser.parseString(wrong));
			assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).isError(), wrong);
		}
	}

	private static JsonObject encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
	}

	private static Preset decode(JsonElement json) {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}
}
