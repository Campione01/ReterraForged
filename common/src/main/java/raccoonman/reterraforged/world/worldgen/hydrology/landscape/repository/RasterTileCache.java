package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TileSource;

/**
 * The read layer's {@link TileSource} over one island's raster file: tiles are decoded on demand and kept in a bounded cache.
 * <p>
 * Absent tiles, and whether a tile is ALL_OWNED, are answered from the tile index read at construction, without decoding. A hit is
 * one array read and, the first time after the clock hand passed, one volatile write of the entry's "used" bit: no lock, no
 * allocation, no ThreadLocal. Loads are single-flight per tile: the first reader of a missing tile installs a loading future,
 * readers of the same tile wait for it, other tiles load in parallel.
 * <p>
 * The bound: every slot that holds a tile or a load in progress owns one unit of {@link #resident()}, taken by compare-and-set only
 * while the count is below the capacity, before the load decodes anything; a unit is given back only by the thread whose
 * compare-and-set emptied the slot. So the count, and the number of decoded tiles the cache holds or is building, never exceeds the
 * capacity, also under concurrent misses: a load that finds the cache full evicts first (clock, second chance, loads in progress
 * are never evicted) and waits for another load to finish when every slot is still loading. A tile is immutable; a reader that
 * holds one while it is evicted keeps reading it unchanged, and the next lookup loads it again.
 * <p>
 * {@link #release()} drops every loaded tile; loads in progress finish and stay. Afterwards reads load again; answers do not
 * change. A load that fails (I/O, CRC, inflate, layers, flags) throws an unchecked exception to every reader waiting for it and
 * leaves the slot empty: never a zero correction instead.
 * <p>
 * Built over a verified index and the raster's path, the cache holds no file handle: each load opens the file, reads its tile and
 * closes it again, so the store's files can be replaced or removed while the cache lives (on Windows an open handle prevents both).
 */
public final class RasterTileCache implements TileSource {
	public static final int DEFAULT_CAPACITY = 96;

	private static final class Entry {
		final StoredForm.Tile tile;
		volatile boolean used = true;

		Entry(StoredForm.Tile tile) {
			this.tile = tile;
		}
	}

	@FunctionalInterface
	private interface Reader {
		StoredForm.Tile read(int tx, int tz) throws IOException;
	}

	/** A tile of one landmass cannot be read (I/O, CRC, inflate, layers, flags). No other landmass is affected. */
	public static final class TileUnavailableException extends UncheckedIOException {
		private static final long serialVersionUID = 1L;
		private final String domainId;
		private final int tileX, tileZ;

		TileUnavailableException(String domainId, int tileX, int tileZ, IOException cause) {
			super("Cannot load REALISTIC landscape tile " + tileX + "," + tileZ + ": " + cause.getMessage() + " (landmass " + domainId + ")", cause);
			this.domainId = domainId;
			this.tileX = tileX;
			this.tileZ = tileZ;
		}

		public String domainId() {
			return this.domainId;
		}

		public int tileX() {
			return this.tileX;
		}

		public int tileZ() {
			return this.tileZ;
		}
	}

	private final Reader reader;
	private final String domainId;
	private final int tilesX, tilesZ, capacity;
	private final boolean[] present, allOwned;
	private final AtomicReferenceArray<Object> slots;
	private final AtomicInteger resident = new AtomicInteger();
	private final AtomicInteger hand = new AtomicInteger();
	private final AtomicLong loads = new AtomicLong();

	/** The caller keeps {@code raster} open for the life of this cache. */
	public RasterTileCache(RasterContainer raster, int capacity) {
		this(raster.header(), raster::tileMetadata, (tx, tz) -> StoredFormFiles.readTile(raster, tx, tz), capacity);
	}

	/** Over the raster at {@code path}, verified as {@code index}; no file stays open between loads. */
	public RasterTileCache(Path path, RasterContainer.VerifiedIndex index, int capacity) {
		this(index.header(), index::tileMetadata,
			(tx, tz) -> StoredFormFiles.toStoredTile(tx, tz, index.readTile(path, tx, tz)), capacity);
	}

	private RasterTileCache(RasterContainer.Header header, java.util.function.BiFunction<Integer, Integer, RasterContainer.TileMetadata> metadata, Reader reader,
		int capacity) {
		if (capacity < 1) {
			throw new IllegalArgumentException("A tile cache needs room for at least one tile");
		}
		this.reader = reader;
		this.domainId = header.domainId();
		this.capacity = capacity;
		this.tilesX = header.tilesX();
		this.tilesZ = header.tilesZ();
		int count = Math.multiplyExact(this.tilesX, this.tilesZ);
		this.present = new boolean[count];
		this.allOwned = new boolean[count];
		for (int tz = 0; tz < this.tilesZ; tz++) {
			for (int tx = 0; tx < this.tilesX; tx++) {
				RasterContainer.TileMetadata entry = metadata.apply(tx, tz);
				this.present[tz * this.tilesX + tx] = entry.present();
				this.allOwned[tz * this.tilesX + tx] = entry.present() && entry.allOwned();
			}
		}
		this.slots = new AtomicReferenceArray<>(count);
	}

	public int capacity() {
		return this.capacity;
	}

	/** Slots holding a tile or a load in progress. */
	public int resident() {
		return this.resident.get();
	}

	/** Slots counted one by one (not atomic as a whole): a check on {@link #resident()} that does not trust its bookkeeping. */
	int occupied() {
		int count = 0;
		for (int index = 0; index < this.slots.length(); index++) {
			count += this.slots.get(index) == null ? 0 : 1;
		}
		return count;
	}

	/** Tiles decoded since construction. */
	public long loads() {
		return this.loads.get();
	}

	/** Whether tile (tx, tz) exists in the index; false outside the tile grid. */
	public boolean present(int tx, int tz) {
		return this.inGrid(tx, tz) && this.present[tz * this.tilesX + tx];
	}

	/** Whether every interior node of tile (tx, tz) is OWNED, from the index; false outside the grid and for absent tiles. */
	public boolean allOwned(int tx, int tz) {
		return this.inGrid(tx, tz) && this.allOwned[tz * this.tilesX + tx];
	}

	private boolean inGrid(int tx, int tz) {
		return tx >= 0 && tz >= 0 && tx < this.tilesX && tz < this.tilesZ;
	}

	@Override
	public StoredForm.Tile tile(int tx, int tz) {
		if (!this.present(tx, tz)) {
			return null;
		}
		int index = tz * this.tilesX + tx;
		for (;;) {
			Object slot = this.slots.get(index);
			if (slot instanceof Entry entry) {
				if (!entry.used) {
					entry.used = true;
				}
				return entry.tile;
			}
			if (slot instanceof CompletableFuture<?> loading) {
				return await(loading);
			}
			CompletableFuture<StoredForm.Tile> mine = new CompletableFuture<>();
			if (this.slots.compareAndSet(index, null, mine)) {
				return this.load(index, tx, tz, mine);
			}
		}
	}

	private StoredForm.Tile load(int index, int tx, int tz, CompletableFuture<StoredForm.Tile> mine) {
		this.reserve();
		StoredForm.Tile tile;
		try {
			tile = this.reader.read(tx, tz);
			if (tile == null) {
				throw new IOException("the tile index says present but the raster returned no tile");
			}
		} catch (IOException | RuntimeException | Error failure) {
			this.slots.compareAndSet(index, mine, null);
			this.resident.decrementAndGet();
			RuntimeException thrown = failure instanceof IOException io
				? new TileUnavailableException(this.domainId, tx, tz, io)
				: failure instanceof RuntimeException runtime ? runtime : new RuntimeException(failure);
			mine.completeExceptionally(thrown);
			if (failure instanceof Error error) {
				throw error;
			}
			throw thrown;
		}
		this.loads.incrementAndGet();
		this.slots.set(index, new Entry(tile));
		mine.complete(tile);
		return tile;
	}

	private static StoredForm.Tile await(CompletableFuture<?> loading) {
		try {
			return (StoredForm.Tile) loading.join();
		} catch (CompletionException failed) {
			Throwable cause = failed.getCause();
			throw cause instanceof RuntimeException runtime ? runtime : failed;
		}
	}

	// One unit of the bound for the slot about to load; evicts, or waits for a load to finish, while the cache is full.
	private void reserve() {
		for (;;) {
			int count = this.resident.get();
			if (count < this.capacity) {
				if (this.resident.compareAndSet(count, count + 1)) {
					return;
				}
				continue;
			}
			if (!this.evictOne()) {
				Thread.yield();
			}
		}
	}

	// Clock with second chance over the loaded entries; false when two sweeps found nothing to evict (all slots loading).
	private boolean evictOne() {
		int n = this.slots.length();
		for (int step = 0; step < 2 * n; step++) {
			int index = Math.floorMod(this.hand.getAndIncrement(), n);
			if (this.slots.get(index) instanceof Entry entry) {
				if (entry.used) {
					entry.used = false;
				} else if (this.slots.compareAndSet(index, entry, null)) {
					this.resident.decrementAndGet();
					return true;
				}
			}
		}
		return false;
	}

	/** Drops every loaded tile; later reads load them again. Safe at any time, also concurrently with reads and other releases. */
	public void release() {
		for (int index = 0; index < this.slots.length(); index++) {
			if (this.slots.get(index) instanceof Entry entry && this.slots.compareAndSet(index, entry, null)) {
				this.resident.decrementAndGet();
			}
		}
	}
}
