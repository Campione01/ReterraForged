package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.util.concurrent.CancellationException;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochRollbackPages;

/** One private cold floor log. Only a complete reservation can be used for rollback. */
final class RollbackStorage implements EpochRollbackPages.Segment {
	private final TerrainScratch.Lease file;

	private RollbackStorage(TerrainScratch.Lease file) {
		this.file = file;
	}

	static @Nullable RollbackStorage open(@Nullable TerrainScratch scratch, long bytes) {
		if (scratch == null || bytes == 0) return null;
		try {
			var lease = scratch.openExact(bytes);
			if (lease == null) return null;
			boolean accepted = false;
			try {
				if (!lease.canWrite(bytes)) return null;
				var storage = new RollbackStorage(lease);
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
		// A cancelled proposal still has to restore the state it inherited.
		boolean interrupted = Thread.interrupted();
		try {
			transfer(offset, data, false);
		} finally {
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	private void transfer(long offset, ByteBuffer data, boolean write) {
		java.util.Objects.checkFromIndexSize(offset, data.remaining(), this.file.limit);
		try {
			while (data.hasRemaining()) {
				int count = write ? this.file.file.write(data, offset) : this.file.file.read(data, offset);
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
