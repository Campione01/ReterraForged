package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentHooks;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;
import raccoonman.reterraforged.world.worldgen.terrablender.TBClimateSampler;

/**
 * Puts the fluvial water above sea level into a chunk at the head of SurfaceSystem.buildSurface. The noise stage fills fluid only
 * below sea level, so a channel carved above it is air until here. Running before the surface rules lets them see the water above
 * the beds (underwater materials) and give raised banks the local surface material.
 */
public final class FluvialWaterPlacement {
	private FluvialWaterPlacement() {
	}

	/**
	 * Plans and places the chunk's water. Returns at once, before any lookup, when the context has no overlay (REALISTIC off) or the
	 * overlay owns nothing near the chunk's halo.
	 *
	 * @param stone the surface system's default block, used to seal banks
	 * @return whether a block changed
	 */
	public static boolean place(ChunkAccess chunk, BiomeManager biomes, GeneratorContext context, BlockState stone) {
		WaterPlan plan = planFor(chunk, biomes, context);
		return plan != null && apply(chunk, biomes, plan, stone);
	}

	/** The chunk's plan, or null before any lookup without an overlay or out of its reach, and null when it plans nothing. */
	private static WaterPlan planFor(ChunkAccess chunk, BiomeManager biomes, GeneratorContext context) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null) {
			return null;
		}
		if (!reaches(overlay, chunk.getPos())) {
			return null;
		}
		WaterPlan plan = plan(context, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ(), freezer(biomes));
		return plan.isEmpty() ? null : plan;
	}

	/** Whether the overlay owns anything in the chunk or the one-block ring its plan reads. */
	private static boolean reaches(FluvialOverlay overlay, ChunkPos pos) {
		int minX = pos.getMinBlockX();
		int minZ = pos.getMinBlockZ();
		return overlay.intersects(minX - 1, minZ - 1, minX + WaterPlan.CHUNK_SIZE, minZ + WaterPlan.CHUNK_SIZE);
	}

	/**
	 * As {@link #place(ChunkAccess, BiomeManager, GeneratorContext, BlockState)}, reading the biomes of the settle's halo from the
	 * state's biome source and its climate functions with every cell read from its tile ({@link #tileClimate}): the noise biomes the
	 * biome stage stored in those chunks, through the same zoom, because the surface stage's own biome manager reads a WorldGenRegion
	 * that holds only this chunk.
	 */
	public static boolean place(ChunkAccess chunk, BiomeManager biomes, GeneratorContext context, BlockState stone, RandomState randomState) {
		if (context.fluvialOverlay() == null) {
			return false;
		}
		BiomeSource source = (Object) randomState instanceof RTFRandomState rtfRandomState ? rtfRandomState.biomeSource() : null;
		return place(chunk, biomes, context, stone, source, randomState.router(), randomState.sampler(), SamplerRegion.TERRABLENDER);
	}

	/**
	 * The production path of {@link #place(ChunkAccess, BiomeManager, GeneratorContext, BlockState, RandomState)} with the state's
	 * parts: its biome source (null: the chunk's own biome manager throughout), router and climate sampler, and where the sampler
	 * keeps a mod's region function. The tile climate is built only for a chunk the overlay reaches.
	 */
	static boolean place(ChunkAccess chunk, BiomeManager biomes, GeneratorContext context, BlockState stone, @Nullable BiomeSource source, NoiseRouter router,
		Climate.Sampler stateSampler, SamplerRegion region) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !reaches(overlay, chunk.getPos())) {
			return false;
		}
		BiomeManager beyond = biomes;
		if (source != null) {
			Climate.Sampler sampler = tileClimate(router, stateSampler, region);
			beyond = biomes.withDifferentSource((x, y, z) -> source.getNoiseBiome(x, y, z, sampler));
		}
		byte[] directions = CurrentHooks.collecting() ? new byte[ChunkCurrent.COLUMNS] : null;
		int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
		WaterPlan plan = plan(context, minX, minZ, freezer(beyond), directions);
		if (plan.isEmpty()) {
			return false;
		}
		boolean changed = apply(chunk, beyond, plan, stone);
		if (directions != null) {
			int minY = chunk.getMinBuildHeight(), maxY = chunk.getMaxBuildHeight();
			ChunkCurrent current = ChunkCurrent.settle(directions, column -> plan.currentSurface(column, minY, maxY));
			CurrentHooks.publish(chunk, current);
		}
		if (chunk instanceof FluvialPlanSlot slot && hasSeals(plan)) {
			slot.reterraforged$setWaterPlan(plan);
		}
		return changed;
	}

	/**
	 * The state's climate sampler with every cell read from its tile, generated if it is not cached. The biome stage reads a chunk's
	 * climate from the chunk's own tile; the state's own sampler reads a cell outside the current noise chunk from the tile only while
	 * that tile is cached and otherwise from the uncached path, whose heights lack the tile filters and so can resolve a quart's
	 * continentalness (fake water, beaches) differently. Read this way, the halo's biomes are the stored ones whatever the cache holds.
	 * The state sampler's region function (TerraBlender's, see {@link SamplerRegion}) goes onto the new sampler through the same
	 * mapping, or the biome table would fall back to TerraBlender's own region noise and so to other regions than the stored biomes.
	 */
	public static Climate.Sampler tileClimate(RandomState randomState) {
		return tileClimate(randomState.router(), randomState.sampler(), SamplerRegion.TERRABLENDER);
	}

	static Climate.Sampler tileClimate(NoiseRouter router, Climate.Sampler stateSampler, SamplerRegion region) {
		CellSampler.Cache2d cells = tileCells();
		DensityFunction.Visitor visitor = function -> function instanceof CellSampler sampler ? sampler.new CacheChunk(null, cells, 0, 0) : function;
		Climate.Sampler sampler = new Climate.Sampler(router.temperature().mapAll(visitor), router.vegetation().mapAll(visitor), router.continents().mapAll(visitor),
			router.erosion().mapAll(visitor), router.depth().mapAll(visitor), router.ridges().mapAll(visitor), stateSampler.spawnTarget());
		// Halo queries must observe the same cave exclusion near the surface as the stored quart biomes.
		raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler.copyUndergroundBiomes(stateSampler, sampler);
		DensityFunction regionFunction = region.get(stateSampler);
		if (regionFunction != null) {
			region.set(sampler, regionFunction.mapAll(visitor));
		}
		return sampler;
	}

	/**
	 * Optional region density function kept by TerraBlender. Underground biome selection is copied separately.
	 */
	interface SamplerRegion {
		SamplerRegion TERRABLENDER = new SamplerRegion() {
			@Override
			public DensityFunction get(Climate.Sampler sampler) {
				return (Object) sampler instanceof TBClimateSampler region ? region.getUniqueness() : null;
			}

			@Override
			public void set(Climate.Sampler sampler, DensityFunction function) {
				if ((Object) sampler instanceof TBClimateSampler region) {
					region.setUniqueness(function);
				}
			}
		};

		@Nullable
		DensityFunction get(Climate.Sampler sampler);

		void set(Climate.Sampler sampler, DensityFunction function);
	}

	/** A cell cache that reads every cell from its tile, generating the tile when it is not cached; one per thread and plan. */
	public static CellSampler.Cache2d tileCells() {
		return new CellSampler.Cache2d() {
			@Override
			protected boolean loadsTiles() {
				return true;
			}
		};
	}

	/**
	 * Fills the noise stage's dips in the overlay's dry land, before the water is placed: on each owned dry column whose read-layer
	 * floor stands above the sea's top water block, the air and water from that floor down to the first solid block become the
	 * default block, so the column stands at the floor the reader gives. The read layer lowers valleys to a block or two above the
	 * sea, where cavities the noise stage leaves deep under RTF's own ground come near the surface and fill with sea water. A cavity
	 * under a solid roof is left alone. The floor is read from the chunk's tile (the heights the noise stage built from), whatever
	 * the cache holds; wetted columns and the overlay's sea are left alone.
	 *
	 * @return the number of blocks filled
	 */
	public static int fillToFloors(ChunkAccess chunk, GeneratorContext context, BlockState stone) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null) {
			return 0;
		}
		int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
		if (!overlay.intersects(minX, minZ, minX + WaterPlan.CHUNK_SIZE - 1, minZ + WaterPlan.CHUNK_SIZE - 1)) {
			return 0;
		}
		int minY = chunk.getMinBuildHeight(), maxY = chunk.getMaxBuildHeight() - 1;
		Cell cell = new Cell();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int filled = 0;
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			int x = minX + column % WaterPlan.CHUNK_SIZE, z = minZ + column / WaterPlan.CHUNK_SIZE;
			if (!overlay.owns(x, z)) {
				continue;
			}
			context.lookup.applyCell(cell.reset(), x, z, true, false);
			if (cell.fluvialLandform == FluvialLandform.SEA || WaterSurfaceResolver.surfaceY(cell, context.levels) != WaterSurfaceResolver.NO_WATER) {
				continue;
			}
			int floor = WaterSurfaceResolver.floorY(cell, context.levels);
			if (floor <= context.levels.waterY) {
				continue;
			}
			for (int y = Math.min(floor, maxY); y >= minY; y--) {
				BlockState state = chunk.getBlockState(pos.set(x, y, z));
				if (!state.isAir() && !state.is(Blocks.WATER)) {
					break;
				}
				chunk.setBlockState(pos, stone, false);
				filled++;
			}
		}
		return filled;
	}

	private static boolean hasSeals(WaterPlan plan) {
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			if (plan.hasSeal(column)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * At the end of the surface step: the surface rules dress the top of the ground, seals included, and some of their blocks let
	 * water through. Every seal position that does not block motion is made solid again: powder snow becomes a snow block, any other
	 * dressing the block the seal had (the default block, which the seal was written as or which the noise stage left there). Fluids
	 * are left as they are, as placement does.
	 *
	 * @return the number of blocks changed
	 */
	public static int closeSeals(ChunkAccess chunk, WaterPlan plan, BlockState stone) {
		BlockState snow = Blocks.SNOW_BLOCK.defaultBlockState();
		int minY = chunk.getMinBuildHeight();
		int maxY = chunk.getMaxBuildHeight() - 1;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int changed = 0;
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			if (!plan.hasSeal(column)) {
				continue;
			}
			int x = plan.minBlockX() + column % WaterPlan.CHUNK_SIZE;
			int z = plan.minBlockZ() + column / WaterPlan.CHUNK_SIZE;
			for (int y = Math.max(minY, plan.sealBottom(column)); y <= Math.min(maxY, plan.sealTop(column)); y++) {
				BlockState state = chunk.getBlockState(pos.set(x, y, z));
				if (state.blocksMotion() || !state.getFluidState().isEmpty()) {
					continue;
				}
				chunk.setBlockState(pos, state.is(Blocks.POWDER_SNOW) ? snow : stone, false);
				changed++;
			}
		}
		return changed;
	}

	/**
	 * Where the game freezes an exposed source: its freeze feature reads the biome at the block above the water's heightmap top and
	 * freezes the water when that biome is cold enough to snow at the water's own position.
	 */
	public static FluvialWaterPlanner.Freezer freezer(BiomeManager biomes) {
		return (x, y, z) -> biomes.getBiome(new BlockPos(x, y + 1, z)).value().coldEnoughToSnow(new BlockPos(x, y, z));
	}

	/** The plan of the chunk at (minBlockX, minBlockZ) where nothing freezes. */
	public static WaterPlan plan(GeneratorContext context, int minBlockX, int minBlockZ) {
		return plan(context, minBlockX, minBlockZ, FluvialWaterPlanner.Freezer.NEVER);
	}

	/** The plan of the chunk at (minBlockX, minBlockZ), from cached tiles where present and the uncached path elsewhere. */
	public static WaterPlan plan(GeneratorContext context, int minBlockX, int minBlockZ, FluvialWaterPlanner.Freezer freezer) {
		return plan(context, minBlockX, minBlockZ, freezer, null);
	}

	private static WaterPlan plan(GeneratorContext context, int minBlockX, int minBlockZ, FluvialWaterPlanner.Freezer freezer, @Nullable byte[] directions) {
		WorldLookup lookup = context.lookup;
		Cell scratch = new Cell();
		return FluvialWaterPlanner.plan(context.levels, (x, z) -> {
			lookup.applyCell(scratch.reset(), x, z, false, false);
			if (directions != null && x - minBlockX >= 0 && x - minBlockX < 16 && z - minBlockZ >= 0 && z - minBlockZ < 16) {
				directions[ChunkCurrent.index(x, z)] = scratch.fluvialCurrent;
			}
			return scratch;
		}, minBlockX, minBlockZ, freezer);
	}

	/**
	 * Writes a plan into its chunk: first the seals (air to stone), then each water column's settled blocks from the block above its
	 * bed (source, flowing or falling water at the planned level, ice where the game would freeze the exposed source) whatever the
	 * noise stage left there; only bedrock is never replaced. Nothing else can be in the way yet, as this runs before features and
	 * structures. Then gravel on each wetted bed whose block below is solid, so the gravel cannot fall. Every water block written is
	 * marked for post-processing, which gives it one fluid tick when the chunk is promoted; the plan is a fixed point, so that tick
	 * changes nothing.
	 *
	 * @return whether a block changed
	 */
	public static boolean apply(ChunkAccess chunk, BiomeManager biomes, WaterPlan plan, BlockState stone) {
		BlockState source = Blocks.WATER.defaultBlockState();
		BlockState ice = Blocks.ICE.defaultBlockState();
		BlockState gravel = Blocks.GRAVEL.defaultBlockState();
		int minY = chunk.getMinBuildHeight();
		int maxY = chunk.getMaxBuildHeight() - 1;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		boolean changed = false;
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			if (!plan.hasSeal(column)) {
				continue;
			}
			int x = plan.minBlockX() + column % WaterPlan.CHUNK_SIZE;
			int z = plan.minBlockZ() + column / WaterPlan.CHUNK_SIZE;
			for (int y = Math.max(minY, plan.sealBottom(column)); y <= Math.min(maxY, plan.sealTop(column)); y++) {
				if (chunk.getBlockState(pos.set(x, y, z)).isAir()) {
					chunk.setBlockState(pos, stone, false);
					changed = true;
				}
			}
		}
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			if (!plan.hasWater(column)) {
				continue;
			}
			int x = plan.minBlockX() + column % WaterPlan.CHUNK_SIZE;
			int z = plan.minBlockZ() + column / WaterPlan.CHUNK_SIZE;
			byte[] blocks = plan.profile(column);
			for (int k = 0; k < blocks.length; k++) {
				int y = plan.bed(column) + 1 + k;
				if (y < minY || y > maxY) {
					continue;
				}
				BlockState current = chunk.getBlockState(pos.set(x, y, z));
				if (current.is(Blocks.BEDROCK)) {
					continue;
				}
				int level = WaterPlan.level(blocks[k]);
				BlockState wanted = level < 0 ? ice : source.setValue(LiquidBlock.LEVEL, level);
				if (current != wanted) {
					chunk.setBlockState(pos, wanted, false);
					changed = true;
				}
				if (level >= 0) {
					chunk.markPosForPostprocessing(pos);
				}
			}
			int bed = plan.bed(column);
			if (bed - 1 >= minY && bed + 1 <= maxY && chunk.getBlockState(pos.set(x, bed, z)) == stone
				&& chunk.getBlockState(pos.set(x, bed + 1, z)).is(Blocks.WATER) && isSolid(chunk.getBlockState(pos.set(x, bed - 1, z)))) {
				chunk.setBlockState(pos.set(x, bed, z), gravel, false);
				changed = true;
			}
		}
		return changed;
	}

	private static boolean isSolid(BlockState state) {
		return !state.isAir() && state.getFluidState().isEmpty();
	}
}
