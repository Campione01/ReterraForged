package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.NoiseSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

class PresetAquiferFluidPickerTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void onlyRaisedLavaInANewMatchingWorldUsesTheColumnPicker() {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT);
		var props = preset.world().properties;
		assertFalse(PresetAquiferFluidPicker.needed(preset));
		props.lavaLevel = props.seaLevel - props.oceanDepth - 5;
		assertFalse(PresetAquiferFluidPicker.needed(preset));
		props.lavaLevel++;
		assertTrue(PresetAquiferFluidPicker.needed(preset));
		assertFalse(PresetAquiferFluidPicker.needed(TestContexts.withRules(preset, WorldRules.STRUCTURE_PLACES - 1)));
		var shape = NoiseSettings.create(-props.worldDepth, props.worldDepth + props.worldHeight, 1, 2);
		assertTrue(PresetAquiferFluidPicker.matches(props, shape, props.seaLevel));
		assertFalse(PresetAquiferFluidPicker.matches(props, shape, props.seaLevel + 1));
		assertFalse(PresetAquiferFluidPicker.matches(props, NoiseSettings.create(-props.worldDepth, props.worldHeight, 1, 2), props.seaLevel));
		props.oceanDepth = 1000;
		assertEquals(props.seaLevel + props.worldDepth - 10, props.effectiveOceanDepth());
		assertEquals(-props.worldDepth + 5, props.effectiveLavaLevel());
	}

	@Test
	void lavaRisesAcrossTheCoastButLeavesFiveBlocksUnderTheLocalBed() {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT);
		var world = preset.world();
		world.properties.worldDepth = world.properties.worldHeight = 1024;
		world.properties.oceanDepth = 900;
		world.properties.lavaLevel = 100;
		world.controlPoints.shallowOcean = 0.25F;
		world.controlPoints.coast = 0.75F;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0, 3, 1, 2, null);
		try {
			var picker = new PresetAquiferFluidPicker(context, Blocks.WATER.defaultBlockState());
			Cell cell = new Cell();
			cell.height = 0.5F;
			cell.continentEdge = 0.25F;
			assertEquals(-842, picker.lavaLevel(cell));
			cell.continentEdge = 0.5F;
			assertEquals(-371, picker.lavaLevel(cell));
			cell.continentEdge = 1;
			assertEquals(100, picker.lavaLevel(cell));
			cell.height = -0.5F;
			assertEquals(-133, picker.lavaLevel(cell));
			for (byte form : new byte[] {FluvialLandform.CHANNEL, FluvialLandform.LAKE, FluvialLandform.SEA}) {
				cell.fluvialLandform = form;
				assertEquals(-842, picker.lavaLevel(cell));
			}
			cell.fluvialLandform = FluvialLandform.NONE;
			cell.terrain = TerrainType.RIVER;
			cell.height = context.levels.scale(-900);
			assertEquals(-905, picker.lavaLevel(cell));
		} finally {
			context.close();
		}
	}

	@Test
	void aMissingNeighbourUsesTheSameFilteredBedAsAResidentTile() {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT);
		preset.world().properties.lavaLevel = 40;
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
		try {
			context.cache.provideAtChunk(0, 0);
			assertNull(context.cache.provideAtChunkIfPresent(-1, 0));
			var cold = new PresetAquiferFluidPicker(context, Blocks.WATER.defaultBlockState());
			var status = cold.computeFluid(-1, Integer.MIN_VALUE, 0);
			var neighbour = context.cache.provideAtChunkIfPresent(-1, 0);
			assertNotNull(neighbour);
			var warm = new PresetAquiferFluidPicker(context, Blocks.WATER.defaultBlockState());
			int boundary = warm.lavaLevel(neighbour.lookup(-1, 0));
			assertEquals(Blocks.LAVA.defaultBlockState(), status.at(boundary - 1));
			assertEquals(Blocks.AIR.defaultBlockState(), status.at(boundary));
			assertEquals(Blocks.LAVA.defaultBlockState(), warm.computeFluid(-1, boundary - 1, 0).at(boundary - 1));
			assertEquals(Blocks.WATER.defaultBlockState(), cold.computeFluid(-1, boundary, 0).at(boundary));
			assertEquals(Blocks.WATER.defaultBlockState(), warm.computeFluid(-1, boundary, 0).at(boundary));
		} finally {
			context.close();
		}
	}
}
