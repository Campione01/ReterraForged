package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.InvalidPathException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

/** Attempt-local raw frames. Only the solve coordinator reads or writes the cache. */
final class TerrainFrameCache implements AutoCloseable {
	private static final Logger LOGGER = LogUtils.getLogger();
	static final int MAX_BUFFER_BYTES = 2 << 20;
	static final int MAX_FRAMES = 8192;

	private final TerrainScratch scratch;
	private final int frameLimit;
	private final Map<Frame, Long> offsets = new HashMap<>();
	private TerrainScratch.Lease lease;
	private ByteBuffer buffer;
	private long end;
	private long writeThrough;
	private boolean disabled;

	TerrainFrameCache(TerrainScratch scratch) {
		this(scratch, MAX_FRAMES);
	}

	TerrainFrameCache(TerrainScratch scratch, int frameLimit) {
		this.scratch = scratch;
		this.frameLimit = frameLimit;
	}

	/** Borrow only the scratch provider. The page owner outlives individual frame caches. */
	static HeightPageRing openRing(TerrainScratch scratch, long least, long most, int directorySlots) {
		if (scratch == null || least == 0 || directorySlots == 0) return null;
		try {
			var grant = scratch.openHeightRing(least, most);
			return grant == null ? null : new HeightPageRing(grant, directorySlots);
		} catch (IOException | InvalidPathException | SecurityException failure) {
			if (failure instanceof ClosedByInterruptException) throw interrupted(failure);
			LOGGER.debug("Optional height ring unavailable", failure);
			return null;
		}
	}

	boolean read(int x, int z, int edge, int count, float[] destination) {
		if (this.lease == null) return false;
		Long offset = this.offsets.get(new Frame(x, z, edge, count));
		if (offset == null) return false;
		this.buffer.clear().limit(count * Float.BYTES);
		try {
			var file = this.lease.file;
			file.position(offset);
			while (this.buffer.hasRemaining()) {
				if (file.read(this.buffer) < 0) throw new EOFException("Incomplete raw terrain frame");
			}
			this.buffer.flip().asFloatBuffer().get(destination, 0, count);
			return true;
		} catch (IOException failure) {
			this.disable(failure);
			return false;
		}
	}

	boolean reservePrefill(long bytes) {
		if (this.disabled || this.scratch == null || this.lease != null) return false;
		try {
			this.lease = this.scratch.open(bytes, true);
			return this.lease != null;
		} catch (IOException | InvalidPathException | SecurityException failure) {
			this.disable(failure);
			return false;
		}
	}

	boolean admitBatch(long bytes) {
		try {
			if (this.lease == null || !this.lease.canWrite(bytes)) return false;
			this.writeThrough = this.end + bytes;
			return true;
		} catch (IOException | SecurityException failure) {
			this.disable(failure);
			return false;
		}
	}

	boolean remember(int x, int z, int edge, int count, float[] source) {
		if (this.disabled || count == 0 || (long) count * Float.BYTES > MAX_BUFFER_BYTES
				|| this.offsets.size() == this.frameLimit || this.scratch == null) return false;
		int bytes = count * Float.BYTES;
		try {
			if (this.lease == null) {
				this.lease = this.scratch.open(bytes, false);
				if (this.lease == null) {
					this.disabled = true;
					return false;
				}
			}
			if (bytes > this.lease.limit - this.end) return false;
			if (bytes > this.writeThrough - this.end && !this.admitBatch(bytes)) return false;
			this.write(this.end, count, source);
			this.offsets.put(new Frame(x, z, edge, count), this.end);
			this.end += bytes;
			return true;
		} catch (IOException | InvalidPathException | SecurityException failure) {
			this.disable(failure);
			return false;
		}
	}

	/** Persists newly resolved heights inside the original frame's existing disk allocation. */
	boolean rewrite(int x, int z, int edge, int count, float[] source) {
		Long offset = this.offsets.get(new Frame(x, z, edge, count));
		if (offset == null) return false;
		try {
			this.write(offset, count, source);
			return true;
		} catch (IOException | SecurityException failure) {
			this.disable(failure);
			return false;
		}
	}

	private void write(long offset, int count, float[] source) throws IOException {
		int bytes = count * Float.BYTES;
		if (this.buffer == null || this.buffer.capacity() < bytes) {
			this.buffer = ByteBuffer.allocate(bytes).order(ByteOrder.nativeOrder());
		}
		this.buffer.clear().limit(bytes);
		this.buffer.asFloatBuffer().put(source, 0, count);
		var file = this.lease.file;
		file.position(offset);
		while (this.buffer.hasRemaining()) file.write(this.buffer);
	}

	void endBatch() {
		this.writeThrough = this.end;
	}

	private void disable(Exception failure) {
		LOGGER.debug("Raw terrain frame cache unavailable", failure);
		this.close();
		if (failure instanceof ClosedByInterruptException) throw interrupted(failure);
	}

	private static CancellationException interrupted(Exception failure) {
		var cancelled = new CancellationException("Raw terrain frame I/O was interrupted");
		cancelled.initCause(failure);
		return cancelled;
	}

	@Override
	public void close() {
		this.disabled = true;
		this.offsets.clear();
		this.buffer = null;
		if (this.lease != null) {
			try {
				this.lease.close();
			} catch (IOException | SecurityException failure) {
				LOGGER.debug("Closing raw terrain frame cache", failure);
			} finally {
				this.lease = null;
			}
		}
	}

	private record Frame(int x, int z, int edge, int count) {
	}
}
