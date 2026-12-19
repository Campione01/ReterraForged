package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.concurrent.pool.ArrayPool;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile.Chunk;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;

public class TileGenerator {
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
	private Executor executor = ThreadPools.WORLD_GEN;
	@Nullable
	private final FluvialOverlay overlay;
	private final boolean farView;
	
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
		this.farView = farView && overlay != null;
		this.filters = filters;
		this.cellPool = ArrayPool.of(100, (length) -> {
			Cell[] cells = new Cell[length];
			for(int i = 0; i < cells.length; i++) {
				cells[i] = new Cell();
			}
			return cells;
		});
		this.chunkPool = ArrayPool.of(100, Chunk[]::new);
		this.tileChunks = tileChunks;
		this.tileBorder = tileBorder;
		this.tileSizeBlocks = Size.blocks(tileChunks, tileBorder);
		this.tileSizeChunks = Size.chunks(tileChunks, tileBorder);
		this.batchSize = getBatchSize(batchCount, this.tileSizeChunks);
		this.batchCount = batchCount;
	}
	
	public Heightmap getHeightmap() {
		return this.heightmap;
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
	
	public void close() {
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
						this.fillWithOverlay(tile, placement, chunkX, chunkZ, maxX, maxZ, false, 1.0F, 0.0F, 0.0F);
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

	private CompletableFuture<Tile> generateTile(int tileX, int tileZ, boolean zoomed, float zoom, float translateX, float translateZ, boolean applyOptionalFilters) {
		Tile tile;
		Executor executor = this.executor;
		OverlayRead read;
		try (var scope = this.farView ? FluvialQueryOrigin.farView() : null) {
			if (this.farView) FluvialQueryOrigin.checkInterrupted();
			tile = this.makeTile(tileX, tileZ);
			try {
				read = this.overlayFor(tile, zoomed, zoom, translateX, translateZ);
			} catch (RuntimeException | Error failure) {
				tile.close();
				throw failure;
			}
		}
		FluvialOverlay overlay = read.overlay();

		CompletableFuture<?>[] futures = new CompletableFuture<?>[this.batchCount * this.batchCount];
		try {
			for (int batchZ = 0; batchZ < this.batchCount; batchZ++) {
				for (int batchX = 0; batchX < this.batchCount; batchX++) {
					int chunkX = batchX * this.batchSize;
					int chunkZ = batchZ * this.batchSize;
					futures[batchX * this.batchCount + batchZ] = CompletableFuture.runAsync(() -> {
						try (var scope = this.farView ? FluvialQueryOrigin.farView() : null) {
							if (this.farView) FluvialQueryOrigin.checkInterrupted();
							int maxX = Math.min(this.tileSizeChunks.total(), chunkX + this.batchSize);
							int maxZ = Math.min(this.tileSizeChunks.total(), chunkZ + this.batchSize);
							if (overlay != null) {
								this.fillWithOverlay(tile, overlay, chunkX, chunkZ, maxX, maxZ, zoomed, zoom, translateX, translateZ);
							} else {
								this.fillWithoutOverlay(tile, chunkX, chunkZ, maxX, maxZ, zoomed, zoom, translateX, translateZ);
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
				}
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

	private void fillWithoutOverlay(Tile tile, int chunkX, int chunkZ, int maxX, int maxZ, boolean zoomed, float zoom, float translateX, float translateZ) {
		for (int cZ = chunkZ; cZ < maxZ; cZ++) {
			for (int cX = chunkX; cX < maxX; cX++) {
				Chunk chunk = tile.getChunkWriter(cX, cZ);
				Rivermap rivers = null;
				for (int dz = 0; dz < 16; dz++) {
					for (int dx = 0; dx < 16; dx++) {
						int blockX = chunk.getBlockX() + dx;
						int blockZ = chunk.getBlockZ() + dz;
						float worldX = zoomed ? blockX * zoom + translateX : blockX;
						float worldZ = zoomed ? blockZ * zoom + translateZ : blockZ;
						Cell cell = chunk.getCell(dx, dz);

						this.heightmap.applyTerrainForFilters(cell, worldX, worldZ);
						rivers = Rivermap.get(cell, rivers, this.heightmap);
						this.heightmap.applyRivers(cell, worldX, worldZ, rivers);
						this.heightmap.applyClimate(cell, worldX, worldZ, true);
					}
				}
			}
		}
	}

	// The overlay for one tile: null without an overlay (the only cost of REALISTIC off) or when it owns nothing near the tile.
	private record OverlayRead(@Nullable FluvialOverlay overlay, @Nullable FluvialOverlay.ReadLease lease) {
		private static final OverlayRead NONE = new OverlayRead(null, null);

		void close() {
			if (this.lease != null) this.lease.close();
		}
	}

	private OverlayRead overlayFor(Tile tile, boolean zoomed, float zoom, float translateX, float translateZ) {
		FluvialOverlay overlay = this.overlay;
		if (overlay == null) {
			return OverlayRead.NONE;
		}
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
			boolean touched = overlay.intersects(x0, z0, x1, z1);
			if (this.farView) FluvialQueryOrigin.checkInterrupted();
			if (!touched) return OverlayRead.NONE;
			retained = true;
			return new OverlayRead(overlay, lease);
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
	
	// The cell fill of one batch with an overlay: legacy rivers only where the overlay does not own the node. Coordinates are
	// computed exactly as in the fill without an overlay.
	private void fillWithOverlay(Tile tile, FluvialOverlay overlay, int chunkX, int chunkZ, int maxX, int maxZ, boolean zoomed, float zoom, float translateX, float translateZ) {
		Object scratch = overlay.newScratch();
		for (int cZ = chunkZ; cZ < maxZ; cZ++) {
			for (int cX = chunkX; cX < maxX; cX++) {
				Chunk chunk = tile.getChunkWriter(cX, cZ);
				Rivermap rivers = null;
				for (int dz = 0; dz < 16; dz++) {
					for (int dx = 0; dx < 16; dx++) {
						int blockX = chunk.getBlockX() + dx;
						int blockZ = chunk.getBlockZ() + dz;
						float worldX = zoomed ? blockX * zoom + translateX : blockX;
						float worldZ = zoomed ? blockZ * zoom + translateZ : blockZ;
						Cell cell = chunk.getCell(dx, dz);
						
						this.heightmap.applyTerrainForFilters(cell, worldX, worldZ);
						boolean owned = overlay.owns(worldX, worldZ);
						if (owned) {
							FluvialMarks.mark(overlay, this.heightmap, cell, worldX, worldZ, scratch);
							VolcanoPopulator.modifyVolcanoType(cell, this.heightmap.levels());
						} else if (overlay.suppressesLegacyRivers(cell, worldX, worldZ)) {
							VolcanoPopulator.modifyVolcanoType(cell, this.heightmap.levels());
						} else {
							rivers = Rivermap.get(cell, rivers, this.heightmap);
							this.heightmap.applyRivers(cell, worldX, worldZ, rivers);
						}
						this.heightmap.applyClimate(cell, worldX, worldZ, true);
						if (owned) {
							FluvialMarks.afterClimate(cell, this.heightmap, overlay.landTemperature());
						}
					}
				}
			}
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
		Object scratch = overlay.newScratch();
		for (int z = 0; z < size.total(); z++) {
			for (int x = 0; x < size.total(); x++) {
				int blockX = originX + x;
				int blockZ = originZ + z;
				float worldX = zoomed ? blockX * zoom + translateX : blockX;
				float worldZ = zoomed ? blockZ * zoom + translateZ : blockZ;
				if (overlay.owns(worldX, worldZ)) {
					changed |= overlay.compose(cells[size.indexOf(x, z)], worldX, worldZ, scratch);
				}
			}
		}
		if (changed) {
			this.filters.reapplyRequiredFilters(tile);
		}
	}
	
	private Tile makeTile(int x, int z) {
		return new Tile(x, z, this.tileChunks, this.tileBorder, this.tileSizeBlocks, this.tileSizeChunks, this.cellPool.get(this.tileSizeBlocks.arraySize()), this.chunkPool.get(this.tileSizeChunks.arraySize()));
	}
	
    private static int getBatchSize(int batchCount, Size chunkSize) {
        int batchSize = chunkSize.total() / batchCount;
        if (batchSize * batchCount < chunkSize.total()) {
            ++batchSize;
        }
        return batchSize;
    }
}
