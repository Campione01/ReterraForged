package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * An independent check that placed water is a fixed point of the game's fluid rules (FlowingFluid of 1.21.1), written from the
 * game's code and not from {@link FluvialWaterSettler}: for every water block, a fluid tick keeps its level (a source stays; any
 * other block becomes a source between two sources over something solid or a source, falling water under water, else the largest
 * horizontal neighbour amount minus one), it has no open space below it, it has no open space beside it when it spreads sideways
 * (a source, or a block standing on something solid), and it is not an exposed source where the game freezes. Every open block of
 * the column is checked from its side too: water above it or a neighbour that spreads sideways into it is reported, so water running
 * into a planned-dry cell is seen when only the dry cell's column is checked (water across a chunk border). Both sides report the
 * same text, so a caller that checks both columns collects the problems in a set.
 */
final class FluidFixedPoint {
	@FunctionalInterface
	interface World {
		/** The block at a position, or null where the world is not built (checks that would read it are skipped). */
		BlockState at(int x, int y, int z);
	}

	private FluidFixedPoint() {
	}

	static boolean water(BlockState state) {
		return state != null && state.is(Blocks.WATER);
	}

	static int level(BlockState state) {
		return state.getValue(LiquidBlock.LEVEL);
	}

	static int amount(BlockState state) {
		if (!water(state)) {
			return 0;
		}
		int level = level(state);
		return level == 0 || level >= 8 ? 8 : 8 - level;
	}

	static boolean open(BlockState state) {
		return state != null && state.isAir();
	}

	static boolean solid(BlockState state) {
		return state != null && !state.isAir() && state.getFluidState().isEmpty();
	}

	static String describe(BlockState state) {
		return state == null ? "?" : water(state) ? "w" + level(state) : state.isAir() ? "air" : state.getBlock().toString().replace("Block{minecraft:", "").replace("}", "");
	}

	static final int[][] SIDES = { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };

	/** Whether water spreads sideways from a block with this block below it (FlowingFluid.spread). */
	static boolean spreadsSideways(BlockState state, BlockState below) {
		int level = level(state);
		return (level == 0 || solid(below)) && (level == 0 || level >= 8 || 8 - level - 1 > 0);
	}

	static String fallsInto(int x, int y, int z) {
		return "falls into open space below " + x + "," + y + "," + z;
	}

	static String spreadsInto(int x, int y, int z, int tx, int tz) {
		return "spreads sideways from " + x + "," + y + "," + z + " into open space at " + tx + "," + y + "," + tz;
	}

	/** Every violation at the water blocks of the column (x, z) between y0 and y1, and every flow into its open blocks there. */
	static List<String> check(World world, int x, int z, int y0, int y1, FluvialWaterPlanner.Freezer freezer) {
		List<String> problems = new ArrayList<>();
		for (int y = y0; y <= y1; y++) {
			BlockState state = world.at(x, y, z);
			if (open(state)) {
				if (water(world.at(x, y + 1, z))) {
					problems.add(fallsInto(x, y + 1, z));
				}
				for (int[] side : SIDES) {
					int nx = x + side[0], nz = z + side[1];
					BlockState neighbour = world.at(nx, y, nz);
					BlockState under = water(neighbour) ? world.at(nx, y - 1, nz) : null;
					if (under != null && spreadsSideways(neighbour, under)) {
						problems.add(spreadsInto(nx, y, nz, x, z));
					}
				}
				continue;
			}
			if (!water(state)) {
				continue;
			}
			String where = x + "," + y + "," + z;
			BlockState below = world.at(x, y - 1, z), above = world.at(x, y + 1, z);
			BlockState[] side = new BlockState[4];
			boolean known = below != null && above != null;
			for (int k = 0; k < 4; k++) {
				side[k] = world.at(x + SIDES[k][0], y, z + SIDES[k][1]);
				known &= side[k] != null;
			}
			if (!known) {
				continue;
			}
			int level = level(state);
			if (level != 0) {
				int sources = 0, amount = 0;
				for (BlockState s : side) {
					if (water(s) && level(s) == 0) {
						sources++;
					}
					amount = Math.max(amount, amount(s));
				}
				int expected;
				if (sources >= 2 && (solid(below) || water(below) && level(below) == 0)) {
					expected = 0;
				} else if (water(above)) {
					expected = 8;
				} else {
					expected = amount - 1 <= 0 ? -1 : 8 - (amount - 1);
				}
				if (expected != level) {
					problems.add("level " + level + " becomes " + (expected < 0 ? "air" : "level " + expected) + " at " + where + " (sides " + describe(side[0]) + " "
						+ describe(side[1]) + " " + describe(side[2]) + " " + describe(side[3]) + ", below " + describe(below) + ", above " + describe(above) + ")");
				}
			}
			if (open(below)) {
				problems.add(fallsInto(x, y, z));
			}
			if (spreadsSideways(state, below)) {
				for (int k = 0; k < 4; k++) {
					if (open(side[k])) {
						problems.add(spreadsInto(x, y, z, x + SIDES[k][0], z + SIDES[k][1]));
					}
				}
			}
			if (level == 0 && open(above) && freezer.freezes(x, y, z)) {
				problems.add("an exposed source the game freezes at " + where);
			}
		}
		return problems;
	}
}
