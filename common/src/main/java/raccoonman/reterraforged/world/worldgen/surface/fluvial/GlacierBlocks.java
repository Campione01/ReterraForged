package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;

/** Columns between the filtered bed and the stored top. A bridge is a second, short interval above the crack. */
public final class GlacierBlocks {
	private GlacierBlocks() {}

	public static BlockState top(long ice) {
		return switch (GlacierIce.cover(ice)) {
			case GlacierIce.SNOW -> Blocks.SNOW_BLOCK.defaultBlockState();
			case GlacierIce.BLUE -> Blocks.BLUE_ICE.defaultBlockState();
			case GlacierIce.GRAVEL -> Blocks.GRAVEL.defaultBlockState();
			case GlacierIce.ANDESITE -> Blocks.ANDESITE.defaultBlockState();
			case GlacierIce.GRIT -> Blocks.TUFF.defaultBlockState();
			default -> Blocks.PACKED_ICE.defaultBlockState();
		};
	}

	/** Whether a top block is debris or the blue ice of a crack, which a layer of snow would hide. The game lays none on packed ice. */
	public static boolean showsThroughSnow(BlockState top) {
		return top.is(Blocks.BLUE_ICE) || top.is(Blocks.GRAVEL) || top.is(Blocks.ANDESITE) || top.is(Blocks.TUFF);
	}

	/** The same of a column of {@code FluvialOverlay.glacier}, false for 0. */
	public static boolean showsThroughSnow(long ice) {
		return ice != 0 && showsThroughSnow(top(ice));
	}

	static BlockState layer(long ice, int y, double tilt, double lens) {
		int depth = GlacierIce.roof(ice) - y;
		if (depth == 0) return top(ice);
		if (y < GlacierIce.base(ice)) return Blocks.AIR.defaultBlockState();
		if (GlacierIce.has(ice, GlacierIce.BRIDGE)) {
			if (depth < GlacierIce.CAP_BLOCKS) return Blocks.SNOW_BLOCK.defaultBlockState();
			if (depth < GlacierIce.BRIDGE_FLOOR_DEPTH) return Blocks.AIR.defaultBlockState();
		} else if (depth <= GlacierIce.coverDepth(ice, lens)) {
			return (GlacierIce.cover(ice) == GlacierIce.SNOW ? Blocks.SNOW_BLOCK : Blocks.ANDESITE).defaultBlockState();
		}
		double distance = y - GlacierIce.rock(ice);
		boolean blue = GlacierIce.has(ice, GlacierIce.CRACK) && depth <= 4
			|| distance < 3 * lens || Math.abs(depth - tilt) < 2.7 * lens;
		return (blue ? Blocks.BLUE_ICE : Blocks.PACKED_ICE).defaultBlockState();
	}

	static void place(ChunkAccess chunk, BlockPos.MutableBlockPos pos, BlockState stone, long ice, int x, int z) {
		// At a run end the float tile coordinate can alias the next, ice-free block.
		if (ice == 0) return;
		int rock = GlacierIce.rock(ice);
		int top = Math.min(chunk.getMaxBuildHeight() - 1, GlacierIce.roof(ice));
		double tilt = 6 + 27 * ValueNoise.at(412, x / 53.0, z / 67.0);
		double lens = GlacierIce.lens(x, z);
		// The surveyed bed can intersect an aquifer beneath the first solid block of the noise column.
		BlockState floor = chunk.getBlockState(pos.set(x, rock, z));
		if (floor.isAir() || !floor.getFluidState().isEmpty()) chunk.setBlockState(pos, stone, false);
		for (int y = rock + 1; y <= top; y++) {
			chunk.setBlockState(pos.set(x, y, z), layer(ice, y, tilt, lens), false);
		}
	}
}
