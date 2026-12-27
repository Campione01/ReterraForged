package raccoonman.reterraforged.world.worldgen.feature;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** What {@link DecorateSnowFeature} asks and does in a column, for tests of other packages. */
public final class DecorateSnowTestAccess {
	private DecorateSnowTestAccess() {
	}

	public static boolean slides(ErodeFeature.Config config, Noise random, Cell cell, int blockX, int blockZ) {
		return SnowErosion.slides(config, random, cell, blockX, blockZ);
	}

	public static void erodeSnow(ChunkAccess chunk, BlockPos.MutableBlockPos pos) {
		DecorateSnowFeature.erodeSnow(chunk, pos);
	}

	public static void raise(GeneratorContext context, ChunkAccess chunk) {
		SnowLayers.raise(context, null, chunk);
	}
}
