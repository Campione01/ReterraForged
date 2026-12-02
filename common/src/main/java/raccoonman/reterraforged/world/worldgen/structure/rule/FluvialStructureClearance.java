package raccoonman.reterraforged.world.worldgen.structure.rule;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;

/**
 * Keeps structure starts on nodes a fluvial overlay owns away from its channels and lakes: a start is refused when its cell, or a
 * sample of a 5 x 5 grid at 4-block spacing out to {@link #RADIUS} blocks, is a channel or a lake. Floodplains, walls and filled
 * basins are fine. The grid catches every channel at least 4 * sqrt(2) (about 5.7) blocks wide that comes within the radius at any
 * angle; narrower streams can pass between samples.
 *
 * The radius is the floor of the clearance the seam design asks for (max(8, structure radius)): a structure rule sees only the
 * start position, not the structure, so the structure's own size is not known here.
 */
final class FluvialStructureClearance {
	static final int RADIUS = 8;
	static final int STEP = 4;

	private FluvialStructureClearance() {
	}

	static boolean isClear(WorldLookup lookup, Cell start, int x, int z) {
		if (FluvialLandform.holdsWater(start.fluvialLandform)) {
			return false;
		}
		Cell sample = new Cell();
		for (int dz = -RADIUS; dz <= RADIUS; dz += STEP) {
			for (int dx = -RADIUS; dx <= RADIUS; dx += STEP) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				lookup.applyCell(sample.reset(), x + dx, z + dz, false);
				if (FluvialLandform.holdsWater(sample.fluvialLandform)) {
					return false;
				}
			}
		}
		return true;
	}
}
