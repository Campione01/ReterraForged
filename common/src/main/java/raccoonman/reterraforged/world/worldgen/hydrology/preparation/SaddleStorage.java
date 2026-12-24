package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.InvalidPathException;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.LongConsumer;
import java.util.zip.CRC32C;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage;

/** One dedicated file for a topology's old result, source bands and merge target.
 * The next topology (belt rebind) borrows it after the previous result retires. */
final class SaddleStorage implements EpochDrainage.SaddleLease, AutoCloseable {
	private static final int LEAST_PAGES = 256, ROWS = 4096, WORDS = 5 * ROWS, PAGE_BYTES = WORDS * Integer.BYTES;
	private static final int BLOCK = 256, RUNS = 64 + 2;
	// Same channel, lock and lease allowance as NativeAdaptiveArcStorage.
	private static final long FILE_BYTES = 4096, RUN_BYTES = 64, BLOCK_BYTES = array(8L * BLOCK);
	private final TerrainScratch scratch;
	private final LongConsumer debit, credit;
	private final Runnable drained;
	private TerrainScratch.Lease file;
	private Workspace workspace;
	private int nodes = -1, runs;
	private long live, peak, read, written;
	private boolean closed;

	SaddleStorage(@Nullable TerrainScratch scratch, LongConsumer reserve, LongConsumer release) {
		this(scratch, reserve, release, () -> {});
	}

	SaddleStorage(@Nullable TerrainScratch scratch, LongConsumer reserve, LongConsumer release, Runnable drained) {
		this.scratch = scratch;
		this.debit = Objects.requireNonNull(reserve);
		this.credit = Objects.requireNonNull(release);
		this.drained = Objects.requireNonNull(drained);
	}

	private static long array(long payload) { return 32 + ((payload + 15) & ~15L); }

	private static long workspaceBytes(long pages) {
		// Free slot stack (at most 39,321 ints under the island cap), one shared codec
		// and channel transfer page, workspace, two buffer views and checksum.
		return array(4 * pages) + 2 * array(PAGE_BYTES) + 64 + 2 * 128 + 32;
	}

	private static long runBytes(long pages) {
		return RUN_BYTES + array(8 * Math.ceilDiv(pages, BLOCK));
	}

	/** Pages of one generation of rows that stay in the heap. All others have to fit into the largest file. */
	static int memoryPages(int nodes) {
		long file = TerrainScratch.ISLAND_BYTES / (3L * PAGE_BYTES);
		return (int) Math.max(LEAST_PAGES, Math.ceilDiv(4L * nodes, (long) ROWS) - file);
	}

	static long externalBytes(int nodes) {
		return EpochDrainage.saddleExternalBytes(nodes, memoryPages(nodes));
	}

	static long boundedHeapBytes(int nodes) {
		long pages = externalBytes(nodes) / PAGE_BYTES;
		long rows = EpochDrainage.saddlePeakBytes(nodes, memoryPages(nodes));
		if (pages == 0) return rows;
		// Each run has at most one partial or pending index block. All other blocks
		// cover disjoint groups of 256 physical pages, including during reduction.
		return rows + FILE_BYTES + workspaceBytes(pages) + RUNS * runBytes(pages)
			+ (pages / BLOCK + RUNS) * BLOCK_BYTES;
	}

	synchronized long heapBound(int nodes) {
		return this.file != null && this.nodes == nodes ? boundedHeapBytes(nodes)
			: EpochDrainage.saddlePeakBytes(nodes, Integer.MAX_VALUE);
	}

	/** Bind before the first rebuild. Failure to acquire the complete segment leaves
	 * the original resident-only path in force for the entire build. */
	synchronized boolean bind(int nodes) {
		if (this.closed) throw new IllegalStateException("Saddle storage closed");
		long bytes = externalBytes(nodes);
		if (this.nodes == nodes && this.file != null) return true;
		if (this.live != (this.file == null ? 0 : FILE_BYTES)) throw new IllegalStateException("Saddle rows still live");
		this.closeFile();
		this.nodes = nodes;
		if (bytes == 0) return true;
		if (this.scratch == null || bytes > TerrainScratch.ISLAND_BYTES) return false;
		this.reserve(FILE_BYTES);
		TerrainScratch.Lease attempt = null;
		Throwable primary = null;
		try {
			attempt = this.scratch.openExact(bytes);
			if (attempt == null || !attempt.canWrite(bytes)) return false;
			this.file = attempt;
			return true;
		} catch (ClosedByInterruptException interrupted) {
			var cancellation = interrupted(interrupted);
			primary = cancellation;
			throw cancellation;
		} catch (IOException | InvalidPathException | SecurityException unavailable) {
			return false;
		} catch (RuntimeException | Error failure) {
			primary = failure;
			throw failure;
		} finally {
			if (this.file == null) {
				var unbound = attempt;
				if (primary == null) this.retireFile(unbound);
				else cleanupAfter(primary, () -> this.retireFile(unbound));
			}
		}
	}

	@Override public synchronized int inMemoryPages() {
		return this.file == null ? Integer.MAX_VALUE : memoryPages(this.nodes);
	}

	@Override public synchronized void reserve(long bytes) {
		if (this.closed) throw new IllegalStateException("Saddle storage closed");
		long next = Math.addExact(this.live, bytes);
		this.debit.accept(bytes);
		this.live = next;
		this.peak = Math.max(this.peak, next);
	}

	@Override public synchronized void release(long bytes) {
		if (bytes < 0 || bytes > this.live) throw new IllegalStateException("Saddle storage underflow");
		if (bytes == 0) return;
		try {
			this.credit.accept(bytes);
		} finally {
			this.live -= bytes;
			// SaddleRows returns its buffer after closing the run, even if the owner has gone.
			if (this.closed && this.live == 0) this.drained.run();
		}
	}

	synchronized long reservedBytes() { return this.file == null ? 0 : this.file.limit; }
	synchronized long bytes() { return this.live; }
	synchronized long peakBytes() { return this.peak; }
	synchronized long readBytes() { return this.read; }
	synchronized long writtenBytes() { return this.written; }

	@Override public synchronized EpochDrainage.SaddleRun openRun() {
		if (this.file == null || this.runs == RUNS) throw new IllegalStateException("No saddle run available");
		int pages = Math.toIntExact(this.file.limit / PAGE_BYTES);
		long bytes = runBytes(pages) + (this.workspace == null ? workspaceBytes(pages) : 0);
		this.reserve(bytes);
		try {
			var run = new Run(pages);
			if (this.workspace == null) this.workspace = new Workspace(pages);
			this.runs++;
			return run;
		} catch (RuntimeException | Error failure) {
			this.release(bytes);
			throw failure;
		}
	}

	// A band, the old result and a replacement can interleave their writes. Only
	// page transfers take this lock. All merging and comparisons use the caller's pages.
	private static final class Workspace {
		final int[] free;
		final ByteBuffer page = ByteBuffer.allocate(PAGE_BYTES).order(ByteOrder.nativeOrder());
		final IntBuffer data = this.page.asIntBuffer();
		final CRC32C crc = new CRC32C();
		int returned, next;

		Workspace(int pages) { this.free = new int[pages]; }

		long checksum() {
			this.crc.reset();
			this.crc.update(this.page.array(), 0, PAGE_BYTES);
			return this.crc.getValue();
		}
	}

	private final class Run implements EpochDrainage.SaddleRun {
		private long[][] index;
		private int count;
		private long bytes;

		Run(int pages) {
			this.index = new long[Math.ceilDiv(pages, BLOCK)][];
			this.bytes = runBytes(pages);
		}

		private void check(int[] words) {
			if (this.index == null) throw new IllegalStateException("Saddle run closed");
			if (words.length != WORDS) throw new IllegalArgumentException("Incomplete saddle page");
		}

		@Override public void write(int page, int[] words) {
			synchronized (SaddleStorage.this) {
				this.check(words);
				if (page != this.count) throw new IllegalArgumentException("Nonconsecutive saddle page");
				var io = workspace;
				int slot = io.returned == 0 ? io.next : io.free[io.returned - 1];
				if (slot >= io.free.length) throw new IllegalStateException("Saddle segment full");
				int block = page / BLOCK;
				if (this.index[block] == null) {
					reserve(BLOCK_BYTES);
					this.bytes += BLOCK_BYTES;
					this.index[block] = new long[BLOCK];
				}
				io.data.clear().put(words);
				transfer(slot, true);
				if (io.returned == 0) io.next++;
				else io.returned--;
				this.index[block][page % BLOCK] = (io.checksum() << 32) | slot;
				this.count++;
			}
		}

		@Override public void read(int page, int[] words) {
			synchronized (SaddleStorage.this) {
				this.check(words);
				Objects.checkIndex(page, this.count);
				long entry = this.index[page / BLOCK][page % BLOCK];
				transfer((int) entry, false);
				if (workspace.checksum() != entry >>> 32) throw new IllegalStateException("Corrupt saddle page");
				workspace.data.clear().get(words);
			}
		}

		@Override public void close() {
			synchronized (SaddleStorage.this) {
				if (this.index == null) return;
				var io = workspace;
				for (int i = 0; i < this.count; i++) io.free[io.returned++] = (int) this.index[i / BLOCK][i % BLOCK];
				this.index = null;
				if (--runs == 0) {
					workspace = null;
					this.bytes += workspaceBytes(io.free.length);
				}
				retireRun(this.bytes);
			}
		}
	}

	private void retireRun(long bytes) {
		try {
			this.release(bytes);
		} catch (RuntimeException | Error failure) {
			if (this.closed && this.runs == 0) cleanupAfter(failure, this::closeFile);
			throw failure;
		}
		if (this.closed && this.runs == 0) this.closeFile();
	}

	private static void cleanupAfter(Throwable failure, Runnable cleanup) {
		try {
			cleanup.run();
		} catch (RuntimeException | Error secondary) {
			if (failure != secondary) failure.addSuppressed(secondary);
		}
	}

	private void transfer(int slot, boolean write) {
		long offset = (long) slot * PAGE_BYTES;
		var page = this.workspace.page.clear();
		try {
			while (page.hasRemaining()) {
				int n = write ? this.file.file.write(page, offset) : this.file.file.read(page, offset);
				if (n <= 0) throw new IOException("Incomplete saddle segment");
				offset += n;
				if (write) this.written += n;
				else this.read += n;
			}
		} catch (ClosedByInterruptException interrupted) {
			throw interrupted(interrupted);
		} catch (IOException failure) {
			throw new UncheckedIOException("Saddle segment transfer", failure);
		}
	}

	private static CancellationException interrupted(ClosedByInterruptException cause) {
		var failure = new CancellationException("Saddle segment interrupted");
		failure.initCause(cause);
		return failure;
	}

	private void retireFile(TerrainScratch.Lease lease) {
		try {
			if (lease != null) lease.close();
		} catch (IOException cause) {
			var failure = new UncheckedIOException("Saddle segment close", cause);
			cleanupAfter(failure, () -> this.release(FILE_BYTES));
			throw failure;
		} catch (RuntimeException | Error failure) {
			cleanupAfter(failure, () -> this.release(FILE_BYTES));
			throw failure;
		}
		this.release(FILE_BYTES);
	}

	private void closeFile() {
		var previous = this.file;
		this.file = null;
		if (previous != null) this.retireFile(previous);
	}

	@Override public synchronized void close() {
		if (this.closed) return;
		this.closed = true;
		// An interrupted row pool can return its final borrowed run after the owner.
		if (this.live == 0) this.drained.run();
		else if (this.runs == 0) this.closeFile();
	}
}
