package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The seabed and shore selections are independent of each other and of old stored depths. */
class ShoreDepthCodecTest {

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void builtInPresetsUseTheNewDefaultsAndOmitAllThreeFields() {
		for (Preset preset : List.of(Presets.makeRTFDefault(), Presets.makeLegacyDefault(), Presets.makeLegacyVanillaish(), Presets.makeLegacyBeautiful(), Presets.makeLegacyLite(), Presets.makeLegacyHugeBiomes())) {
			assertDefaultModes(preset.world().properties);
			assertEquals(0, preset.world().properties.shoreDepth);
			JsonElement json = encode(preset);
			JsonObject fields = properties(json);
			assertFalse(fields.has("seabedMode"));
			assertFalse(fields.has("shoreProfile"));
			assertFalse(fields.has("shoreDepth"));
			Preset decoded = decode(json);
			assertDefaultModes(decoded.world().properties);
			assertEquals(0, decoded.world().properties.shoreDepth);
			assertEquals(json.toString(), encode(decoded).toString());
		}
	}

	@Test
	void anOldNumericDepthSurvivesWithoutSelectingTheLegacyProfile() {
		JsonElement json = encode(Presets.makeRTFDefault());
		properties(json).addProperty("shoreDepth", 16);
		Preset decoded = decode(json);
		assertDefaultModes(decoded.world().properties);
		assertEquals(16, decoded.world().properties.shoreDepth);
		assertEquals(16, decoded.copy().world().properties.shoreDepth);
		assertEquals(json, encode(decoded));

		properties(json).addProperty("seabedMode", "unclamped");
		properties(json).addProperty("shoreProfile", "coastal");
		WorldSettings.Properties explicit = decode(json).world().properties;
		assertDefaultModes(explicit);
		assertEquals(16, explicit.shoreDepth);
		JsonObject encoded = properties(encode(decode(json)));
		assertFalse(encoded.has("seabedMode"));
		assertFalse(encoded.has("shoreProfile"));
		assertEquals(16, encoded.get("shoreDepth").getAsInt());
	}

	@Test
	void explicitModesRoundTripIndependentlyAndSurviveCopying() {
		JsonElement json = encode(Presets.makeRTFDefault());
		JsonObject fields = properties(json);
		fields.addProperty("shoreDepth", 7);
		fields.addProperty("seabedMode", "legacy_zero");
		WorldSettings.Properties seabedOnly = decode(json).world().properties;
		assertEquals(SeabedMode.LEGACY_ZERO, seabedOnly.seabedMode);
		assertEquals(ShoreProfileMode.COASTAL, seabedOnly.shoreProfile);

		fields.remove("seabedMode");
		fields.addProperty("shoreProfile", "off");
		WorldSettings.Properties shoreOnly = decode(json).world().properties;
		assertEquals(SeabedMode.UNCLAMPED, shoreOnly.seabedMode);
		assertEquals(ShoreProfileMode.OFF, shoreOnly.shoreProfile);
		assertEquals(json, encode(decode(json)));

		fields.addProperty("seabedMode", "legacy_zero");
		fields.addProperty("shoreProfile", "legacy_depth");
		Preset decoded = decode(json);
		WorldSettings.Properties copy = decoded.copy().world().properties;
		assertEquals(SeabedMode.LEGACY_ZERO, copy.seabedMode);
		assertEquals(ShoreProfileMode.LEGACY_DEPTH, copy.shoreProfile);
		assertEquals(7, copy.shoreDepth);
		assertEquals(json, encode(decoded));
	}

	@Test
	void malformedExplicitModesAreRefused() {
		for (String field : List.of("seabedMode", "shoreProfile")) {
			for (JsonElement bad : List.of(new JsonPrimitive("unknown"), new JsonPrimitive("UNCLAMPED"), new JsonPrimitive("COASTAL"), new JsonPrimitive(1), new JsonObject())) {
				JsonElement json = encode(Presets.makeRTFDefault());
				properties(json).add(field, bad);
				assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).error().isPresent(), field + "=" + bad);
			}
		}
	}

	@Test
	void theOldConstructorsKeepTheirDepthAndUseTheNewSelections() {
		for (WorldSettings.Properties old : List.of(
			new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 320, 32, 70, -20),
			new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 320, 32, 70, 40, -20),
			new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 320, 32, 70, 40, -20, 5, 6)
		)) {
			assertDefaultModes(old);
			assertEquals(0, old.shoreDepth);
		}
		WorldSettings.Properties old = new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 320, 32, 70, 40, -20, 5, 6, 7);
		assertDefaultModes(old);
		JsonElement json = WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, old).getOrThrow();
		assertEquals(7, json.getAsJsonObject().get("shoreDepth").getAsInt());
		WorldSettings.Properties decoded = WorldSettings.Properties.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		assertDefaultModes(decoded);
		assertEquals(7, decoded.shoreDepth);
		assertEquals(5, decoded.spawnX);
		assertEquals(6, decoded.spawnZ);
	}

	private static void assertDefaultModes(WorldSettings.Properties properties) {
		assertEquals(SeabedMode.UNCLAMPED, properties.seabedMode);
		assertEquals(ShoreProfileMode.COASTAL, properties.shoreProfile);
	}

	private static JsonObject properties(JsonElement preset) {
		return preset.getAsJsonObject().getAsJsonObject("world").getAsJsonObject("properties");
	}

	private static JsonElement encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow();
	}

	private static Preset decode(JsonElement json) {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}
}
