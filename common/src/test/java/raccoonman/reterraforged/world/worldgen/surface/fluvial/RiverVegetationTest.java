package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;

@Isolated
class RiverVegetationTest {
	@BeforeAll static void start() {
		TestContexts.bootstrapMinecraft();
	}

	private static Cell[] bank(int width, int sand) {
		var cells = new Cell[16 * 16];
		Arrays.setAll(cells, i -> new Cell());
		var mask = new DesertBank();
		for (int z = 0; z < 16; z++) {
			int water = z * 16 + 1;
			cells[water].fluvialLandform = FluvialLandform.CHANNEL;
			cells[water].height = 0.1F;
			cells[water].fluvialWaterLevel = 0.2F;
			for (int x = 1; x <= width; x++) {
				int i = water + sand + x;
				cells[i].fluvialReach = RiverDeposit.DESERT | RiverDeposit.SWAMP | 4;
				cells[i].fluvialGrowth = RiverGrowth.BELT;
				mask.add(i);
			}
		}
		mask.finish(cells, 16);
		return cells;
	}

	@Test void neitherANarrowLineNorTurfBehindADryBarSurvives() {
		for (int width = 1; width <= 6; width++) {
			for (int sand : new int[] {0, 1, 7}) {
				var cells = bank(width, sand);
				for (int x = 1; x <= width; x++) {
					var c = cells[8 * 16 + 1 + sand + x];
					assertEquals(sand == 0 && width >= 3, RiverDeposit.oasis(c.fluvialReach));
					assertFalse(RiverDeposit.tuft(c.fluvialReach, c.fluvialGrowth));
				}
			}
		}
	}

	@Test void evenTheDarkestSoilPatchKeepsTurfOnBothEdges() {
		var cells = bank(3, 0);
		for (int x = 2; x <= 4; x++) {
			var c = cells[8 * 16 + x];
			assertSame(x == 3 ? Blocks.DIRT : Blocks.GRASS_BLOCK, RiverCover.choose(c, false, false, false, false, 0, 0));
		}
	}

	@Test void aShelteredStandFillsInBehindTheCaneOnlyOnMarkedShelves() throws Exception {
		var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
		var chunk = new FreezeTestChunk(new ChunkPos(0, 0), plains);
		var c = new Cell();
		c.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
		c.fluvialReach = RiverDeposit.shore(0, ColumnClass.GRAIN_MUD);
		var p = new RiverPlants.Patch(0, 0, 42, null, chunk.reader(), chunk) {
			@Override Cell cell(int x, int z) { return c; }
			@Override int floor(int x, int z) { return 64; }
			@Override boolean cold(int x, int z) { return false; }
			@Override boolean quiet(int x, int y, int z) { return true; }
		};
		try (var tags = new RiverPlantsTest.Tags<>(BuiltInRegistries.BLOCK, BlockTags.DIRT, Blocks.GRASS_BLOCK)) {
			int tall = 0;
			for (int x = 1; x < 15; x++) {
				chunk.setBlockState(new BlockPos(x, 64, 8), Blocks.GRASS_BLOCK.defaultBlockState(), false);
				c.fluvialGrowth = RiverGrowth.BELT;
				RiverVegetation.shore(p, x, 8, c, 0.9, 0.6);
				assertTrue(p.state(x, 65, 8).isAir());
				c.fluvialGrowth |= RiverGrowth.BAY_GRASS;
				RiverVegetation.shore(p, x, 8, c, 0.9, 0.6);
				if (p.state(x, 65, 8).is(Blocks.TALL_GRASS)) {
					assertTrue(p.state(x, 66, 8).is(Blocks.TALL_GRASS));
					tall++;
				}
			}
			assertTrue(tall > 1);
			assertEquals(0, p.reeds);
		}
	}

	@Test void aSingleTuftAndAnOccasionalShrubHaveSupportWithoutAGreenStrip() throws Exception {
		var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
		var chunk = new FreezeTestChunk(new ChunkPos(0, 0), plains);
		var c = new Cell();
		c.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
		var p = new RiverPlants.Patch(0, 0, 42, null, chunk.reader(), chunk) {
			@Override Cell cell(int x, int z) { return c; }
			@Override int floor(int x, int z) { return 64; }
			@Override boolean cold(int x, int z) { return false; }
			@Override boolean quiet(int x, int y, int z) { return true; }
		};
		c.fluvialReach = RiverDeposit.DESERT;
		c.fluvialClass = ColumnClass.of(0, 0, ColumnClass.BAND_BANK, 0);
		c.fluvialGrowth = RiverGrowth.BELT;
		assertFalse(RiverDeposit.oasis(c.fluvialReach));
		assertNull(RiverCover.choose(c, false, true, false, false, 0, 0));
		try (var tags = new RiverPlantsTest.Tags<>(BuiltInRegistries.BLOCK, BlockTags.DIRT, Blocks.GRASS_BLOCK)) {
			for (int x : new int[] {2, 4, 6}) {
				var floor = RiverCover.choose(c, false, false, false, false, 0, 0);
				assertSame(Blocks.GRASS_BLOCK, floor);
				chunk.setBlockState(new BlockPos(x, 64, 8), floor.defaultBlockState(), false);
				RiverVegetation.tuft(p, x, 8, x == 2 ? 0.5 : 0);
			}
			assertEquals(3, p.plants);
			assertEquals(1, p.shrubs);
			assertTrue(p.state(2, 65, 8).is(Blocks.SHORT_GRASS));
			assertTrue(p.state(4, 65, 8).is(Blocks.AZALEA));
			assertTrue(p.state(6, 65, 8).is(Blocks.SHORT_GRASS));
		}
	}
}
