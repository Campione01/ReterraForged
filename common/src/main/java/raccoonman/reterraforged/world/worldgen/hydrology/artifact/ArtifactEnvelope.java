package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.CRC32C;

final class ArtifactEnvelope {
	static final int MAGIC = 0x52544648;
	static final int FORMAT_VERSION = 1;
	static final int HEADER_BYTES = 88;

	private ArtifactEnvelope() {
	}

	static byte[] encode(ArtifactKey key, byte[] payload, ArtifactCompression compression, ArtifactLimits limits) throws IOException {
		if (payload.length > limits.maximumUncompressedBytes()) {
			throw new IOException("Hydrology artifact payload exceeds configured limit");
		}
		byte[] encoded = compression.compress(payload, limits);
		if (encoded.length > limits.maximumEncodedBytes()) {
			throw new IOException("Encoded hydrology artifact exceeds configured limit");
		}
		byte[] payloadHash = ArtifactFingerprint.hash(payload).bytes();
		int checksum = checksum(encoded);
		ByteArrayOutputStream buffer = new ByteArrayOutputStream(HEADER_BYTES + encoded.length);
		try (DataOutputStream output = new DataOutputStream(buffer)) {
			output.writeInt(MAGIC);
			output.writeShort(FORMAT_VERSION);
			output.writeByte(key.kind().id());
			output.writeByte(compression.codec().id());
			output.writeInt(key.semanticVersion());
			output.write(key.fingerprint().bytes());
			output.writeInt(payload.length);
			output.writeInt(encoded.length);
			output.write(payloadHash);
			output.writeInt(checksum);
			output.write(encoded);
		}
		return buffer.toByteArray();
	}

	static byte[] decode(byte[] envelope, ArtifactKey expected, ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		if (envelope.length < HEADER_BYTES || envelope.length > limits.maximumEncodedBytes() + HEADER_BYTES) {
			throw new ArtifactRejectedException("Hydrology artifact envelope length is invalid");
		}
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(envelope))) {
			if (input.readInt() != MAGIC) throw new ArtifactRejectedException("Hydrology artifact magic is invalid");
			if (input.readUnsignedShort() != FORMAT_VERSION) throw new ArtifactRejectedException("Hydrology artifact format version is unsupported");
			ArtifactKind kind = readKind(input.readUnsignedByte());
			CompressionCodec codec = readCodec(input.readUnsignedByte());
			int semanticVersion = input.readInt();
			byte[] fingerprint = input.readNBytes(ArtifactFingerprint.BYTE_LENGTH);
			int uncompressedLength = input.readInt();
			int encodedLength = input.readInt();
			byte[] payloadHash = input.readNBytes(ArtifactFingerprint.BYTE_LENGTH);
			int expectedChecksum = input.readInt();
			validateHeader(expected, kind, semanticVersion, fingerprint, uncompressedLength, encodedLength, envelope.length, limits);
			byte[] encoded = input.readNBytes(encodedLength);
			if (encoded.length != encodedLength || input.read() != -1) {
				throw new ArtifactRejectedException("Hydrology artifact is truncated or contains trailing data");
			}
			if (checksum(encoded) != expectedChecksum) throw new ArtifactRejectedException("Hydrology artifact checksum does not match");
			byte[] payload = codecs.require(codec).decompress(encoded, uncompressedLength, limits);
			if (payload.length != uncompressedLength) throw new ArtifactRejectedException("Decoded hydrology artifact length does not match");
			if (!Arrays.equals(ArtifactFingerprint.hash(payload).bytes(), payloadHash)) {
				throw new ArtifactRejectedException("Hydrology artifact payload hash does not match");
			}
			return payload;
		} catch (EOFException exception) {
			throw new ArtifactRejectedException("Hydrology artifact is truncated", exception);
		}
	}

	private static void validateHeader(ArtifactKey expected, ArtifactKind kind, int semanticVersion, byte[] fingerprint, int uncompressedLength, int encodedLength, int envelopeLength, ArtifactLimits limits) throws IOException {
		validateHeader(expected, kind, semanticVersion, fingerprint, uncompressedLength, encodedLength, limits);
		if (HEADER_BYTES + (long) encodedLength != envelopeLength) {
			throw new ArtifactRejectedException("Hydrology artifact encoded length is invalid");
		}
	}

	static void validateHeader(ArtifactKey expected, ArtifactKind kind, int semanticVersion, byte[] fingerprint, int uncompressedLength, int encodedLength, ArtifactLimits limits) throws ArtifactRejectedException {
		if (kind != expected.kind() || semanticVersion != expected.semanticVersion()) {
			throw new ArtifactRejectedException("Hydrology artifact identity does not match request");
		}
		if (fingerprint.length != ArtifactFingerprint.BYTE_LENGTH || !Arrays.equals(fingerprint, expected.fingerprint().bytes())) {
			throw new ArtifactRejectedException("Hydrology artifact fingerprint does not match request");
		}
		if (uncompressedLength < 0 || uncompressedLength > limits.maximumUncompressedBytes()) {
			throw new ArtifactRejectedException("Hydrology artifact decoded length exceeds configured limit");
		}
		if (encodedLength < 0 || encodedLength > limits.maximumEncodedBytes()) {
			throw new ArtifactRejectedException("Hydrology artifact encoded length is invalid");
		}
	}

	static ArtifactKind readKind(int id) throws ArtifactRejectedException {
		try {
			return ArtifactKind.fromId(id);
		} catch (IllegalArgumentException exception) {
			throw new ArtifactRejectedException("Hydrology artifact kind is unknown", exception);
		}
	}

	static CompressionCodec readCodec(int id) throws ArtifactRejectedException {
		try {
			return CompressionCodec.fromId(id);
		} catch (IllegalArgumentException exception) {
			throw new ArtifactRejectedException("Hydrology artifact compression codec is unknown", exception);
		}
	}

	private static int checksum(byte[] value) {
		CRC32C checksum = new CRC32C();
		checksum.update(value, 0, value.length);
		return (int) checksum.getValue();
	}
}
