package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.concurrent.pool.ArrayPool;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

/** Generates one quick, unfiltered terrain preview frame while retaining REALISTIC overlay marks. */
final class PreviewTerrainGenerator {
	private static final int FILL_TASKS = 16;
	private static final ArrayPool<Cell> CELL_POOL = ArrayPool.of(4, length -> {
		Cell[] cells = new Cell[length];
		for (int i = 0; i < cells.length; i++) {
			cells[i] = new Cell();
		}
		return cells;
	});
	private static final ArrayPool<Tile.Chunk> CHUNK_POOL = ArrayPool.of(8, length -> new Tile.Chunk[length]);

	private PreviewTerrainGenerator() {
	}

	/** A failed mark step releases the generated tile instead of retaining pooled resources. */
	static MarkedTile marked(Tile tile, @Nullable FluvialResult result, float originX, float originZ, float step, int size,
		BooleanSupplier current) {
		try {
			return new MarkedTile(tile, RealisticMarks.of(result, originX, originZ, step, size, current));
		} catch (RuntimeException | Error failure) {
			tile.close();
			throw failure;
		}
	}

	record MarkedTile(Tile tile, @Nullable RealisticMarks marks) {
	}

	static CompletableFuture<Tile> generateRaw(GeneratorContext context, int tileChunks, int tileBorder, float centerX, float centerZ,
		float sampleScale, Executor executor, BooleanSupplier current) {
		Heightmap heightmap = context.generator.getHeightmap();
		Size blocks = Size.blocks(tileChunks, tileBorder);
		Size chunks = Size.chunks(tileChunks, tileBorder);
		float translateX = centerX - blocks.size() * sampleScale / 2.0F;
		float translateZ = centerZ - blocks.size() * sampleScale / 2.0F;
		Tile tile = new Tile(0, 0, tileChunks, tileBorder, blocks, chunks, CELL_POOL.get(blocks.arraySize()), CHUNK_POOL.get(chunks.arraySize()));

		OverlayRead read;
		try {
			read = overlayFor(context.generator.getFluvialOverlay(), blocks, sampleScale, translateX, translateZ);
		} catch (RuntimeException | Error failure) {
			tile.close();
			throw failure;
		}

		CompletableFuture<Tile> result = new CompletableFuture<>();
		BooleanSupplier active = () -> !result.isCancelled() && current.getAsBoolean();
		try {
			CompletableFuture<Tile> work = fillAndFinish(context, heightmap, tile, read.overlay(), blocks, sampleScale,
				translateX, translateZ, executor, active);
			work.whenComplete((ready, failure) -> {
				try {
					read.close();
				} finally {
					Throwable cause = unwrap(failure);
					if (cause != null) {
						tile.close();
						result.completeExceptionally(cause);
					} else if (result.isCancelled() || !result.complete(ready)) {
						ready.close();
					}
				}
			});
		} catch (RuntimeException | Error failure) {
			try {
				read.close();
			} finally {
				tile.close();
			}
			throw failure;
		}
		return result;
	}

	private static CompletableFuture<Tile> fillAndFinish(GeneratorContext context, Heightmap heightmap, Tile tile,
		@Nullable FluvialOverlay overlay, Size blocks, float sampleScale, float translateX, float translateZ,
		Executor executor, BooleanSupplier current) {
		CompletableFuture<Void> filled = fill(tile, heightmap, overlay, sampleScale, translateX, translateZ, executor, current);
		return filled.thenApply(ignored -> {
			checkCurrent(current);
			WorldFilters filters = new WorldFilters(context);
			try {
				finish(tile, heightmap, filters, overlay, sampleScale, translateX, translateZ, current);
			} finally {
				filters.close();
			}
			return tile;
		});
	}

	private static CompletableFuture<Void> fill(Tile tile, Heightmap heightmap, @Nullable FluvialOverlay overlay,
		float sampleScale, float translateX, float translateZ, Executor executor, BooleanSupplier current) {
		Size chunkSize = tile.getChunksSize();
		int totalChunks = chunkSize.total();
		List<Runnable> tasks = new ArrayList<>();
		int rowsPerTask = Math.max(1, ceilDiv(totalChunks, FILL_TASKS));
		for (int start = 0; start < totalChunks; start += rowsPerTask) {
			int fromChunk = start;
			int toChunk = Math.min(totalChunks, start + rowsPerTask);
			tasks.add(() -> {
				try {
					Object scratch = overlay == null ? null : overlay.newScratch();
					for (int chunkZ = fromChunk; chunkZ < toChunk; chunkZ++) {
						checkCurrent(current);
						for (int chunkX = 0; chunkX < totalChunks; chunkX++) {
							if ((chunkX & 3) == 0) checkCurrent(current);
							Tile.Chunk chunk = tile.getChunkWriter(chunkX, chunkZ);
							Rivermap rivers = null;
							for (int dz = 0; dz < 16; dz++) {
								for (int dx = 0; dx < 16; dx++) {
									int blockX = chunk.getBlockX() + dx;
									int blockZ = chunk.getBlockZ() + dz;
									float worldX = blockX * sampleScale + translateX;
									float worldZ = blockZ * sampleScale + translateZ;
									Cell cell = chunk.getCell(dx, dz);
									heightmap.applyRawTerrainForFilters(cell, worldX, worldZ);
									if (overlay != null) {
										boolean owned = overlay.owns(worldX, worldZ);
										if (owned) {
											FluvialMarks.mark(overlay, heightmap, cell, worldX, worldZ, scratch);
											VolcanoPopulator.modifyVolcanoType(cell, heightmap.levels());
										} else if (overlay.suppressesLegacyRivers(cell, worldX, worldZ)) {
											VolcanoPopulator.modifyVolcanoType(cell, heightmap.levels());
										} else {
											rivers = Rivermap.get(cell, rivers, heightmap);
											heightmap.applyRivers(cell, worldX, worldZ, rivers);
										}
										heightmap.applyClimate(cell, worldX, worldZ, true);
										if (owned) FluvialMarks.afterClimate(cell, heightmap, overlay.landTemperature());
									} else {
										rivers = Rivermap.get(cell, rivers, heightmap);
										heightmap.applyRivers(cell, worldX, worldZ, rivers);
										heightmap.applyClimate(cell, worldX, worldZ, true);
									}
								}
							}
						}
					}
				} finally {
					CellSampler.clearThreadLocalCache();
				}
			});
		}
		return submitAll(tasks, executor);
	}

	private static void finish(Tile tile, Heightmap heightmap, WorldFilters filters, @Nullable FluvialOverlay overlay,
		float sampleScale, float translateX, float translateZ, BooleanSupplier current) {
		filters.apply(tile, false, () -> finishTerrain(heightmap, tile, sampleScale, translateX, translateZ));
		if (overlay == null) return;
		checkCurrent(current);
		Size size = tile.getBlockSize();
		Cell[] cells = tile.getBacking();
		int originX = tile.getBlockX() - size.border();
		int originZ = tile.getBlockZ() - size.border();
		boolean changed = false;
		Object scratch = overlay.newScratch();
		for (int z = 0; z < size.total(); z++) {
			for (int x = 0; x < size.total(); x++) {
				int blockX = originX + x;
				int blockZ = originZ + z;
				float worldX = blockX * sampleScale + translateX;
				float worldZ = blockZ * sampleScale + translateZ;
				if (overlay.owns(worldX, worldZ)) {
					changed |= overlay.compose(cells[size.indexOf(x, z)], worldX, worldZ, scratch);
				}
			}
		}
		if (changed) filters.reapplyRequiredFilters(tile);
	}

	private static void finishTerrain(Heightmap heightmap, Tile tile, float sampleScale, float translateX, float translateZ) {
		if (!heightmap.needsTerrainFinish()) return;
		Cell[] cells = tile.getBacking();
		Size size = tile.getBlockSize();
		if (!heightmap.finishSeabed(cells, size.arraySize())) return;
		int originX = tile.getBlockX() - size.border();
		int originZ = tile.getBlockZ() - size.border();
		for (int z = 0; z < size.total(); z++) {
			float worldZ = (originZ + z) * sampleScale + translateZ;
			for (int x = 0; x < size.total(); x++) {
				float worldX = (originX + x) * sampleScale + translateX;
				heightmap.shapeShore(cells[size.indexOf(x, z)], worldX, worldZ);
			}
		}
	}

	private static OverlayRead overlayFor(@Nullable FluvialOverlay overlay, Size blocks, float sampleScale,
		float translateX, float translateZ) {
		if (overlay == null) return OverlayRead.NONE;
		int minX = -blocks.border();
		int minZ = -blocks.border();
		int maxX = minX + blocks.total() - 1;
		int maxZ = minZ + blocks.total() - 1;
		float x0 = minX * sampleScale + translateX;
		float z0 = minZ * sampleScale + translateZ;
		float x1 = maxX * sampleScale + translateX;
		float z1 = maxZ * sampleScale + translateZ;
		FluvialOverlay.ReadLease lease = overlay.retain(x0, z0, x1, z1);
		boolean retained = false;
		try {
			if (!overlay.intersects(x0, z0, x1, z1)) return OverlayRead.NONE;
			retained = true;
			return new OverlayRead(overlay, lease);
		} finally {
			if (!retained) lease.close();
		}
	}

	private static CompletableFuture<Void> submitAll(List<Runnable> tasks, Executor executor) {
		List<CompletableFuture<Void>> futures = new ArrayList<>(tasks.size());
		RuntimeException rejection = null;
		for (Runnable task : tasks) {
			try {
				futures.add(CompletableFuture.runAsync(task, executor));
			} catch (RuntimeException failure) {
				rejection = failure;
				break;
			}
		}
		CompletableFuture<Void> accepted = futures.isEmpty() ? CompletableFuture.completedFuture(null)
			: CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]));
		if (rejection == null) return accepted;
		RuntimeException cause = rejection;
		return accepted.thenCompose(ignored -> CompletableFuture.failedFuture(cause));
	}

	private static void checkCurrent(BooleanSupplier current) {
		if (!current.getAsBoolean()) throw new CancellationException("Preview generation superseded");
	}

	private static int ceilDiv(int value, int divisor) {
		return (value + divisor - 1) / divisor;
	}

	@Nullable
	private static Throwable unwrap(@Nullable Throwable failure) {
		Throwable cause = failure;
		while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
		return cause;
	}

	private record OverlayRead(@Nullable FluvialOverlay overlay, @Nullable FluvialOverlay.ReadLease lease) {
		private static final OverlayRead NONE = new OverlayRead(null, null);

		void close() {
			if (this.lease != null) this.lease.close();
		}
	}
}
