package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileChannel;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochRollbackPages;

/** One private cold floor log. Only a complete reservation can be used for rollback. */
final class RollbackStorage implements EpochRollbackPages.Segment {
	@FunctionalInterface
	interface Reader {
		int read(FileChannel channel, ByteBuffer data, long offset) throws IOException;
	}

	private final TerrainScratch.Lease file;
	private final Reader reader;

	private RollbackStorage(TerrainScratch.Lease file, Reader reader) {
		this.file = file;
		this.reader = reader;
	}

	static @Nullable RollbackStorage open(@Nullable TerrainScratch scratch, long bytes) {
		return open(scratch, bytes, FileChannel::read);
	}

	static @Nullable RollbackStorage open(@Nullable TerrainScratch scratch, long bytes, Reader reader) {
		if (scratch == null || bytes == 0) return null;
		try {
			var lease = scratch.openExact(bytes);
			if (lease == null) return null;
			boolean accepted = false;
			try {
				if (!lease.canWrite(bytes)) return null;
				var storage = new RollbackStorage(lease, reader);
				accepted = true;
				return storage;
			} finally {
				if (!accepted) lease.close();
			}
		} catch (ClosedByInterruptException interrupted) {
			throw interrupted(interrupted);
		} catch (IOException | SecurityException unavailable) {
			// No data has been handed off yet. The resident upper bound still applies.
			return null;
		}
	}

	@Override public void write(long offset, ByteBuffer data) {
		transfer(offset, data, true);
	}

	@Override public void read(long offset, ByteBuffer data) {
		// Only the coordinator receives solve cancellation. Closing its FileChannel halfway
		// through recovery would leave the floor log partly applied and impossible to replay.
		var recovery = new FutureTask<Void>(() -> transfer(offset, data, false), null);
		Thread.ofVirtual().inheritInheritableThreadLocals(false).start(recovery);
		boolean interrupted = false;
		try {
			for (;;) {
				try {
					recovery.get();
					return;
				} catch (InterruptedException cancelled) {
					interrupted = true;
				}
			}
		} catch (ExecutionException failure) {
			if (failure.getCause() instanceof RuntimeException cause) throw cause;
			if (failure.getCause() instanceof Error cause) throw cause;
			throw new AssertionError(failure.getCause());
		} finally {
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	private void transfer(long offset, ByteBuffer data, boolean write) {
		java.util.Objects.checkFromIndexSize(offset, data.remaining(), this.file.limit);
		try {
			while (data.hasRemaining()) {
				int count = write ? this.file.file.write(data, offset) : this.reader.read(this.file.file, data, offset);
				if (count <= 0) throw new IOException("Incomplete rollback page");
				offset += count;
			}
		} catch (ClosedByInterruptException failure) {
			throw interrupted(failure);
		} catch (IOException failure) {
			throw new UncheckedIOException("Rollback page transfer", failure);
		}
	}

	private static CancellationException interrupted(IOException cause) {
		return (CancellationException) new CancellationException("Rollback page I/O interrupted").initCause(cause);
	}

	@Override public void close() {
		try {
			this.file.close();
		} catch (IOException failure) {
			throw new UncheckedIOException("Rollback segment close", failure);
		}
	}
}
