package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.DamagedMark;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;

/**
 * The mark of a world that holds landmasses of a newer producer than the one its record names. The record keeps the producer that
 * began the world, so without the mark an older build would open the world and fail in play, at the first landmass it cannot read.
 * <p>
 * The file has the ending and the magic of a commit journal, under a landmass id that no landmass has. Every build since the release
 * 0.0.9 reads all journals when it opens a world, and one that does not know this file refuses it by its format, as made by a newer
 * version. It is on the disk before the first file of such a landmass, its land geometry included, also when that landmass is never finished
 * or is refused, and before the first index page of a newer form, which an older build would build again from the whole geometry each time it
 * needs it. It names the newest producer that stored here, and is never removed.
 * Its layout is fixed for later builds too, which tell this one by the producer.
 */
final class NewerLandmassMark {
	static final String FILE_NAME = "0".repeat(LandmassEntry.DOMAIN_ID_LENGTH) + PendingLandmassCommit.SUFFIX;
	/** Newer than the only journal format the release 0.0.9 knows, {@link PendingLandmassCommit#VERSION}. */
	private static final int FORMAT = 2;
	private static final int INPUT_FORMAT = 3;
	/** A shorter journal is refused as damaged before its format is read. */
	private static final int BYTES = PendingLandmassCommit.MINIMUM_BYTES;
	private static final int BODY_BYTES = BYTES - ArtifactFingerprint.BYTE_LENGTH;
	private static final int PRODUCER_OFFSET = 2 * Integer.BYTES;
	private static final int INPUT_OFFSET = PRODUCER_OFFSET + Integer.BYTES;

	private NewerLandmassMark() {
	}

	/** A mark that is there but does not check out. The message names the file and what is wrong with it. */
	static final class DamagedMarkException extends IOException {
		private static final long serialVersionUID = 1L;
		private final DamagedMark mark;

		private DamagedMarkException(Path file, DamagedMark.Damage damage, String detail, @Nullable Throwable cause) {
			super(file + " " + detail, cause);
			this.mark = new DamagedMark(file.getFileName().toString(), damage);
		}

		DamagedMark mark() { return this.mark; }
	}

	static int requireReadable(Path directory, String where, int latest) throws DamagedMarkException, FluvialOverlayUnavailableException {
		int producer = read(directory);
		if (producer > latest) {
			throw FluvialOverlayUnavailableException.unsupportedVersion("the landscape in " + where + " holds landmasses of producer algorithm "
				+ producer + " (this build reads " + latest + ")", VersionDirection.NEWER);
		}
		return producer;
	}

	/** The producer the mark names, or 0 when the world has none. Changes nothing, whatever it finds. */
	static int read(Path storeDirectory) throws DamagedMarkException {
		Path file = storeDirectory.resolve(FILE_NAME);
		byte[] found = readBytes(file);
		if (found == null) return 0;
		int producer = ByteBuffer.wrap(found).getInt(PRODUCER_OFFSET);
		verify(file, found, producer, null);
		if (producer < 1) throw new DamagedMarkException(file, DamagedMark.Damage.INVALID_CONTENT, "names no producer: " + producer, null);
		return producer;
	}

	/** The inputs of the producer that the mark names. The refusal names a file to move out, so a missing one is a fault of the mark. */
	static ArtifactFingerprint readInput(Path directory, int producer) throws DamagedMarkException {
		Path file = directory.resolve(inputName(producer));
		byte[] found = readBytes(file);
		if (found == null) {
			throw new DamagedMarkException(directory.resolve(FILE_NAME), DamagedMark.Damage.INVALID_CONTENT,
				"names producer " + producer + " whose inputs are missing", null);
		}
		var input = ArtifactFingerprint.ofBytes(Arrays.copyOfRange(found, INPUT_OFFSET, INPUT_OFFSET + ArtifactFingerprint.BYTE_LENGTH));
		verify(file, found, producer, input);
		return input;
	}

	private static byte @Nullable [] readBytes(Path file) throws DamagedMarkException {
		byte[] found;
		try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
			found = input.readNBytes(BYTES + 1);
		} catch (NoSuchFileException absent) {
			return null;
		} catch (IOException unreadable) {
			throw new DamagedMarkException(file, DamagedMark.Damage.UNREADABLE, "cannot be read: " + unreadable, unreadable);
		}
		if (found.length != BYTES) {
			throw new DamagedMarkException(file, DamagedMark.Damage.WRONG_LENGTH,
				found.length < BYTES ? "has " + found.length + " bytes instead of " + BYTES : "has more than " + BYTES + " bytes", null);
		}
		return found;
	}

	private static void verify(Path file, byte[] found, int producer, @Nullable ArtifactFingerprint input) throws DamagedMarkException {
		if (!Arrays.equals(found, encode(producer, input))) {
			throw new DamagedMarkException(file, DamagedMark.Damage.INVALID_CONTENT, "does not match its own hash or format", null);
		}
	}

	// Released readers check even the zero padding of the journal. Force the writer's inputs separately before naming
	// that producer. Until the journal moves, a restart still sees the previous producer and its own file, if any.
	static void write(Path directory, int producer, ArtifactFingerprint input) throws IOException {
		publish(directory, inputName(producer), encode(producer, input));
		write(directory, producer);
	}

	private static String inputName(int producer) {
		return "writer-" + producer + ".input";
	}

	/** Replaces the mark in one step and forces it to the disk. */
	static void write(Path storeDirectory, int producer) throws IOException {
		publish(storeDirectory, FILE_NAME, encode(producer, null));
	}

	private static void publish(Path directory, String name, byte[] bytes) throws IOException {
		Path target = directory.resolve(name);
		Path temporary = StoreFiles.stage(directory, name, bytes, null);
		try {
			StoreFiles.move(temporary, target);
		} catch (IOException | RuntimeException | Error failure) {
			StoreFiles.discard(temporary, failure);
			throw failure;
		}
		StoreFiles.force(target);
	}

	private static byte[] encode(int producer, @Nullable ArtifactFingerprint input) {
		ByteBuffer bytes = ByteBuffer.allocate(BYTES).putInt(PendingLandmassCommit.MAGIC).putInt(input == null ? FORMAT : INPUT_FORMAT).putInt(producer);
		if (input != null) bytes.put(input.bytes());
		bytes.put(BODY_BYTES, ArtifactFingerprint.hash(Arrays.copyOf(bytes.array(), BODY_BYTES)).bytes());
		return bytes.array();
	}
}
