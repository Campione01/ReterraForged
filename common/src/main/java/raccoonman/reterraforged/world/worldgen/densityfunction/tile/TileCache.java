package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import java.lang.ref.SoftReference;
import java.util.BitSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.concurrent.cache.Cache;
import raccoonman.reterraforged.concurrent.cache.CacheEntry;
import raccoonman.reterraforged.concurrent.cache.CacheManager;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.MirrorFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.RiverWaits;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

public class TileCache implements TileFactory {
	// How far beyond itself a chunk's terrain reads tiles. Minecraft's Aquifer.NoiseBasedAquifer sets it: its centres lie up to one chunk away,
	// and each asks for the surface 3 chunks west to 1 east and 1 north and south of it (SURFACE_SAMPLING_OFFSETS_IN_CHUNKS).
	// Carvers ask for biomes up to 8 chunks away, and with Realistic Hydrology that reads a tile too. They are left out on purpose: tiles would
	// stay for 576 chunks instead of 168. A reader that comes after its tile has left makes the same tile again.
	static final int READS_WEST_CHUNKS = 4;
	static final int READS_EAST_CHUNKS = 2;
	static final int READS_NORTH_SOUTH_CHUNKS = 2;
	private int tileSize;
	private boolean queue;
	private Cache<CacheEntry<Entry>> cache;
	private TileGenerator generator;
	private final @Nullable TileStarts<Long> queuedBy;
	@Nullable
	private final MirrorFluvialOverlay mirror;
	private volatile boolean closed;
	// A failed tile fails at once for this long, then the next request generates it again.
	long failureRetryMillis = 5000L;
	private final Object lateLock = new Object();
	private long lateKey;
	private SoftReference<Pending> late;

	public TileCache(int tileSize, boolean queue, TileGenerator generator) {
		this.tileSize = tileSize;
		this.queue = queue;
		this.cache = CacheManager.createCache(256, 60L, 20L, TimeUnit.SECONDS);
		this.generator = generator;
		this.queuedBy = generator.getFluvialOverlay() == null ? null : new TileStarts<>();
		this.mirror = generator.getFluvialOverlay() instanceof MirrorFluvialOverlay mirror ? mirror : null;
	}

	public TileGenerator getGenerator() {
		return this.generator;
	}

	@Nullable
	public Tile provideIfPresent(int tileX, int tileZ) {
		var reading = HydrologySearch.reading(this.generator.getFluvialOverlay());
		if (reading == HydrologySearch.Reading.GENERATED) return this.provideIfFinished(tileX, tileZ);
		boolean search = reading != null;
		if (search) HydrologySearch.checkTime();
		try (var scope = this.generator.isFarView() ? FluvialQueryOrigin.farView() : null) {
			if (scope != null) FluvialQueryOrigin.checkInterrupted();
			this.requireLiveOwner();
			long key = PosUtil.pack(tileX, tileZ);
			CacheEntry<Entry> entry = search ? this.cache.getIfAvailable(key, HydrologySearch::unavailable) : this.cache.get(key);
			if (search && entry != null && !entry.isDone()) throw HydrologySearch.unavailable();
			Tile tile = entry != null && !failed(entry) ? this.read(entry).tile : null;
			if (scope != null) FluvialQueryOrigin.checkInterrupted();
			return tile;
		}
	}

	/** As {@link #provideIfPresent}, but a tile that is still being made is not waited for: that one may wait for hydrology. */
	public @Nullable Tile provideIfFinished(int tileX, int tileZ) {
		this.requireLiveOwner();
		CacheEntry<Entry> entry = this.cache.get(PosUtil.pack(tileX, tileZ));
		return entry != null && entry.isDone() && !failed(entry) ? this.read(entry).tile : null;
	}

	/** The generator's bank decision when it is already available. A locate cannot wait on a pending tile. */
	public int finishedSite(int x, int z) {
		Tile tile = this.provideIfFinished(this.chunkToTile(x >> 4), this.chunkToTile(z >> 4));
		return tile == null ? -1 : tile.getChunkReader(x >> 4, z >> 4).site(x, z);
	}

	@Nullable
	public Tile provideAtChunkIfPresent(int chunkX, int chunkZ) {
		return this.provideIfPresent(this.chunkToTile(chunkX), this.chunkToTile(chunkZ));
	}

	/** How often a tile came or went so far: while it stays the same, {@link #provideIfPresent} finds the tiles that it found before. */
	public int changes() {
		return this.cache.changes();
	}

	@Override
	public Tile provide(int tileX, int tileZ) {
		var reading = HydrologySearch.reading(this.generator.getFluvialOverlay());
		if (reading == HydrologySearch.Reading.GENERATED) return HydrologySearch.decidedTiles().provide(this, tileX, tileZ);
		if (reading != null) {
			Tile tile = this.provideIfPresent(tileX, tileZ);
			if (tile == null) throw HydrologySearch.unavailable();
			return tile;
		}
		try (var scope = this.generator.isFarView() ? FluvialQueryOrigin.farView() : null) {
			if (scope != null) FluvialQueryOrigin.checkInterrupted();
			this.requireLiveOwner();
			return this.read(this.computeEntry(tileX, tileZ)).tile;
		}
	}

	@Override
	public void queue(int tileX, int tileZ) {
		this.queue(tileX, tileZ, PendingTile.NO_CHUNK);
	}

	@Override
	public void queueAtChunk(int x, int z) {
		this.queue(chunkToTile(x), chunkToTile(z), ChunkPos.asLong(x, z));
	}

	private void queue(int tileX, int tileZ, long chunk) {
		// Nobody waits for a queued tile, so a closed cache does not start one. Nor does a search: it may not wait for hydrology, so its
		// tile could fail where generation, which would find it here, only has to wait.
		if(this.queue && !this.closed && HydrologySearch.reading(this.generator.getFluvialOverlay()) == null) {
			this.requireLiveOwner();
			try (var start = this.queuedBy == null || chunk == PendingTile.NO_CHUNK ? null : this.queuedBy.offer(tileX, tileZ, chunk)) {
				this.computeEntry(tileX, tileZ);
			}
		}
	}

	@Override
	public void drop(int tileX, int tileZ) {
		CacheEntry<Entry> entry = this.cache.get(PosUtil.pack(tileX, tileZ));
		if(entry != null && !failed(entry)) {
			this.cache.removeEntry(entry);
		}
	}

	@Override
	public void dropAtChunk(int chunkX, int chunkZ) {
		for(int tileZ = this.chunkToTile(chunkZ - READS_NORTH_SOUTH_CHUNKS); tileZ <= this.chunkToTile(chunkZ + READS_NORTH_SOUTH_CHUNKS); tileZ++) {
			for(int tileX = this.chunkToTile(chunkX - READS_WEST_CHUNKS); tileX <= this.chunkToTile(chunkX + READS_EAST_CHUNKS); tileX++) {
				// Not through read(): a chunk that is done does not wait for a tile that is still being made.
				if(this.cache.get(PosUtil.pack(tileX, tileZ)) instanceof Pending entry && !failed(entry)
						&& entry.lastReader(chunkX - (tileX << this.tileSize), chunkZ - (tileZ << this.tileSize), 1 << this.tileSize)) {
					// Only this entry: the same coordinates may have been regenerated since it was looked up.
					this.cache.removeEntry(entry);
				}
			}
		}
	}

	@Override
	public int chunkToTile(int chunkCoord) {
		return chunkCoord >> this.tileSize;
	}

	public void close() {
		this.closed = true;
		try {
			this.cache.close();
		} catch (Exception e) {
			e.printStackTrace();
		}
		this.cache.clear();
		CacheManager.remove(this.cache);
	}

	private void requireLiveOwner() {
		if (this.mirror != null) {
			this.mirror.requireLiveOwner();
		}
	}

	private Entry read(CacheEntry<Entry> entry) {
		return this.generator.isFarView() ? entry.getInterruptibly() : entry.get();
	}

	private CacheEntry<Entry> computeEntry(int tileX, int tileZ) {
		long packedTilePos = PosUtil.pack(tileX, tileZ);
		CacheEntry<Entry> entry = this.cache.get(packedTilePos);
		if(entry != null) {
			if(!retryDue(entry)) {
				return entry;
			}
			this.cache.removeEntry(entry);
		}
		if(this.closed) {
			return this.computeLate(tileX, tileZ, packedTilePos);
		}
		Long chunk = this.queuedBy == null ? null : this.queuedBy.claim(tileX, tileZ);
		Pending created = new Pending(packedTilePos, new Result(chunk == null ? PendingTile.NO_CHUNK : chunk));
		entry = this.cache.computeIfAbsent(packedTilePos, (k) -> created);
		if(entry == created) {
			// The cache may have been closed since the check above: it must stay empty, and this caller still gets its tile.
			if(this.closed) {
				this.cache.removeEntry(created);
			}
			this.generate(tileX, tileZ, created);
		}
		return entry;
	}

	// A closed cache holds nothing for the level that is gone, but callers that keep asking for one tile share one tile.
	private CacheEntry<Entry> computeLate(int tileX, int tileZ, long packedTilePos) {
		Pending created;
		synchronized(this.lateLock) {
			Pending late = this.late != null && this.lateKey == packedTilePos ? this.late.get() : null;
			if(late != null && !retryDue(late)) {
				return late;
			}
			created = new Pending(packedTilePos, new Result(PendingTile.NO_CHUNK));
			this.lateKey = packedTilePos;
			this.late = new SoftReference<>(created);
		}
		this.generate(tileX, tileZ, created);
		return created;
	}

	// Runs outside the map lock: allocating and submitting a tile must not block other tile lookups.
	private void generate(int tileX, int tileZ, Pending entry) {
		CompletableFuture<Tile> tile;
		// Companion mods wrap this very call.
		try (var start = this.generator.startFor(tileX, tileZ, (PendingTile) entry.result)) {
			tile = this.generator.generate(tileX, tileZ);
		} catch (Throwable failure) {
			this.fail(entry, failure);
			throw failure;
		}
		tile.whenComplete((value, failure) -> {
			Throwable cause = failure;
			if(cause == null) {
				try {
					// In the parameter itself, so that a companion's hook at complete() gets the tile that readers get.
					value = PackedTile.of(value);
					Entry ready = new Entry(value);
					entry.settled = System.currentTimeMillis();
					entry.result.complete(ready);
				} catch (Throwable unexpected) {
					cause = unexpected;
				}
			}
			if(cause != null) {
				this.fail(entry, cause);
			}
		});
	}

	// A failed tile keeps its place for a short while, so a failure that repeats is not paid for by every request.
	private void fail(Pending entry, Throwable failure) {
		long now = System.currentTimeMillis();
		entry.settled = now;
		if (this.generator.isFarView()) {
			Throwable cause = failure;
			while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
			if (cause instanceof CancellationException cancelled) {
				entry.retryAt = 1L;
				entry.result.completeExceptionally(cancelled);
				this.cache.removeEntry(entry);
				return;
			}
		}
		entry.retryAt = Math.max(1L, now + this.failureRetryMillis);
		entry.result.completeExceptionally(failure);
	}

	private static boolean failed(CacheEntry<?> entry) {
		return entry instanceof Pending pending && pending.retryAt != 0L;
	}

	private static boolean retryDue(CacheEntry<?> entry) {
		if(entry instanceof Pending pending) {
			long retryAt = pending.retryAt;
			return retryAt != 0L && System.currentTimeMillis() >= retryAt;
		}
		return false;
	}

	private final class Result extends CompletableFuture<Entry> implements PendingTile {
		private final long chunk;

		Result(long chunk) { this.chunk = chunk; }
		@Override public long queuedBy() { return this.chunk; }
		@Override public Object cache() { return TileCache.this; }

		@Override public Entry join() {
			Entry ready = getNow(null);
			if (ready != null) return ready;
			if (TileCache.this.generator.getFluvialOverlay() == null) return super.join();
			try (var reader = RiverWaits.reading(this)) {
				return super.join();
			}
		}
	}

	private static final class Pending extends CacheEntry<Entry> implements Cache.Keyed {
		private final long key;
		private final CompletableFuture<Entry> result;
		private volatile long settled;
		private volatile long retryAt;
		private final BitSet readersDone = new BitSet();

		private Pending(long key, Result result) {
			super(result);
			this.key = key;
			this.result = result;
		}

		@Override
		public long cacheKey() {
			return this.key;
		}

		// A tile still being generated never expires, and a finished one counts from the moment it was ready.
		@Override
		public long getTimestamp() {
			return this.isDone() ? Math.max(super.getTimestamp(), this.settled) : Long.MAX_VALUE;
		}

		/**
		 * Notes that a chunk, given from the tile's first chunk, is done with this tile, and tells whether all its readers are.
		 * A chunk whose features run again is still one reader.
		 */
		private synchronized boolean lastReader(int chunkX, int chunkZ, int tileChunks) {
			int readersX = tileChunks + READS_WEST_CHUNKS + READS_EAST_CHUNKS;
			int readersZ = tileChunks + 2 * READS_NORTH_SOUTH_CHUNKS;
			this.readersDone.set((chunkZ + READS_NORTH_SOUTH_CHUNKS) * readersX + chunkX + READS_EAST_CHUNKS);
			return this.readersDone.cardinality() == readersX * readersZ;
		}
	}

	private class Entry {
		private Tile tile;

		public Entry(Tile tile) {
			this.tile = tile;
		}
	}
}
