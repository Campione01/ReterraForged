package raccoonman.reterraforged.world.worldgen.feature;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.feature.SurfaceErosion.Ground;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

/** Immutable surface choices. Only the four hillside variants replace a bounded layer of soil. */
enum SlopeCover {
	KEEP(Ground.KEEP, 0, null), ROCK(Ground.ROCK, 0, null), DIRT(Ground.DIRT, 0, null), SCREE(Ground.SCREE, 0, null),
	OUTCROP(Ground.ROCK, 4, null), TURF(Ground.DIRT, 3, Blocks.GRASS_BLOCK.defaultBlockState()),
	EARTH(Ground.DIRT, 2, Blocks.DIRT.defaultBlockState()), COARSE(Ground.DIRT, 2, Blocks.COARSE_DIRT.defaultBlockState());

	// On a plane rising one block per block, Steepness sums 16 blocks and scales by 10.
	private static final double RISE_SCALE = 160;
	final Ground ground;
	private final int depth;
	private final @Nullable BlockState cap;

	SlopeCover(Ground ground, int depth, @Nullable BlockState cap) {
		this.ground = ground;
		this.depth = depth;
		this.cap = cap;
	}

	static SlopeCover ordinary(Ground ground) {
		return switch (ground) {
			case KEEP -> KEEP;
			case ROCK -> ROCK;
			case DIRT -> DIRT;
			case SCREE -> SCREE;
		};
	}

	static boolean eligible(Cell cell, BlockState top, int y, int units) {
		if (cell.gradient * units < 0.70 * RISE_SCALE || y + 1 < (int) (cell.height * units)) return false;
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

	static SlopeCover choose(Cell cell, BlockPos above, boolean keepTurf, int seed, int units) {
		double rise = cell.gradient * units / RISE_SCALE;
		double exposure = ValleyCover.exposure(seed, above.getX(), above.getZ(), 75, cell.height * units / 6.5);
		double soil = threshold(rise) - exposure;
		if (soil <= 0) return OUTCROP;
		// Loose earth borders the rock and collects in hollows. Turf roots in the wider gaps.
		double fringe = 0.14 + Math.min(0.12, Math.max(0, cell.sediment * units));
		if (soil >= fringe) return keepTurf ? KEEP : TURF;
		return soil < fringe * 0.45 ? COARSE : EARTH;
	}

	// Quantiles of the interpolated patch values at approximately 45, 55 and 65 degrees.
	private static double threshold(double rise) {
		if (rise < 1) return 0.60 + (1 - rise) * 1.3;
		if (rise < 1.43) return 0.60 - (rise - 1) * (0.10 / 0.43);
		return Math.max(0.06, 0.50 - (rise - 1.43) * (0.36 / 0.715));
	}

	/** Without a writer only the surface is needed. A column's shift is the same at every depth. */
	@Nullable BlockState surfaceAt(BlockPos above, BlockState top, @Nullable RockBeds beds, @Nullable BlockState stone,
			@Nullable SurfaceErosion.Writer writer) {
		boolean rock = this == OUTCROP;
		int y = above.getY() - 1;
		int shift = rock && beds != null ? beds.shift(above.getX(), above.getZ()) : 0;
		BlockState surface = rock ? (beds == null ? stone : beds.at(shift + y)) : this.cap;
		if (writer != null) {
			var chunk = writer.chunk;
			var pos = writer.pos;
			if (surface != top) chunk.setBlockState(pos, surface, false);
			for (int below = 1; below < this.depth; below++) {
				BlockState present = chunk.getBlockState(pos.setY(y - below));
				if (!natural(present) && !present.is(Blocks.SAND) && !present.is(Blocks.CLAY)) break;
				BlockState material = rock ? (beds == null ? stone : beds.at(shift + y - below)) : Blocks.DIRT.defaultBlockState();
				if (material != present) chunk.setBlockState(pos, material, false);
			}
		}
		return surface;
	}
}
