package raccoonman.reterraforged.world.worldgen.feature;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion.Ground;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

/** Cover between outcrops on steep ground. The caller reuses one column at a time. */
final class SlopeCover {
	// On a plane rising one block per block, Steepness sums 16 blocks and scales by 10.
	private static final double RISE_SCALE = 160;
	private final int seed;
	private final int units;
	private BlockState cap;
	private int depth;

	SlopeCover(int seed, int units) {
		this.seed = seed + 731;
		this.units = units;
	}

	boolean begin(Cell cell, BlockState top, int y) {
		this.depth = 0;
		if (cell.gradient * this.units < 0.70 * RISE_SCALE || y + 1 < (int) (cell.height * this.units)) return false;
		if (cell.fluvialLandform != FluvialLandform.NONE && cell.fluvialLandform != FluvialLandform.WALL
				|| Float.isFinite(cell.fluvialBankBaseHeight) || cell.fluvialGorgeWall || cell.fluvialTerraceLevel != 0
				|| cell.fluvialRill != null || (cell.fluvialFlags & (Cell.BLUFF | Cell.CREEK_SIDE)) != 0
				|| SurfaceErosion.ledge(cell) || SurfaceErosion.apron(cell)) return false;
		if (cell.biome == BiomeType.ALPINE || cell.biome == BiomeType.TUNDRA || cell.biome == BiomeType.COLD_STEPPE
				|| cell.biome == BiomeType.DESERT || cell.terrain == TerrainType.BADLANDS || cell.terrain.isVolcano()
				|| cell.terrain.isLake() || cell.terrain.isSubmerged()) return false;
		return natural(top);
	}

	private static boolean natural(BlockState state) {
		if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)
				|| state.is(Blocks.GRAVEL) || state.is(Blocks.STONE) || state.is(Blocks.ANDESITE)
				|| state.is(Blocks.DIORITE) || state.is(Blocks.GRANITE) || state.is(Blocks.TUFF) || state.is(Blocks.CALCITE)) return true;
		// The erosion tag admits other soils, but also contains snow.
		return state.is(RTFBlockTags.ERODIBLE) && !state.is(Blocks.SNOW_BLOCK) && !state.is(Blocks.POWDER_SNOW)
			&& !state.is(Blocks.SNOW) && !SurfaceErosion.exposedRock(state);
	}

	boolean selected() {
		return this.depth != 0;
	}

	Ground choose(Cell cell, BlockPos above, boolean keepTurf) {
		double rise = cell.gradient * this.units / RISE_SCALE;
		double exposure = ValleyCover.exposure(this.seed, above.getX(), above.getZ(), 75, cell.height * this.units / 6.5);
		double soil = threshold(rise) - exposure;
		if (soil <= 0) {
			this.cap = null;
			this.depth = 4;
			return Ground.ROCK;
		}
		// Loose earth borders the rock and collects in hollows. Turf roots in the wider gaps.
		double fringe = 0.14 + Math.min(0.12, Math.max(0, cell.sediment * this.units));
		if (soil >= fringe && keepTurf) return Ground.KEEP;
		this.cap = (soil >= fringe ? Blocks.GRASS_BLOCK : soil < fringe * 0.45 ? Blocks.COARSE_DIRT : Blocks.DIRT).defaultBlockState();
		this.depth = soil >= fringe ? 3 : 2;
		return Ground.DIRT;
	}

	// Quantiles of the interpolated patch values at approximately 45, 55 and 65 degrees.
	private static double threshold(double rise) {
		if (rise < 1) return 0.60 + (1 - rise) * 1.3;
		if (rise < 1.43) return 0.60 - (rise - 1) * (0.10 / 0.43);
		return Math.max(0.06, 0.50 - (rise - 1.43) * (0.36 / 0.715));
	}

	void apply(ChunkAccess chunk, BlockPos.MutableBlockPos pos, BlockState top, @Nullable RockBeds beds, BlockState stone) {
		boolean rock = this.cap == null;
		if (rock && SurfaceErosion.exposedRock(top)) return;

		int y = pos.getY();
		int shift = rock && beds != null ? beds.shift(pos.getX(), pos.getZ()) : 0;
		for (int below = 0; below < this.depth; below++) {
			BlockState present = below == 0 ? top : chunk.getBlockState(pos.setY(y - below));
			if (below > 0 && !natural(present) && !present.is(Blocks.SAND) && !present.is(Blocks.CLAY)) break;
			BlockState material;
			if (rock) {
				material = beds == null ? stone : beds.at(shift + y - below);
			} else {
				material = below == 0 ? this.cap : Blocks.DIRT.defaultBlockState();
			}
			if (material != present) chunk.setBlockState(pos, material, false);
		}
	}
}
