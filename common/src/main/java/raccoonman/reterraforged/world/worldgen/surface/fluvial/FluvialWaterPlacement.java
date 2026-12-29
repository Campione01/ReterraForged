package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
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
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentHooks;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;
import raccoonman.reterraforged.world.worldgen.terrablender.TBClimateSampler;

/**
 * Puts the fluvial water above sea level into a chunk at the head of SurfaceSystem.buildSurface. The noise stage fills fluid only
 * below sea level, so a channel carved above it is air until here. Running before the surface rules lets them see the water above
 * the beds (underwater materials) and give raised banks the local surface material.
 */
public final class FluvialWaterPlacement {
	private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState();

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
		if (context.fluvialOverlay() == null) return false;
		var facts = new BedFacts(chunk.getPos(), context.fluvialOverlay());
		WaterPlan plan = planFor(chunk, biomes, context, facts);
		return plan != null && apply(chunk, biomes, plan, stone, facts);
	}

	/** The chunk's plan, or null before any lookup without an overlay or out of its reach, and null when it plans nothing. */
	private static WaterPlan planFor(ChunkAccess chunk, BiomeManager biomes, GeneratorContext context, BedFacts facts) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null) {
			return null;
		}
		if (!reaches(overlay, chunk.getPos())) {
			return null;
		}
		WaterPlan plan = plan(context, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ(), freezer(biomes), facts);
		if (facts.mouth != null) facts.mouth.protect(chunk, context.levels.waterY);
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
	 * keeps a mod's region function. The freezer and bed material share the tile climate only within this call.
	 */
	static boolean place(ChunkAccess chunk, BiomeManager biomes, GeneratorContext context, BlockState stone, @Nullable BiomeSource source, NoiseRouter router,
		Climate.Sampler stateSampler, SamplerRegion region) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !reaches(overlay, chunk.getPos())) {
			return false;
		}
		BiomeManager beyond = biomes;
		if (source != null) {
			beyond = biomes.withDifferentSource(new BiomeManager.NoiseBiomeSource() {
				private Climate.Sampler sampler;

				@Override
				public Holder<Biome> getNoiseBiome(int x, int y, int z) {
					if (this.sampler == null) this.sampler = tileClimate(router, stateSampler, region);
					return source.getNoiseBiome(x, y, z, this.sampler);
				}
			});
		}
		var facts = new BedFacts(chunk.getPos(), overlay);
		WaterPlan plan = plan(context, chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ(), freezer(beyond), facts);
		if (facts.mouth != null) facts.mouth.protect(chunk, context.levels.waterY);
		if (plan.isEmpty()) {
			return false;
		}
		boolean changed = apply(chunk, beyond, plan, stone, facts);
		if (CurrentHooks.records(context.preset)) {
			CurrentHooks.store(chunk, currents(overlay, plan, facts.places, chunk.getMinBuildHeight(), chunk.getMaxBuildHeight() - 1));
		}
		if (chunk instanceof FluvialPlanSlot slot && hasSeals(plan)) {
			slot.reterraforged$setWaterPlan(plan);
		}
		return changed;
	}

	/** The currents on the open water of the chunk's channels. The overlay is asked for these columns alone. */
	private static ChunkCurrent currents(FluvialOverlay overlay, WaterPlan plan, @Nullable byte[] places, int minY, int maxY) {
		byte[] flows = places;
		Object scratch = null;
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			if (!plan.hasWater(column) || plan.landform(column) != FluvialLandform.CHANNEL
					|| plan.openSurface(column, minY, maxY) == ChunkCurrent.NO_SURFACE) {
				if (flows != null) flows[column] = 0;
				continue;
			}
			if (flows == null) flows = new byte[WaterPlan.COLUMNS];
			if (scratch == null) scratch = overlay.newScratch();
			flows[column] = overlay.plannedRiverFlow(plan.minBlockX() + column % WaterPlan.CHUNK_SIZE,
				plan.minBlockZ() + column / WaterPlan.CHUNK_SIZE, plan.surface(column), flows[column], scratch);
		}
		return flows == null ? ChunkCurrent.EMPTY : ChunkCurrent.of(flows, column -> plan.openSurface(column, minY, maxY));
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
		DensityFunction regionFunction = region.get(stateSampler);
		if (regionFunction != null) {
			region.set(sampler, regionFunction.mapAll(visitor));
		}
		ManagedClimate managed = ManagedClimate.of(stateSampler);
		if (managed != null) {
			managed.applyTo(sampler, visitor);
		}
		return sampler;
	}

	/**
	 * Climate state a mod keeps on a Climate.Sampler beside its six functions and spawn target. In this mod that is only
	 * TerraBlender's region function: RTF puts its biome region cell on the state's sampler (MixinRandomState, TBClimateSampler)
	 * and the noise chunk copies it onto the sampler the biome stage uses (terrablender.MixinNoiseChunk). Without TerraBlender a
	 * sampler is no TBClimateSampler and there is nothing to carry.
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
	 * the cache holds. Dry gullies open to their exact floor here, even in a chunk without a water plan.
	 * Wetted columns and the overlay's sea are left alone.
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
			if (cell.fluvialRill != null && !cell.fluvialRill.isWet()) {
				FluvialRillPlacement.openGully(chunk, pos, x, z, floor, context.levels.scale(cell.height), stone);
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
	 * Reads the exposed biome from above the water's heightmap top, as the game's freeze feature does. The original temperature
	 * test still settles the terrain supports. The REALISTIC snow policy decides whether each settled cap is placed as ice.
	 */
	public static FluvialWaterPlanner.Freezer freezer(BiomeManager biomes) {
		return new FluvialWaterPlanner.Freezer() {
			@Override
			public boolean freezes(int x, int y, int z) {
				BlockPos water = new BlockPos(x, y, z);
				return biomes.getBiome(water.above()).value().coldEnoughToSnow(water);
			}

			@Override
			public boolean keepsIce(int x, int y, int z, byte landform, @Nullable Biome lakeLandBiome) {
				BlockPos water = new BlockPos(x, y, z);
				return FluvialFreezePolicy.canFreeze(landform, biomes.getBiome(water.above()).value(), lakeLandBiome, water);
			}
		};
	}

	/** The plan of the chunk at (minBlockX, minBlockZ) where nothing freezes. */
	public static WaterPlan plan(GeneratorContext context, int minBlockX, int minBlockZ) {
		return plan(context, minBlockX, minBlockZ, FluvialWaterPlanner.Freezer.NEVER);
	}

	/** The plan of the chunk at (minBlockX, minBlockZ), from cached tiles where present and the uncached path elsewhere. */
	public static WaterPlan plan(GeneratorContext context, int minBlockX, int minBlockZ, FluvialWaterPlanner.Freezer freezer) {
		return plan(context, minBlockX, minBlockZ, freezer, null);
	}

	private static WaterPlan plan(GeneratorContext context, int minBlockX, int minBlockZ, FluvialWaterPlanner.Freezer freezer,
			@Nullable BedFacts facts) {
		WorldLookup lookup = context.lookup;
		Cell scratch = lookup.inBoundedSearch() ? new Cell() : new Cell.WaterSample();
		return FluvialWaterPlanner.plan(context.levels, (x, z) -> {
			lookup.applyCell(scratch.reset(), x, z, false, false);
			if (facts != null && scratch.fluvialSurface()) facts.surface(x, z, scratch);
			if (facts != null && scratch.fluvialBlock != null) facts.record(x, z, scratch.fluvialBlock);
			if (facts != null && scratch.fluvialLandform == FluvialLandform.CHANNEL && scratch.fluvialClass != 0) {
				facts.place(x, z, ColumnClass.place(scratch.fluvialClass));
			}
			return scratch;
		}, minBlockX, minBlockZ, freezer);
	}

	static final class BedFacts {
		private final int x0, z0;
		private final FluvialOverlay overlay;
		private BlockFacts.Column[] columns;
		private java.util.BitSet dressed;
		private FluvialFreezeProtection.Mouth mouth;
		// Reused as the flow bytes after settling, so a classified channel needs no second placement read.
		private byte[] places;

		void surface(int x, int z, Cell cell) {
			int dx = x - this.x0, dz = z - this.z0;
			if (dx < 0 || dx >= WaterPlan.CHUNK_SIZE || dz < 0 || dz >= WaterPlan.CHUNK_SIZE) return;
			if (cell.fluvialMouthWater() && cell.fluvialLandform == FluvialLandform.SEA) {
				if (this.mouth == null) this.mouth = new FluvialFreezeProtection.Mouth();
				this.mouth.record(dx, dz);
			}
			if (!FluvialLandform.holdsWater(cell.fluvialLandform)) return;
			if (this.dressed == null) this.dressed = new java.util.BitSet(WaterPlan.COLUMNS);
			this.dressed.set(WaterPlan.column(dx, dz));
		}

		void place(int x, int z, int place) {
			int dx = x - this.x0, dz = z - this.z0;
			if (dx < 0 || dx >= WaterPlan.CHUNK_SIZE || dz < 0 || dz >= WaterPlan.CHUNK_SIZE) return;
			if (this.places == null) this.places = new byte[WaterPlan.COLUMNS];
			this.places[WaterPlan.column(dx, dz)] = (byte) place;
		}

		BedFacts(ChunkPos pos, FluvialOverlay overlay) {
			this.x0 = pos.getMinBlockX();
			this.z0 = pos.getMinBlockZ();
			this.overlay = overlay;
		}

		/** The block of a wetted bed without exact material facts. */
		BlockState bed(BiomeManager biomes, byte landform, BlockPos floor, BlockState rock) {
			if (landform != FluvialLandform.CHANNEL || !this.overlay.biomeRiverBeds(floor.getX(), floor.getZ())) return GRAVEL;
			return FluvialMaterialPalette.at(biomes.getBiome(floor), floor).block(Round6Contracts.Material.BED_GRAVEL.code, rock);
		}

		void record(int x, int z, BlockFacts.Column column) {
			if (column.wet() == Round6Contracts.WetKind.DRY
					|| (!column.bareBedrock() && column.material() == Round6Contracts.Material.BASE)) return;
			int dx = x - this.x0, dz = z - this.z0;
			if (dx < 0 || dx >= WaterPlan.CHUNK_SIZE || dz < 0 || dz >= WaterPlan.CHUNK_SIZE) return;
			if (this.columns == null) this.columns = new BlockFacts.Column[WaterPlan.COLUMNS];
			this.columns[WaterPlan.column(dx, dz)] = column;
		}

		BlockFacts.Column at(int i) { return this.columns == null ? null : this.columns[i]; }
	}

	/**
	 * Writes a plan into its chunk: open the narrow rill grooves and place the seals, then each water column's settled blocks from
	 * the block above its bed (source, flowing or falling water at the planned level, ice where the game would freeze the exposed
	 * source) whatever the noise stage left there. Bedrock is preserved. Beds with exact material facts are dressed by the surface
	 * rule. Other wetted beds receive gravel, or the bed material of the biome (FluvialOverlay.biomeRiverBeds), where the block below
	 * is solid. Every water block written is marked for post-processing, which gives it one fluid tick when the chunk is promoted.
	 * Sources restored in place of ineligible ice are free to flow when that tick runs.
	 *
	 * @return whether a block changed
	 */
	public static boolean apply(ChunkAccess chunk, BiomeManager biomes, WaterPlan plan, BlockState stone) {
		return apply(chunk, biomes, plan, stone, null);
	}

	static boolean apply(ChunkAccess chunk, BiomeManager biomes, WaterPlan plan, BlockState stone, @Nullable BedFacts facts) {
		BlockState source = Blocks.WATER.defaultBlockState();
		BlockState ice = Blocks.ICE.defaultBlockState();
		int minY = chunk.getMinBuildHeight();
		int maxY = chunk.getMaxBuildHeight() - 1;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		boolean changed = false;
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			boolean rill = plan.landform(column) == FluvialLandform.RILL;
			if (!rill && !plan.hasSeal(column)) {
				continue;
			}
			int x = plan.minBlockX() + column % WaterPlan.CHUNK_SIZE;
			int z = plan.minBlockZ() + column / WaterPlan.CHUNK_SIZE;
			if (rill) {
				changed |= FluvialRillPlacement.open(chunk, pos, x, z, plan.bed(column), plan.waterTop(column), stone);
			}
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
					if (plan.landform(column) == FluvialLandform.RILL) {
						FluvialRillPlacement.reportBlockedWater(x, y, z);
					}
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
					if (k == blocks.length - 1 && plan.keepsLiquid(column)) {
						FluvialFreezeProtection.add(chunk, pos);
					}
				}
			}
			int bed = plan.bed(column);
			// Surface rules replace stone. A gravel prefill here would hide the classified bed from them.
			if (facts != null && facts.dressed != null && facts.dressed.get(column)) continue;
			var exact = facts == null ? null : facts.at(column);
			if (exact != null && bed >= minY && exact.solidTopY() == bed && exact.waterTopY() <= maxY
					&& exact.waterTopY() == plan.surface(column)) {
				// The surface rule reads the planned level even when a fall changes the settled water profile.
				continue;
			}
			boolean restoresShallowSource = blocks.length == 1 && blocks[0] == WaterPlan.SOURCE_OVER_UNCHANGED_BED;
			if (restoresShallowSource || bed - 1 < minY || bed + 1 > maxY || chunk.getBlockState(pos.set(x, bed, z)) != stone) {
				continue;
			}
			BlockState cover = chunk.getBlockState(pos.set(x, bed + 1, z));
			boolean frozenShallowBed = blocks.length == 1 && blocks[0] == WaterPlan.ICE && cover.is(Blocks.ICE);
			if ((cover.is(Blocks.WATER) || frozenShallowBed) && isSolid(chunk.getBlockState(pos.set(x, bed - 1, z)))) {
				pos.set(x, bed, z);
				chunk.setBlockState(pos, facts == null ? GRAVEL : facts.bed(biomes, plan.landform(column), pos, stone), false);
				changed = true;
			}
		}
		return changed;
	}

	private static boolean isSolid(BlockState state) {
		return !state.isAir() && state.getFluidState().isEmpty();
	}
}
