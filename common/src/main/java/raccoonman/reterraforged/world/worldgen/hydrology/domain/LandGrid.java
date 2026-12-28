package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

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
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	static final int SHIFT = 5, SIDE = 1 << SHIFT, MASK = SIDE - 1, WORDS = SIDE * SIDE / Long.SIZE;
	private static final long TILE_BYTES = 2L * (16 + 8L * WORDS) + 96;
	/**
	 * When all workers of a new JVM meet the terrain's code at once, they interpret it side by side while the compiler's queue is full, which
	 * costs more than the sampling itself. So a quarter of them goes ahead until all passes together have taken this long.
	 */
	private static final long FEW_WORKERS_NANOS = 6_000_000_000L;
	/** What all passes in this JVM have taken. It decides who samples a tile, never a bit. */
	private static final AtomicLong passNanos = new AtomicLong();
	private final ConcurrentHashMap<Long, Tile> tiles = new ConcurrentHashMap<>();
	private final LongAdder terrainSamples = new LongAdder();
	/** Passes the pool has taken and not ended. */
	private final AtomicInteger passes = new AtomicInteger();
	private final AtomicBoolean failureReported = new AtomicBoolean();
	private volatile @Nullable Executor pool;
	volatile @Nullable LandHeights heights;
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

	@Nullable Executor pool() { return this.pool; }
	long terrainSamples() { return this.terrainSamples.sum(); }
	int tileCount() { return this.tiles.size(); }
	long retainedBytes() { return 64L + TILE_BYTES * this.tiles.size(); }
	void clear() {
		this.heights = null;
		this.tiles.clear();
	}

	/** One caller's last tile: node searches and connection checks walk tile by tile, so most lookups skip the shared map. */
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
		return tile.known(bit) ? tile.land(bit) : sample(tile, bit, local, scratch);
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

	/** The rows of the tile at these tile coordinates as {@link Tile#rows} gives them; false, and nothing written, when nobody has stored a bit of it. */
	boolean rows(int tx, int tz, int[] known, int[] land) {
		Tile tile = this.tiles.get(key(tx, tz));
		if (tile == null) return false;
		tile.rows(known, land);
		return true;
	}

	/** Stores a bit its caller knows from the same terrain (a stored sample, its own sampling). */
	void store(Cursor cursor, int gx, int gz, boolean land) {
		enter(cursor, gx, gz, null).set(bit(gx, gz), land);
	}

	/** The tile at these tile coordinates (a node's shifted by {@link #SHIFT}), with the look-ahead a caller that enters it causes. */
	Tile open(int tx, int tz, @Nullable TerrainSurfaceSampler terrain) {
		Tile tile = tile(key(tx, tz), tx, tz);
		Executor workers = this.pool;
		if (workers != null && terrain != null && (!tile.ahead || tile.requested == 0)) lookAhead(tile, terrain, workers);
		return tile;
	}

	/** Hands the tile alone to the pool unless it was handed over already. False when there is no pool or it has no room. */
	boolean offer(Tile tile, TerrainSurfaceSampler terrain) {
		Executor workers = this.pool;
		return workers != null && request(tile, terrain, workers);
	}

	/** Samples one node of the tile on the calling thread and stores its bit. */
	boolean sample(Tile tile, int bit, TerrainSurfaceSampler local, TerrainSurfaceSampler.Sample scratch) {
		local.sample(tile.blockX(bit), tile.blockZ(bit), scratch);
		this.terrainSamples.increment();
		boolean land = scratch.land();
		tile.set(bit, land);
		return land;
	}

	private Tile enter(Cursor cursor, int gx, int gz, @Nullable TerrainSurfaceSampler terrain) {
		int tx = gx >> SHIFT, tz = gz >> SHIFT;
		long key = key(tx, tz);
		Tile tile = cursor.key == key ? cursor.tile : null;
		if (tile != null) return tile;
		tile = open(tx, tz, terrain);
		cursor.key = key;
		cursor.tile = tile;
		return tile;
	}

	private void lookAhead(Tile center, TerrainSurfaceSampler terrain, Executor workers) {
		center.ahead = true;
		boolean room = request(center, terrain, workers);
		int r = this.ring;
		for (int dz = -r; dz <= r && room; dz++) for (int dx = -r; dx <= r && room; dx++) {
			if ((dx | dz) == 0) continue;
			int nx = center.tx + dx, nz = center.tz + dz;
			room = request(tile(key(nx, nz), nx, nz), terrain, workers);
		}
	}

	/** False when the pool took nothing more. */
	private boolean request(Tile tile, TerrainSurfaceSampler terrain, Executor workers) {
		if (passNanos.get() < FEW_WORKERS_NANOS && this.passes.get() >= Math.ceilDiv(HydrologyWorkers.capacity(), 4)) return false;
		if (!Tile.REQUESTED.compareAndSet(tile, 0, 1)) return true;
		boolean taken = false;
		this.passes.incrementAndGet();
		try {
			workers.execute(new Fill(tile, this, terrain, workers instanceof LandSamplers pool ? pool : null));
			return taken = true;
		} catch (RejectedExecutionException closing) {
			return false;
		} finally {
			if (!taken) {
				this.passes.decrementAndGet();
				tile.requested = 0;
			}
		}
	}

	/** One line a world: a terrain that fails does so in thousands of tiles. */
	private void reportFailedPass(Tile tile, Throwable failed) {
		if (!this.failureReported.get() && this.failureReported.compareAndSet(false, true)) {
			LOGGER.warn("REALISTIC hydrology: LAND could not be sampled ahead in the tile from block {}, {}; every search samples what it needs itself, "
				+ "and this is logged only once a world", tile.blockX(0), tile.blockZ(0), failed);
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

		private final @Nullable LandSamplers pool;

		Fill(Tile tile, LandGrid grid, TerrainSurfaceSampler terrain, @Nullable LandSamplers pool) {
			this.tile = tile;
			this.grid = grid;
			this.terrain = terrain;
			this.pool = pool;
		}

		@Override
		public void dropped() {
			this.grid.passes.decrementAndGet();
			this.tile.requested = 0;
		}

		@Override
		public void run() {
			long start = System.nanoTime();
			try {
				sample();
			} finally {
				this.grid.passes.decrementAndGet();
				passNanos.addAndGet(System.nanoTime() - start);
			}
		}

		private void sample() {
			if (this.tile.takenOver) {
				// A flood samples what it needs of this tile itself; the next caller to enter it may ask again.
				this.tile.takenOver = false;
				this.tile.requested = 0;
				return;
			}
			boolean filled = false;
			long sampled = 0;
			this.tile.running = true;
			try {
				var pass = this.pool == null ? new LandSamplers.Pass(this.terrain) : this.pool.borrow(this.terrain);
				int[] x = pass.x, z = pass.z;
				boolean[] land = pass.land;
				long[] asked = pass.asked;
				var heights = this.grid.heights;
				var page = heights == null ? null : heights.page();
				for (int word = 0; word < WORDS; word += asked.length) {
					if (Thread.currentThread().isInterrupted()) return;
					int count = 0;
					for (int k = 0; k < asked.length; k++) {
						asked[k] = ~this.tile.known.get(word + k);
						for (long missing = asked[k]; missing != 0; missing &= missing - 1) {
							int bit = word + k << 6 | Long.numberOfTrailingZeros(missing);
							x[count] = this.tile.blockX(bit);
							z[count++] = this.tile.blockZ(bit);
						}
					}
					if (count == 0) continue;
					pass.columns.read(x, z, count, land, page);
					sampled += count;
					for (int k = 0, at = 0; k < asked.length; k++) {
						long dry = 0;
						for (long missing = asked[k]; missing != 0; missing &= missing - 1) if (land[at++]) dry |= Long.lowestOneBit(missing);
						this.tile.store(word + k, asked[k], dry);
					}
				}
				if (page != null) heights.publish(this.tile.tx, this.tile.tz, page);
				if (this.pool != null) this.pool.release(pass);
				filled = true;
			} catch (CancellationException stopped) {
				// Whoever withdrew the work knows that it did, and a caller that still needs these bits samples them itself.
			} catch (RuntimeException | Error failed) {
				// The caller that needs these bits samples them itself and meets the failure there, in its own order.
				this.grid.reportFailedPass(this.tile, failed);
				if (failed instanceof Error error) throw error;
			} finally {
				this.grid.terrainSamples.add(sampled);
				this.tile.running = false;
				// A pass that did not finish is forgotten, so the tile can be handed to the pool again.
				if (!filled) this.tile.requested = 0;
			}
		}
	}

	/** 32 by 32 nodes; bit {@code (z & 31) << 5 | x & 31} of either word array is one node's. */
	static final class Tile {
		private static final AtomicIntegerFieldUpdater<Tile> REQUESTED = AtomicIntegerFieldUpdater.newUpdater(Tile.class, "requested");
		private final int tx, tz;
		private final AtomicLongArray known = new AtomicLongArray(WORDS), land = new AtomicLongArray(WORDS);
		/** The ring around this tile was handed to the pool. */
		private volatile boolean ahead;
		/** 1 while this tile's own pass is queued, running or done; 0 before, and again after a pass that failed. */
		private volatile int requested;
		/** A worker is inside this tile's pass. */
		private volatile boolean running;
		/** Set for a pass that has not begun: whoever set it samples the tile, so the pass has nothing to do. */
		private volatile boolean takenOver;

		Tile(int tx, int tz) { this.tx = tx; this.tz = tz; }

		/** True when the caller may sample this tile by itself: no worker is in it, and one that comes to it leaves it alone. */
		boolean takeOver() {
			if (this.running) return false;
			if (this.requested != 0) this.takenOver = true;
			return true;
		}

		/** The rows of the tile, bit x of row z. A bit that reads as known has its LAND value; one that does not reads as anything. */
		void rows(int[] known, int[] land) {
			for (int word = 0; word < WORDS; word++) {
				long bits = this.known.get(word);
				known[2 * word] = (int) bits;
				known[2 * word + 1] = (int) (bits >>> 32);
			}
			for (int word = 0; word < WORDS; word++) {
				long bits = this.land.get(word);
				land[2 * word] = (int) bits;
				land[2 * word + 1] = (int) (bits >>> 32);
			}
		}

		boolean known(int bit) { return (this.known.get(bit >>> 6) & 1L << bit) != 0; }
		boolean land(int bit) { return (this.land.get(bit >>> 6) & 1L << bit) != 0; }

		private int blockX(int bit) { return (this.tx * SIDE + (bit & MASK)) * GeodesicLandRegion.FINE_SPACING; }
		private int blockZ(int bit) { return (this.tz * SIDE + (bit >>> SHIFT)) * GeodesicLandRegion.FINE_SPACING; }

		void set(int bit, boolean value) { store(bit >>> 6, 1L << bit, value ? 1L << bit : 0); }

		/** Stores the bits {@code sampled} of one word, of which {@code dry} are LAND. */
		private void store(int word, long sampled, long dry) {
			// LAND first: a reader that sees the known bit sees the value.
			if (dry != 0) or(this.land, word, dry);
			or(this.known, word, sampled);
		}

		private static void or(AtomicLongArray words, int index, long mask) {
			for (long word = words.get(index); (word & mask) != mask && !words.compareAndSet(index, word, word | mask);) word = words.get(index);
			Runnable probe = afterWordStored;
			if (probe != null) probe.run();
		}
	}
}
