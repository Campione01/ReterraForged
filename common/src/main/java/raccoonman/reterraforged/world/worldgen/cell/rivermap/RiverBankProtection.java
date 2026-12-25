package raccoonman.reterraforged.world.worldgen.cell.rivermap;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;

/** Shared classification for legacy river/lake valleys and their dry surface banks. */
public final class RiverBankProtection {
	private RiverBankProtection() {
	}

	/** Whether a cell is part of an ordinary river, lake, wetland, or its carved valley. */
	public static boolean isLegacyWaterOrValley(Cell cell) {
		return cell.riverMask < 1.0F || cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland();
	}

	/** Whether a cell is a dry bank instead of the water-bearing river/lake channel itself. */
	public static boolean isBank(Cell cell) {
		if (cell.fluvialLandform == FluvialLandform.BANK || cell.fluvialLandform == FluvialLandform.WALL) {
			return true;
		}
		return cell.riverMask < 1.0F && !cell.terrain.isRiver() && !cell.terrain.isLake() && !cell.terrain.isWetland();
	}

	/** Returns the soil/grass band for an ordinary dry river or lake bank, or null outside it. */
	public static BlockState bankSurfaceMaterial(boolean bank, int y, int surfaceY) {
		if (!bank || y > surfaceY || y < surfaceY - 4) {
			return null;
		}
		return y == surfaceY ? Blocks.GRASS_BLOCK.defaultBlockState() : Blocks.DIRT.defaultBlockState();
	}
}
