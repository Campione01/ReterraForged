package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BiFunction;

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
	private static final Accounting MEMORY = new Accounting();

	/**
	 * Array charges across raster caches. Decoding covers the indexed encoded blob, not codec scratch. Evicted tiles
	 * stay charged until the collector clears their weak references, which can be later than the last read.
	 * These diagnostics are neither a reservation nor a heap bound.
	 */
	public record MemoryUsage(long decodingBytes, long cachedBytes, long evictedBytes) {
	}

	/** A concurrent sample. Each load is observed in one state, without stopping readers or requesting collection. */
	public static MemoryUsage memoryUsage() {
		return MEMORY.snapshot();
	}

	/** The array charge includes a header and the payload rounded up to a multiple of 16 bytes. */
	public static long arrayBytes(long payload) {
		if (payload < 0) throw new IllegalArgumentException("Negative array payload");
		return Math.addExact(32L, Math.addExact(payload, 15L) & ~15L);
	}

	/** All primitive arrays of one decoded tile. The codec allocates a distinct array for each present layer. */
	public static long tileBytes(StoredForm.Tile tile) {
		return Math.addExact(layerBytes(tile), joinBytes(tile));
	}

	private static long layerBytes(StoredForm.Tile tile) {
		long bytes = arrayBytes(Math.multiplyExact((long) tile.dz.length, Short.BYTES));
		bytes = Math.addExact(bytes, arrayBytes(tile.flags.length));
		if (tile.zFinal != null) bytes = Math.addExact(bytes, arrayBytes(Math.multiplyExact((long) tile.zFinal.length, Short.BYTES)));
		if (tile.lake != null) bytes = Math.addExact(bytes, arrayBytes(Math.multiplyExact((long) tile.lake.length, Short.BYTES)));
		if (tile.rock != null) bytes = Math.addExact(bytes, arrayBytes(tile.rock.length));
		if (tile.alluvium != null) bytes = Math.addExact(bytes, arrayBytes(tile.alluvium.length));
		if (tile.flags2 != null) bytes = Math.addExact(bytes, arrayBytes(tile.flags2.length));
		if (tile.landLaid != null) bytes = Math.addExact(bytes, arrayBytes(Math.multiplyExact((long) tile.landLaid.length, Float.BYTES)));
		if (tile.beltCorrection != null) bytes = Math.addExact(bytes, arrayBytes(Math.multiplyExact((long) tile.beltCorrection.length, Short.BYTES)));
		if (tile.support2 != null) bytes = Math.addExact(bytes, arrayBytes(tile.support2.length));
		return bytes;
	}

	private static long joinBytes(StoredForm.Tile tile) {
		// DrainageTile.bytes() is the combined payload of equal-length long[] and double[] arrays.
		return tile.joins == null ? 0 : Math.multiplyExact(2L, arrayBytes(tile.joins.bytes() / 2L));
	}

	// A load cannot keep its cache, tile or joins alive. Losing the whole cache without release() also ends ownership.
	private static final class Charge extends WeakReference<RasterTileCache> {
		final long encodedBytes;
		Payload joins;
		volatile Payload tile;

		Charge(RasterTileCache cache, int length) {
			super(cache);
			this.encodedBytes = arrayBytes(length);
		}

		void decoded(StoredForm.Tile value, ReferenceQueue<Object> retired) {
			// BlockSample can keep its last DrainageTile independently. Publish both charges in one volatile write.
			if (value.joins != null) this.joins = new Payload(value.joins, retired, this, joinBytes(value));
			this.tile = new Payload(value, retired, this, layerBytes(value));
		}

		long liveBytes() {
			long layers = this.tile.liveBytes();
			return this.joins == null ? layers : Math.addExact(layers, this.joins.liveBytes());
		}
	}

	private static final class Payload extends WeakReference<Object> {
		final Charge charge;
		final long bytes;

		Payload(Object value, ReferenceQueue<Object> retired, Charge charge, long bytes) {
			super(value, retired);
			this.charge = charge;
			this.bytes = bytes;
		}

		long liveBytes() {
			return this.refersTo(null) ? 0 : this.bytes;
		}
	}

	static final class Accounting {
		private final Set<Charge> active = ConcurrentHashMap.newKeySet();
		private final ReferenceQueue<Object> retired = new ReferenceQueue<>();

		private void drain() {
			for (Reference<?> ref; (ref = this.retired.poll()) != null;) {
				Charge charge = ((Payload) ref).charge;
				if (charge.tile != null && charge.liveBytes() == 0) this.active.remove(charge);
			}
		}

		MemoryUsage snapshot() {
			this.drain();
			long decoding = 0, cached = 0, evicted = 0;
			for (Charge charge : this.active) {
				if (charge.tile == null) decoding = Math.addExact(decoding, charge.encodedBytes);
				else if (charge.refersTo(null)) evicted = Math.addExact(evicted, charge.liveBytes());
				else cached = Math.addExact(cached, charge.liveBytes());
			}
			return new MemoryUsage(decoding, cached, evicted);
		}
	}

	private static final class Entry {
		final StoredForm.Tile tile;
		final Charge charge;
		volatile boolean used = true;

		Entry(StoredForm.Tile tile, Charge charge) {
			this.tile = tile;
			this.charge = charge;
		}
	}

	@FunctionalInterface
	interface Reader {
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
	private final BiFunction<Integer, Integer, RasterContainer.TileMetadata> metadata;
	private final Accounting accounting;
	private final String domainId;
	private final int tilesX, tilesZ, capacity;
	private final boolean[] present, allOwned;
	private final AtomicReferenceArray<Object> slots;
	private final AtomicInteger resident = new AtomicInteger();
	private final AtomicInteger hand = new AtomicInteger();
	private final AtomicLong loads = new AtomicLong();

	/** The caller keeps {@code raster} open for the life of this cache. */
	public RasterTileCache(RasterContainer raster, int capacity) {
		this(raster.header(), raster::tileMetadata, (tx, tz) -> StoredFormFiles.readTile(raster, tx, tz), capacity, MEMORY);
	}

	/** Over the raster at {@code path}, verified as {@code index}; no file stays open between loads. */
	public RasterTileCache(Path path, RasterContainer.VerifiedIndex index, int capacity) {
		this(index.header(), index::tileMetadata,
			(tx, tz) -> StoredFormFiles.toStoredTile(tx, tz, index.readTile(path, tx, tz)), capacity, MEMORY);
	}

	RasterTileCache(RasterContainer.Header header, BiFunction<Integer, Integer, RasterContainer.TileMetadata> metadata, Reader reader,
		int capacity, Accounting accounting) {
		if (capacity < 1) {
			throw new IllegalArgumentException("A tile cache needs room for at least one tile");
		}
		this.reader = reader;
		this.metadata = metadata;
		this.accounting = accounting;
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

	/** Arrays owned by the cache itself, separate from the file index and decoded payloads. */
	public long directoryBytes() {
		return Math.addExact(Math.multiplyExact(2L, arrayBytes(this.present.length)),
			arrayBytes(Math.multiplyExact(8L, this.slots.length())));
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
		Charge charge = null;
		try {
			this.accounting.drain();
			charge = new Charge(this, this.metadata.apply(tx, tz).length());
			this.accounting.active.add(charge);
			tile = this.reader.read(tx, tz);
			if (tile == null) {
				throw new IOException("the tile index says present but the raster returned no tile");
			}
			Entry entry = new Entry(tile, charge);
			charge.decoded(tile, this.accounting.retired);
			this.loads.incrementAndGet();
			this.slots.set(index, entry);
		} catch (IOException | RuntimeException | Error failure) {
			if (charge != null) this.accounting.active.remove(charge);
			this.slots.compareAndSet(index, mine, null);
			this.resident.decrementAndGet();
			if (failure instanceof Error error) {
				mine.completeExceptionally(error);
				throw error;
			}
			RuntimeException thrown = failure instanceof IOException io
				? new TileUnavailableException(this.domainId, tx, tz, io)
				: (RuntimeException) failure;
			mine.completeExceptionally(thrown);
			throw thrown;
		}
		mine.complete(tile);
		return tile;
	}

	private static StoredForm.Tile await(CompletableFuture<?> loading) {
		try {
			return (StoredForm.Tile) loading.join();
		} catch (CompletionException failed) {
			Throwable cause = failed.getCause();
			if (cause instanceof Error error) throw error;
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
					entry.charge.clear();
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
				entry.charge.clear();
				this.resident.decrementAndGet();
			}
		}
	}
}
