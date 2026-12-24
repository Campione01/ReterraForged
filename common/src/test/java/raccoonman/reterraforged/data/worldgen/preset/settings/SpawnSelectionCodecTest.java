package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The selectable spawn: optional coordinates that old presets never carry, and a spawn type that only acts when chosen. */
class SpawnSelectionCodecTest {

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void defaultSpawnCoordinatesAreNotWritten() {
		for (Preset preset : List.of(Presets.makeRTFDefault(), Presets.makeLegacyDefault(), Presets.makeLegacyVanillaish(), Presets.makeLegacyBeautiful(), Presets.makeLegacyLite(), Presets.makeLegacyHugeBiomes())) {
			JsonObject properties = properties(encode(preset));
			assertFalse(properties.has("spawnX"), "spawnX written at its default");
			assertFalse(properties.has("spawnZ"), "spawnZ written at its default");
			assertFalse(preset.world().properties.spawnType == SpawnType.USER_SELECTED, "a built-in preset selects its spawn");
		}
	}

	@Test
	void propertiesWithoutASelectedSpawnEncodeByteForByteAsBefore() {
		// The codec of rtf-0.0.7, before the spawn coordinates existed.
		Codec<WorldSettings.Properties> before = RecordCodecBuilder.create(instance -> instance.group(
			SpawnType.CODEC.fieldOf("spawnType").forGetter((o) -> o.spawnType),
			Codec.INT.fieldOf("worldHeight").forGetter((o) -> o.worldHeight),
			Codec.INT.optionalFieldOf("worldDepth", 64).forGetter((o) -> o.worldDepth),
			Codec.INT.fieldOf("seaLevel").forGetter((o) -> o.seaLevel),
			Codec.INT.optionalFieldOf("oceanDepth", WorldSettings.Properties.DEFAULT_OCEAN_DEPTH).forGetter((o) -> o.oceanDepth),
			Codec.INT.optionalFieldOf("lavaLevel", -54).forGetter((o) -> o.lavaLevel)
		).apply(instance, WorldSettings.Properties::new));
		List<WorldSettings.Properties> samples = List.of(
			Presets.makeRTFDefault().world().properties,
			new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 320, 32, 70, 40, -20),
			new WorldSettings.Properties(SpawnType.ISLANDS, 256, 64, 63, -54)
		);
		for (WorldSettings.Properties properties : samples) {
			String expected = before.encodeStart(JsonOps.INSTANCE, properties).getOrThrow().toString();
			assertEquals(expected, WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).getOrThrow().toString());
		}
	}

	@Test
	void anOldPresetLoadsWithSpawnAtTheOrigin() {
		JsonElement json = encode(Presets.makeLegacyDefault());
		Preset old = decode(json);
		assertEquals(0, old.world().properties.spawnX);
		assertEquals(0, old.world().properties.spawnZ);
		assertEquals(json.toString(), encode(old).toString(), "an old preset re-encodes unchanged");
	}

	@Test
	void aSelectedSpawnRoundTrips() {
		Preset preset = Presets.makeLegacyDefault();
		WorldSettings.Properties properties = preset.world().properties;
		properties.spawnType = SpawnType.USER_SELECTED;
		properties.spawnX = -1234;
		properties.spawnZ = 5678;
		properties.seabedMode = SeabedMode.LEGACY_ZERO;
		properties.shoreProfile = ShoreProfileMode.OFF;

		JsonElement json = encode(preset);
		assertEquals("USER_SELECTED", properties(json).get("spawnType").getAsString());
		assertEquals(-1234, properties(json).get("spawnX").getAsInt());
		assertEquals(5678, properties(json).get("spawnZ").getAsInt());

		WorldSettings.Properties decoded = decode(json).world().properties;
		assertEquals(SpawnType.USER_SELECTED, decoded.spawnType);
		assertEquals(-1234, decoded.spawnX);
		assertEquals(5678, decoded.spawnZ);

		WorldSettings.Properties copy = decoded.copy();
		assertEquals(-1234, copy.spawnX);
		assertEquals(5678, copy.spawnZ);
	}

	@Test
	void theSelectedSpawnIsTheSearchCenterOnlyWhenChosen() {
		Preset preset = TestContexts.preset();
		WorldSettings.Properties properties = preset.world().properties;
		properties.spawnX = -1234;
		properties.spawnZ = 5678;
		GeneratorContext context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT);
		try {
			assertEquals(new BlockPos(-1234, 0, 5678), SpawnType.USER_SELECTED.getSearchCenter(context));
			assertEquals(BlockPos.ZERO, SpawnType.WORLD_ORIGIN.getSearchCenter(context));
			assertEquals(BlockPos.ZERO, SpawnType.ISLANDS.getSearchCenter(context));
			assertTrue(SpawnType.WORLD_ORIGIN.getParameterPoints().isEmpty());
			assertEquals(1, SpawnType.USER_SELECTED.getParameterPoints().size());
		} finally {
			context.close();
		}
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
