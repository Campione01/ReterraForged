package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;

class PresetAquiferFluidPickerTest {

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void matchingIncludesThePresetFloorAndCombinedHeight() {
		WorldSettings.Properties properties = Presets.makeRTFDefault().world().properties;
		assertTrue(PresetAquiferFluidPicker.matches(properties,
			NoiseSettings.create(-properties.worldDepth, properties.worldDepth + properties.worldHeight, 1, 2),
			properties.seaLevel));
		assertFalse(PresetAquiferFluidPicker.matches(properties,
			NoiseSettings.create(-properties.worldDepth, properties.worldHeight, 1, 2), properties.seaLevel),
			"a height-only match must not accept a different generation floor");
		assertFalse(PresetAquiferFluidPicker.matches(properties,
			NoiseSettings.create(-properties.worldDepth - 16, properties.worldDepth + properties.worldHeight + 16, 1, 2),
			properties.seaLevel), "another dimension's expanded noise settings must keep its original picker");
	}

	@Test
	void raisedLavaRetainsLandLevelButNotUnderOceanOrRealisticWater() {
		WorldSettings world = Presets.makeRTFDefault().world();
		world.properties.worldDepth = world.properties.worldHeight = 1024;
		world.properties.oceanDepth = 900;
		world.properties.lavaLevel = 100;
		world.controlPoints.shallowOcean = 0.25F;
		world.controlPoints.coast = 0.75F;
		int[] samples = {0};
		Aquifer.FluidPicker picker = PresetAquiferFluidPicker.create(world, Blocks.WATER.defaultBlockState(), (x, z, cell) -> {
			samples[0]++;
			cell.height = 0.25F;
			cell.continentEdge = x == 0 ? 0.25F : x == 1 ? 0.5F : 1;
			if (x == 3) cell.fluvialLandform = FluvialLandform.CHANNEL;
			if (x == 4) cell.fluvialLandform = FluvialLandform.LAKE;
			if (x == 5) cell.height = -0.5F;
		});
		assertBoundary(picker, 0, -842);
		assertEquals(1, samples[0], "same column reuses the terrain sample");
		assertBoundary(picker, 1, -371);
		assertEquals(Blocks.LAVA.defaultBlockState(), picker.computeFluid(2, 62, 0).at(62));
		assertEquals(Blocks.AIR.defaultBlockState(), picker.computeFluid(2, 63, 0).at(63));
		assertBoundary(picker, 3, -842);
		assertBoundary(picker, 4, -842);
		assertBoundary(picker, 5, -133);
	}

	@Test
	void ordinaryLavaNeedsNoTerrainLookup() {
		var world = Presets.makeRTFDefault().world();
		var picker = PresetAquiferFluidPicker.create(world, Blocks.WATER.defaultBlockState(), (x, z, cell) -> {
			throw new AssertionError("unexpected lookup");
		});
		assertBoundary(picker, 0, world.properties.lavaLevel);
	}

	private static void assertBoundary(Aquifer.FluidPicker picker, int x, int boundary) {
		assertEquals(Blocks.LAVA.defaultBlockState(), picker.computeFluid(x, boundary - 1, 0).at(boundary - 1));
		assertEquals(Blocks.WATER.defaultBlockState(), picker.computeFluid(x, boundary, 0).at(boundary));
	}
}
