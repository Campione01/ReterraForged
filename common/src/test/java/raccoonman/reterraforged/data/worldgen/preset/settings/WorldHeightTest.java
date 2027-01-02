package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.NoiseSettings;
import raccoonman.reterraforged.data.worldgen.preset.PresetDimensionTypes;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class WorldHeightTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static JsonObject encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
	}

	private static JsonObject properties(JsonObject preset) {
		return preset.getAsJsonObject("world").getAsJsonObject("properties");
	}

	@Test
	void theSelectedHeightSurvivesTheWorldAndDimensionCodecs() {
		for (int height = WorldHeight.MIN; height <= WorldHeight.MAX; height += WorldHeight.STEP) {
			var preset = TestContexts.preset().forNewWorld();
			var world = preset.world().properties;
			world.worldDepth = 80;
			assertTrue(WorldHeight.valid(height, world.worldDepth));
			world.worldHeight = height;
			int top = WorldHeight.get(world);
			JsonObject data = encode(preset);
			assertEquals(WorldRules.CURRENT, data.get(WorldRules.KEY).getAsInt());
			assertEquals(height, top);
			assertFalse(properties(data).has(WorldHeight.AIR_SECTIONS));
			assertFalse(properties(data).has(WorldHeight.REFERENCE));
			var decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).getOrThrow().copy();
			var read = decoded.world().properties;
			assertEquals(top, WorldHeight.get(read));
			assertEquals(height, WorldHeight.ground(read));
			assertEquals((top - height) / WorldHeight.STEP, read.airSections);
			assertEquals(height, WorldHeight.reference(read));
			assertEquals(Math.min(256, height), read.terrainScaler());
			assertEquals(1.0F, WorldHeight.factor(read));
			assertEquals(data.toString(), encode(decoded).toString());

			var registries = new RegistrySetBuilder().add(Registries.DIMENSION_TYPE,
				ctx -> PresetDimensionTypes.bootstrap(decoded, ctx)).build(RegistryAccess.EMPTY);
			var type = registries.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(PresetDimensionTypes.OVERWORLD).value();
			var json = DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, type).getOrThrow();
			var dimension = DimensionType.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
			assertEquals(-80, dimension.minY());
			assertEquals(top + 80, dimension.height());
			assertEquals(dimension.height(), dimension.logicalHeight());
			assertEquals(dimension.height(), NoiseSettings.create(-80, WorldHeight.span(read), 1, 2).height());
		}
	}

	@Test
	void earlierHandwrittenHeightSurvivesTheCodec() {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.LARGE_LANDMASSES);
		preset.world().properties.worldHeight = 1536;
		var data = encode(preset);
		var loaded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).getOrThrow();
		assertEquals(data.toString(), encode(loaded.copy()).toString());
		assertEquals(1536, WorldHeight.get(loaded.world().properties));
		assertEquals(1.0F, WorldHeight.factor(loaded.world().properties));
	}

	@Test
	void invalidSelectionsAndCorruptOrIncompatibleShapesAreRefused() {
		var p = TestContexts.withRules(TestContexts.preset(), WorldRules.EXTRA_AIR);
		var world = p.world().properties;
		world.worldHeight = 1216;
		world.heightReference = 1024;
		for (int top : new int[] {0, 1215, WorldHeight.MAX + WorldHeight.STEP}) {
			assertFalse(WorldHeight.valid(top, world.worldDepth));
		}
		var data = encode(p);
		for (String bad : List.of("null", "true", "-1", "12.5", "127")) {
			properties(data).add(WorldHeight.AIR_SECTIONS, JsonParser.parseString(bad));
			assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).isError(), bad);
		}
		data = encode(p);
		for (String bad : List.of("-1", "1", "255", "256.5")) {
			properties(data).add(WorldHeight.REFERENCE, JsonParser.parseString(bad));
			assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).isError(), bad);
		}
		for (int reference : new int[] {0, 256, 1000}) {
			properties(data).addProperty(WorldHeight.REFERENCE, reference);
			assertEquals(reference, Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).getOrThrow().world().properties.heightReference);
		}
		data = encode(p);
		data.addProperty(WorldRules.KEY, WorldRules.PLAIN_HEIGHT);
		assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).isError());
		data.addProperty(WorldRules.KEY, WorldRules.LARGE_LANDMASSES);
		assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).isError());
		assertFalse(WorldHeight.valid(WorldHeight.MAX, -WorldHeight.MAX));
		assertTrue(WorldHeight.valid(WorldHeight.MAX, -DimensionType.MIN_Y));
		assertFalse(WorldHeight.valid(WorldHeight.MAX, -DimensionType.MIN_Y + WorldHeight.STEP));
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_HEIGHT_1216", matches = ".+")
	void theRulesFiveOwnerPresetKeepsItsAirAndReference() throws IOException {
		assertEquals(-1L, Files.mismatch(Path.of(System.getenv("RTF_OWNER_PRESET")), Path.of(System.getenv("RTF_HEIGHT_1216"))));
		var before = JsonParser.parseString(Files.readString(Path.of(System.getenv("RTF_OWNER_PRESET")))).getAsJsonObject();
		var after = JsonParser.parseString(Files.readString(Path.of(System.getenv("RTF_HEIGHT_1216")))).getAsJsonObject();
		var old = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, before).getOrThrow();
		assertEquals(properties(before).toString(), properties(encode(old)).toString());
		assertEquals(1024, WorldHeight.get(old.world().properties));

		after.addProperty(WorldRules.KEY, WorldRules.EXTRA_AIR);
		properties(after).addProperty(WorldHeight.AIR_SECTIONS, 12);
		var air = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, after).getOrThrow();
		assertEquals(1024, WorldHeight.ground(air.world().properties));
		assertEquals(1216, WorldHeight.get(air.world().properties));

		properties(after).addProperty("worldHeight", 1536);
		properties(after).addProperty(WorldHeight.REFERENCE, 1024);
		properties(after).addProperty(WorldHeight.AIR_SECTIONS, 16);
		var reopened = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, after).getOrThrow();
		assertEquals(1024, WorldHeight.reference(reopened.world().properties));
		assertEquals(1.5F, WorldHeight.factor(reopened.world().properties));
		assertEquals(1792, WorldHeight.get(reopened.world().properties));
		assertEquals(properties(after), properties(encode(reopened.copy())));
	}

	@Test
	void untouchedPresetKeepsItsTop() {
		assertPlain(1024, 0, 0, 1024);
	}

	@Test
	void airOnlyBecomesPartOfTheTop() {
		assertPlain(1024, 12, 0, 1216);
	}

	@Test
	void draggedUpKeepsTheTopAndLosesTheGain() {
		assertPlain(1536, 16, 1024, 1792);
	}

	@Test
	void draggedDownKeepsTheTopAndLosesTheGain() {
		assertPlain(512, 0, 1024, 512);
	}

	private static void assertPlain(int ground, int sections, int reference, int expected) {
		var source = TestContexts.withRules(TestContexts.preset(), WorldRules.EXTRA_AIR);
		var original = source.world().properties;
		original.worldHeight = ground;
		original.heightReference = reference;
		original.airSections = sections;
		var saved = encode(source);
		var loaded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow();
		assertEquals(expected, WorldHeight.get(loaded.world().properties));
		assertEquals(reference == 0 ? 1.0F : (float) ground / reference, WorldHeight.factor(loaded.world().properties));
		var next = loaded.forNewWorld();
		var world = next.world().properties;
		assertEquals(WorldRules.CURRENT, next.rulesVersion());
		assertEquals(expected, world.worldHeight);
		assertEquals(expected, WorldHeight.get(world));
		assertEquals(1.0F, WorldHeight.factor(world));
		var data = encode(next);
		assertFalse(properties(data).has(WorldHeight.AIR_SECTIONS));
		assertFalse(properties(data).has(WorldHeight.REFERENCE));
		var terrain = saved.getAsJsonObject("terrain").deepCopy();
		assertFalse(terrain.has("stratovolcano"));
		assertFalse(terrain.has("subOctaveDetail"));
		terrain.add("stratovolcano", JsonParser.parseString("{\"enabled\":true}"));
		terrain.addProperty("subOctaveDetail", true);
		assertEquals(terrain, data.get("terrain"));
		assertEquals(data, encode(next.forNewWorld()));
		world.worldHeight = WorldHeight.MAX;
		assertEquals(saved.toString(), encode(loaded).toString());
	}

	@Test
	void uneditedBuiltinsNeedNoAir() {
		for (Preset preset : List.of(Presets.makeRTFDefault(), Presets.makeLegacyDefault(), Presets.makeLegacyBeautiful(),
				Presets.makeLegacyHugeBiomes(), Presets.makeLegacyLite(), Presets.makeLegacyVanillaish())) {
			var p = preset.forNewWorld().world().properties;
			assertEquals(0, p.airSections);
			assertEquals(1.0F, WorldHeight.factor(p));
		}
	}
}
