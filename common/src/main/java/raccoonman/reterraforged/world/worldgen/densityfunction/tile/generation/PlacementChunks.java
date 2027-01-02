package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.HashCommon;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Modifier;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

/**
 * The columns of one fixed placement view as the tile filters receive them, chunk by chunk. Neighbouring padded tiles share
 * most of their borders, so a chunk stays here until newer ones take its place. Safe for all lanes of one run; never hand it
 * to a second view, whose marks differ.
 */
public final class PlacementChunks {
	private static final int SIDE = 16;
	static final int COLUMNS = SIDE * SIDE;
	/** The planes with their headers, the chunk, the map node with its key, and the queue node. */
	public static final int CHUNK_BYTES = 2 * (Float.BYTES * COLUMNS + 16) + COLUMNS / Byte.SIZE + 16 + 128;
	private static final Modifier UNIT_HEIGHT = height -> 1.0F;

	/** One chunk in row order: normalized heights before the filters, the part of the filters' modifier that the height does not
	 * change, and one bit per column that keeps its height. Null until a lane has sampled it, read-only from then on. */
	static final class Columns {
		float[] height, strength;
		long[] masked;
		/** A lane is sampling this chunk. */
		private volatile boolean taken;
	}

	private final Heightmap heightmap;
	private final FluvialOverlay overlay;
	private final int capacity;
	private final ConcurrentHashMap<Long, Columns> chunks;
	private final ConcurrentLinkedQueue<Long> order = new ConcurrentLinkedQueue<>();
	private final AtomicInteger held = new AtomicInteger();

	/** @param overlay a view that is resolved everywhere
	 * @param capacity the most chunks to keep, at {@link #CHUNK_BYTES} each */
	public PlacementChunks(Heightmap heightmap, FluvialOverlay overlay, int capacity) {
		if (overlay instanceof FluvialOverlay.Lazy) throw new IllegalArgumentException("Placement needs a fixed overlay");
		this.heightmap = heightmap;
		this.overlay = Objects.requireNonNull(overlay);
		this.capacity = capacity;
		this.chunks = new ConcurrentHashMap<>(Math.max(16, capacity));
	}

	/** A sampled chunk. After a failed or cancelled sampling the next lane that needs the chunk samples it again.
	 * @param wait whether to wait, about a millisecond, for a chunk that another lane is sampling
	 * @return null for such a chunk without {@code wait} */
	@Nullable Columns get(int chunkX, int chunkZ, Sampler sampler, boolean wait) {
		// The hash of a Long folds its halves, so without the mixing all chunks of a diagonal would share a bin.
		long key = HashCommon.mix((long) chunkX << 32 | Integer.toUnsignedLong(chunkZ));
		var columns = this.chunks.get(key);
		if (columns == null) columns = this.chunks.computeIfAbsent(key, at -> new Columns());
		if (!wait && columns.taken) return null;
		synchronized (columns) {
			if (columns.height != null) return columns;
			columns.taken = true;
			try {
				sampler.chunk(chunkX, chunkZ, columns);
			} finally {
				columns.taken = false;
			}
		}
		this.order.add(key);
		this.held.incrementAndGet();
		while (this.held.get() > this.capacity) {
			var oldest = this.order.poll();
			if (oldest == null) break;
			this.chunks.remove(oldest);
			this.held.decrementAndGet();
		}
		return columns;
	}

	Sampler sampler() {
		return new Sampler();
	}

	/** The scratch of one lane. */
	final class Sampler {
		private final Cell[] cells = new Cell[COLUMNS];
		private final float[] xs = new float[COLUMNS], zs = new float[COLUMNS];
		private final TerrainBatch terrain = PlacementChunks.this.heightmap.terrainBatch(COLUMNS);
		private final FluvialOverlay view = PlacementChunks.this.overlay instanceof RealisticFluvialOverlay nativeView
			? nativeView.placementLane() : PlacementChunks.this.overlay;
		private final Object scratch = this.view.newScratch();
		private final ClimateModule.LastRegion region = new ClimateModule.LastRegion();

		private Sampler() {
			for (int i = 0; i < COLUMNS; i++) this.cells[i] = new Cell();
		}

		/** Queues a column for {@link #sample}. */
		void column(int i, int x, int z) {
			this.cells[i].reset();
			this.xs[i] = x;
			this.zs[i] = z;
		}

		private void chunk(int chunkX, int chunkZ, Columns columns) {
			for (int i = 0; i < COLUMNS; i++) this.column(i, (chunkX << 4) + i % SIDE, (chunkZ << 4) + i / SIDE);
			this.sample(COLUMNS, false);
			var height = new float[COLUMNS];
			var strength = new float[COLUMNS];
			var masked = new long[COLUMNS / Long.SIZE];
			for (int i = 0; i < COLUMNS; i++) {
				Cell cell = this.cells[i];
				height[i] = cell.height;
				strength[i] = UNIT_HEIGHT.modify(cell, 1.0F);
				if (cell.erosionMask) masked[i >>> 6] |= 1L << i;
			}
			columns.height = height;
			columns.strength = strength;
			columns.masked = masked;
		}

		/** The first n queued columns as the tile fill leaves them, as far as a height can depend on it.
		 * @param finish whether the terrain finish reads them as well, and not only the filters */
		private void sample(int n, boolean finish) {
			var heightmap = PlacementChunks.this.heightmap;
			var overlay = this.view;
			if (overlay instanceof RealisticFluvialOverlay) this.terrain.placement(this.cells, this.xs, this.zs, n);
			else if (!finish) this.terrain.chunkFilters(this.cells, this.xs, this.zs);
			else this.terrain.filters(this.cells, this.xs, this.zs, n);
			Rivermap rivers = null;
			for (int i = 0; i < n; i++) {
				Cell cell = this.cells[i];
				float x = this.xs[i], z = this.zs[i];
				boolean owned = overlay.owns(x, z);
				if (owned && !finish) {
					FluvialMarks.lock(overlay, heightmap, cell, x, z, this.scratch);
					VolcanoPopulator.modifyVolcanoType(cell, heightmap.levels());
				} else {
					rivers = TileGenerator.shape(heightmap, overlay, cell, x, z, owned, this.scratch, rivers);
				}
				if (climateReachesHeight(cell.terrain)) heightmap.climate().applyCoast(cell, x, z, this.region);
			}
		}

		/** Applies the terrain finish to the first n queued columns. Read each result with {@link #height}.
		 * @param filtered their normalized heights after the filters */
		void finish(float[] filtered, int n) {
			this.sample(n, true);
			for (int i = 0; i < n; i++) {
				this.cells[i].height = filtered[i];
				PlacementChunks.this.heightmap.finishTerrain(this.cells[i], this.xs[i], this.zs[i]);
			}
		}

		float height(int i) {
			return this.cells[i].height;
		}

		/** Drops what the lane keeps between samples of one tile. */
		void reset() {
			this.terrain.reset();
		}
	}

	/**
	 * Climate writes no height. All it can do to the terrain is to turn land into coast, and coast under water into ocean. The
	 * filters and the finish treat both like any terrain with the modifier 1 that is no lake, wetland or deep ocean, so only land
	 * that is something else needs the climate.
	 */
	private static boolean climateReachesHeight(Terrain terrain) {
		return terrain.isOverground()
			&& (terrain.erosionModifier() != 1.0F || terrain.isWetland() || terrain.isLake() || terrain.isDeepOcean());
	}
}
