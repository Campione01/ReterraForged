package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;

class WorldHeightSettingsTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void oceanDepthLeavesTenBlocksAtBothEndsWherePossible() {
		WorldSettings.Properties properties = Presets.makeRTFDefault().world().properties.copy();
		assertEquals(10, properties.minimumOceanDepth());
		assertEquals(117, properties.maximumOceanDepth());
		properties.oceanDepth = 1;
		var json = WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).getOrThrow().getAsJsonObject();
		assertEquals(10, json.get("oceanDepth").getAsInt());
		assertEquals(1, properties.oceanDepth);
		json.addProperty("oceanDepth", 0);
		assertEquals(10, WorldSettings.Properties.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().oceanDepth);

		properties.worldDepth = 1024;
		properties.seaLevel = 255;
		assertEquals(1269, properties.maximumOceanDepth());
		properties.worldDepth = 16;
		properties.seaLevel = 0;
		assertEquals(6, properties.minimumOceanDepth());
		assertEquals(6, properties.effectiveOceanDepth());
		assertEquals(6, properties.maximumOceanDepth());

		properties.worldDepth = 8;
		properties.seaLevel = -20;
		assertEquals(0, properties.maximumOceanDepth(), "a sea level below the floor has no legal ocean depth");
	}

	@Test
	void codecRejectsOceanDepthBelowZeroOrBelowTheDimensionFloor() {
		WorldSettings.Properties properties = Presets.makeRTFDefault().world().properties.copy();
		int maximum = properties.maximumOceanDepth();
		properties.oceanDepth = maximum + 1;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent(),
			"encoding must not publish an ocean floor below the dimension floor");

		properties.oceanDepth = -1;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent());
	}

	@Test
	void codecRejectsInvalidDimensionFloorCeilingAndSeaLevel() {
		WorldSettings.Properties properties = Presets.makeRTFDefault().world().properties.copy();

		properties.worldDepth = -16;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent(), "negative depth");

		properties = Presets.makeRTFDefault().world().properties.copy();
		properties.worldDepth = 65;
		properties.worldHeight = 383;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent(), "unaligned dimension floor");

		properties = Presets.makeRTFDefault().world().properties.copy();
		properties.worldHeight = 0;
		properties.seaLevel = 0;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent(), "empty world height");

		properties = Presets.makeRTFDefault().world().properties.copy();
		properties.worldDepth = 2048;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent(), "dimension floor below the Minecraft limit");

		properties = Presets.makeRTFDefault().world().properties.copy();
		properties.worldHeight = 2048;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent(), "dimension ceiling above the Minecraft limit");

		properties = Presets.makeRTFDefault().world().properties.copy();
		properties.seaLevel = properties.worldHeight + 1;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent(), "sea above dimension ceiling");

		properties = Presets.makeRTFDefault().world().properties.copy();
		properties.seaLevel = -properties.worldDepth - 1;
		assertTrue(WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, properties).error().isPresent(), "sea below dimension floor");
	}

	@Test
	void decodedSettingsRejectAnOceanDepthThatExceedsTheCurrentWorldBounds() {
		WorldSettings.Properties valid = Presets.makeRTFDefault().world().properties.copy();
		var json = WorldSettings.Properties.CODEC.encodeStart(JsonOps.INSTANCE, valid).getOrThrow().getAsJsonObject();
		json.addProperty("oceanDepth", valid.maximumOceanDepth() + 1);
		assertTrue(WorldSettings.Properties.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
	}

	@Test
	void runtimeEffectiveOceanDepthClampsDirectlyConstructedSettings() {
		WorldSettings.Properties properties = Presets.makeRTFDefault().world().properties.copy();
		properties.oceanDepth = properties.maximumOceanDepth() + 100;
		assertEquals(properties.maximumOceanDepth(), properties.effectiveOceanDepth());
		properties.oceanDepth = properties.maximumOceanDepth();
		properties.lavaLevel = Integer.MAX_VALUE;
		assertEquals(-properties.worldDepth + 5, properties.effectiveLavaLevel());

		properties.oceanDepth = 0;
		assertEquals(properties.seaLevel - 15, properties.effectiveLavaLevel());
	}
}
