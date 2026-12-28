package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The number that tells new worlds from those made before it: missing means before, and only {@link Preset#forNewWorld} writes it. */
class WorldRulesCodecTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void anExistingWorldKeepsItsRulesHoweverItsPresetIsPassedOn() {
		JsonObject json = encode(Presets.makeRTFDefault());
		assertFalse(json.has(WorldRules.KEY));
		Preset world = decode(json);
		assertEquals(WorldRules.ORIGINAL, world.rulesVersion());
		Preset changed = world.copy().withFluvialErosion(world.fluvialErosion()).withOverworldTerrainOverrides(Map.of()).withBiomes(new BiomeSettings());
		assertEquals(json.toString(), encode(changed).toString());
	}

	@Test
	void aNewWorldKeepsTheNumberItWasMadeWith() {
		Preset source = Presets.makeRTFDefault();
		Preset made = source.forNewWorld();
		assertEquals(WorldRules.ORIGINAL, source.rulesVersion());
		JsonObject json = encode(made);
		assertEquals(WorldRules.CURRENT, json.get(WorldRules.KEY).getAsInt());
		Preset read = decode(json);
		assertEquals(WorldRules.CURRENT, read.rulesVersion());
		Preset changed = read.copy().withFluvialErosion(read.fluvialErosion()).withOverworldTerrainOverrides(Map.of()).withBiomes(new BiomeSettings());
		assertEquals(json.toString(), encode(changed).toString());

		json.remove(WorldRules.KEY);
		assertEquals(encode(source).toString(), json.toString(), "nothing else changes");
	}

	@Test
	void theNewCoverBelongsOnlyToANewWorld() {
		var source = Presets.makeRTFDefault().forNewWorld();
		var saved = encode(source);
		saved.addProperty(WorldRules.KEY, WorldRules.EXTRA_AIR);
		var read = decode(saved);
		assertEquals(saved, encode(read.copy()));
		assertFalse(new raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels(read).riverFaceCover);
		assertTrue(new raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels(source).riverFaceCover);
	}

	@Test
	void numbersOfNoKnownRulesAreRefused() {
		for (String wrong : List.of("null", "true", "\"1\"", "-1", String.valueOf(WorldRules.CURRENT + 1))) {
			JsonObject json = encode(Presets.makeRTFDefault());
			json.add(WorldRules.KEY, JsonParser.parseString(wrong));
			assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).isError(), wrong);
		}
	}

	@Test
	void theRefusalOfALaterVersionsWorldSaysSo() {
		JsonObject json = encode(Presets.makeRTFDefault());
		json.addProperty(WorldRules.KEY, WorldRules.CURRENT + 1);
		String refusal = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).error().orElseThrow().message();
		assertTrue(refusal.contains("newer version of ReTerraForged"), refusal);
	}

	private static JsonObject encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
	}

	private static Preset decode(JsonElement json) {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}
}
