package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;

import org.jetbrains.annotations.Nullable;

/**
 * World-scoped LAND bits of the fixed 16-block grid, shared by every flood, every coarse connection check and every nearest-land
 * search of one world. A bit is a pure function of the world's terrain, so who samples it, in which order and on which thread
 * changes no answer.
 * <p>
 * Nobody waits here. A caller that needs a bit nobody has stored yet samples it itself. A sampling pool only looks ahead: the
 * first time a caller enters a tile, that tile and the ring around it are handed to the pool once, and its workers store what is
 * still missing. A worker that is slow, descheduled or gone costs look-ahead, never the caller's progress.
 */
final class LandGrid {
	static final int SHIFT = 5, SIDE = 1 << SHIFT, MASK = SIDE - 1, WORDS = SIDE * SIDE / Long.SIZE;
	private static final long TILE_BYTES = 2L * (16 + 8L * WORDS) + 96;
	private final ConcurrentHashMap<Long, Tile> tiles = new ConcurrentHashMap<>();
	private final LongAdder terrainSamples = new LongAdder();
	private volatile @Nullable Executor pool;
	private volatile int ring = 1;
	/** Test hook: runs on the storing thread after each word update of a stored bit, so a test can look between the two. */
	static volatile @Nullable Runnable afterWordStored;

	/**
	 * Tiles are then sampled ahead by the pool's workers: each tile a caller enters and the ring of tiles around it. The pool's
	 * {@code execute} is called on the flooding thread: it must not block on anything a worker can hold ({@link LandSamplers}).
	 */
	void samplingPool(@Nullable Executor pool, int ring) {
		if (ring < 0) throw new IllegalArgumentException("Negative prefetch ring");
		this.pool = pool;
		this.ring = ring;
	}

	long terrainSamples() { return this.terrainSamples.sum(); }
	int tileCount() { return this.tiles.size(); }
	long retainedBytes() { return 64L + TILE_BYTES * this.tiles.size(); }
	void clear() { this.tiles.clear(); }

	/** One caller's last tile: floods and connection checks walk tile by tile, so most lookups skip the shared map. */
	static final class Cursor {
		private long key = Long.MIN_VALUE;
		private @Nullable Tile tile;
	}

	/**
	 * LAND at the 16-grid node. A missing bit is sampled here, through the caller's confined sampler; {@code terrain} is the
	 * thread-safe sampler of the same terrain the pool may look ahead with, or null for no look-ahead.
	 */
	boolean land(Cursor cursor, int gx, int gz, TerrainSurfaceSampler local, @Nullable TerrainSurfaceSampler terrain, TerrainSurfaceSampler.Sample scratch) {
		Tile tile = enter(cursor, gx, gz, terrain);
		int bit = bit(gx, gz);
		if (tile.known(bit)) return tile.land(bit);
		local.sample(gx * GeodesicLandRegion.FINE_SPACING, gz * GeodesicLandRegion.FINE_SPACING, scratch);
		this.terrainSamples.increment();
		boolean land = scratch.land();
		tile.set(bit, land);
		return land;
	}

	/** 1 LAND, 0 not LAND, -1 when nobody has stored the node's bit; never samples and never asks the pool. */
	int peek(Cursor cursor, int gx, int gz) {
		long key = key(gx >> SHIFT, gz >> SHIFT);
		Tile tile = cursor.key == key ? cursor.tile : this.tiles.get(key);
		if (tile == null) return -1;
		cursor.key = key;
		cursor.tile = tile;
		int bit = bit(gx, gz);
		return !tile.known(bit) ? -1 : tile.land(bit) ? 1 : 0;
	}

	/** Stores a bit its caller knows from the same terrain (a stored sample, its own sampling). */
	void store(Cursor cursor, int gx, int gz, boolean land) {
		enter(cursor, gx, gz, null).set(bit(gx, gz), land);
	}

	private Tile enter(Cursor cursor, int gx, int gz, @Nullable TerrainSurfaceSampler terrain) {
		int tx = gx >> SHIFT, tz = gz >> SHIFT;
		long key = key(tx, tz);
		Tile tile = cursor.key == key ? cursor.tile : null;
		if (tile != null) return tile;
		tile = tile(key, tx, tz);
		cursor.key = key;
		cursor.tile = tile;
		Executor workers = this.pool;
		if (workers != null && terrain != null && (!tile.ahead || tile.requested == 0)) lookAhead(tile, terrain, workers);
		return tile;
	}

	private void lookAhead(Tile center, TerrainSurfaceSampler terrain, Executor workers) {
		center.ahead = true;
		request(center, terrain, workers);
		int r = this.ring;
		for (int dz = -r; dz <= r; dz++) for (int dx = -r; dx <= r; dx++) {
			if ((dx | dz) == 0) continue;
			int nx = center.tx + dx, nz = center.tz + dz;
			request(tile(key(nx, nz), nx, nz), terrain, workers);
		}
	}

	private void request(Tile tile, TerrainSurfaceSampler terrain, Executor workers) {
		if (!Tile.REQUESTED.compareAndSet(tile, 0, 1)) return;
		try {
			workers.execute(new Fill(tile, this, terrain));
		} catch (RejectedExecutionException closing) {
			tile.requested = 0;
		}
	}

	private Tile tile(long key, int tx, int tz) {
		Tile tile = this.tiles.get(key);
		return tile != null ? tile : this.tiles.computeIfAbsent(key, ignored -> new Tile(tx, tz));
	}

	// Packed coordinates hash badly as Long (x ^ z); the bijective mix spreads them across the map's bins.
	private static long key(int tx, int tz) { return it.unimi.dsi.fastutil.HashCommon.mix(GeodesicLandRegion.pack(tx, tz)); }

	private static int bit(int gx, int gz) { return (gz & MASK) << SHIFT | gx & MASK; }

	/** A worker's pass over one tile: every bit nobody has stored yet. Nobody waits for it. */
	private static final class Fill implements LandSamplers.Task {
		private final Tile tile;
		private final LandGrid grid;
		private final TerrainSurfaceSampler terrain;

		Fill(Tile tile, LandGrid grid, TerrainSurfaceSampler terrain) { this.tile = tile; this.grid = grid; this.terrain = terrain; }

		@Override
		public void dropped() { this.tile.requested = 0; }

		@Override
		public void run() {
			boolean filled = false;
			long sampled = 0;
			try {
				var sample = new TerrainSurfaceSampler.Sample();
				for (int word = 0; word < WORDS; word++) {
					if (Thread.currentThread().isInterrupted()) return;
					for (long missing = ~this.tile.known.get(word); missing != 0; missing &= missing - 1) {
						int bit = word << 6 | Long.numberOfTrailingZeros(missing);
						if (this.tile.known(bit)) continue;
						int gx = this.tile.tx * SIDE + (bit & MASK), gz = this.tile.tz * SIDE + (bit >>> SHIFT);
						this.terrain.sample(gx * GeodesicLandRegion.FINE_SPACING, gz * GeodesicLandRegion.FINE_SPACING, sample);
						sampled++;
						this.tile.set(bit, sample.land());
					}
				}
				filled = true;
			} catch (RuntimeException failed) {
				// Look-ahead only: whoever needs the tile's bits samples them, and the next caller to enter the tile asks again.
			} finally {
				this.grid.terrainSamples.add(sampled);
				// A pass that did not finish is forgotten, so the tile can be handed to the pool again.
				if (!filled) this.tile.requested = 0;
			}
		}
	}

	private static final class Tile {
		static final AtomicIntegerFieldUpdater<Tile> REQUESTED = AtomicIntegerFieldUpdater.newUpdater(Tile.class, "requested");
		private final int tx, tz;
		private final AtomicLongArray known = new AtomicLongArray(WORDS), land = new AtomicLongArray(WORDS);
		/** The ring around this tile was handed to the pool. */
		private volatile boolean ahead;
		/** 1 while this tile's own pass is queued, running or done; 0 before, and again after a pass that failed. */
		private volatile int requested;

		Tile(int tx, int tz) { this.tx = tx; this.tz = tz; }

		boolean known(int bit) { return (this.known.get(bit >>> 6) & 1L << bit) != 0; }
		boolean land(int bit) { return (this.land.get(bit >>> 6) & 1L << bit) != 0; }

		void set(int bit, boolean value) {
			// LAND first: a reader that sees the known bit sees the value.
			if (value) or(this.land, bit >>> 6, 1L << bit);
			or(this.known, bit >>> 6, 1L << bit);
		}

		private static void or(AtomicLongArray words, int index, long mask) {
			for (long word = words.get(index); (word & mask) == 0 && !words.compareAndSet(index, word, word | mask);) word = words.get(index);
			Runnable probe = afterWordStored;
			if (probe != null) probe.run();
		}
	}
}
