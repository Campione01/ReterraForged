package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

/**
 * The mark of a world that holds landmasses of a newer producer than the one its record names. The record keeps the producer that
 * began the world, so without the mark an older build would open the world and fail in play, at the first landmass it cannot read.
 * <p>
 * The file has the ending and the magic of a commit journal, under a landmass id that no landmass has. Every build since the release
 * 0.0.9 reads all journals when it opens a world, and one that does not know this file refuses it by its format, as made by a newer
 * version. It is on the disk before the first such landmass, names the newest producer that stored one here, and is never removed.
 * Its layout is fixed for later builds too, which tell this one by the producer.
 */
final class NewerLandmassMark {
	static final String FILE_NAME = "0".repeat(LandmassEntry.DOMAIN_ID_LENGTH) + PendingLandmassCommit.SUFFIX;
	/** Newer than the only journal format the release 0.0.9 knows, {@link PendingLandmassCommit#VERSION}. */
	private static final int FORMAT = 2;
	/** A shorter journal is refused as damaged before its format is read. */
	private static final int BYTES = PendingLandmassCommit.MINIMUM_BYTES;
	private static final int BODY_BYTES = BYTES - ArtifactFingerprint.BYTE_LENGTH;
	private static final int PRODUCER_OFFSET = 2 * Integer.BYTES;

	private NewerLandmassMark() {
	}

	/** The producer the mark names, or 0 when the world has none. */
	static int read(Path storeDirectory) throws IOException {
		Path file = storeDirectory.resolve(FILE_NAME);
		byte[] found;
		try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
			found = input.readNBytes(BYTES + 1);
		} catch (NoSuchFileException absent) {
			return 0;
		}
		int producer = found.length == BYTES ? ByteBuffer.wrap(found).getInt(PRODUCER_OFFSET) : 0;
		if (producer < 1 || !Arrays.equals(found, encode(producer))) throw new IOException("Invalid mark of newer landmasses: " + file);
		return producer;
	}

	/** Replaces the mark in one step and forces it to the disk. */
	static void write(Path storeDirectory, int producer) throws IOException {
		Path target = storeDirectory.resolve(FILE_NAME);
		Path temporary = StoreFiles.stage(storeDirectory, FILE_NAME, encode(producer), null);
		try {
			StoreFiles.move(temporary, target);
		} catch (IOException | RuntimeException | Error failure) {
			StoreFiles.discard(temporary, failure);
			throw failure;
		}
		StoreFiles.force(target);
	}

	private static byte[] encode(int producer) {
		ByteBuffer bytes = ByteBuffer.allocate(BYTES).putInt(PendingLandmassCommit.MAGIC).putInt(FORMAT).putInt(producer);
		bytes.put(BODY_BYTES, ArtifactFingerprint.hash(Arrays.copyOf(bytes.array(), BODY_BYTES)).bytes());
		return bytes.array();
	}
}
