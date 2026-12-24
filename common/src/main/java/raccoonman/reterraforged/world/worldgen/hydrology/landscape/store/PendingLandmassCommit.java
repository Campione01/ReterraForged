package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.EnvelopeRef;

/** Durable intent to publish an explored READY entry from already staged artifacts. */
record PendingLandmassCommit(LandmassEntry entry, List<EnvelopeRef> geometry) {
	static final String SUFFIX = ".pending-commit";
	private static final String RASTER_SUFFIX = ".pending-raster";
	static final int MAGIC = 0x52544650;
	static final int VERSION = 1;
	private static final int FIXED_BYTES = 4 * Integer.BYTES + ArtifactFingerprint.BYTE_LENGTH;
	private static final int MINIMUM_ENTRY_BYTES = 2 * Integer.BYTES + ArtifactFingerprint.BYTE_LENGTH;
	static final int MINIMUM_BYTES = FIXED_BYTES + MINIMUM_ENTRY_BYTES;
	private static final int MAXIMUM_GEOMETRY_REFERENCES = LandmassCommitReceipt.MAXIMUM_GEOMETRY_REFERENCES;
	private static final long MAXIMUM_BYTES = encodedLength(LandmassEntry.MAXIMUM_BYTES, MAXIMUM_GEOMETRY_REFERENCES);

	PendingLandmassCommit {
		if (entry == null || entry.status() != LandmassEntry.Status.READY || entry.origin() != LandmassEntry.Origin.EXPLORED) {
			throw new IllegalArgumentException("A pending commit must hold an explored READY entry");
		}
		if (geometry == null || geometry.size() > MAXIMUM_GEOMETRY_REFERENCES) {
			throw new IllegalArgumentException("Invalid pending commit geometry count");
		}
		var keys = new HashSet<ArtifactKey>();
		for (EnvelopeRef proof : geometry) {
			if (proof == null || proof.key().kind() != ArtifactKind.DOMAIN
				|| proof.key().semanticVersion() != GeodesicOwnershipCodec.SEMANTIC_VERSION
				|| proof.decodedBytes() > GeodesicOwnershipCodec.MAXIMUM_BYTES || !keys.add(proof.key())) {
				throw new IllegalArgumentException("Invalid or duplicate pending commit geometry proof");
			}
		}
		geometry = List.copyOf(geometry);
	}

	static Path path(Path storeDirectory, String domainId) {
		return named(storeDirectory, domainId, SUFFIX);
	}

	static Path raster(Path storeDirectory, String domainId) {
		return named(storeDirectory, domainId, RASTER_SUFFIX);
	}

	/** Publishes under the caller's exclusive access to this landmass. */
	void publish(Path storeDirectory) throws IOException {
		Path target = path(storeDirectory, this.entry.domainId());
		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(target.toString());
		Path temporary = Files.createTempFile(storeDirectory, target.getFileName() + ".", StoreFiles.TEMPORARY_SUFFIX);
		try {
			this.write(temporary);
			StoreFiles.move(temporary, target);
		} catch (IOException | RuntimeException | Error failure) {
			StoreFiles.discard(temporary, failure);
			throw failure;
		}
		StoreFiles.force(target);
	}

	static @Nullable PendingLandmassCommit read(Path storeDirectory, String domainId, ArtifactFingerprint expectedWorld)
		throws IOException, StoredLandmassException {
		Path file = path(storeDirectory, domainId);
		BasicFileAttributes attributes;
		try {
			attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		} catch (NoSuchFileException missing) {
			return null;
		}
		long size = attributes.size();
		if (!attributes.isRegularFile() || size < MINIMUM_BYTES || size > MAXIMUM_BYTES) {
			throw new IOException("Invalid pending landmass commit file type or size: " + file);
		}
		var digest = ArtifactFingerprint.sha256();
		try (var hashed = new DigestInputStream(new BufferedInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)), digest);
			var input = new DataInputStream(hashed)) {
			if (input.readInt() != MAGIC) throw new IOException("Invalid pending landmass commit magic: " + file);
			int version = input.readInt();
			if (version != VERSION) throw new UnsupportedArtifactVersionException("Pending landmass commit", "format", version, VERSION);
			int entryLength = input.readInt();
			int count = input.readInt();
			if (entryLength < MINIMUM_ENTRY_BYTES || entryLength > LandmassEntry.MAXIMUM_BYTES
				|| count < 0 || count > MAXIMUM_GEOMETRY_REFERENCES || encodedLength(entryLength, count) != size) {
				throw new IOException("Invalid pending landmass commit entry length or geometry count: " + file);
			}
			byte[] encodedEntry = new byte[entryLength];
			input.readFully(encodedEntry);
			var geometry = new ArrayList<EnvelopeRef>(count);
			for (int index = 0; index < count; index++) {
				geometry.add(EnvelopeRef.read(input, ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION));
			}
			hashed.on(false);
			if (!FluvialTransportIdentity.readHash(input).equals(ArtifactFingerprint.ofBytes(digest.digest())) || input.read() != -1) {
				throw new IOException("Pending landmass commit checksum or length does not match: " + file);
			}
			LandmassEntry entry = LandmassEntry.parse(encodedEntry, domainId);
			if (!domainId.equals(entry.domainId()) || !expectedWorld.equals(entry.identityKey())) {
				throw new StoredLandmassException(domainId, StoredLandmassException.Reason.BOUND_ELSEWHERE,
					StoredLandmassException.Part.ENTRY, "the pending commit belongs to another world or landmass", null);
			}
			return new PendingLandmassCommit(entry, geometry);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("Invalid pending landmass commit: " + file, invalid);
		}
	}

	private void write(Path temporary) throws IOException {
		byte[] encodedEntry = this.entry.serialize();
		var digest = ArtifactFingerprint.sha256();
		try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE);
			var hashed = new DigestOutputStream(new BufferedOutputStream(Channels.newOutputStream(channel)), digest);
			var output = new DataOutputStream(hashed)) {
			output.writeInt(MAGIC);
			output.writeInt(VERSION);
			output.writeInt(encodedEntry.length);
			output.writeInt(this.geometry.size());
			output.write(encodedEntry);
			for (EnvelopeRef proof : this.geometry) proof.write(output);
			hashed.on(false);
			output.write(digest.digest());
			output.flush();
			channel.force(true);
		}
	}

	private static Path named(Path storeDirectory, String domainId, String suffix) {
		if (!LandmassEntry.isDomainId(domainId)) throw new IllegalArgumentException("Invalid pending commit landmass id");
		return storeDirectory.resolve(domainId + suffix);
	}

	private static long encodedLength(int entryLength, int geometryCount) {
		return FIXED_BYTES + entryLength + (long) geometryCount * EnvelopeRef.WIRE_BYTES;
	}
}
