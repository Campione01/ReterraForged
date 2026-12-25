package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

/**
 * Reads the water of one column from the fluvial overlay's result in a cell. Only that result makes water here: a column holds
 * water when the overlay classed it CHANNEL or LAKE and its water level lies above its floor. riverMask, legacy rivers and the
 * sea level play no part.
 */
public final class WaterSurfaceResolver {
	/** The surface of a column without fluvial water. */
	public static final int NO_WATER = Integer.MIN_VALUE;
	/** Blocks within which a water level counts as the sea's level. */
	static final double SEA_TOLERANCE = 1.0E-3;

	private WaterSurfaceResolver() {
	}

	/** The top solid block the noise stage builds for the cell's height. */
	public static int floorY(Cell cell, Levels levels) {
		return levels.scale(cell.height);
	}

	/** The top water block of a water level (height units), whatever the bed: the floor rule with the sea snap of surfaceY. */
	public static int topBlock(float waterLevel, Levels levels) {
		double level = waterLevel * (double) levels.worldHeight;
		return Math.abs(level - levels.water * levels.worldHeight) < SEA_TOLERANCE ? levels.waterY : (int) Math.floor(level);
	}

	/**
	 * The top water block of the column, or {@link #NO_WATER}. A water level W (in blocks) covers the blocks y <= floor(W), as the sea
	 * does: its level in blocks is Levels.water x worldHeight (62 for sea level 63) and its top water block is y 62. A river graded to
	 * the sea's level therefore meets the sea at the sea's own top block. Terrain follows the same rule: the noise stage quantises a
	 * height H to (int) H + 1 (ClampToNearestUnit) and its density changes sign 0.48 below that, so H tops out at block (int) H, also
	 * where H is a whole number.
	 *
	 * The sea's level in blocks is computed in float (Levels.water x worldHeight) and lands a few millionths below the whole number
	 * for terrain heights that are not powers of two (61.999996 at 112 for sea level 63); a water level that close to it takes the
	 * preset's own sea top block (Levels.waterY), so water graded to the sea still meets the sea's top block.
	 */
	public static int surfaceY(Cell cell, Levels levels) {
		if (!FluvialLandform.holdsWater(cell.fluvialLandform) || cell.fluvialWaterLevel <= 0.0F) {
			return NO_WATER;
		}
		int surface = topBlock(cell.fluvialWaterLevel, levels);
		return surface > floorY(cell, levels) ? surface : NO_WATER;
	}
}
