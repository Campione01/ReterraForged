package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Missing mode selects ENHANCED, while existing explicit selections round-trip. */
class IslandSettingsCodecTest {
	/** IslandSettings.CODEC verbatim as it was at 8571e88, before the two fields existed. */
	static final Codec<IslandSettings> CODEC_8571E88 = RecordCodecBuilder.create(instance -> instance.group(
		Codec.BOOL.fieldOf("enableArchipelago").forGetter((o) -> o.enableArchipelago),
		Codec.FLOAT.fieldOf("islandDensity").forGetter((o) -> o.islandDensity),
		Codec.FLOAT.fieldOf("islandSize").forGetter((o) -> o.islandSize),
		Codec.FLOAT.fieldOf("islandHeight").forGetter((o) -> o.islandHeight),
		Codec.FLOAT.fieldOf("islandBaseScale").forGetter((o) -> o.islandBaseScale),
		Codec.FLOAT.fieldOf("islandVerticalScale").forGetter((o) -> o.islandVerticalScale),
		Codec.FLOAT.fieldOf("islandHorizontalScale").forGetter((o) -> o.islandHorizontalScale),
		Codec.FLOAT.fieldOf("mountainChance").forGetter((o) -> o.mountainChance),
		Codec.FLOAT.fieldOf("volcanoChance").forGetter((o) -> o.volcanoChance),
		Codec.FLOAT.fieldOf("offshoreDepth").forGetter((o) -> o.offshoreDepth),
		Codec.FLOAT.fieldOf("beachWidth").forGetter((o) -> o.beachWidth),
		Codec.FLOAT.fieldOf("beachCoverage").forGetter((o) -> o.beachCoverage)
	).apply(instance, IslandSettings::new));
	static final List<String> ORIGINAL_KEYS = keys(CODEC_8571E88.encodeStart(JsonOps.INSTANCE, IslandSettings.makeDefault()).getOrThrow().getAsJsonObject());

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void anIslandObjectWithoutTheFieldsDecodesToEnhancedAndTheDefaultChance() {
		JsonObject old = JsonParser.parseString("{\"enableArchipelago\": true, \"islandDensity\": 0.5, \"islandSize\": 200.0, \"islandHeight\": 0.5,"
			+ " \"islandBaseScale\": 0.3, \"islandVerticalScale\": 1.0, \"islandHorizontalScale\": 1.0, \"mountainChance\": 0.3,"
			+ " \"volcanoChance\": 0.1, \"offshoreDepth\": 0.5, \"beachWidth\": 0.15, \"beachCoverage\": 0.3}").getAsJsonObject();
		IslandSettings decoded = IslandSettings.CODEC.parse(JsonOps.INSTANCE, old).getOrThrow();
		assertSame(IslandGenerationMode.ENHANCED, decoded.generationMode);
		assertEquals(IslandSettings.DEFAULT_MUSHROOM_ISLAND_CHANCE, decoded.mushroomIslandChance);
		assertEquals(0.05F, IslandSettings.DEFAULT_MUSHROOM_ISLAND_CHANCE);
		assertTrue(decoded.enableArchipelago);

		for (Preset preset : builtIns()) {
			Preset again = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encode(preset)).getOrThrow();
			assertSame(IslandGenerationMode.ENHANCED, preset.island().generationMode);
			assertSame(IslandGenerationMode.ENHANCED, again.island().generationMode);
			assertFalse(again.island().enableArchipelago);
			assertEquals(IslandSettings.DEFAULT_MUSHROOM_ISLAND_CHANCE, again.island().mushroomIslandChance);
		}
	}

	@Test
	void enhancedIslandsAtTheDefaultChanceKeepTheOriginalFieldOrder() {
		List<IslandSettings> settings = new ArrayList<>();
		settings.add(IslandSettings.makeDefault());
		IslandSettings on = IslandSettings.makeDefault();
		on.enableArchipelago = true;
		settings.add(on);
		IslandSettings explicit = new IslandSettings(true, 0.8F, 320.0F, 0.7F, 0.6F, 1.6F, 1.3F, 0.7F, 0.4F, 0.8F, 0.3F, 0.6F,
			IslandSettings.DEFAULT_MUSHROOM_ISLAND_CHANCE, IslandGenerationMode.ENHANCED);
		settings.add(explicit);
		for (IslandSettings island : settings) {
			JsonObject json = IslandSettings.CODEC.encodeStart(JsonOps.INSTANCE, island).getOrThrow().getAsJsonObject();
			assertEquals(ORIGINAL_KEYS, keys(json), "default ENHANCED keeps the original fields and their order");
			assertEquals(CODEC_8571E88.encodeStart(JsonOps.INSTANCE, island).getOrThrow().toString(), json.toString());
		}
		assertEquals(12, ORIGINAL_KEYS.size());
		for (Preset preset : builtIns()) {
			preset.island().enableArchipelago = true;
			assertEquals(ORIGINAL_KEYS, keys(encode(preset).getAsJsonObject().getAsJsonObject("island")));
		}
	}

	@Test
	void macroDensityIsOptionalStrictAndCopied() {
		var island = IslandSettings.makeDefault();
		assertEquals(1.0F, island.macroDensityPercentage);
		island.macroDensityPercentage = 0.35F;
		var json = IslandSettings.CODEC.encodeStart(JsonOps.INSTANCE, island.copy()).getOrThrow().getAsJsonObject();
		assertEquals(0.35F, IslandSettings.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().macroDensityPercentage);
		json.addProperty("macroDensityPercentage", 1.01F);
		assertTrue(IslandSettings.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
	}

	@Test
	void eachFieldIsWrittenOnlyWhenItLeavesItsDefault() {
		for (boolean enabled : new boolean[] {false, true}) {
			Preset preset = Presets.makeRTFDefault();
			preset.island().enableArchipelago = enabled;
			preset.island().generationMode = IslandGenerationMode.LEGACY;
			Preset copy = preset.copy();
			assertSame(IslandGenerationMode.LEGACY, copy.island().generationMode);

			JsonObject full = encode(copy).getAsJsonObject();
			JsonObject json = full.getAsJsonObject("island");
			assertTrue(json.has("generationMode"), "the LEGACY choice survives saving");
			assertEquals("LEGACY", json.get("generationMode").getAsString());
			assertFalse(json.has("mushroomIslandChance"));
			Preset decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, full).getOrThrow();
			assertSame(IslandGenerationMode.LEGACY, decoded.island().generationMode);
			assertEquals(enabled, decoded.island().enableArchipelago);
			assertEquals(full, encode(decoded));

			json.addProperty("generationMode", "ENHANCED");
			json.addProperty("mushroomIslandChance", 0.35F);
			decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, full).getOrThrow();
			assertSame(IslandGenerationMode.ENHANCED, decoded.island().generationMode);
			JsonObject canonical = encode(decoded).getAsJsonObject().getAsJsonObject("island");
			assertFalse(canonical.has("generationMode"));
			assertEquals(0.35F, canonical.get("mushroomIslandChance").getAsFloat());
			assertEquals(0.35F, decoded.copy().island().mushroomIslandChance);
		}
	}

	@Test
	void malformedValuesAreRefused() {
		JsonObject json = IslandSettings.CODEC.encodeStart(JsonOps.INSTANCE, IslandSettings.makeDefault()).getOrThrow().getAsJsonObject();
		JsonObject badMode = json.deepCopy();
		badMode.addProperty("generationMode", "SOMETIMES");
		assertTrue(IslandSettings.CODEC.parse(JsonOps.INSTANCE, badMode).error().isPresent());
		JsonObject badChance = json.deepCopy();
		badChance.addProperty("mushroomIslandChance", 1.5F);
		assertTrue(IslandSettings.CODEC.parse(JsonOps.INSTANCE, badChance).error().isPresent());
	}

	private static List<Preset> builtIns() {
		return List.of(Presets.makeRTFDefault(), Presets.makeLegacyDefault(), Presets.makeLegacyVanillaish(), Presets.makeLegacyBeautiful(),
			Presets.makeLegacyLite(), Presets.makeLegacyHugeBiomes());
	}

	private static JsonElement encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow();
	}

	private static List<String> keys(JsonObject json) {
		List<String> keys = new ArrayList<>();
		for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
			keys.add(entry.getKey());
		}
		return keys;
	}
}
