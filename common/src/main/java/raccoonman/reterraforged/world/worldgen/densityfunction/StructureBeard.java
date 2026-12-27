package raccoonman.reterraforged.world.worldgen.densityfunction;

import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.compat.beard.BeardReach;

/**
 * The game's beardifier, which knows how high its structures reach. Its kernel and its bury distance both end
 * {@link Beardifier#BEARD_KERNEL_RADIUS} blocks above the box or the ground level of a piece, and above the ground level of a junction.
 */
public interface StructureBeard {
	/** The lowest block from which on the game's own formula gives 0 in every column, or the smallest int without any structure. */
	int reterraforged$endY();

	/** First height with no positive contribution. A beard of unknown reach needs the full scan. */
	static int endOf(DensityFunction beard, int topY) {
		return endOf(beard, Integer.MIN_VALUE + 1, topY);
	}

	private static int endOf(DensityFunction beard, int minY, int topY) {
		return beard.getClass() == Beardifier.class && beard instanceof StructureBeard structures
			? BeardReach.endOf(structures, minY, topY) : topY;
	}

	static int endOf(DensityFunction beard, MutableFunctionContext at, int minX, int minZ, int minY, int topY) {
		int end = endOf(beard, minY, topY);
		return end == topY ? topY : BeardReach.checkedEnd(beard, at, minX, minZ, end, topY);
	}
}
