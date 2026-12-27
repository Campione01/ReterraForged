package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

/** Atomic file steps for durable store records and rebuildable index projections. */
final class StoreFiles {
	static final String TEMPORARY_SUFFIX = ".tmp";

	private StoreFiles() {
	}

	/**
	 * Writes {@code bytes} to a new file {@code <finalName>.<random>.tmp} in {@code directory} and forces it to the disk. The file is
	 * removed again when the write fails; a process that dies leaves it, to be reported and ignored by the next start.
	 *
	 * @param halfWritten called with the first half of the bytes in the file; for tests that stop a writer there
	 */
	static Path stage(Path directory, String finalName, byte[] bytes, @Nullable Runnable halfWritten) throws IOException {
		return stage(directory, finalName, bytes, halfWritten, true);
	}

	/** An unforced stage is suitable only for a derived file that can be rebuilt from a checkpoint. */
	static Path stage(Path directory, String finalName, byte[] bytes, @Nullable Runnable halfWritten, boolean force) throws IOException {
		return stage(directory, finalName, channel -> {
			int half = bytes.length / 2;
			write(channel, ByteBuffer.wrap(bytes, 0, half));
			if (halfWritten != null) {
				halfWritten.run();
			}
			write(channel, ByteBuffer.wrap(bytes, half, bytes.length - half));
		}, force);
	}

	@FunctionalInterface
	interface Content {
		/** Writes the whole file into an empty one, which it neither forces nor closes. */
		void write(FileChannel channel) throws IOException;
	}

	/** The same for a file that is not held in memory. */
	static Path stage(Path directory, String finalName, Content content, boolean force) throws IOException {
		Path temporary = directory.resolve(finalName + "." + UUID.randomUUID() + TEMPORARY_SUFFIX);
		try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			content.write(channel);
			if (force) channel.force(true);
		} catch (IOException | RuntimeException | Error failure) {
			discard(temporary, failure);
			throw failure;
		}
		return temporary;
	}

	/** One atomic step: readers of {@code target} see the old state or the complete new file. Replaces an existing target. */
	static void move(Path temporary, Path target) throws IOException {
		Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
	}

	/**
	 * Forces a file that already has its final name. Java cannot flush a directory on Windows; flushing the renamed file makes NTFS
	 * write its log up to that point, and the log holds the rename. On other systems the directory is flushed as well.
	 */
	static void force(Path file) throws IOException {
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
			channel.force(true);
		}
		try (FileChannel directory = FileChannel.open(file.toAbsolutePath().getParent(), StandardOpenOption.READ)) {
			directory.force(true);
		} catch (IOException unsupported) {
			// Windows refuses to open a directory this way.
		}
	}

	static void discard(Path temporary, Throwable failure) {
		try {
			Files.deleteIfExists(temporary);
		} catch (IOException | RuntimeException cleanupFailure) {
			failure.addSuppressed(cleanupFailure);
		}
	}

	private static void write(FileChannel channel, ByteBuffer buffer) throws IOException {
		while (buffer.hasRemaining()) {
			channel.write(buffer);
		}
	}
}
