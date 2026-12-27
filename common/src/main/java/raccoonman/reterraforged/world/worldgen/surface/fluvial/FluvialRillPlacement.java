package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

/** Opens the exact block column before the surface rules dress the terrain and water. */
final class FluvialRillPlacement {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private FluvialRillPlacement() {}

	static void reportBlockedWater(int x, int y, int z) {
		LOGGER.warn("REALISTIC rill water at {}, {}, {} encounters bedrock", x, y, z);
	}

	static void openGully(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int x, int z, int bed, int ground, BlockState stone) {
		int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
		// Preserve raised foundations and any column with other blocks in the cut.
		if (top <= bed || top > ground || chunk.isOutsideBuildHeight(bed)) return;
		for (int y = top; y > bed; y--) {
			if (chunk.getBlockState(pos.set(x, y, z)) != stone) return;
		}
		for (int y = top; y > bed; y--) {
			chunk.setBlockState(pos.set(x, y, z), Blocks.AIR.defaultBlockState(), false);
		}
	}

	static boolean open(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int x, int z, int bed, int top, BlockState stone) {
		if (chunk.isOutsideBuildHeight(bed) || chunk.isOutsideBuildHeight(top)) {
			LOGGER.warn("REALISTIC rill at {}, {} extends outside build height from {} to {}", x, z, bed, top);
			if (top < chunk.getMinBuildHeight() || bed >= chunk.getMaxBuildHeight() - 1) {
				return false;
			}
		}
		// Coarse density interpolation can leave a roof above a narrow channel. Open its own column only.
		int highest = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
		boolean changed = false;
		BlockState air = Blocks.AIR.defaultBlockState();
		for (int y = highest; y > top; y--) {
			BlockState state = chunk.getBlockState(pos.set(x, y, z));
			if (state.is(Blocks.BEDROCK)) {
				LOGGER.warn("REALISTIC rill at {}, {} encounters bedrock above its water at {}", x, z, y);
			} else if (!state.isAir()) {
				chunk.setBlockState(pos, air, false);
				changed = true;
			}
		}
		// The noise stage can also leave a dip below the cut. Close the bed down to the first solid block.
		for (int y = bed; y >= chunk.getMinBuildHeight(); y--) {
			if (chunk.getBlockState(pos.set(x, y, z)).blocksMotion()) {
				break;
			}
			chunk.setBlockState(pos, stone, false);
			changed = true;
		}
		return changed;
	}
}
