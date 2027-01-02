package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/**
 * Water graded to the sea meets the sea's top block (the preset's sea level minus one) at every terrain height, also where the
 * sea's level in blocks is computed a few millionths below the whole number (terrain heights that are not powers of two). The
 * level reaches the cell as the overlay composes it: the stored level in blocks divided by the context's Levels.worldHeight.
 * The context's terrain height is the preset's world height capped at 256 (WorldSettings.Properties.terrainScaler), so worlds
 * taller than 256 are the 256 case; the heights below are the distinct terrain heights tested. Only levels within the sea tolerance
 * snap to the sea's top block: a level a hundredth of a block below the sea keeps the floor rule (one block lower).
 */
class WaterSurfaceResolverTest {
	static final int[] TERRAIN_HEIGHTS = { 112, 128, 176, 200, 240, 256 };

	static Cell channel(Levels levels, double waterBlocks) {
		Cell cell = new Cell();
		FluvialMarks.channel(cell, 10.0F);
		cell.height = (float) ((waterBlocks - 3.0) / levels.worldHeight);
		cell.fluvialWaterLevel = (float) (waterBlocks / levels.worldHeight);
		return cell;
	}

	@Test
	void aStoredCrossingKeepsBothProductsAndTheOneDeepBedOnEveryScale() {
		for (int units = WorldHeight.MIN; units <= WorldHeight.MAX; units += WorldHeight.STEP) {
			for (int y = -64; y <= units; y++) {
				crossing(Math.nextDown((float) y), units);
				crossing(y, units);
				crossing(Math.nextUp((float) y), units);
			}
		}
		// The chord reaches the rounding boundary halfway between two stored floats.
		crossing(99 - 0.5 * Math.ulp(99F), 208);
	}

	private static void crossing(double water, int units) {
		int top = (int) Math.floor((float) water);
		float level = WaterSurfaceResolver.encodedWater(water, units, true);
		float bed = WaterSurfaceResolver.encodedBed(water - 1, water, units, true);
		assertEquals(top, (int) Math.floor(level * (double) units), () -> "double at " + water + " / " + units);
		assertEquals(top, (int) Math.floor(level * units), () -> "float at " + water + " / " + units);
		assertEquals(top - 1, (int) (bed * units), () -> "bed at " + water + " / " + units);
	}

	@Test
	void preparedRillUsesExactSignedBedsAndWaterWithoutFloatConversion() {
		for (int height : TERRAIN_HEIGHTS) {
			Levels levels = new Levels(height, 63);
			for (int top : new int[] {-31, 0, 97}) {
				Cell cell = new Cell();
				cell.height = levels.scale(top + 2);
				FluvialMarks.rill(cell, new RillPlan.Column(-1, -17, top - 1, top), levels.scale(top));
				assertEquals(top - 1, WaterSurfaceResolver.floorY(cell, levels), "terrain height " + height + ", water top " + top);
				assertEquals(top, WaterSurfaceResolver.surfaceY(cell, levels), "terrain height " + height + ", water top " + top);
			}
		}
	}

	@Test
	void waterAtTheSeasLevelTopsOutAtTheSeasTopBlock() {
		for (int seaLevel : new int[] { 63, 64 }) {
			for (int height : TERRAIN_HEIGHTS) {
				// The context's Levels, as GeneratorContext builds them.
				Levels levels = new Levels(height, seaLevel);
				double sea = FluvialRepository.Identity.seaLevelBlocks(levels);
				Cell cell = channel(levels, sea);
				assertEquals(FluvialLandform.CHANNEL, cell.fluvialLandform);
				assertEquals(seaLevel - 1, WaterSurfaceResolver.surfaceY(cell, levels), "terrain height " + height + ", sea level " + seaLevel + " (" + sea + " blocks)");
			}
		}
	}

	@Test
	void levelsAwayFromTheSeaKeepTheFloorRule() {
		for (int height : TERRAIN_HEIGHTS) {
			Levels levels = new Levels(height, 63);
			assertEquals(70, WaterSurfaceResolver.surfaceY(channel(levels, 70.9), levels), "terrain height " + height);
			assertEquals(70, WaterSurfaceResolver.surfaceY(channel(levels, 70.4), levels), "terrain height " + height);
			assertEquals(62, WaterSurfaceResolver.surfaceY(channel(levels, 62.5), levels), "terrain height " + height);
		}
	}

	// Just below the sea: a level 0.01 block under the sea's level in blocks S is outside the tolerance and tops out at S - 1, one
	// block under the sea's top block; 0.0002 under it is inside and takes the sea's top block.
	@Test
	void levelsJustBelowTheSeaSnapOnlyWithinTheTolerance() {
		for (int seaLevel : new int[] { 63, 64 }) {
			for (int height : TERRAIN_HEIGHTS) {
				Levels levels = new Levels(height, seaLevel);
				double sea = FluvialRepository.Identity.seaLevelBlocks(levels);
				String where = "terrain height " + height + ", sea level " + seaLevel;
				assertEquals(seaLevel - 2, WaterSurfaceResolver.surfaceY(channel(levels, sea - 0.01), levels), where + ", 0.01 below");
				assertEquals(seaLevel - 1, WaterSurfaceResolver.surfaceY(channel(levels, sea - 0.0002), levels), where + ", 0.0002 below");
				assertEquals(seaLevel - 2, WaterSurfaceResolver.topBlock((float) ((sea - 0.01) / levels.worldHeight), levels), where + ", top block 0.01 below");
			}
		}
	}
}
