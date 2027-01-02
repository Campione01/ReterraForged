package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;

/**
 * Reads the water of one column from the fluvial overlay's result in a cell. Only that result makes water here: a column holds
 * water when the overlay classed it CHANNEL, LAKE or RILL and its water level lies above its floor.
 */
public final class WaterSurfaceResolver {
	/** The surface of a column without fluvial water. */
	public static final int NO_WATER = Integer.MIN_VALUE;
	/** Blocks within which a water level counts as the sea's level. */
	static final double SEA_TOLERANCE = 1.0E-3;
	// The packed cell carries no producer number. Only dry bars can use this bit for trees.
	private static final int SIGNED_WATER = RiverDeposit.WOODED;

	private WaterSurfaceResolver() {
	}

	/** The top solid block of the effective surface, with the exact authored bed for a narrow rill. */
	public static int floorY(Cell cell, Levels levels) {
		return cell.fluvialRill == null ? levels.scale(cell.height) : cell.fluvialRill.bedY();
	}

	/** Use the noise stage's float multiplication and truncation before publishing an exact block. */
	public static float encodedFloor(float preferred, int top, int units) {
		if (units <= 0) return Float.NaN;
		if (Float.isFinite(preferred) && (int) (preferred * units) == top) return preferred;
		float inside = (float) ((top + (top < 0 ? -0.5 : 0.5)) / units);
		return (int) (inside * units) == top ? inside : Float.NaN;
	}

	/** Effective terrain height for consumers that work in normalized units, after the narrow rill cut. */
	public static float floorHeight(Cell cell, Levels levels) {
		return cell.fluvialRill == null ? cell.height : levels.scale(cell.fluvialRill.bedY());
	}

	/**
	 * Preserve the stored level's block when publishing a normalized float. The surface multiplies back in double,
	 * while banks and biome heights multiply in float. On older land the rounded quotient itself is part of the terrain.
	 */
	public static float encodedWater(double blocks, int units, boolean graded) {
		float level = (float) (blocks / units);
		if (!graded) return level;
		// RiverSteps places the crossing halfway between the two adjacent stored floats.
		double top = Math.floor((float) blocks);
		// A chord can round across a boundary before division. One adjacent quotient need not clear it.
		while (level * (double) units < top || level * units < top) level = Math.nextUp(level);
		while (Math.floor(level * (double) units) > top || Math.floor(level * units) > top) level = Math.nextDown(level);
		return level;
	}

	public static int storedTop(double blocks, Levels levels, boolean graded) {
		return topBlock(encodedWater(blocks, levels.worldHeight, graded), levels);
	}

	/** Tile readers have the scale but no sea datum. Publish the sea's own block before handing them the cell. */
	public static float encodedWater(double blocks, int units, boolean graded, double sea) {
		float level = encodedWater(blocks, units, graded);
		return graded && atSea(level, units, sea) ? encodedWater(Math.round(sea), units, true) : level;
	}

	/** Publish a wet column after its reach has been assigned. Older land treats nonpositive levels as absent. */
	public static void publishWater(Cell cell, double blocks, int units, boolean graded, double sea) {
		cell.fluvialWaterLevel = encodedWater(blocks, units, graded, sea);
		markSignedWater(cell, graded);
	}

	/** Only wet columns of a new reader can supply water at or below zero. */
	public static void markSignedWater(Cell cell, boolean graded) {
		if (graded && cell.fluvialWaterLevel <= 0) cell.fluvialReach |= SIGNED_WATER;
	}

	public static boolean hasPublishedLevel(Cell cell) {
		return Float.isFinite(cell.fluvialWaterLevel) && (cell.fluvialWaterLevel > 0 || (cell.fluvialReach & SIGNED_WATER) != 0);
	}

	/** On signed levels the truncation used by older tiles would pick the block above the water. */
	public static int publishedTop(Cell cell, int units) {
		float level = cell.fluvialWaterLevel;
		if (level <= 0 && (cell.fluvialReach & SIGNED_WATER) != 0) {
			return cell.fluvialRill != null ? cell.fluvialRill.waterY() : (int) Math.floor(level * (double) units);
		}
		return (int) (level * units);
	}

	/** A one-deep bed crosses with its water. Below zero terrain truncation would lift the bed into the water. */
	public static int bedBlock(double bed, double water, int terrainTop) {
		if (bed == water - 1) return (int) Math.floor((float) water) - 1;
		return water <= 0 ? (int) Math.floor(bed) : terrainTop;
	}

	public static float encodedBed(double bed, double water, int units, boolean graded) {
		float height = (float) (bed / units);
		if (!graded) return height;
		int terrainTop = (int) (height * units);
		int top = bedBlock(bed, water, terrainTop);
		return top == terrainTop ? height : encodedFloor(height, top, units);
	}

	/** The top water block of a water level (height units), whatever the bed: the floor rule with the sea snap of surfaceY. */
	public static int topBlock(float waterLevel, Levels levels) {
		return atSea(waterLevel, levels.worldHeight, levels.water * levels.worldHeight)
			? levels.waterY : (int) Math.floor(waterLevel * (double) levels.worldHeight);
	}

	private static boolean atSea(float level, int units, double sea) {
		return Math.abs(level * (double) units - sea) < SEA_TOLERANCE;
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
		if (cell.fluvialRill != null) {
			return cell.fluvialRill.waterY();
		}
		var exact = cell.fluvialBlock;
		if (exact != null && exact.overridesPlacement() && exact.solidTopY() == floorY(cell, levels)) {
			return FluvialLandform.holdsWater(cell.fluvialLandform) ? exact.waterTopY() : NO_WATER;
		}
		if (!FluvialLandform.holdsWater(cell.fluvialLandform) || !hasPublishedLevel(cell)) {
			return NO_WATER;
		}
		int surface = topBlock(cell.fluvialWaterLevel, levels);
		return surface > floorY(cell, levels) ? surface : NO_WATER;
	}
}
