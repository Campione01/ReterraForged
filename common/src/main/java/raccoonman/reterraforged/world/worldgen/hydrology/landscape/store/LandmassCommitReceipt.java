package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.EnvelopeRef;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry.Status;

/** Independent committed coverage and geometry proofs for one landmass. */
public record LandmassCommitReceipt(ArtifactFingerprint identityKey, String domainId, ArtifactFingerprint entryHash, Status status,
	List<EnvelopeRef> geometry) {
	public static final int VERSION = 1;
	public static final String DIRECTORY_NAME = "landmass_receipts";
	public static final String FILE_SUFFIX = ".receipt";
	public static final int MAXIMUM_GEOMETRY_REFERENCES = CanonicalLandmassFile.MAXIMUM_GEOMETRY_REFERENCES;
	private static final int MAGIC = 0x52544643;
	private static final int FIXED_BYTES = 3 * Integer.BYTES + LandmassEntry.DOMAIN_ID_LENGTH + Byte.BYTES + 3 * ArtifactFingerprint.BYTE_LENGTH;
	private static final long MAXIMUM_BYTES = encodedLength(MAXIMUM_GEOMETRY_REFERENCES);
	private static final Comparator<EnvelopeRef> BY_KEY = Comparator.comparing(proof -> proof.key().fingerprint().value());
	private static final Object[] PUBLISH_LOCKS = new Object[64];

	static {
		Arrays.setAll(PUBLISH_LOCKS, index -> new Object());
	}

	public LandmassCommitReceipt {
		if (identityKey == null || !LandmassEntry.isDomainId(domainId) || entryHash == null || status == null || geometry == null
			|| geometry.size() > MAXIMUM_GEOMETRY_REFERENCES || (status == Status.READY && geometry.isEmpty())) {
			throw new IllegalArgumentException("Invalid landmass commit receipt or missing READY geometry");
		}
		String previous = null;
		for (EnvelopeRef proof : geometry) {
			if (proof == null || proof.key().kind() != ArtifactKind.DOMAIN || proof.key().semanticVersion() != GeodesicOwnershipCodec.SEMANTIC_VERSION
				|| proof.decodedBytes() > GeodesicOwnershipCodec.MAXIMUM_BYTES) {
				throw new IllegalArgumentException("Invalid landmass geometry proof");
			}
			String key = proof.key().fingerprint().value();
			if (previous != null && previous.compareTo(key) >= 0) {
				throw new IllegalArgumentException("Landmass geometry proofs must have distinct ascending keys");
			}
			previous = key;
		}
		geometry = List.copyOf(geometry);
	}

	/** Seals the complete geometry proof set supplied by the entry's producer. */
	public static LandmassCommitReceipt of(LandmassEntry entry, List<EnvelopeRef> geometry) {
		Objects.requireNonNull(entry);
		if (geometry == null || geometry.size() > MAXIMUM_GEOMETRY_REFERENCES) {
			throw new IllegalArgumentException("Invalid landmass geometry proof count");
		}
		List<EnvelopeRef> ordered = new ArrayList<>(geometry);
		ordered.sort(Comparator.nullsFirst(BY_KEY));
		return new LandmassCommitReceipt(entry.identityKey(), entry.domainId(), entry.hash(), entry.status(), ordered);
	}

	public static Path directory(Path activeDirectory) {
		return activeDirectory.resolve(DIRECTORY_NAME);
	}

	public static Path path(Path activeDirectory, String domainId) {
		if (!LandmassEntry.isDomainId(domainId)) {
			throw new IllegalArgumentException("Invalid landmass receipt id");
		}
		return directory(activeDirectory).resolve(domainId + FILE_SUFFIX);
	}

	/** Returns null for an absent receipt. An unreadable or conflicting receipt is a checked failure. */
	public static @Nullable LandmassCommitReceipt read(Path activeDirectory, String domainId, ArtifactFingerprint expectedWorld) throws IOException {
		Objects.requireNonNull(expectedWorld);
		Path file = path(activeDirectory, domainId);
		BasicFileAttributes directory = attributes(file.getParent());
		if (directory == null) return null;
		if (!directory.isDirectory()) throw new IOException("The landmass receipt directory is invalid: " + file.getParent());
		BasicFileAttributes receipt = attributes(file);
		if (receipt == null) return null;
		if (!receipt.isRegularFile() || receipt.size() < FIXED_BYTES || receipt.size() > MAXIMUM_BYTES) {
			throw new IOException("The landmass receipt has an invalid file type or size: " + file);
		}
		return read(file, receipt.size(), domainId, expectedWorld);
	}

	private static LandmassCommitReceipt read(Path file, long size, String domainId, ArtifactFingerprint expectedWorld) throws IOException {
		MessageDigest digest = sha256();
		try (var hashed = new DigestInputStream(new BufferedInputStream(Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)), digest);
			var input = new DataInputStream(hashed)) {
			if (input.readInt() != MAGIC) throw new IOException("Invalid landmass receipt magic: " + file);
			int version = input.readInt();
			if (version != VERSION) throw new UnsupportedArtifactVersionException("Landmass commit receipt", "format", version, VERSION);
			ArtifactFingerprint world = FluvialTransportIdentity.readHash(input);
			byte[] id = new byte[LandmassEntry.DOMAIN_ID_LENGTH];
			input.readFully(id);
			String foundId = new String(id, StandardCharsets.US_ASCII);
			if (!expectedWorld.equals(world) || !domainId.equals(foundId)) {
				throw new IOException("Landmass receipt belongs to another world or landmass: " + file);
			}
			ArtifactFingerprint entryHash = FluvialTransportIdentity.readHash(input);
			Status status = switch (input.readUnsignedByte()) {
				case 1 -> Status.READY;
				case 2 -> Status.LEGACY_RIVERS;
				default -> throw new IOException("Unknown landmass receipt status: " + file);
			};
			int count = input.readInt();
			if (count < 0 || count > MAXIMUM_GEOMETRY_REFERENCES || encodedLength(count) != size) {
				throw new IOException("Invalid landmass receipt geometry count or length: " + file);
			}
			List<EnvelopeRef> geometry = new ArrayList<>(count);
			for (int index = 0; index < count; index++) {
				geometry.add(EnvelopeRef.read(input, ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION));
			}
			hashed.on(false);
			if (!FluvialTransportIdentity.readHash(input).equals(ArtifactFingerprint.ofBytes(digest.digest())) || input.read() != -1) {
				throw new IOException("Landmass receipt checksum or length does not match: " + file);
			}
			return new LandmassCommitReceipt(world, foundId, entryHash, status, geometry);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("Invalid landmass receipt: " + file, invalid);
		}
	}

	public void requireEntry(@Nullable LandmassEntry entry) throws IOException {
		if (entry == null || !this.identityKey.equals(entry.identityKey()) || !this.domainId.equals(entry.domainId())
			|| !this.entryHash.equals(entry.hash()) || this.status != entry.status()) {
			throw new IOException("The committed receipt for " + this.domainId + " does not match its landmass entry");
		}
	}

	/**
	 * Publishes under the same exclusive world access used by the caller's entry commit. Identical retries recheck and force
	 * the existing receipt. In-process publishers serialize their check and atomic move.
	 */
	public void publish(Path activeDirectory) throws IOException {
		Path target = path(activeDirectory, this.domainId);
		Path directory = target.getParent();
		try {
			Files.createDirectory(directory);
		} catch (FileAlreadyExistsException present) {
			var existing = attributes(directory);
			if (existing == null || !existing.isDirectory()) throw present;
		}
		Path resolvedTarget = directory.toRealPath().resolve(target.getFileName());
		Object lock = PUBLISH_LOCKS[Math.floorMod(resolvedTarget.hashCode(), PUBLISH_LOCKS.length)];
		synchronized (lock) {
			LandmassCommitReceipt existing = read(activeDirectory, this.domainId, this.identityKey);
			if (existing != null) {
				if (!this.equals(existing)) throw new FileAlreadyExistsException(target.toString(), null, "A different landmass receipt is committed");
				StoreFiles.force(target);
				return;
			}
			Path temporary = Files.createTempFile(directory, target.getFileName() + ".", StoreFiles.TEMPORARY_SUFFIX);
			try {
				this.write(temporary);
				StoreFiles.move(temporary, target);
			} catch (IOException | RuntimeException | Error failure) {
				StoreFiles.discard(temporary, failure);
				throw failure;
			}
			StoreFiles.force(target);
		}
	}

	private void write(Path temporary) throws IOException {
		MessageDigest digest = sha256();
		try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE);
			var hashed = new DigestOutputStream(new BufferedOutputStream(Channels.newOutputStream(channel)), digest);
			var output = new DataOutputStream(hashed)) {
			output.writeInt(MAGIC);
			output.writeInt(VERSION);
			output.write(this.identityKey.bytes());
			output.write(this.domainId.getBytes(StandardCharsets.US_ASCII));
			output.write(this.entryHash.bytes());
			output.writeByte(switch (this.status) {
				case READY -> 1;
				case LEGACY_RIVERS -> 2;
			});
			output.writeInt(this.geometry.size());
			for (EnvelopeRef proof : this.geometry) {
				proof.write(output);
			}
			hashed.on(false);
			output.write(digest.digest());
			output.flush();
			channel.force(true);
		}
	}

	private static @Nullable BasicFileAttributes attributes(Path path) throws IOException {
		try {
			return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		} catch (NoSuchFileException missing) {
			return null;
		}
	}

	private static long encodedLength(int geometryCount) {
		return FIXED_BYTES + (long) geometryCount * EnvelopeRef.WIRE_BYTES;
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException unavailable) {
			throw new IllegalStateException("SHA-256 is unavailable", unavailable);
		}
	}
}
