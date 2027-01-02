package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

import com.mojang.logging.LogUtils;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.PageCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.PageVolumes;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.WorkSample;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.LeaseEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.LivePart;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.PartEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/** One previously granted, optional pool per terrain recipe. The coordinator pins batches
 * before dispatch. Workers compute under a page-local writer lock, never the directory lock.
 * The file is read and written without the directory lock too, see {@link #transfer}. */
final class RawHeightPages {
	/** One slot in so many is memory for a page on its way to the file. */
	private static final int SLOTS_PER_OUTGOING = 512;

	/** Each slot covers a 4 KiB payload, bitmap, index and links. Doubles take two slots.
	 * Pins cover simultaneous batch entries (including aliases), independent of page count.
	 * The file takes {@code ampleDiskBytes} where nothing else needs the room, see {@link TerrainScratch#openHeightRing}. */
	record Capacity(int slots, int pins, int historyPages, long diskBytes, long ampleDiskBytes, int directorySlots) {
		private static final int SLOT_BYTES = 5120;

		Capacity(int slots, int pins, int historyPages, long diskBytes, int directorySlots) {
			this(slots, pins, historyPages, diskBytes, diskBytes, directorySlots);
		}

		/** Heap bytes of {@code slots} slots that all hold a page. */
		static long pageBytes(int slots) { return (long) SLOT_BYTES * slots; }

		Capacity {
			if (slots < 1 || pins < 1 || historyPages < 0 || diskBytes < 0 || ampleDiskBytes < diskBytes || directorySlots < 0) {
				throw new IllegalArgumentException("Invalid height page grant");
			}
		}

		long heapBytes(boolean measured) {
			return 4096L + Lease.array(8L * this.slots) + pageBytes(this.slots) + 256L * this.pins
				+ (measured ? historyCapacity(this.historyPages) : 0)
				+ (this.diskBytes == 0 || this.directorySlots == 0 ? 0
					: HeightPageCodec.DENSE_BYTES + HeightPageRing.capacityBytes(this.ampleDiskBytes, this.directorySlots)
						+ HeightPageRing.capacityBytes(this.parkingBytes(), this.slots));
		}

		/** The file that takes every resident page in {@link RawHeightPages#park}. */
		long parkingBytes() { return (long) HeightPageCodec.DENSE_BYTES * this.slots; }
	}

	@FunctionalInterface
	interface Evaluator {
		float evaluate(int x, int z);
	}

	/** One worker's distinct columns in request order. Indices, not float coordinates,
	 * identify page sites. The evaluator writes only the listed misses back to values. */
	abstract static class RawBatch {
		final int[] x, z, missing;
		final float[] values;

		RawBatch(int capacity) {
			this.x = new int[capacity];
			this.z = new int[capacity];
			this.missing = new int[capacity];
			this.values = new float[capacity];
		}

		abstract void evaluateMissing(int count);

		void evaluateAll(int count) {
			for (int i = 0; i < count; i++) this.missing[i] = i;
			this.evaluateMissing(count);
		}
	}

	/** The caller checks ownership and classification before submitting each coordinate. */
	final class Access {
		final ChangeSet.Lease epoch;
		final SurfaceView.Key source;
		private final long binding = handoffs;

		private Access(ChangeSet.Lease epoch, SurfaceView.Key source) {
			this.epoch = epoch;
			this.source = source;
			this.check();
			if (!owner.identity().terrain().equals(source.revision().identity().terrain())) {
				throw new IllegalArgumentException("Wrong terrain recipe");
			}
			RawHeightKey.of(source, 0);
		}

		void check() {
			var current = this.epoch.revision();
			if (current != this.source.revision()) current.require(this.source.revision());
			if (released || this.binding != handoffs) throw new IllegalStateException("Expired height binding");
		}

		/** The raw pages that fit into the pool's memory at once. */
		int residentPages() { return slots; }

		void requireRaw() {
			this.check();
			if (this.source.layer() != SurfaceView.Layer.RAW) throw new IllegalStateException("Expected raw input");
		}

		/** Null means split the batch or compute directly. Never wait while owning other pins. */
		@Nullable HeightPageLease pin(long... addresses) {
			this.check();
			return borrow(this, addresses);
		}

		/** A frame run never crosses a page. The pin stays live through the F4 call,
		 * including direct computation when all resident slots are busy. */
		void rawBatch(RawBatch batch, int count, boolean consume) {
			long address = RawHeightKey.address(batch.x[0], batch.z[0]);
			var page = pinOne(this, address);
			try {
				int misses = page == null ? count : page.readBatch(batch, count, consume);
				if (counts != null) counts.lookup(count, count - misses);
				if (misses == 0) return;
				if (page == null) {
					batch.evaluateAll(count);
					this.check();
					if (counts != null) counts.success(address, batch, count);
					return;
				}
				// Share the point writer's lock. A racing fill can turn an initial
				// miss into a read, but it cannot turn it into a second billed hit.
				synchronized (page.low) {
					this.check();
					int remaining = page.recheck(batch, misses, consume);
					if (remaining == 0) return;
					batch.evaluateMissing(remaining);
					this.check();
					page.publishBatch(batch, remaining, consume);
					if (counts != null) counts.success(address, batch, remaining);
				}
			} finally {
				unpin(page);
			}
		}

		float raw(int x, int z, boolean consume, Evaluator exact) {
			var page = pinOne(this, RawHeightKey.address(x, z));
			try {
				return evaluate(this, page, x, z, consume, exact);
			} finally {
				unpin(page);
			}
		}

		/** A private way to single columns for one thread. */
		Reader reader() {
			this.requireRaw();
			return new Reader(this);
		}
	}

	/** Single raw columns for one thread. It remembers the pages it read last without pinning them, so reads
	 * inside a neighbourhood take the page's own lock and not the pool's. A page that left the pool in the
	 * meantime is looked up again. Every value, count and check is the one {@link Access#raw} gives. */
	final class Reader {
		// Eight by eight pages, addressed by their position: a square of 256 columns never collides.
		private static final int SIDE = 8;
		// An unpinned read does not move a page to the young end of the pool. Go through the pool now and then.
		private static final int RENEWAL = 64;
		private final Access access;
		private final Resident[] pages = new Resident[SIDE * SIDE];
		private final int[] uses = new int[SIDE * SIDE];

		private Reader(Access access) { this.access = access; }

		float raw(int x, int z, boolean consume, Evaluator exact) {
			this.access.requireRaw();
			long address = RawHeightKey.address(x, z);
			int slot = Math.floorMod(Math.floorDiv(z, RawHeightKey.EDGE), SIDE) * SIDE
				+ Math.floorMod(Math.floorDiv(x, RawHeightKey.EDGE), SIDE);
			var known = this.pages[slot];
			if (known != null && known.key.address() == address && this.uses[slot] > 0) {
				this.uses[slot]--;
				int index = RawHeightKey.index(x, z);
				long bits = known.peek(index, consume);
				if (bits >= 0) {
					if (counts != null) counts.lookup(true);
					return Float.intBitsToFloat((int) bits);
				}
				if (bits == Resident.MISSING) return this.fill(known, x, z, address, index, consume, exact);
			}
			var page = pinOne(this.access, address);
			try {
				float value = evaluate(this.access, page, x, z, consume, exact);
				this.pages[slot] = page;
				this.uses[slot] = RENEWAL;
				return value;
			} finally {
				unpin(page);
			}
		}

		// The page may leave the pool while its column is computed. The value is right all the same, only
		// the late publication is dropped.
		private float fill(Resident page, int x, int z, long address, int index, boolean consume, Evaluator exact) {
			if (counts != null) counts.lookup(false);
			synchronized (page.low) {
				this.access.check();
				long bits = page.peek(index, consume);
				if (bits >= 0) return Float.intBitsToFloat((int) bits);
				float value = exact.evaluate(x, z);
				this.access.check();
				page.publish(index, Integer.toUnsignedLong(Float.floatToRawIntBits(value)), consume);
				if (counts != null) counts.success(address, index);
				return value;
			}
		}
	}

	/** No reference escapes a batch except through the checked read-only view. */
	static final class Resident {
		static final long MISSING = -1, RETIRED = -2;
		final RawHeightKey key;
		final long generation;
		final int[] low, high;
		final long[] valid = new long[RawHeightKey.COLUMNS / Long.SIZE];
		long retained;
		boolean used, retired;
		int readers;
		Resident previous, next;
		/** The columns are still in the file. Whoever put the page into the pool brings them, the others wait. */
		HeightPageRing.Saved saved;

		Resident(RawHeightKey key, long generation, int[] low, int[] high) {
			this.key = key;
			this.generation = generation;
			this.low = low;
			this.high = high;
		}

		synchronized boolean valid(int index) {
			if (this.saved != null) this.await();
			return (this.valid[index >>> 6] & (1L << index)) != 0;
		}

		// One transfer takes as long as one read of the file. Like a wait for a lock it does not answer an interrupt.
		private void await() {
			boolean interrupted = false;
			while (this.saved != null) {
				try {
					this.wait();
				} catch (InterruptedException later) {
					interrupted = true;
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}

		/** The end of the wait, with the columns of this generation or, for 0, with none. */
		synchronized void arrive(long generation) {
			this.retained = Math.abs(generation);
			this.used = generation < 0;
			this.saved = null;
			this.notifyAll();
		}

		/** The low 32 bits of a column for a reader without a pin, or one of the two negative codes. */
		synchronized long peek(int index, boolean consume) {
			if (this.retired) return RETIRED;
			if (!this.valid(index)) return MISSING;
			this.used |= consume;
			return Integer.toUnsignedLong(this.low[index]);
		}

		/** From here on the arrays belong to the pool again. No reader without a pin may touch them. */
		synchronized void retire() { this.retired = true; }

		/** The page stays in the pool after all. */
		synchronized void resume() { this.retired = false; }

		synchronized long read(int index, boolean consume) {
			if (!this.valid(index)) throw new IllegalStateException("Uncomputed height");
			this.used |= consume;
			return Integer.toUnsignedLong(this.low[index]) | (this.high == null ? 0L : (long) this.high[index] << 32);
		}

		synchronized int readBatch(RawBatch batch, int count, boolean consume) {
			for (int i = 0; i < count; i++) batch.missing[i] = i;
			return this.recheck(batch, count, consume);
		}

		synchronized int recheck(RawBatch batch, int count, boolean consume) {
			if (this.saved != null) this.await();
			int n = 0;
			for (int i = 0; i < count; i++) {
				int lane = batch.missing[i];
				int index = RawHeightKey.index(batch.x[lane], batch.z[lane]);
				if ((this.valid[index >>> 6] & (1L << index)) == 0) batch.missing[n++] = lane;
				else batch.values[lane] = Float.intBitsToFloat(this.low[index]);
			}
			this.used |= consume && n != count;
			return n;
		}

		synchronized void publishBatch(RawBatch batch, int count, boolean consume) {
			for (int i = 0; i < count; i++) {
				int lane = batch.missing[i];
				int index = RawHeightKey.index(batch.x[lane], batch.z[lane]);
				this.low[index] = Float.floatToRawIntBits(batch.values[lane]);
				this.valid[index >>> 6] |= 1L << index;
			}
			if (this.retained == 0) this.retained = this.generation;
			this.used |= consume;
		}

		synchronized boolean publish(int index, long bits, boolean consume) {
			if (this.retired || this.valid(index)) return false;
			if (this.high == null && (bits >>> 32) != 0) throw new IllegalArgumentException("Expected low 32 bits");
			this.low[index] = (int) bits;
			if (this.high != null) this.high[index] = (int) (bits >>> 32);
			if (this.retained == 0) this.retained = this.generation;
			this.used |= consume;
			this.valid[index >>> 6] |= 1L << index;
			return true;
		}
	}

	private final WorkKey owner;
	private final long generation;
	private final Capacity capacity;
	/** Heap bytes that the owner has provided. */
	private long grant;
	private final Consumer<PartEvent> events;
	private final HeightPageRing ring;
	private final @Nullable TerrainScratch scratch;
	/** The pages of {@link #park} that nobody has asked for yet. */
	private HeightPageRing parked;
	private final Counts counts;
	private Map<RawHeightKey, Resident> resident = new HashMap<>();
	private int[][] free;
	/** The slots for pages, 0 after {@link #giveUp}. Changes under this lock. */
	private volatile int slots;
	/** Slots whose memory the ring has for pages on their way to the file. */
	private int outgoing;
	private int allocated, spare, pinned, batchPins, busySlots, arriving;
	private Resident oldest, newest;
	private long nextGeneration, sequence, retired, unused;
	private volatile boolean released;
	private volatile long handoffs;
	private ChangeSet.Revision revision;

	/** Call only after the owner has provided Capacity.heapBytes and its optional disk ceiling. */
	RawHeightPages(WorkKey owner, long generation, Capacity capacity, @Nullable TerrainScratch scratch,
			boolean measured, @Nullable Consumer<PartEvent> events) {
		this.owner = owner;
		this.generation = generation;
		this.nextGeneration = generation;
		this.capacity = capacity;
		this.grant = capacity.heapBytes(measured);
		this.events = events;
		this.event("OPEN", LeaseEvent.GRANT);
		this.free = new int[capacity.slots][];
		this.counts = measured ? new Counts(capacity.historyPages) : null;
		this.scratch = scratch;
		var file = TerrainFrameCache.openRing(scratch, capacity.diskBytes, capacity.ampleDiskBytes, capacity.directorySlots);
		this.ring = file == null || file.reservedBytes() == 0 ? null : file;
		this.outgoing = this.ring == null ? 0 : capacity.slots / SLOTS_PER_OUTGOING;
		if (this.outgoing > 0) this.ring.hold(this.outgoing);
		this.slots = capacity.slots - this.outgoing;
		this.event("OPEN", LeaseEvent.ALLOCATE);
	}

	synchronized Access bind(ChangeSet.Lease epoch, SurfaceView.Key source) {
		var access = new Access(epoch, source);
		if (this.revision != null && this.revision != source.revision()) this.revision.require(source.revision());
		this.revision = source.revision();
		return access;
	}

	private HeightPageLease borrow(Access access, long[] requested) {
		Resident[] pages, loaded = null;
		HeightPageLease lease;
		synchronized (this) {
			access.check();
			if (requested.length == 0 || requested.length > this.capacity.pins - this.batchPins) return null;
			long[] addresses = requested.clone();
			Arrays.sort(addresses);
			int n = 0;
			for (long address : addresses) {
				if (n == 0 || address != addresses[n - 1]) addresses[n++] = address;
			}
			int weight = access.source.unit() == SurfaceView.Unit.BLOCKS_DOUBLE ? 2 : 1;
			if (n > this.slots / weight) return null;
			pages = new Resident[n];
			int needed = 0;
			for (int i = 0; i < n; i++) {
				pages[i] = this.resident.get(RawHeightKey.of(access.source, addresses[i]));
				if (pages[i] == null || pages[i].readers == 0) needed += weight;
			}
			if (needed > this.slots - this.busySlots) return null;
			// Protect the entire resident subset before making room for the first miss.
			for (var page : pages) if (page != null) this.hold(page);
			try {
				for (int i = 0; i < n; i++) {
					if (pages[i] != null) continue;
					if (loaded == null) loaded = new Resident[n];
					loaded[i] = pages[i] = this.load(RawHeightKey.of(access.source, addresses[i]));
				}
				lease = new HeightPageLease(this, access, addresses, pages);
			} catch (RuntimeException | Error failure) {
				if (loaded != null) for (var page : loaded) this.abandon(page);
				for (var page : pages) if (page != null) this.unpin(page);
				throw failure;
			}
			this.batchPins += requested.length;
		}
		if (loaded == null) return lease;
		try {
			this.transfer(loaded);
			return lease;
		} catch (RuntimeException | Error failure) {
			for (var page : loaded) this.abandon(page);
			lease.close();
			throw failure;
		}
	}

	private Resident pinOne(Access access, long address) {
		Resident page;
		synchronized (this) {
			access.requireRaw();
			// The unpinned tail is already in the directory. Reuse only its lookup,
			// never its pin: hold/unpin must keep the same last-release ordering.
			var last = this.newest;
			if (last != null && last.key.address() == address && last.key.raw()) {
				this.hold(last);
				return last;
			}
			var key = RawHeightKey.of(access.source, address);
			var hit = this.resident.get(key);
			if (hit != null) {
				this.hold(hit);
				return hit;
			}
			if (this.busySlots >= this.slots) {
				this.pinned++;
				return null;
			}
			page = this.load(key);
		}
		try {
			this.transfer(page);
			return page;
		} catch (RuntimeException | Error failure) {
			this.abandon(page);
			this.unpin(page);
			throw failure;
		}
	}

	/** Under this lock. The caller owes a {@link #transfer} without it: the columns may still be in the file. */
	private Resident load(RawHeightKey key) {
		// Detach a disk hit before the outgoing victim can overwrite it on a full ring.
		var saved = key.raw() && this.ring != null ? this.takeSaved(key.address()) : null;
		while (this.slots - this.allocated + this.spare < (key.wide() ? 2 : 1)) this.evict();
		var page = new Resident(key, ++this.nextGeneration, this.slot(), key.wide() ? this.slot() : null);
		if (saved != null) {
			if (saved.ring().copy(saved, page.low, page.valid)) {
				page.arrive(saved.generation());
			} else {
				page.saved = saved;
				this.arriving++;
			}
		}
		this.resident.put(key, page);
		this.hold(page);
		return page;
	}

	private HeightPageRing.Saved takeSaved(long address) {
		var saved = this.parked == null ? null : this.parked.take(address);
		return saved != null ? saved : this.ring.take(address);
	}

	/** The part of a request that uses the file. The calling thread has just loaded these pages, still pins them and does
	 * not hold this lock: other readers of the pool do not wait for the disk, readers of these pages wait for the page.
	 * Every page has arrived afterwards, with its columns or empty, also after a failure. */
	private void transfer(Resident... loaded) {
		if (this.ring == null) return;
		Throwable first = null;
		for (var page : loaded) {
			if (page == null || page.saved == null) continue;
			try {
				this.restore(page);
			} catch (RuntimeException | Error failure) {
				if (first == null) first = failure;
				else first.addSuppressed(failure);
			}
		}
		if (first instanceof Error error) throw error;
		if (first != null) throw (RuntimeException) first;
		try {
			this.ring.flush();
		} catch (IOException | SecurityException failure) {
			this.disable(this.ring, failure);
		}
	}

	private void restore(Resident page) {
		var saved = page.saved;
		boolean intact = false;
		Exception failure = null;
		try {
			intact = saved.ring().read(saved, page.low, page.valid);
		} catch (IOException | SecurityException unread) {
			failure = unread;
		} finally {
			this.arrived(page, intact);
		}
		if (failure != null) this.disable(saved.ring(), failure);
	}

	private synchronized void arrived(Resident page, boolean intact) {
		var saved = page.saved;
		if (!intact) {
			// The counts of a parked file that has closed in the meantime are in this pool's own already.
			if (saved.ring() == this.ring || saved.ring() == this.parked) saved.ring().lost();
			else this.retired++;
		}
		page.arrive(intact ? saved.generation() : 0);
		this.arriving--;
		this.closeEmptyParked();
	}

	/** A page that is still on its way when its request fails, for want of memory for one, arrives empty. Its other readers
	 * would wait for ever. */
	private void abandon(@Nullable Resident page) {
		if (page != null && page.saved != null) this.arrived(page, false);
	}

	private synchronized void disable(HeightPageRing file, Exception failure) {
		try {
			file.disable(failure);
		} finally {
			this.closeEmptyParked();
		}
	}

	// A page on its way may still need the file.
	private void closeEmptyParked() {
		if (this.parked != null && this.arriving == 0 && this.parked.livePages() == 0) this.closeParked();
	}

	/** Moves the unpinned raw pages into a file of their own and lets go of their columns, for a long stretch without a reader.
	 * The first request for a page takes it back, so no height is computed twice.
	 * Returns the pages moved, all or none. When it is 0 every resident page has stayed, and the log says why. Pages that an earlier
	 * call had moved are lost if the file then refuses a page, their heights are evaluated again. */
	synchronized int park(Runnable checkpoint) {
		if (this.released) return 0;
		int count = 0;
		for (var key : this.resident.keySet()) if (key.raw()) count++;
		if (count == 0) return 0;
		if (this.pinned != 0) return stay(count, "a page is in use");
		if (this.ring == null) return stay(count, "the pool has no scratch file");
		if (this.parked != null) this.parked.hold(1);
		else this.parked = TerrainFrameCache.openRing(this.scratch, this.capacity.parkingBytes(), this.capacity.parkingBytes(), this.capacity.slots);
		if (this.parked == null) return stay(count, "no file for them, the scratch folder is busy or full");
		int moved = 0;
		boolean stored = false;
		try {
			for (var page = this.oldest; page != null; page = page.next) {
				if (!page.key.raw()) continue;
				if (moved % 256 == 0) checkpoint.run();
				page.retire(); // as in evict
				if (!this.parked.put(page.key.address(), page.retained, page.used, page.low, page.valid)) break;
				moved++;
			}
			stored = moved == count && this.parked.finish();
		} finally {
			if (!stored) {
				this.closeParked();
				this.retired -= moved; // these are still resident
				for (var page = this.oldest; page != null; page = page.next) page.resume();
			}
		}
		if (!stored) return stay(count, moved < count ? "their file took only " + moved : "their file could not be completed");
		for (var page = this.oldest; page != null;) {
			var following = page.next;
			if (page.key.raw()) {
				this.unlink(page);
				this.resident.remove(page.key);
				this.allocated--;
			}
			page = following;
		}
		Arrays.fill(this.free, 0, this.spare, null);
		this.allocated -= this.spare;
		this.spare = 0;
		this.ring.trim();
		return moved;
	}

	private static int stay(int pages, String reason) {
		LogUtils.getLogger().info("{} raw height pages stay in the heap: {}", pages, reason);
		return 0;
	}

	/**
	 * Gives the memory back for good, because something needs it that cannot do without. The pool stays open and bound: each request from
	 * now on computes its heights directly, as when all slots are busy, so every value stays the same. A page in use goes with its last
	 * reader, and a page on its way from a file arrives empty.
	 *
	 * @return the heap bytes that the pool still needs, never more than it had
	 */
	synchronized long giveUp() {
		if (this.released || this.slots == 0) return this.released ? 0L : this.grant;
		this.slots = 0;
		for (var page = this.oldest; page != null;) {
			var following = page.next;
			this.unlink(page);
			this.leave(page);
			page = following;
		}
		Arrays.fill(this.free, 0, this.spare, null);
		this.allocated -= this.spare;
		this.spare = 0;
		if (this.parked != null) this.closeParked();
		if (this.ring != null) {
			this.retired += this.ring.livePages();
			this.ring.close();
		}
		this.outgoing = 0;
		long history = this.counts == null ? 0L : historyCapacity(this.capacity.historyPages) - this.counts.bytes();
		this.grant = Math.min(this.grant, this.retainedBytes() + history);
		return this.grant;
	}

	/** The page and its columns are gone, without a copy in a file. */
	private void leave(Resident page) {
		page.retire();
		this.resident.remove(page.key);
		this.allocated -= page.key.wide() ? 2 : 1;
		if (page.retained == 0) return;
		this.retired++;
		if (!page.used) this.unused++;
	}

	/** Pages that are lost with the file count as retired, like those of the standing ring. */
	private void closeParked() {
		this.retired += this.parked.livePages() + this.parked.retiredPages() + this.parked.invalidatedPages();
		this.unused += this.parked.evictedBeforeUse();
		this.parked.close();
		this.parked = null;
	}

	private int[] slot() {
		if (this.spare == 0) {
			this.allocated++;
			return new int[RawHeightKey.COLUMNS];
		}
		int[] column = this.free[--this.spare];
		this.free[this.spare] = null;
		return column;
	}

	private void recycle(Resident page) {
		page.retire();
		this.free[this.spare++] = page.low;
		if (page.high != null) this.free[this.spare++] = page.high;
	}

	private void hold(Resident page) {
		this.pinned++;
		if (page.readers++ == 0) {
			this.busySlots += page.key.wide() ? 2 : 1;
			this.unlink(page);
		}
	}

	private void unlink(Resident page) {
		if (page.previous != null) page.previous.next = page.next;
		else if (this.oldest == page) this.oldest = page.next;
		if (page.next != null) page.next.previous = page.previous;
		else if (this.newest == page) this.newest = page.previous;
		page.previous = page.next = null;
	}

	synchronized void releaseBatch(Resident[] pages, int pins) {
		for (var page : pages) this.unpin(page);
		this.batchPins -= pins;
	}

	private synchronized void unpin(Resident page) {
		this.pinned--;
		if (page == null || --page.readers > 0) return;
		this.busySlots -= page.key.wide() ? 2 : 1;
		if (this.slots == 0) {
			this.leave(page);
			return;
		}
		// Discard empty or failed work first. Other eligible pages are ordered by last release.
		if (page.retained == 0) {
			this.resident.remove(page.key);
			this.recycle(page);
			return;
		}
		page.previous = this.newest;
		if (this.newest == null) this.oldest = page;
		else this.newest.next = page;
		this.newest = page;
	}

	private void evict() {
		var page = this.oldest;
		// Before the copy to disk: a reader without a pin could still add a column.
		page.retire();
		boolean saved = page.key.raw() && this.ring != null
			&& this.ring.put(page.key.address(), page.retained, page.used, page.low, page.valid);
		if (!saved) {
			this.retired++;
			if (!page.used) this.unused++;
		}
		this.unlink(page);
		this.resident.remove(page.key);
		this.recycle(page);
	}

	long consume(Resident page, int index) {
		long bits = page.read(index, true);
		if (this.counts != null && page.key.raw()) this.counts.lookup(true);
		return bits;
	}

	float evaluate(Access access, Resident page, int x, int z, boolean consume, Evaluator exact) {
		int index = RawHeightKey.index(x, z);
		boolean hit = page != null && page.valid(index);
		if (this.counts != null) this.counts.lookup(hit);
		if (hit) return Float.intBitsToFloat((int) page.read(index, consume));
		if (page == null) return this.compute(access, null, x, z, index, consume, exact);
		// The payload is private and pinned. One writer per page. Waiting readers count
		// their first miss, but never count a second evaluation of the same fill.
		synchronized (page.low) {
			access.check();
			if (page.valid(index)) return Float.intBitsToFloat((int) page.read(index, consume));
			return this.compute(access, page, x, z, index, consume, exact);
		}
	}

	private float compute(Access access, Resident page, int x, int z, int index, boolean consume, Evaluator exact) {
		float value = exact.evaluate(x, z);
		access.check();
		if (page != null) page.publish(index, Integer.toUnsignedLong(Float.floatToRawIntBits(value)), consume);
		if (this.counts != null) this.counts.success(RawHeightKey.address(x, z), index);
		return value;
	}

	private static long historyCapacity(int pages) {
		return pages == 0 ? 0 : 256L + 384L * pages;
	}

	/** Optional successful-evaluation history, shared across all stages of this terrain only.
	 * Exhaustion makes the split unknown for the remaining scope, never a cache hit. */
	private static final class Counts {
		private Map<Long, long[]> seen;
		private long lastAddress;
		private long[] lastMask;
		private final int limit;
		private boolean lost;
		// Every lane counts every read. A lock here would be the busiest one of a measured run.
		private final LongAdder requests = new LongAdder(), hits = new LongAdder();
		private long fresh, recomputed, previousRetired, previousUnused;

		Counts(int limit) {
			this.limit = limit;
			this.seen = limit == 0 ? null : new HashMap<>();
		}

		void lookup(boolean hit) { this.lookup(1, hit ? 1 : 0); }

		void lookup(int requests, int hits) {
			this.requests.add(requests);
			this.hits.add(hits);
		}

		private long[] history(long address) {
			if (this.lost) return null;
			if (address == this.lastAddress && this.lastMask != null) return this.lastMask;
			long key = RawHeightKey.mixed(address);
			long[] mask = this.seen == null ? null : this.seen.get(key);
			if (mask == null) {
				if (this.seen == null || this.seen.size() == this.limit) {
					this.lost = true;
					return null;
				}
				mask = new long[RawHeightKey.COLUMNS / Long.SIZE];
				this.seen.put(key, mask);
			}
			this.lastAddress = address;
			this.lastMask = mask;
			return mask;
		}

		synchronized void success(long address, int index) {
			long[] mask = this.history(address);
			if (mask != null) this.mark(mask, index);
		}

		synchronized void success(long address, RawBatch batch, int count) {
			long[] mask = this.history(address);
			if (mask == null) return;
			for (int i = 0; i < count; i++) {
				int lane = batch.missing[i];
				this.mark(mask, RawHeightKey.index(batch.x[lane], batch.z[lane]));
			}
		}

		private void mark(long[] mask, int index) {
			if ((mask[index >>> 6] & 1L << index) == 0) this.fresh++;
			else this.recomputed++;
			mask[index >>> 6] |= 1L << index;
		}

		synchronized long bytes() {
			return this.seen == null ? 0L : historyCapacity(this.seen.size());
		}
	}

	record Invoice(PageVolumes volumes, PageCost costs, boolean incompleteHistory) {}

	/** One exclusive interval after joining workers. Other owners supply the five downstream
	 * events via the same sample. An absent input is unknown, never an observed zero. */
	synchronized Invoice drain(WorkSample sample, @Nullable PageVolumes downstream, @Nullable PageCost consumers) {
		var c = this.counts;
		var identity = this.revision == null ? this.owner.identity() : this.revision.identity();
		if (c == null || this.pinned != 0 || !identity.equals(sample.key().identity())
				|| (downstream != null && !sample.equals(downstream.sample()))
				|| (consumers != null && !sample.equals(consumers.sample()))) {
			throw new IllegalStateException("Unmeasured, busy or mismatched height interval");
		}
		long total = this.retired + (this.ring == null ? 0 : this.ring.retiredPages() + this.ring.invalidatedPages());
		long evicted = this.unused + (this.ring == null ? 0 : this.ring.evictedBeforeUse());
		var volumes = new PageVolumes(sample, c.requests.sum(), downstream == null ? -1 : downstream.filteredRequests(),
			downstream == null ? -1 : downstream.filteredOffers(), downstream == null ? -1 : downstream.compositionRequests(),
			downstream == null ? -1 : downstream.exactTileRequests(), total - c.previousRetired, c.bytes());
		var costs = new PageCost(sample, c.hits.sum(), c.lost ? -1 : c.fresh, c.lost ? -1 : c.recomputed,
			consumers == null ? -1 : consumers.filteredAlreadyPresent(),
			consumers == null ? -1 : consumers.filteredRetainedAtGeneration(),
			consumers == null ? -1 : consumers.filteredRebuilt(), consumers == null ? -1 : consumers.composeOnly(),
			consumers == null ? -1 : consumers.exactTileMiss(), evicted - c.previousUnused);
		c.requests.reset();
		c.hits.reset();
		c.fresh = c.recomputed = 0;
		c.previousRetired = total;
		c.previousUnused = evicted;
		return new Invoice(volumes, costs, c.lost);
	}

	/** The standing ring, without the pages that are still in memory on their way to it. The file of {@link #park} is not
	 * part of it. */
	record External(long reservedBytes, long highWater, long readBytes, long writtenBytes, long wraps) {}

	synchronized External external() {
		return this.ring == null ? new External(0, 0, 0, 0, 0)
			: new External(this.ring.reservedBytes(), this.ring.highWater(), this.ring.readBytes(),
				this.ring.writtenBytes(), this.ring.wraps());
	}

	synchronized long retainedBytes() {
		if (this.released || this.free == null) return 0;
		// A second codec reads the file while the first one serves the pool.
		return 4096L + Lease.array(8L * this.free.length) + Capacity.pageBytes(this.allocated + this.outgoing)
			+ 256L * this.batchPins + (this.counts == null ? 0 : this.counts.bytes())
			+ (this.ring == null ? 0 : this.ring.retainedBytes() + HeightPageCodec.DENSE_BYTES)
			+ (this.parked == null ? 0 : this.parked.retainedBytes());
	}

	private LivePart part() {
		long live = this.retainedBytes();
		return new LivePart(this.owner, "height-pages", this.generation, this.capacity.slots,
			this.released ? 0 : this.grant, live, 0, false, true, this.pinned == 0);
	}

	private void event(String phase, LeaseEvent event) {
		if (this.events != null) this.events.accept(new PartEvent(this.sequence++, phase, event, this.part(),
			this.nextGeneration, -1));
	}

	/** After the old readers drain, drop obsolete derived values. A changed raw recipe
	 * requires a different pool. The same work allocation survives the handoff. */
	synchronized void handoff(String phase, ChangeSet.Revision next) {
		if (this.released || this.pinned != 0 || !this.owner.identity().terrain().equals(next.identity().terrain())
				|| (this.revision != null && this.revision.identity().equals(next.identity())
					&& !this.revision.equals(next) && this.revision.generation() >= next.generation())) {
			throw new IllegalStateException("Unsafe height handoff");
		}
		for (Resident page = this.oldest; page != null;) {
			var following = page.next;
			if (!page.key.raw() && !page.key.derived().revision().equals(next)) {
				this.unlink(page);
				this.resident.remove(page.key);
				this.recycle(page);
				this.retired++;
			}
			page = following;
		}
		this.handoffs++;
		this.revision = next;
		this.event(phase, LeaseEvent.HANDOFF);
	}

	synchronized void release(WorkState state) {
		if (this.released) return;
		this.part().requireRetirement(state, this.generation, this.pinned);
		this.event("CLOSE", LeaseEvent.RETIRE);
		this.retired += this.resident.size();
		if (this.parked != null) this.closeParked();
		if (this.ring != null) {
			this.retired += this.ring.livePages();
			this.ring.close();
		}
		this.resident = null;
		this.oldest = this.newest = null;
		this.free = null;
		if (this.counts != null) {
			this.counts.seen = null;
			this.counts.lastMask = null;
		}
		this.released = true;
		this.event("CLOSE", LeaseEvent.RELEASE);
	}
}
