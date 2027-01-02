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

		assertTrue(made.subOctaveDetailEnabled() && made.fitVillageSlope());
		assertTrue(made.stratovolcanoEnabled());
		assertEquals(0.11F, made.terrain().stratovolcano.chance);
		assertFalse(made.waterfallsEnabled() || made.tallFallsEnabled() || made.glaciersEnabled() || made.flowPushesSwimmers() || made.quietFlowParticles());
		made.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		assertTrue(made.waterfallsEnabled() && made.tallFallsEnabled() && made.glaciersEnabled() && made.flowPushesSwimmers() && made.quietFlowParticles());
		assertTrue(made.glaciers().tunnels && made.glaciers().meltwater);
		assertEquals(1, made.glaciers().count);
		assertEquals(0.7F, made.glaciers().mountains);
		assertEquals(0.5F, made.glaciers().cold);
		made.rivers().waterfalls.enabled = false;
		assertFalse(made.tallFallsEnabled());
		made.rivers().hydrologyMode = HydrologyMode.FLAT;
		assertTrue(made.stratovolcanoEnabled());
		assertEquals(encode(Presets.makeRTFDefault()), encode(source), "creation cannot edit the source");

		json.remove(WorldRules.KEY);
		json.remove("glaciers");
		var rivers = json.getAsJsonObject("rivers");
		rivers.remove("waterfalls");
		rivers.remove("flowPushesSwimmers");
		rivers.remove("quietFlowParticles");
		json.getAsJsonObject("structures").remove("fitVillageSlope");
		json.getAsJsonObject("terrain").remove("subOctaveDetail");
		json.getAsJsonObject("terrain").remove(StratovolcanoSettings.KEY);
		assertEquals(encode(source).toString(), json.toString(), "nothing else changes");
	}

	@Test
	void onlyAnAbsentVolcanoGroupGetsTheNewWorldDefault() {
		var file = encode(Presets.makeRTFDefault());
		file.addProperty(WorldRules.KEY, WorldRules.BEACH_TURF);
		var old = decode(file);
		old.rivers().hydrologyMode = HydrologyMode.FLAT;
		assertFalse(old.stratovolcanoEnabled());
		assertTrue(old.copy().forNewWorld().stratovolcanoEnabled());
		for (boolean enabled : new boolean[]{false, true}) {
			var group = new JsonObject();
			group.addProperty("enabled", enabled);
			if (enabled) group.addProperty("chance", 0.23F);
			file.getAsJsonObject("terrain").add(StratovolcanoSettings.KEY, group);
			var preset = decode(encode(decode(file).copy()));
			assertFalse(preset.stratovolcanoEnabled());
			var chosen = preset.forNewWorld();
			assertEquals(enabled, chosen.stratovolcanoEnabled());
			assertEquals(enabled ? 0.23F : 0.11F, chosen.terrain().stratovolcano.chance);
			assertEquals(enabled, decode(encode(chosen)).forNewWorld().stratovolcanoEnabled());
		}
	}

	@Test
	void anInstalledVolcanoWorldKeepsItsFloorWhenTheEditorCreatesANewOne() {
		var file = encode(Presets.makeRTFDefault().forNewWorld());
		file.addProperty(WorldRules.KEY, WorldRules.STRATOVOLCANOES);
		var existing = decode(file).copy();
		var fresh = existing.forNewWorld();
		assertEquals(file, encode(existing));
		assertEquals(WorldRules.CRATER_FLOOR, fresh.rulesVersion());
		file.addProperty(WorldRules.KEY, WorldRules.CRATER_FLOOR);
		assertEquals(file, encode(fresh));
	}

	@Test
	void aSavedChoiceOfOffIsNotPromotedAgain() {
		var file = encode(Presets.makeRTFDefault());
		file.addProperty(WorldRules.KEY, WorldRules.CURRENT);
		var chosen = decode(file).forNewWorld();
		assertEquals(file, encode(chosen));
		chosen.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		assertFalse(chosen.waterfallsEnabled() || chosen.glaciersEnabled() || chosen.flowPushesSwimmers() || chosen.quietFlowParticles());
		assertFalse(chosen.stratovolcanoEnabled() || chosen.subOctaveDetailEnabled() || chosen.fitVillageSlope());
	}

	@Test
	void newGroupsKeepTheirValuesThroughCopyAndCodecAndAreInertInAnOlderWorld() {
		var made = Presets.makeRTFDefault().forNewWorld();
		made.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		made.terrain().stratovolcano.enabled = true;
		made.terrain().stratovolcano.footprintScale = 2.5F;
		made.glaciers().count = 4;
		var json = encode(made);
		var copy = made.copy();
		copy.terrain().stratovolcano.chance = 0;
		copy.rivers().waterfalls.tallFalls = false;
		copy.glaciers().count = 1;
		assertEquals(json, encode(made));
		assertEquals(json, encode(decode(json).copy().forNewWorld()));
		for (int version = WorldRules.ORIGINAL; version <= WorldRules.BEACH_TURF; version++) {
			var old = TestContexts.withRules(made, version);
			assertFalse(old.waterfallsEnabled() || old.tallFallsEnabled() || old.glaciersEnabled() || old.flowPushesSwimmers() || old.quietFlowParticles());
			assertFalse(old.stratovolcanoEnabled() || old.subOctaveDetailEnabled() || old.fitVillageSlope());
			var legacy = encode(TestContexts.withRules(Presets.makeRTFDefault(), version));
			assertEquals(legacy.toString(), encode(decode(legacy).copy()).toString());
		}
	}

	@Test
	void aMalformedChoiceCannotSilentlyBecomeTheDefault() {
		var file = encode(Presets.makeRTFDefault().forNewWorld());
		for (String wrong : List.of("null", "0", "1.5", "5", "true", "4294967297")) {
			var bad = file.deepCopy();
			bad.getAsJsonObject("glaciers").add("count", JsonParser.parseString(wrong));
			assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, bad).isError(), wrong);
		}
		for (String invalid : List.of("{\"enabled\":1}", "{\"cold\":true}", "{\"cold\":1.1}")) {
			assertTrue(GlacierSettings.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(invalid)).isError(), invalid);
		}
		file.getAsJsonObject("terrain").add("stratovolcano", JsonParser.parseString("{\"footprintScale\":2.51}"));
		assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, file).isError());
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
