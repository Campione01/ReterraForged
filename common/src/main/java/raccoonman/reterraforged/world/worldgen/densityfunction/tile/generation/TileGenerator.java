package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.concurrent.pool.ArrayPool;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.biome.territory.BankGrids;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomePatches;
import raccoonman.reterraforged.world.worldgen.biome.territory.SnowCaps;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialScratch;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialTile;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile.Chunk;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileStarts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SideSteps;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.BeachPatch;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.DesertBank;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverCover;

public class TileGenerator {
	/** The cells of this many tiles wait for the next ones. That is about how many are open at a time: a finished tile gives its cells back. */
	private static final int IDLE_TILES = 4;

	/** Worker-owned filters that can poll the synchronous placement request during a pass. */
	public interface PlacementFilters {
		void applyPlacement(Tile tile, Runnable finishTerrain, @Nullable TileCost cost, Runnable checkCancelled);
	}

	private Heightmap heightmap;
	private WorldFilters filters;
	private ArrayPool<Cell> cellPool;
	private ArrayPool<Chunk> chunkPool;
	private int tileChunks;
	private int tileBorder;
	private Size tileSizeBlocks;
	private Size tileSizeChunks;
	private int batchSize;
	private int batchCount;
	@Nullable private volatile ArrayBlockingQueue<ChunkTerrain> idleTerrain;
	private Executor executor = ThreadPools.WORLD_GEN;
	@Nullable
	private final FluvialOverlay overlay;
	private final boolean farView;
	private final @Nullable BankGrids banks;
	private final @Nullable TileStarts<PendingTile> starts;
	private boolean marksShores;

	public TileGenerator(Heightmap heightmap, WorldFilters filters, int tileChunks, int tileBorder, int batchCount) {
		this(heightmap, filters, tileChunks, tileBorder, batchCount, null);
	}
	
	public TileGenerator(Heightmap heightmap, WorldFilters filters, int tileChunks, int tileBorder, int batchCount, @Nullable FluvialOverlay overlay) {
		this(heightmap, filters, tileChunks, tileBorder, batchCount, overlay, false);
	}

	public TileGenerator(Heightmap heightmap, WorldFilters filters, int tileChunks, int tileBorder, int batchCount, @Nullable FluvialOverlay overlay,
			boolean farView) {
		this.heightmap = heightmap;
		this.overlay = overlay;
		this.starts = overlay == null ? null : new TileStarts<>();
		this.farView = farView && overlay != null;
		this.filters = filters;
		this.cellPool = ArrayPool.of(IDLE_TILES, (length) -> {
			Cell[] cells = new Cell[length];
			for(int i = 0; i < cells.length; i++) {
				cells[i] = new Cell();
			}
			return cells;
		});
		this.chunkPool = ArrayPool.of(IDLE_TILES, Chunk[]::new);
		this.tileChunks = tileChunks;
		this.tileBorder = tileBorder;
		this.tileSizeBlocks = Size.blocks(tileChunks, tileBorder);
		this.tileSizeChunks = Size.chunks(tileChunks, tileBorder);
		this.banks = overlay == null ? null : new BankGrids(this.tileSizeBlocks, overlay);
		this.batchSize = getBatchSize(batchCount, this.tileSizeChunks);
		this.batchCount = batchCount;
		// Only retain as many idle slots as one tile can use on the world pool.
		this.idleTerrain = new ArrayBlockingQueue<>(Math.min(batchCount * batchCount, ThreadPools.WORLD_GEN.getMaximumPoolSize()));
	}
	
	public Heightmap getHeightmap() {
		return this.heightmap;
	}

	public BiomePatches.Window bankWindow(CellLookup source) {
		// Locate windows clip their source to a changing owner and can read a finished, filtered tile.
		if (this.banks == null || source instanceof BiomePatches.Search) return new BiomePatches.Window(source, this.tileSizeBlocks, this.overlay);
		return new BiomePatches.Window(source, this.tileSizeBlocks, this.overlay, this.banks);
	}
	
	@Nullable
	public FluvialOverlay getFluvialOverlay() {
		return this.overlay;
	}

	/** The inclusive overlay bounds of a production tile, including the terrain filter border. */
	public HydrologyBounds hydrologyFootprint(int tileX, int tileZ) {
		int minX = this.overlayMinBlock(tileX * this.tileSizeBlocks.size());
		int minZ = this.overlayMinBlock(tileZ * this.tileSizeBlocks.size());
		// The overlay takes float coordinates in both the batch and the preflight, including near the world edge.
		return new HydrologyBounds((int) (float) minX, (int) (float) minZ,
			(int) (float) this.overlayMaxBlock(minX), (int) (float) this.overlayMaxBlock(minZ));
	}

	public boolean isFarView() {
		return this.farView;
	}
	
	public Executor getExecutor() {
		return this.executor;
	}
	
	// Set once, before the generator is shared with other threads.
	public void setExecutor(Executor executor) {
		this.executor = executor;
	}

	public boolean marksShores() {
		return this.marksShores;
	}

	/** Lets the overlay mark the shores in every cell ({@link FluvialOverlay#composeWithShores}). Like the executor set before it is shared. */
	public void markShores() {
		this.marksShores = true;
	}

	/**
	 * A generator of the same tiles that runs their batches on this executor. It has array pools of its own, but the heightmap, the filters and
	 * the overlay are those of this generator. Never close it: {@link #close} would release them for this one too.
	 */
	public TileGenerator sharing(Executor executor) {
		var generator = new TileGenerator(this.heightmap, this.filters, this.tileChunks, this.tileBorder, this.batchCount, this.overlay, this.farView);
		generator.setExecutor(executor);
		generator.marksShores = this.marksShores;
		return generator;
	}
	
	public void close() {
		// Late requests still work but cannot repopulate the released pool.
		this.idleTerrain = null;
		if (this.banks != null) this.banks.close();
		try {
			this.heightmap.continent().close();
			this.filters.close();
		} finally {
			FluvialOverlay overlay = this.overlay;
			if(overlay != null) {
				overlay.release();
			}
		}
	}
	
	public CompletableFuture<Tile> generate(int tileX, int tileZ) {
		return this.generateTile(tileX, tileZ, false, 1.0F, 0.0F, 0.0F, true);
	}

	/** While it is open, {@link #generate} on this thread at these coordinates works for the request: the overlay is checked before any executor submission. */
	public @Nullable TileStarts.Scope startFor(int tileX, int tileZ, PendingTile request) {
		return this.starts == null ? null : this.starts.offer(tileX, tileZ, request);
	}

	/**
	 * Builds the canonical, unzoomed tile through the filters for a fixed placement view.
	 * The supplied view must already cover the padded tile and must never resolve hydrology.
	 */
	public Tile generatePlacementBase(int tileX, int tileZ, FluvialOverlay placement, Runnable checkCancelled) {
		return this.generatePlacementBase(tileX, tileZ, placement, checkCancelled, null);
	}

	/** Optionally observes this synchronous generation with a fresh, caller-owned cost sample. */
	public Tile generatePlacementBase(int tileX, int tileZ, FluvialOverlay placement, Runnable checkCancelled, @Nullable TileCost cost) {
		Objects.requireNonNull(placement);
		Objects.requireNonNull(checkCancelled);
		if (this.overlay != null || placement instanceof FluvialOverlay.Lazy) {
			throw new IllegalArgumentException("Placement needs a dedicated generator and a fixed overlay");
		}
		return this.filteredBase(tileX, tileZ, placement, checkCancelled, cost);
	}

	/** Confirm a possible bank match on the search thread. Keep only the site mask, never a tile or a worker job. */
	public BiomePatches locateBanks(int tileX, int tileZ) {
		if (HydrologySearch.reading(this.overlay) != HydrologySearch.Reading.UNFILTERED) {
			throw new IllegalStateException("Bank confirmation needs the resident search view");
		}
		FluvialOverlay view = this.overlay instanceof FluvialTile.Source source ? source.forTile(this.tileSizeChunks.total()) : this.overlay;
		try (Tile tile = this.filteredBase(tileX, tileZ, view, HydrologySearch::checkTime, null)) {
			this.composeWithOverlay(tile, view, false, 1, 0, 0);
			return BiomePatches.prepare(tile, this.heightmap, this.overlay);
		} finally {
			if (view != this.overlay && view instanceof FluvialTile layer) layer.finish();
		}
	}

	private Tile filteredBase(int tileX, int tileZ, FluvialOverlay placement, Runnable checkCancelled, @Nullable TileCost cost) {
		if (cost != null) cost.start();
		checkCancelled.run();
		Tile tile = this.makeTile(tileX, tileZ);
		boolean completed = false;
		try {
			if (cost != null) cost.beginTerrain();
			int total = this.tileSizeChunks.total();
			for (int chunkZ = 0; chunkZ < total; chunkZ += this.batchSize) {
				for (int chunkX = 0; chunkX < total; chunkX += this.batchSize) {
					checkCancelled.run();
					try {
						int maxX = Math.min(total, chunkX + this.batchSize);
						int maxZ = Math.min(total, chunkZ + this.batchSize);
						FluvialOverlay batch = this.overlay != null && placement != this.overlay && placement instanceof FluvialTile view
							? view.forFill() : placement;
						try {
							this.fill(tile, batch, chunkX, chunkZ, maxX, maxZ, false, 1.0F, 0.0F, 0.0F);
						} finally {
							if (batch != placement && batch instanceof FluvialTile layer) layer.finish();
						}
					} finally {
						CellSampler.clearThreadLocalCache();
					}
				}
			}
			checkCancelled.run();
			if (cost != null) cost.inputReady(tile);
			this.applyFilters(tile, true, 1.0F, 0.0F, 0.0F, cost, checkCancelled);
			checkCancelled.run();
			if (cost != null) cost.complete(tile);
			completed = true;
			return tile;
		} finally {
			if (!completed) tile.close();
		}
	}

	public CompletableFuture<Tile> generateZoomed(float centerX, float centerZ, float zoom, boolean applyOptionalFilters) {
		float translateX = centerX - this.tileSizeBlocks.size() * zoom / 2.0F;
		float translateZ = centerZ - this.tileSizeBlocks.size() * zoom / 2.0F;
		return this.generateTile(0, 0, true, zoom, translateX, translateZ, applyOptionalFilters);
	}

	private CompletableFuture<Tile> generateTile(int tileX, int tileZ, boolean zoomed, float zoom, float translateX, float translateZ,
			boolean applyOptionalFilters) {
		Tile tile;
		Executor executor = this.executor;
		OverlayRead read;
		try (var scope = this.farView ? FluvialQueryOrigin.farView() : null) {
			if (this.farView) FluvialQueryOrigin.checkInterrupted();
			tile = zoomed && this.heightmap.levels().biomeRules.active() ? new PreviewFrame(zoom, translateX, translateZ) : this.makeTile(tileX, tileZ);
			try {
				read = this.overlayFor(tile, zoomed, zoom, translateX, translateZ);
			} catch (RuntimeException | Error failure) {
				tile.close();
				throw failure;
			}
		}
		CompletableFuture<?>[] futures = new CompletableFuture<?>[this.batchCount * this.batchCount];
		FluvialOverlay overlay;
		try {
			overlay = read.view();
			if (!zoomed && overlay != null) tile.prepareBarLinks();
			for (int batchZ = 0; batchZ < this.batchCount; batchZ++) {
				for (int batchX = 0; batchX < this.batchCount; batchX++) {
					int chunkX = batchX * this.batchSize;
					int chunkZ = batchZ * this.batchSize;
					futures[batchX * this.batchCount + batchZ] = CompletableFuture.runAsync(() -> {
						try (var scope = this.farView ? FluvialQueryOrigin.farView() : null) {
							if (this.farView) FluvialQueryOrigin.checkInterrupted();
							int maxX = Math.min(this.tileSizeChunks.total(), chunkX + this.batchSize);
							int maxZ = Math.min(this.tileSizeChunks.total(), chunkZ + this.batchSize);
							tile.open();
							FluvialOverlay batch = !zoomed && overlay instanceof FluvialTile view ? view.forFill() : overlay;
							try {
								this.fill(tile, batch, chunkX, chunkZ, maxX, maxZ, zoomed, zoom, translateX, translateZ);
							} finally {
								if (batch != overlay && batch instanceof FluvialTile layer) layer.finish();
							}
							if (this.farView) FluvialQueryOrigin.checkInterrupted();
						} finally {
							CellSampler.clearThreadLocalCache();
						}
					}, executor);
				}
			}
		} catch (RuntimeException | Error failure) {
			// Accepted batches can still be writing. Return their arrays only after every accepted batch has settled.
			CompletableFuture<?>[] accepted = Arrays.stream(futures).filter(Objects::nonNull).toArray(CompletableFuture<?>[]::new);
			CompletableFuture.allOf(accepted).whenComplete((v, batchFailure) -> {
				try { tile.close(); }
				finally { read.close(); }
			});
			throw failure;
		}

		CompletableFuture<Tile> finished = CompletableFuture.allOf(futures).handle((v, failure) -> {
			boolean completed = false;
			try (var scope = this.farView ? FluvialQueryOrigin.farView() : null) {
				if (failure != null) {
					throw failure instanceof CompletionException completion ? completion : new CompletionException(failure);
				}
				if (this.farView) FluvialQueryOrigin.checkInterrupted();
				this.applyFilters(tile, applyOptionalFilters, zoom, translateX, translateZ, null, null);
				if (overlay != null) {
					this.composeWithOverlay(tile, overlay, zoomed, zoom, translateX, translateZ);
					if (this.heightmap.levels().biomeRules.sites() && !zoomed && this.heightmap.managedLand() != null) {
						tile.setSites(BiomePatches.prepare(tile, this.heightmap, read.overlay()));
					}
				}
				if (!zoomed && this.heightmap.managedLand() != null) tile.setSnowCaps(SnowCaps.of(tile, this.heightmap.levels()));
				if (this.farView) FluvialQueryOrigin.checkInterrupted();
				completed = true;
				return tile;
			} finally {
				try { if (!completed) tile.close(); }
				finally { read.close(); }
			}
		});
		if (read.lease() == null) return finished;
		// Cancelling the returned future must not skip settlement of the pinned input or abandon its tile.
		var result = new CompletableFuture<Tile>();
		finished.whenComplete((ready, failure) -> {
			if (failure != null) result.completeExceptionally(failure);
			else if (!result.complete(ready)) ready.close();
		});
		return result;
	}

	// The overlay for one tile: null without an overlay (the only cost of REALISTIC off) or when it owns nothing near the tile.
	private record OverlayRead(@Nullable FluvialOverlay overlay, @Nullable FluvialOverlay.ReadLease lease, @Nullable FluvialOverlay view) {
		private static final OverlayRead NONE = new OverlayRead(null, null, null);

		void close() {
			try {
				if (this.view != this.overlay && this.view instanceof FluvialTile layer) layer.finish();
			} finally {
				if (this.lease != null) this.lease.close();
			}
		}
	}

	private OverlayRead overlayFor(Tile tile, boolean zoomed, float zoom, float translateX, float translateZ) {
		FluvialOverlay overlay = this.overlay;
		if (overlay == null) {
			return OverlayRead.NONE;
		}
		PendingTile request = zoomed ? null : this.starts.claim(tile.getX(), tile.getZ());
		int minX = this.overlayMinBlock(tile.getBlockX());
		int minZ = this.overlayMinBlock(tile.getBlockZ());
		int maxX = this.overlayMaxBlock(minX);
		int maxZ = this.overlayMaxBlock(minZ);
		float x0 = zoomed ? minX * zoom + translateX : minX;
		float z0 = zoomed ? minZ * zoom + translateZ : minZ;
		float x1 = zoomed ? maxX * zoom + translateX : maxX;
		float z1 = zoomed ? maxZ * zoom + translateZ : maxZ;
		var lease = overlay.retain(x0, z0, x1, z1);
		boolean retained = false;
		try {
			boolean touched = overlay.intersects(x0, z0, x1, z1, request);
			if (this.farView) FluvialQueryOrigin.checkInterrupted();
			if (!touched) return OverlayRead.NONE;
			FluvialOverlay view = !zoomed && overlay instanceof FluvialTile.Source source
				? source.forTile(this.tileSizeChunks.total()) : overlay;
			retained = true;
			return new OverlayRead(overlay, lease, view);
		} finally {
			if (!retained) lease.close();
		}
	}

	private int overlayMinBlock(int tileOrigin) {
		return tileOrigin - this.tileSizeBlocks.border();
	}

	private int overlayMaxBlock(int minBlock) {
		return minBlock + this.tileSizeBlocks.total() - 1;
	}
	
	/** A fill task borrows its own lane. Only terrain is evaluated ahead of the original column loop. */
	private void fill(Tile tile, @Nullable FluvialOverlay overlay, int chunkX, int chunkZ, int maxX, int maxZ,
			boolean zoomed, float zoom, float translateX, float translateZ) {
		if (chunkX >= maxX || chunkZ >= maxZ) return;
		Object scratch = overlay == null ? null : tile instanceof PreviewFrame frame ? frame.scratch.get(overlay) : overlay.newScratch();
		tile.bindBarLinks(scratch, chunkX, chunkZ, maxX, maxZ);
		var pool = this.idleTerrain;
		ChunkTerrain lane = pool == null ? null : pool.poll();
		if (lane == null) lane = new ChunkTerrain(this.heightmap);
		try {
			for (int cZ = chunkZ; cZ < maxZ; cZ++) {
				for (int cX = chunkX; cX < maxX; cX++) {
					lane.sample(tile.getChunkWriter(cX, cZ), zoomed, zoom, translateX, translateZ);
					Heightmap climate = lane.locateClimate(this.heightmap);
					Rivermap rivers = null;
					for (int i = 0; i < lane.cells.length; i++) {
						float worldX = lane.x[i], worldZ = lane.z[i];
						Cell cell = lane.cells[i];
						boolean owned = overlay instanceof FluvialTile view
							? view.selectForMark(worldX, worldZ, cX, cZ, i) : overlay != null && overlay.owns(worldX, worldZ);
						rivers = shape(this.heightmap, overlay, cell, worldX, worldZ, owned, scratch, rivers);
						climate.applyClimate(cell, worldX, worldZ, true);
						if (owned) FluvialMarks.afterClimate(overlay, cell, this.heightmap, worldX, worldZ);
					}
				}
			}
		} finally {
			lane.reset();
			if (pool != null) pool.offer(lane);
		}
	}

	/** The marks of an owned column, else its legacy rivers, on sampled terrain. Climate comes next. Takes the river map of the
	 * column before, or null, and returns the one to pass on. */
	@Nullable
	static Rivermap shape(Heightmap heightmap, @Nullable FluvialOverlay overlay, Cell cell, float x, float z, boolean owned,
			@Nullable Object scratch, @Nullable Rivermap rivers) {
		if (owned) {
			FluvialMarks.mark(overlay, heightmap, cell, x, z, scratch);
			VolcanoPopulator.modifyVolcanoType(cell, heightmap.levels());
		} else if (overlay != null && overlay.suppressesLegacyRivers(cell, x, z)) {
			VolcanoPopulator.modifyVolcanoType(cell, heightmap.levels());
		} else {
			rivers = Rivermap.get(cell, rivers, heightmap);
			heightmap.applyRivers(cell, x, z, rivers);
		}
		return rivers;
	}

	private static final class ChunkTerrain {
		private final Cell[] cells = new Cell[16 * 16];
		private final float[] x = new float[cells.length], z = new float[cells.length];
		private final TerrainBatch batch;
		private final ClimateModule.Batch climate;
		private final Heightmap climateView;

		ChunkTerrain(Heightmap heightmap) {
			this.batch = heightmap.terrainBatch(this.cells.length);
			this.climate = heightmap.climate().biomeNoise().batch(this.cells.length);
			this.climateView = climate == null ? heightmap : heightmap.withClimateBatch(climate);
		}

		Heightmap locateClimate(Heightmap heightmap) {
			return climate != null && batch.locate(climate, x, z, cells.length) ? climateView : heightmap;
		}

		void sample(Chunk chunk, boolean zoomed, float zoom, float translateX, float translateZ) {
			// Form each position separately: incrementing a scaled origin changes float rounding.
			for (int dz = 0; dz < 16; dz++) {
				int blockZ = chunk.getBlockZ() + dz;
				for (int dx = 0; dx < 16; dx++) {
					int blockX = chunk.getBlockX() + dx;
					int i = (dz << 4) + dx;
					this.x[i] = zoomed ? blockX * zoom + translateX : blockX;
					this.z[i] = zoomed ? blockZ * zoom + translateZ : blockZ;
					this.cells[i] = chunk.getCell(dx, dz);
				}
			}
			this.batch.chunkFilters(this.cells, this.x, this.z);
		}

		void reset() {
			Arrays.fill(this.cells, null);
			this.batch.reset();
		}
	}

	private void applyFilters(Tile tile, boolean applyOptionalFilters, float zoom, float translateX, float translateZ,
			@Nullable TileCost cost, @Nullable Runnable checkCancelled) {
		Runnable finish = () -> this.finishTerrain(tile, zoom, translateX, translateZ);
		if (checkCancelled != null && this.filters instanceof PlacementFilters placement) {
			placement.applyPlacement(tile, finish, cost, checkCancelled);
		} else if (cost == null) {
			this.filters.apply(tile, applyOptionalFilters, finish);
		} else {
			this.filters.apply(tile, applyOptionalFilters, finish, cost);
		}
	}

	private void finishTerrain(Tile tile, float zoom, float translateX, float translateZ) {
		if (!this.heightmap.needsTerrainFinish()) return;
		Cell[] cells = tile.getBacking();
		Size size = this.tileSizeBlocks;
		if (!this.heightmap.finishSeabed(cells, size.arraySize())) return;
		int originX = tile.getBlockX() - size.border();
		int originZ = tile.getBlockZ() - size.border();
		for (int z = 0; z < size.total(); z++) {
			float worldZ = (originZ + z) * zoom + translateZ;
			for (int x = 0; x < size.total(); x++) {
				float worldX = (originX + x) * zoom + translateX;
				this.heightmap.shapeShore(cells[size.indexOf(x, z)], worldX, worldZ);
			}
		}
	}

	// After the tile filters: the overlay's correction on every owned cell of the tile, border included, then steepness and
	// beach again if a height or terrain changed.
	private void composeWithOverlay(Tile tile, FluvialOverlay overlay, boolean zoomed, float zoom, float translateX, float translateZ) {
		Size size = this.tileSizeBlocks;
		Cell[] cells = tile.getBacking();
		int originX = tile.getBlockX() - size.border();
		int originZ = tile.getBlockZ() - size.border();
		boolean changed = false;
		Object scratch = tile instanceof PreviewFrame frame ? frame.scratch.get(overlay) : overlay.newScratch();
		tile.takeBarLinks(scratch);
		SideSteps steps = zoomed ? null : SideSteps.tile(scratch, cells, size.total(), originX, originZ, this.heightmap.levels());
		DesertBank bank = null;
		BeachPatch beach = null;
		for (int z = 0; z < size.total(); z++) {
			for (int x = 0; x < size.total(); x++) {
				int blockX = originX + x;
				int blockZ = originZ + z;
				float worldX = zoomed ? blockX * zoom + translateX : blockX;
				float worldZ = zoomed ? blockZ * zoom + translateZ : blockZ;
				if (overlay instanceof FluvialTile view
						? view.selectForPlacement(x, z, worldX, worldZ) : overlay.owns(worldX, worldZ)) {
					int index = size.indexOf(x, z);
					if (steps != null) steps.column(index);
					Cell cell = cells[index];
					if (this.heightmap.liveCrater(cell, worldX, worldZ)) continue;
					changed |= this.marksShores ? overlay.composeWithShores(cell, worldX, worldZ, scratch) : overlay.compose(cell, worldX, worldZ, scratch);
					if (!zoomed && this.heightmap.levels().riverFaceCover && RiverCover.needsPatch(cell)) {
						if (beach == null) beach = new BeachPatch();
						beach.add(index);
					}
					if (!zoomed && RiverDeposit.oasis(cell.fluvialReach) && cell.fluvialSurface() && cell.fluvialRill == null) {
						if (bank == null) bank = new DesertBank();
						bank.add(index);
					}
				}
			}
		}
		if (!zoomed) SideSteps.finish(scratch);
		if (beach != null) beach.finish(cells, size.total(), this.heightmap.levels());
		if (bank != null) bank.finish(cells, size.total());
		if (changed) {
			this.filters.reapplyRequiredFilters(tile);
		}
	}
	
	private Tile makeTile(int x, int z) {
		return new Tile(x, z, this.tileChunks, this.tileBorder, this.tileSizeBlocks, this.tileSizeChunks, this.cellPool.later(this.tileSizeBlocks.arraySize()), this.chunkPool.later(this.tileSizeChunks.arraySize()), false);
	}

	/** Retains the transform only for an open preview. The padded cells already contain its neighbours. */
	private final class PreviewFrame extends Tile implements BiomeGround.Frame {
		private final float scale, left, top;
		private final @Nullable FluvialScratch scratch = overlay == null ? null : new FluvialScratch();
		private final CellLookup outside = this::sampleOutside;
		private final BiomePatches.Window sites = BiomePatches.Window.preview(this::worldCell, this.getBlockSize(), overlay);

		@Override public BiomePatches.Window cells() { return this.sites; }

		private PreviewFrame(float scale, float left, float top) {
			super(0, 0, TileGenerator.this.tileChunks, TileGenerator.this.tileBorder, TileGenerator.this.tileSizeBlocks, TileGenerator.this.tileSizeChunks,
				TileGenerator.this.cellPool.later(TileGenerator.this.tileSizeBlocks.arraySize()), TileGenerator.this.chunkPool.later(TileGenerator.this.tileSizeChunks.arraySize()), false);
			this.scale = scale;
			this.left = left;
			this.top = top;
		}

		@Override
		public int spacing() {
			return Math.max(1, Math.round(this.scale));
		}

		@Override
		public boolean solved(int x, int z) {
			return overlay != null && overlay.owns(x * this.scale + this.left, z * this.scale + this.top);
		}

		@Override public int worldX(int x) { return (int) Math.floor(x * this.scale + this.left); }
		@Override public int worldZ(int z) { return (int) Math.floor(z * this.scale + this.top); }

		@Override
		public Cell worldCell(int x, int z) {
			int px = Math.round((x - this.left) / this.scale), pz = Math.round((z - this.top) / this.scale);
			int min = -this.getBlockSize().border(), max = this.getBlockSize().upperBorder();
			if (px >= min && pz >= min && px < max && pz < max && this.worldX(px) == x && this.worldZ(pz) == z) return this.lookup(px, pz);
			return this.sites.outside(x, z, this.outside);
		}

		private Cell sampleOutside(int x, int z) {
			var other = new Cell.BiomeSample();
			if (overlay == null || !overlay.owns(x, z)) {
				heightmap.apply(other, x, z, true);
				return other;
			}
			Object scratch = this.scratch.get(overlay);
			heightmap.applyTerrainForFilters(other, x, z);
			shape(heightmap, overlay, other, x, z, true, scratch, null);
			heightmap.applyClimate(other, x, z, true);
			FluvialMarks.afterClimate(overlay, other, heightmap, x, z);
			heightmap.finishTerrain(other, x, z);
			if (!heightmap.liveCrater(other, x, z)) overlay.compose(other, x, z, scratch);
			return other;
		}

		@Override
		public Cell lookup(int x, int z) {
			int border = this.getBlockSize().border();
			return this.getCellRaw(x + border, z + border);
		}
	}
	
    private static int getBatchSize(int batchCount, Size chunkSize) {
        int batchSize = chunkSize.total() / batchCount;
        if (batchSize * batchCount < chunkSize.total()) {
            ++batchSize;
        }
        return batchSize;
    }
}
