package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

/** Attempt-local raw frames. Only the solve coordinator reads or writes the cache. */
final class TerrainFrameCache implements AutoCloseable {
	private static final Logger LOGGER = LogUtils.getLogger();
	private static final long MAX_FILE_BYTES = 5L << 30;
	private static final int MAX_BUFFER_BYTES = 2 << 20;
	private static final int MAX_FRAMES = 8192;

	private final Map<Frame, Long> offsets = new HashMap<>();
	private FileChannel file;
	private ByteBuffer buffer;
	private long end;
	private long limit;
	private boolean disabled;

	boolean read(int x, int z, int edge, int count, float[] destination) {
		if (this.file == null) return false;
		Long offset = this.offsets.get(new Frame(x, z, edge));
		if (offset == null) return false;
		this.buffer.clear().limit(count * Float.BYTES);
		try {
			this.file.position(offset);
			while (this.buffer.hasRemaining()) {
				if (this.file.read(this.buffer) < 0) throw new EOFException("Incomplete raw terrain frame");
			}
			this.buffer.flip().asFloatBuffer().get(destination, 0, count);
			return true;
		} catch (IOException failure) {
			this.disable(failure);
			return false;
		}
	}

	void remember(int x, int z, int edge, int count, float[] source) {
		if (this.disabled || count == 0 || (long) count * Float.BYTES > MAX_BUFFER_BYTES
				|| this.offsets.size() == MAX_FRAMES) return;
		int bytes = count * Float.BYTES;
		try {
			if (this.file == null) this.open(bytes);
			if (this.file == null || this.end + bytes > this.limit) return;
			if (this.buffer == null || this.buffer.capacity() < bytes) {
				this.buffer = ByteBuffer.allocate(bytes).order(ByteOrder.nativeOrder());
			}
			this.buffer.clear().limit(bytes);
			this.buffer.asFloatBuffer().put(source, 0, count);
			this.file.position(this.end);
			while (this.buffer.hasRemaining()) this.file.write(this.buffer);
			this.offsets.put(new Frame(x, z, edge), this.end);
			this.end += bytes;
		} catch (IOException | InvalidPathException | SecurityException failure) {
			this.disable(failure);
		}
	}

	private void open(int bytes) throws IOException {
		String directory = System.getProperty("java.io.tmpdir");
		if (directory == null || directory.isBlank()) {
			this.disabled = true;
			return;
		}
		Path temp = Path.of(directory);
		// Keep space for other users of the scratch volume. The cache is optional if space runs out.
		this.limit = Math.min(MAX_FILE_BYTES, Files.getFileStore(temp).getUsableSpace() / 4);
		if (bytes > this.limit) {
			this.disabled = true;
			return;
		}
		Path path = temp.resolve("rtf-terrain-" + UUID.randomUUID() + ".frames");
		this.file = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
			StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE);
	}

	private void disable(Exception failure) {
		LOGGER.debug("Raw terrain frame cache unavailable", failure);
		this.close();
		if (failure instanceof ClosedByInterruptException) {
			var cancelled = new CancellationException("Raw terrain frame I/O was interrupted");
			cancelled.initCause(failure);
			throw cancelled;
		}
	}

	@Override
	public void close() {
		this.disabled = true;
		this.offsets.clear();
		this.buffer = null;
		if (this.file != null) {
			try {
				this.file.close();
			} catch (IOException failure) {
				LOGGER.debug("Closing raw terrain frame cache", failure);
			} finally {
				this.file = null;
			}
		}
	}

	private record Frame(int x, int z, int edge) {
	}
}
