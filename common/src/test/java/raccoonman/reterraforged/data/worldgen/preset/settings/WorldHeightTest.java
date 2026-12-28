package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
			WorldHeight.set(world, height);
			int top = WorldHeight.get(world);
			JsonObject data = encode(preset);
			assertEquals(WorldRules.EXTRA_AIR, data.get(WorldRules.KEY).getAsInt());
			assertEquals(top > height, properties(data).has(WorldHeight.AIR_SECTIONS));
			var decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).getOrThrow().copy();
			var read = decoded.world().properties;
			assertEquals(top, WorldHeight.get(read));
			assertEquals(height, WorldHeight.ground(read));
			assertEquals((top - height) / WorldHeight.STEP, read.airSections);
			assertEquals(384, WorldHeight.reference(read));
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
	void onlyMovingTheSliderScalesHandwrittenTallTerrain() {
		var p = TestContexts.withRules(TestContexts.preset(), WorldRules.LARGE_LANDMASSES);
		p.world().properties.worldHeight = 1536;
		var data = encode(p);
		assertFalse(properties(data).has(WorldHeight.AIR_SECTIONS));
		var loaded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).getOrThrow();
		assertEquals(data.toString(), encode(loaded.copy()).toString());
		var chosen = loaded.copy().forNewWorld().world().properties;
		assertEquals(1536, WorldHeight.ground(chosen));
		assertEquals(1536, WorldHeight.get(chosen));
		WorldHeight.set(chosen, 1216);
		assertEquals(1536, chosen.heightReference);
		assertEquals(1216.0F / 1536, WorldHeight.factor(chosen));
		WorldHeight.set(chosen, 1536);
		assertEquals(0, chosen.heightReference);
		assertEquals(0, chosen.airSections);
		assertEquals(1536, WorldHeight.ground(loaded.world().properties));
	}

	@Test
	void firstDragOfAShortWorldUsesTheDensityGradientsUnits() {
		var preset = TestContexts.preset();
		preset.world().properties.worldHeight = 128;
		var world = preset.forNewWorld().world().properties;
		assertEquals(128, world.terrainScaler());
		assertEquals(0, world.heightReference);
		WorldHeight.set(world, 512);
		assertEquals(256, world.heightReference);
		assertEquals(256, world.terrainScaler());
		assertEquals(2.0F, WorldHeight.factor(world));
	}

	@Test
	void invalidSelectionsAndCorruptOrIncompatibleShapesAreRefused() {
		var p = TestContexts.preset().forNewWorld();
		var world = p.world().properties;
		WorldHeight.set(world, 1216);
		for (int top : new int[] {0, 1215, WorldHeight.MAX + WorldHeight.STEP}) {
			assertThrows(IllegalArgumentException.class, () -> WorldHeight.set(world, top));
			assertEquals(1216, WorldHeight.get(world));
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
		data.addProperty(WorldRules.KEY, WorldRules.LARGE_LANDMASSES);
		assertTrue(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, data).isError());
		world.worldDepth = -WorldHeight.MAX;
		assertThrows(IllegalArgumentException.class, () -> WorldHeight.set(world, WorldHeight.MAX));
		world.worldDepth = -DimensionType.MIN_Y;
		WorldHeight.set(world, WorldHeight.MAX);
		assertEquals(DimensionType.Y_SIZE, WorldHeight.span(world));
		world.worldDepth += WorldHeight.STEP;
		assertThrows(IllegalArgumentException.class, () -> WorldHeight.set(world, WorldHeight.MAX));
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_HEIGHT_1216", matches = ".+")
	void onlyANewWorldOfTheOwnersUnchangedPresetGainsAir() throws IOException {
		assertEquals(-1L, Files.mismatch(Path.of(System.getenv("RTF_OWNER_PRESET")), Path.of(System.getenv("RTF_HEIGHT_1216"))));
		var before = JsonParser.parseString(Files.readString(Path.of(System.getenv("RTF_OWNER_PRESET")))).getAsJsonObject();
		var after = JsonParser.parseString(Files.readString(Path.of(System.getenv("RTF_HEIGHT_1216")))).getAsJsonObject();
		var old = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, before).getOrThrow();
		var next = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, after).getOrThrow().forNewWorld();
		assertEquals(properties(before).toString(), properties(encode(old)).toString());
		assertEquals(12, properties(encode(next)).get(WorldHeight.AIR_SECTIONS).getAsInt());
		assertEquals(1024, WorldHeight.get(old.world().properties));
		assertEquals(1216, WorldHeight.get(next.world().properties));
		var initial = encode(next);
		var p = next.world().properties;
		assertEquals(1024, WorldHeight.ground(p));
		assertEquals(1744, WorldHeight.largest(p));
		WorldHeight.set(p, 1280);
		assertEquals(1504, WorldHeight.get(p));
		WorldHeight.set(p, 1536);
		assertEquals(1792, WorldHeight.get(p));
		assertEquals(1.5F, WorldHeight.factor(p));
		var reopened = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encode(next)).getOrThrow();
		assertEquals(1024, WorldHeight.reference(reopened.world().properties));
		assertEquals(1.5F, WorldHeight.factor(reopened.world().properties));
		assertEquals(1792, WorldHeight.get(reopened.world().properties));
		WorldHeight.set(p, WorldHeight.largest(p));
		assertEquals(WorldHeight.MAX, WorldHeight.get(p));
		assertThrows(IllegalArgumentException.class, () -> WorldHeight.set(p, WorldHeight.largest(p) + WorldHeight.STEP));
		WorldHeight.set(p, 512);
		assertEquals(0.5F, WorldHeight.factor(p));
		WorldHeight.set(p, 1024);
		assertEquals(initial.toString(), encode(next).toString());
		assertFalse(properties(encode(next)).has(WorldHeight.REFERENCE));
	}

	@Test
	void evenAFullyLoweredConeNeedsRoomForItsFoot() {
		var preset = TestContexts.preset();
		preset.world().properties.worldHeight = 320;
		preset.world().properties.seaLevel = 144;
		preset.terrain().mountains.verticalScale = 0.1F;
		preset.terrain().mountains.baseScale = 1.0F;
		var volcano = preset.terrain().volcano;
		volcano.weight = 1.0F;
		volcano.baseScale = 2.0F;
		volcano.verticalScale = 1.0F;
		// Base 288 plus up to 57 blocks of apron and lowlands, then 32 clear.
		assertEquals(384, WorldHeight.get(preset.forNewWorld().world().properties));
		volcano.weight = 0.0F;
		assertEquals(320, WorldHeight.get(preset.forNewWorld().world().properties));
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
