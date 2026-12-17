package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.nio.file.InvalidPathException;
import java.util.concurrent.CancellationException;
import java.util.zip.CRC32C;

import com.mojang.logging.LogUtils;
import io.netty.util.internal.PlatformDependent;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveArcStorage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

/** Immutable directed arc words in the native preparation's locked scratch lease. Coordinator only. */
final class NativeAdaptiveArcStorage implements AdaptiveArcStorage.Windowed {
	static final int MIN_LEAVES = 1 << 22;
	private static final int WORDS = 3, RANDOM_READ_EDGES = 64, SEQUENTIAL_BLOCKS = 8;
	private static final int WRITE_BATCH_EDGES = 8 * READ_BLOCK_EDGES;
	private final TerrainScratch scratch;
	private final int pageSize, blockEdges, recordBytes, bufferBytes;
	private TerrainScratch.Lease lease;
	private ByteBuffer buffer;
	private CRC32C checksum;
	private int edges, firstBuffered, endBuffered, lastRead = -2;
	private long bytes, blockReads, readCalls, readBytes;
	// 32 full pages = 12,713,984 bytes at 32768 arcs/page. Batch boundaries
	// are 64 KiB aligned. The last map ends exactly at the last complete record.
	private static final int PAGES_PER_MAP = 32;
	private Mapping mappings;
	private long mappedBytes;

	private static final class Mapping {
		final Mapping previous;
		final int first;
		final ByteBuffer[] pages = new ByteBuffer[PAGES_PER_MAP];
		final MappedByteBuffer data;

		Mapping(Mapping previous, FileChannel file, int first, int pageBytes, int count) throws IOException {
			this.previous = previous;
			this.first = first;
			this.data = file.map(FileChannel.MapMode.READ_ONLY, (long) first * pageBytes, (long) count * pageBytes);
		}
	}
	private boolean noMoreWrites, failed, closed;

	NativeAdaptiveArcStorage(TerrainScratch scratch, int pageSize) {
		if (pageSize <= 0 || Integer.bitCount(pageSize) != 1) throw new IllegalArgumentException("invalid adaptive arc page");
		this.scratch = scratch;
		this.pageSize = pageSize;
		this.blockEdges = Math.min(RANDOM_READ_EDGES, pageSize);
		this.recordBytes = recordBytes(this.blockEdges);
		this.bufferBytes = bufferBytes(pageSize);
	}

	private static int recordBytes(int edges) { return Integer.BYTES * (2 + WORDS * edges); }

	private static int bufferBytes(int size) {
		int block = Math.min(RANDOM_READ_EDGES, size);
		return recordBytes(block) * (Math.min(WRITE_BATCH_EDGES, size) / block);
	}

	static long backedPages(int size, long bytes) {
		int block = Math.min(RANDOM_READ_EDGES, size);
		return bytes / ((long) (size / block) * recordBytes(block));
	}

	static long workspaceBytes(int pageSize) { return 4096L + 2L * bufferBytes(pageSize); }

	@Override public int readBlockEdges() { return this.blockEdges; }

	@Override public boolean projectionShortage(RuntimeException failure) {
		return LandmassPreparation.scopedRefusal(failure) != null;
	}

	@Override
	public long workspaceBytes() {
		// The heap codec and FileChannel's bounded transfer buffer, with space for the held lease and objects.
		return workspaceBytes(this.pageSize);
	}

	@Override
	public boolean append(int firstEdge, int[] other, int[] geometry, float[] elevation) {
		this.checkOpen();
		if (firstEdge != this.edges || other.length != this.pageSize || geometry.length != other.length || elevation.length != other.length) {
			throw new IllegalArgumentException("expected a consecutive complete adaptive arc page");
		}
		if (this.noMoreWrites) return false;
		int next = Math.addExact(this.edges, other.length);
		long pageBytes = (long) (other.length / this.blockEdges) * this.recordBytes;
		if (this.lease == null) {
			try {
				this.lease = this.scratch.open(pageBytes, false);
			} catch (IOException | InvalidPathException | SecurityException unavailable) {
				if (unavailable instanceof ClosedByInterruptException) throw this.failure("open", unavailable);
				this.noMoreWrites = true;
				return false;
			}
			if (this.lease == null) {
				this.noMoreWrites = true;
				return false;
			}
		}
		try {
			if (this.lease.file.size() != this.bytes) throw new IOException("adaptive arc file length changed");
			if (pageBytes > this.lease.limit - this.bytes || !this.lease.canWrite(pageBytes)) {
				this.noMoreWrites = true;
				if (this.edges == 0) this.closeLease();
				return false;
			}
			if (this.buffer == null) {
				this.buffer = ByteBuffer.allocate(this.bufferBytes);
				this.checksum = new CRC32C();
			}
			int batchEdges = this.bufferBytes / this.recordBytes * this.blockEdges;
			this.endBuffered = 0;
			this.lastRead = -2;
			long position = this.bytes;
			for (int first = 0; first < other.length; first += batchEdges) {
				this.buffer.clear();
				int end = Math.min(other.length, first + batchEdges);
				for (int block = first; block < end; block += this.blockEdges) {
					int start = this.buffer.position();
					this.buffer.putInt(firstEdge + block);
					for (int i = block; i < block + this.blockEdges; i++) {
						this.buffer.putInt(other[i]).putInt(geometry[i]).putInt(Float.floatToRawIntBits(elevation[i]));
					}
					this.buffer.putInt(this.checksum(start));
				}
				this.buffer.flip();
				while (this.buffer.hasRemaining()) {
					int wrote = this.lease.file.write(this.buffer, position);
					if (wrote <= 0) throw new IOException("no progress writing an adaptive arc record");
					position += wrote;
				}
			}
			this.edges = next;
			this.bytes = position;
			return true;
		} catch (IOException | SecurityException failure) {
			throw this.failure("append", failure);
		}
	}

	@Override
	public void read(int firstEdge, int[] other, int[] geometry, float[] elevation) {
		this.checkOpen();
		if (firstEdge < 0 || (long) firstEdge + other.length > this.edges || geometry.length != other.length || elevation.length != other.length) {
			throw new IllegalArgumentException("adaptive arc read outside the stored prefix");
		}
		try {
			for (int out = 0; out < other.length;) {
				int edge = firstEdge + out, block = edge / this.blockEdges;
				int within = edge % this.blockEdges, count = Math.min(this.blockEdges - within, other.length - out);
				int start = this.readBlock(block, other.length - out + within);
				this.verifyBlock(block, start);
				this.buffer.position(start + Integer.BYTES * (1 + WORDS * within));
				for (int i = out; i < out + count; i++) {
					other[i] = this.buffer.getInt();
					geometry[i] = this.buffer.getInt();
					elevation[i] = Float.intBitsToFloat(this.buffer.getInt());
				}
				out += count;
			}
		} catch (IOException | SecurityException failure) {
			throw this.failure("read", failure);
		}
	}

	@Override
	public void readPacked(int firstEdge, int edgeCount, byte[] destination) {
		this.checkOpen();
		if (firstEdge < 0 || edgeCount <= 0 || firstEdge % this.blockEdges != 0 || edgeCount % this.blockEdges != 0
				|| (long) firstEdge + edgeCount > this.edges || 12L * edgeCount > destination.length) {
			throw new IllegalArgumentException("invalid aligned adaptive arc read");
		}
		this.lastRead = -2;
		this.endBuffered = 0;
		try {
			int first = firstEdge / this.blockEdges, end = first + edgeCount / this.blockEdges, out = 0;
			while (first < end) {
				int blocks = Math.min(end - first, this.bufferBytes / this.recordBytes);
				this.readRecords(first, blocks);
				for (int i = 0; i < blocks; i++) {
					int start = i * this.recordBytes;
					this.verifyBlock(first + i, start);
					int payload = this.blockEdges * 12;
					System.arraycopy(this.buffer.array(), start + Integer.BYTES, destination, out, payload);
					out += payload;
				}
				first += blocks;
			}
		} catch (IOException | SecurityException failure) {
			throw this.failure("read", failure);
		}
	}

	@Override public ByteBuffer verifiedWindow(int firstEdge, int edgeCount) {
		this.checkOpen();
		if (firstEdge < 0 || edgeCount != this.pageSize || firstEdge % this.pageSize != 0
			|| (long) firstEdge + edgeCount > this.edges) {
			throw new IllegalArgumentException("Expected a full stored arc page");
		}
		// The platform must be able to retire a root map before the scratch lease
		// deletes its locked attempt. Otherwise retain the ordinary packed reader.
		if (this.blockEdges != RANDOM_READ_EDGES || !PlatformDependent.hasUnsafe()) return null;
		this.noMoreWrites = true;
		int page = firstEdge / this.pageSize, length = this.pageSize / this.blockEdges * this.recordBytes;
		int first = page - page % PAGES_PER_MAP;
		try {
			var group = this.mappings;
			while (group != null && group.first != first) group = group.previous;
			if (group == null) {
				int count = Math.min(PAGES_PER_MAP, this.edges / this.pageSize - first);
				if (this.lease.file.size() != this.bytes) throw new EOFException("Adaptive arc backing length changed");
				group = new Mapping(this.mappings, this.lease.file, first, length, count);
				this.mappings = group;
				this.mappedBytes += group.data.capacity();
			}
			int slot = page - first;
			if (group.pages[slot] != null) return group.pages[slot];
			ByteBuffer view = group.data.slice(slot * length, length);
			for (int at = 0, edge = firstEdge; at < length; at += this.recordBytes, edge += this.blockEdges) {
				this.checksum.reset();
				view.limit(at + this.recordBytes - Integer.BYTES).position(at);
				this.checksum.update(view);
				view.clear();
				if (view.getInt(at) != edge || (int) this.checksum.getValue() != view.getInt(at + this.recordBytes - Integer.BYTES)) {
					throw new IOException("Invalid mapped adaptive arc at edge " + edge);
				}
				this.blockReads++;
			}
			group.pages[slot] = view;
			return view;
		} catch (IOException | SecurityException failure) {
			throw this.failure("map", failure);
		}
	}

	@Override public void releaseWindows() {
		// Readers have drained. Revoke the slices before freeing their sole root.
		while (this.mappings != null) {
			var group = this.mappings;
			this.mappings = group.previous;
			for (var page : group.pages) if (page != null) page.limit(0);
			PlatformDependent.freeDirectBuffer(group.data);
		}
	}

	private void verifyBlock(int block, int start) throws IOException {
		if (this.buffer.getInt(start) != block * this.blockEdges
				|| this.buffer.getInt(start + this.recordBytes - Integer.BYTES) != this.checksum(start)) {
			throw new IOException("invalid adaptive arc record at edge " + block * this.blockEdges);
		}
		this.blockReads++;
	}

	private void readRecords(int block, int count) throws IOException {
		long position = (long) block * this.recordBytes;
		this.buffer.clear().limit(count * this.recordBytes);
		while (this.buffer.hasRemaining()) {
			int n = this.lease.file.read(this.buffer, position);
			if (n <= 0) throw new EOFException("incomplete adaptive arc record");
			this.readCalls++;
			this.readBytes += n;
			position += n;
		}
		this.buffer.flip();
	}

	/** Seek reads fetch a single authenticated record. Consecutive misses amortize FileChannel reads. */
	private int readBlock(int block, int requestedEdges) throws IOException {
		boolean sequential = block == this.lastRead + 1;
		if (!sequential || block >= this.endBuffered) {
			int available = this.edges / this.blockEdges - block;
			int requested = Math.ceilDiv(requestedEdges, this.blockEdges);
			int desired = Math.max(requested, sequential ? SEQUENTIAL_BLOCKS : 1);
			int count = Math.min(available, Math.min(desired, this.bufferBytes / this.recordBytes));
			this.readRecords(block, count);
			this.firstBuffered = block;
			this.endBuffered = block + count;
		}
		this.lastRead = block;
		return (block - this.firstBuffered) * this.recordBytes;
	}

	long readBytes() { return this.readBytes; }
	long readCalls() { return this.readCalls; }

	private int checksum(int start) {
		this.checksum.reset();
		this.checksum.update(this.buffer.array(), start, this.recordBytes - Integer.BYTES);
		return (int) this.checksum.getValue();
	}

	private void checkOpen() {
		if (this.closed || this.failed) throw this.failure("access", new IOException("adaptive arc backing is unavailable"));
	}

	private RuntimeException failure(String operation, Exception cause) {
		this.failed = true;
		RuntimeException error = cause instanceof ClosedByInterruptException
			? new CancellationException("adaptive arc I/O interrupted")
			: new Refusal(Reason.UNCERTIFIED_CROSSING, "native adaptive arc backing " + operation + " failed: " + cause.getMessage());
		error.initCause(cause);
		return error;
	}

	@Override
	public void close() {
		if (this.closed) return;
		this.closed = true;
		this.buffer = null;
		this.checksum = null;
		try {
			if (this.mappedBytes > 0 && Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
				System.err.println("RTF_ARC_VIEW edges=" + this.edges + " mappedBytes=" + this.mappedBytes);
			}
		} finally {
			try {
				releaseWindows();
			} finally {
				this.closeLease();
			}
		}
	}

	private void closeLease() {
		if (this.lease == null) return;
		try {
			LogUtils.getLogger().info("Native adaptive arc backing: {} edges, {} scratch bytes, {} reserved bytes, {} block reads, {} workspace bytes, {} channel reads ({} bytes)",
				this.edges, this.bytes, this.lease.limit, this.blockReads, this.workspaceBytes(), this.readCalls, this.readBytes);
		} finally {
			try {
				this.lease.close();
			} catch (IOException | SecurityException failure) {
				throw this.failure("close", failure);
			} finally {
				this.lease = null;
			}
		}
	}
}
