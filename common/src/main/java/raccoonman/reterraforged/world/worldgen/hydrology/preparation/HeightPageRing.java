package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;

import org.jetbrains.annotations.Nullable;

import com.mojang.logging.LogUtils;

/** One raw source, one fresh lease. The owning page pool serializes all access except {@link #read} and
 * {@link #flush}. These two are the way to the file and run without the pool's lock, so nobody waits for the disk
 * who does not need it. Lock order: the pool, then {@link #file}, never back. */
final class HeightPageRing implements AutoCloseable {
	private static final int GROWTH_BATCH = 1 << 20;
	private static final int BLOCKS = 4;

	/** A record that left the directory and belongs to the caller alone. A negative generation has already been used. */
	record Saved(HeightPageRing ring, long key, long generation, long start, int bytes) {}

	/** Records that follow each other in the ring. Direct, so that the channel needs no copy. The pool fills a block,
	 * the holder of the file lock writes it, and it stays readable until the pool fills it again. */
	private static final class Block {
		final ByteBuffer bytes;
		long start;
		int length;

		Block(int capacity) { this.bytes = ByteBuffer.allocateDirect(capacity); }
	}

	private final long limit;
	private final int directoryLimit;
	private Directory directory;
	private HeightPageCodec codec;
	private Block[] blocks;
	private Block open;
	private long end, retired, unused, invalidated;
	// Changes under both locks, so either one is enough to read it.
	private TerrainScratch.Lease lease;

	private final ReentrantLock file = new ReentrantLock();
	private HeightPageCodec reader;
	// The logical end of what the file has taken in. Everything one ring length before it is overwritten.
	private long overwriting;
	// Full blocks since the start, counted up under the pool's lock, and those in the file, under the file lock.
	private volatile long filled, stored;
	private volatile long writeThrough, highWater, written, read;

	HeightPageRing(TerrainScratch.Lease lease, int directorySlots) {
		this.lease = lease;
		this.limit = lease == null ? 0 : lease.limit;
		this.directoryLimit = slots(this.limit, directorySlots);
		if (this.directoryLimit == 0) {
			this.close();
			return;
		}
		this.directory = new Directory(this.directoryLimit);
		this.hold(1);
	}

	/** Memory for so many dense pages on their way to the file, at first one. Before the first put, or after
	 * {@link #finish} to put further pages. No transfer may run. */
	void hold(int pages) {
		if (this.lease == null) return;
		this.codec = new HeightPageCodec(false);
		this.reader = null;
		this.blocks = new Block[Math.min(BLOCKS, pages)];
		for (int i = 0; i < this.blocks.length; i++) {
			this.blocks[i] = new Block(pages / this.blocks.length * HeightPageCodec.DENSE_BYTES);
		}
	}

	private static int slots(long limit, int directorySlots) {
		return (int) Math.max(0, Math.min(limit / HeightPageCodec.SPARSE_BYTES, directorySlots));
	}

	static long capacityBytes(long limit, int directorySlots) {
		int size = slots(limit, directorySlots);
		// Directory, lease/object allowance, one codec and the block for one page.
		return size == 0 ? 0 : (3L * Long.BYTES + 4L * Integer.BYTES) * size
			+ 4096L + 2L * HeightPageCodec.DENSE_BYTES;
	}

	/** Only a ring full of sparse pages needs the whole directory. Gives the rest back. It grows again with the pages. */
	void trim() {
		if (this.directory == null) return;
		int pages = this.directory.size;
		this.directory = this.directory.resized(Math.min(this.directoryLimit, pages + pages / 4 + 16));
	}

	long retainedBytes() { return this.directory == null ? 0 : capacityBytes(this.limit, this.directory.keys.length); }
	long reservedBytes() { return this.lease == null ? 0 : this.limit; }
	long livePages() { return this.directory == null ? 0 : this.directory.size; }
	long highWater() { return this.highWater; }
	long writtenBytes() { return this.written; }
	long readBytes() { return this.read; }
	long wraps() { return this.end == 0 ? 0 : (this.end - 1) / this.limit; }
	long retiredPages() { return this.retired; }
	long evictedBeforeUse() { return this.unused; }
	long invalidatedPages() { return this.invalidated; }

	/** Takes a page over and gives it its place in the ring. False means that the caller still has the only copy.
	 * The bytes stay in memory until a {@link #flush} finds their block full. */
	boolean put(long key, long generation, boolean used, int[] bits, long[] valid) {
		if (this.codec == null) return false;
		if (generation <= 0) throw new IllegalArgumentException("Expected a positive raw page generation");
		// A superseded generation is invalid even if its replacement cannot be retained.
		if (this.directory.remove(key) >= 0) this.invalidated++;
		int count = HeightPageCodec.count(valid);
		int bytes = HeightPageCodec.bytes(count);
		if (count == 0 || bytes > this.limit || this.end > Long.MAX_VALUE - 2L * bytes) return false;
		long start = this.end;
		long offset = start % this.limit;
		if (bytes > this.limit - offset) {
			start += this.limit - offset;
			offset = 0;
		}
		long signed = used ? -generation : generation;
		try {
			if (!this.admit(offset + bytes)) return false;
			this.makeRoom(start);
		} catch (IOException | SecurityException failure) {
			this.disable(failure);
			return false;
		} catch (CancellationException cancelled) {
			this.discard();
			throw cancelled;
		}

		var block = this.open;
		block.bytes.put(block.length, this.codec.encode(key, signed, start, count, bits, valid), 0, bytes);
		block.length += bytes;
		if (block.bytes.capacity() - block.length < HeightPageCodec.DENSE_BYTES) this.handOver();

		// Publish only complete records. Skipped tail bytes consume logical ring space.
		this.end = start + bytes;
		var index = this.directory;
		while (index.oldest >= 0 && (index.position(index.oldest) < this.end - this.limit
				|| index.size == this.directoryLimit)) {
			if (index.generations[index.oldest] > 0) this.unused++;
			this.retired++;
			index.remove(index.keys[index.oldest]);
		}
		if (index.size == index.keys.length) {
			this.directory = index = index.resized((int) Math.min(this.directoryLimit, 2L * index.size));
		}
		index.add(key, signed, start, bytes);
		return true;
	}

	/** The open block then takes a record at this place. */
	private void makeRoom(long start) throws IOException {
		// A block ends with the file, also when the next record at its start follows without a gap.
		if (this.open != null && (this.open.start + this.open.length != start || start % this.limit == 0)) this.handOver();
		if (this.open != null) return;
		// The disk is far behind. Wait for it, with the pool: more pages in hand would be more memory.
		if (this.filled - this.stored == this.blocks.length) this.storeAll();
		this.open = this.blocks[(int) (this.filled % this.blocks.length)];
		this.open.start = start;
		this.open.length = 0;
	}

	private void handOver() {
		this.open = null;
		this.filled++;
	}

	private boolean admit(long physicalEnd) throws IOException {
		if (physicalEnd <= this.writeThrough) return true;
		this.file.lock();
		try {
			return physicalEnd <= this.writeThrough || this.grow() && physicalEnd <= this.writeThrough;
		} finally {
			this.file.unlock();
		}
	}

	// Under the file lock, like store.
	private boolean grow() throws IOException {
		if (this.lease.file.size() != this.highWater) throw new IOException("Raw height ring length changed");
		long through = Math.min(this.limit, this.highWater + GROWTH_BATCH);
		if (!this.lease.canWrite(through - this.highWater)) return false;
		this.writeThrough = through;
		return true;
	}

	// In the order of the ring: of two records at one place in the file the younger one has to stay.
	private void store() throws IOException {
		while (this.lease != null && this.stored < this.filled) {
			var block = this.blocks[(int) (this.stored % this.blocks.length)];
			var bytes = block.bytes.slice(0, block.length);
			long offset = block.start % this.limit;
			this.overwriting = block.start + block.length;
			while (bytes.hasRemaining()) {
				int n = this.lease.file.write(bytes, offset);
				if (n <= 0) throw new IOException("Incomplete raw height page write");
				offset += n;
				this.written += n;
				this.highWater = Math.max(this.highWater, offset);
			}
			this.stored++;
		}
	}

	private void storeAll() throws IOException {
		this.file.lock();
		try {
			this.store();
		} finally {
			this.file.unlock();
		}
	}

	/** Writes the full blocks, without the pool's lock. Does nothing when there is none, or when another thread is at the
	 * file: then that thread or the next call writes them, and until then they are read from memory. */
	void flush() throws IOException {
		if (this.stored == this.filled || !this.file.tryLock()) return;
		try {
			this.store();
			// Asking the disk for room takes as long as many writes. Half a batch ahead nobody waits for the answer.
			if (this.lease != null && this.writeThrough < this.limit
					&& this.writeThrough - this.highWater < GROWTH_BATCH / 2) this.grow();
		} finally {
			this.file.unlock();
		}
	}

	/** Brings every page into the file and gives up the memory for further ones until the next {@link #hold}.
	 * False: the ring is lost with its pages. */
	boolean finish() {
		if (this.lease == null) return false;
		if (this.open != null) this.handOver();
		try {
			this.storeAll();
		} catch (IOException | SecurityException failure) {
			this.disable(failure);
			return false;
		}
		this.codec = null;
		this.blocks = null;
		return true;
	}

	/** A hit transfers sole ownership to the resident pool, null is a miss. The columns follow from {@link #copy} or
	 * {@link #read}. */
	@Nullable Saved take(long key) {
		var index = this.directory;
		if (index == null) return null;
		int slot = index.remove(key);
		if (slot < 0) return null;
		long start = index.position(slot);
		if (start < this.end - this.limit) {
			this.invalidated++;
			return null;
		}
		return new Saved(this, key, index.generations[slot], start, index.bytes(slot));
	}

	/** The columns of a taken record that is still in memory. False: it is in the file, use {@link #read}. */
	boolean copy(Saved saved, int[] bits, long[] valid) {
		if (this.blocks == null) return false;
		for (var block : this.blocks) {
			long at = saved.start - block.start;
			if (at < 0 || at >= block.length) continue;
			this.codec.input(saved.bytes).put(block.bytes.slice((int) at, saved.bytes));
			return this.codec.decode(saved.key, saved.generation, saved.start, bits, valid);
		}
		return false;
	}

	/** The columns of a taken record from the file, without the pool's lock. False is a miss and leaves both arrays as
	 * they are: the record is damaged, or younger ones took its place in the meantime. */
	boolean read(Saved saved, int[] bits, long[] valid) throws IOException {
		this.file.lock();
		try {
			if (this.lease == null || saved.start < this.overwriting - this.limit) return false;
			if (this.reader == null) this.reader = new HeightPageCodec(true);
			var buffer = this.reader.input(saved.bytes);
			long offset = saved.start % this.limit;
			while (buffer.hasRemaining()) {
				int n = this.lease.file.read(buffer, offset);
				if (n <= 0) throw new IOException("Incomplete raw height page read");
				offset += n;
				this.read += n;
			}
			return this.reader.decode(saved.key, saved.generation, saved.start, bits, valid);
		} finally {
			this.file.unlock();
		}
	}

	/** A taken record did not come back. */
	void lost() { this.invalidated++; }

	private void discard() {
		this.invalidated += this.livePages();
		this.close();
	}

	/** Ends the ring after a failed transfer, also one of {@link #read} or {@link #flush}. Every page in it is a miss
	 * from now on. An interrupt goes on as a cancellation. */
	void disable(Exception failure) {
		this.discard();
		if (failure instanceof ClosedByInterruptException || Thread.currentThread().isInterrupted()) {
			var cancelled = new CancellationException("Raw height page I/O was interrupted");
			cancelled.initCause(failure);
			throw cancelled;
		}
		LogUtils.getLogger().debug("Raw height page ring unavailable", failure);
	}

	@Override
	public void close() {
		// A running transfer comes to its end first.
		this.file.lock();
		try {
			if (this.lease == null) return;
			var owned = this.lease;
			this.lease = null;
			this.directory = null;
			this.codec = this.reader = null;
			this.blocks = null;
			this.open = null;
			owned.close();
		} catch (IOException | SecurityException failure) {
			LogUtils.getLogger().debug("Closing raw height page ring", failure);
		} finally {
			this.file.unlock();
		}
	}

	/** Hash chains for lookup, FIFO links for capacity retirement. A take immediately frees its slot. */
	private static final class Directory {
		final long[] keys, locations, generations;
		final int[] buckets, chain, older, newer;
		int size, oldest = -1, newest = -1, free = -1;

		Directory(int capacity) {
			this.keys = new long[capacity];
			this.locations = new long[capacity];
			this.generations = new long[capacity];
			this.buckets = new int[capacity];
			this.chain = new int[capacity];
			this.older = new int[capacity];
			this.newer = new int[capacity];
			Arrays.fill(this.buckets, -1);
		}

		/** A copy in the same order. The capacity must hold every page. */
		Directory resized(int capacity) {
			var next = new Directory(capacity);
			for (int slot = this.oldest; slot >= 0; slot = this.newer[slot]) {
				next.add(this.keys[slot], this.generations[slot], this.position(slot), this.bytes(slot));
			}
			return next;
		}

		private int bucket(long key) {
			return Integer.remainderUnsigned((int) ((key * 0x9e3779b97f4a7c15L) >>> 32), this.buckets.length);
		}

		// The low bit selects the record size without a second disk read.
		long position(int slot) { return this.locations[slot] >>> 1; }
		int bytes(int slot) {
			return (this.locations[slot] & 1) == 0 ? HeightPageCodec.SPARSE_BYTES : HeightPageCodec.DENSE_BYTES;
		}

		void add(long key, long generation, long position, int bytes) {
			int slot = this.free < 0 ? this.size : this.free;
			if (this.free >= 0) this.free = this.newer[slot];
			this.keys[slot] = key;
			this.generations[slot] = generation;
			this.locations[slot] = (position << 1) | (bytes == HeightPageCodec.SPARSE_BYTES ? 0 : 1);
			int bucket = this.bucket(key);
			this.chain[slot] = this.buckets[bucket];
			this.buckets[bucket] = slot;
			this.older[slot] = this.newest;
			this.newer[slot] = -1;
			if (this.newest < 0) this.oldest = slot;
			else this.newer[this.newest] = slot;
			this.newest = slot;
			this.size++;
		}

		/** Returns the detached slot, readable until the next insertion. */
		int remove(long key) {
			int bucket = this.bucket(key);
			int previous = -1;
			for (int slot = this.buckets[bucket]; slot >= 0; slot = this.chain[slot]) {
				if (this.keys[slot] == key) {
					if (previous < 0) this.buckets[bucket] = this.chain[slot];
					else this.chain[previous] = this.chain[slot];
					int before = this.older[slot], after = this.newer[slot];
					if (before < 0) this.oldest = after;
					else this.newer[before] = after;
					if (after < 0) this.newest = before;
					else this.older[after] = before;
					this.newer[slot] = this.free;
					this.free = slot;
					this.size--;
					return slot;
				}
				previous = slot;
			}
			return -1;
		}
	}
}
