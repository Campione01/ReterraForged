package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.DigestOutputStream;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32C;
import java.util.zip.CheckedOutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

public final class ArtifactStreams {
	public static final int HEADER_BYTES = ArtifactEnvelope.HEADER_BYTES;
	private static final int BUFFER_BYTES = 1024 * 1024;
	private static final int SERIALIZER_BUFFER_BYTES = 64 * 1024;

	public record Header(ArtifactKey key, CompressionCodec codec, int uncompressedLength, int encodedLength, ArtifactFingerprint payloadHash, int checksum) {
	}

	private ArtifactStreams() {
	}

	public static Header verify(Path path, ArtifactKey expected, ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
			return verify(channel, expected, codecs, limits);
		}
	}

	/** Verifies from offset zero without changing the channel's position or closing it. */
	public static Header verify(FileChannel channel, ArtifactKey expected, ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		return verify(new PositionalInput(channel, 0), expected, codecs, limits);
	}

	public static Header verify(InputStream input, ArtifactKey expected, ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		return verify(input, expected, codecs, limits, null);
	}

	/** The optional decoded sink receives untrusted bytes until verification succeeds. Neither stream is closed or flushed. */
	public static Header verify(InputStream input, ArtifactKey expected, ArtifactCompressionRegistry codecs, ArtifactLimits limits, OutputStream decoded) throws IOException {
		return consume(input, expected, codecs, limits, null, () -> false, (header, payload) -> {
			transfer(payload, decoded, header.uncompressedLength());
			return header;
		});
	}

	static <T> T read(InputStream input, ArtifactKey key, ArtifactCompressionRegistry codecs, ArtifactLimits limits,
		ArtifactSerializer<T> serializer, CompressionCodec requiredCodec, BooleanSupplier cancelled) throws IOException {
		return read(input, key, codecs, limits, serializer, header -> {
			if (requiredCodec != null && header.codec() != requiredCodec) {
				throw new ArtifactRejectedException("Hydrology artifact must use " + requiredCodec);
			}
		}, cancelled);
	}

	@FunctionalInterface
	public interface HeaderCheck {
		void check(Header header) throws IOException;
	}

	/** Validate transport claims before reading the bounded typed payload from a caller-owned stream. */
	public static <T> T readVerified(InputStream input, ArtifactKey key, ArtifactCompressionRegistry codecs, ArtifactLimits limits,
		ArtifactSerializer<T> serializer, HeaderCheck check) throws IOException {
		return read(input, key, codecs, limits, serializer, check, () -> false);
	}

	private static <T> T read(InputStream input, ArtifactKey key, ArtifactCompressionRegistry codecs, ArtifactLimits limits,
		ArtifactSerializer<T> serializer, HeaderCheck check, BooleanSupplier cancelled) throws IOException {
		int maximum = serializer.maximumPayloadBytes();
		ArtifactLimits bounded = new ArtifactLimits(limits.maximumEncodedBytes(),
			Math.min(limits.maximumUncompressedBytes(), maximum), Math.min(limits.maximumInflatedVectorBytes(), maximum));
		return consume(input, key, codecs, bounded, null, cancelled, (header, payload) -> {
			check.check(header);
			BoundedInput data = new BoundedInput(new BufferedInputStream(payload, SERIALIZER_BUFFER_BYTES), header.uncompressedLength());
			T value = serializer.readFrom(data, header.uncompressedLength());
			if (data.remaining() != 0) throw new ArtifactRejectedException("Artifact serializer left unread payload bytes");
			return value;
		});
	}

	/** Writes the envelope into an empty staging file. The caller owns the channel and durability. */
	static <T> Header write(FileChannel channel, ArtifactKey key, T value, ArtifactSerializer<T> serializer,
		ArtifactCompression compression, ArtifactLimits limits) throws IOException {
		return write(channel, key, value, serializer, compression, limits, () -> true);
	}

	/** The same as a step that a worker does early: it throws GaveWay between two encoded blocks when the supplier says false. */
	static <T> Header write(FileChannel channel, ArtifactKey key, T value, ArtifactSerializer<T> serializer,
		ArtifactCompression compression, ArtifactLimits limits, BooleanSupplier goesOn) throws IOException {
		channel.position(HEADER_BYTES);
		Header header = writePayload(new EarlyJob.Watched(Channels.newOutputStream(channel), goesOn), key, value, serializer, compression,
			limits.forArtifact(key, compression.codec()));
		writeHeader(channel, header);
		return header;
	}

	/** Builds the same envelope as the channel writer without first serializing the entire decoded payload to a byte array. */
	static <T> byte[] encode(ArtifactKey key, T value, ArtifactSerializer<T> serializer,
		ArtifactCompression compression, ArtifactLimits limits) throws IOException {
		ArtifactLimits bounded = limits.forArtifact(key, compression.codec());
		var frame = new ByteArrayOutputStream();
		frame.write(new byte[HEADER_BYTES]);
		Header header = writePayload(frame, key, value, serializer, compression,
			new ArtifactLimits(Math.min(Integer.MAX_VALUE - HEADER_BYTES, bounded.maximumEncodedBytes()), bounded.maximumUncompressedBytes()));
		byte[] envelope = frame.toByteArray();
		System.arraycopy(headerBytes(header), 0, envelope, 0, HEADER_BYTES);
		return envelope;
	}

	private static BufferedOutputStream serializerBuffer(ArtifactKey key, OutputStream output) {
		return key.kind() == ArtifactKind.VECTORS ? new VectorBuffer(output, SERIALIZER_BUFFER_BYTES)
			: new BufferedOutputStream(output, SERIALIZER_BUFFER_BYTES);
	}

	private static <T> Header writePayload(OutputStream output, ArtifactKey key, T value, ArtifactSerializer<T> serializer,
		ArtifactCompression compression, ArtifactLimits limits) throws IOException {
		CRC32C checksum = new CRC32C();
		MessageDigest hash = ArtifactFingerprint.sha256();
		BoundedOutput encoded = new BoundedOutput(new CheckedOutputStream(output, checksum),
			Math.min(Integer.MAX_VALUE, limits.maximumEncodedBytes()));
		Deflater deflater = null;
		DeflaterOutputStream compressed = null;
		if (compression instanceof DeflateArtifactCompression deflate) {
			deflater = new Deflater(deflate.level());
			compressed = new DeflaterOutputStream(encoded, deflater, SERIALIZER_BUFFER_BYTES);
		} else if (compression.codec() != CompressionCodec.NONE) {
			throw new ArtifactCodecUnavailableException("Artifact codec is unavailable: " + compression.codec());
		}
		BoundedOutput decoded = new BoundedOutput(new DigestOutputStream(compressed == null ? encoded : compressed, hash),
			Math.min(limits.maximumUncompressedBytes(), serializer.maximumPayloadBytes()));
		try {
			BufferedOutputStream buffered = serializerBuffer(key, decoded);
			serializer.writeTo(value, buffered);
			buffered.flush();
			if (compressed != null) compressed.finish();
		} finally {
			if (deflater != null) deflater.end();
		}
		return new Header(key, compression.codec(), decoded.count, encoded.count,
			ArtifactFingerprint.ofBytes(hash.digest()), (int) checksum.getValue());
	}

	static <T> void requireReadback(InputStream input, Header header, ArtifactCompressionRegistry codecs, ArtifactLimits limits,
		ArtifactSerializer<T> serializer) throws IOException {
		T restored = read(input, header.key(), codecs, limits, serializer, header.codec(), () -> false);
		MessageDigest hash = ArtifactFingerprint.sha256();
		BoundedOutput decoded = new BoundedOutput(new DigestOutputStream(OutputStream.nullOutputStream(), hash), header.uncompressedLength());
		BufferedOutputStream buffered = serializerBuffer(header.key(), decoded);
		serializer.writeTo(restored, buffered);
		buffered.flush();
		if (decoded.count != header.uncompressedLength() || !header.payloadHash().equals(ArtifactFingerprint.ofBytes(hash.digest()))) {
			throw new IOException("Artifact serializer did not round-trip " + header.key().fileName());
		}
	}

	/** Writes the NONE envelope header for a payload already at offset HEADER_BYTES. The caller owns the channel and durability. */
	public static void finishUncompressed(FileChannel channel, ArtifactKey key, ArtifactLimits limits) throws IOException {
		long length = channel.size() - HEADER_BYTES;
		if (length < 0 || length > limits.maximumEncodedBytes() || length > limits.maximumUncompressedBytes()) {
			throw new ArtifactRejectedException("Uncompressed artifact length exceeds configured limits");
		}
		EncodedPayload payload = new EncodedPayload(new PositionalInput(channel, HEADER_BYTES), (int) length, null);
		MessageDigest hash = ArtifactFingerprint.sha256();
		int count;
		while ((count = payload.read()) != -1) hash.update(payload.buffer, 0, count);
		payload.requireEnd();
		writeHeader(channel, new Header(key, CompressionCodec.NONE, (int) length, (int) length,
			ArtifactFingerprint.ofBytes(hash.digest()), payload.checksum()));
	}

	private static void writeHeader(FileChannel channel, Header fields) throws IOException {
		ByteBuffer header = ByteBuffer.wrap(headerBytes(fields));
		long position = 0;
		while (header.hasRemaining()) position += channel.write(header, position);
	}

	static byte[] headerBytes(Header fields) {
		ArtifactKey key = fields.key();
		ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
		header.putInt(ArtifactEnvelope.MAGIC).putShort((short) ArtifactEnvelope.FORMAT_VERSION);
		header.put((byte) key.kind().id()).put((byte) fields.codec().id());
		header.putInt(key.semanticVersion()).put(key.fingerprint().bytes());
		header.putInt(fields.uncompressedLength()).putInt(fields.encodedLength());
		header.put(fields.payloadHash().bytes()).putInt(fields.checksum());
		return header.array();
	}

	static void stageImport(InputStream input, OutputStream staged, ArtifactKey expected, ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		consume(input, expected, codecs, limits, staged, () -> false, (header, payload) -> {
			transfer(payload, null, header.uncompressedLength());
			return null;
		});
	}

	static void copyVerified(FileChannel channel, Header header, OutputStream output) throws IOException {
		PositionalInput source = new PositionalInput(channel, 0);
		long remaining = HEADER_BYTES + (long) header.encodedLength();
		byte[] buffer = new byte[bufferSize(remaining)];
		while (remaining > 0) {
			int count = source.read(buffer, 0, (int) Math.min(buffer.length, remaining));
			if (count < 0) throw new EOFException("Hydrology artifact was truncated during export");
			output.write(buffer, 0, count);
			remaining -= count;
		}
	}

	@FunctionalInterface
	interface Reader<T> {
		T read(Header header, InputStream payload) throws IOException;
	}

	static <T> T consume(InputStream input, ArtifactKey expected, ArtifactCompressionRegistry codecs, ArtifactLimits limits,
		OutputStream staged, BooleanSupplier cancelled, Reader<T> reader) throws IOException {
		byte[] rawHeader = new byte[HEADER_BYTES];
		try {
			new DataInputStream(input).readFully(rawHeader);
		} catch (EOFException truncated) {
			throw new ArtifactRejectedException("Hydrology artifact is truncated", truncated);
		}
		Header header = parseHeader(rawHeader, expected, limits);
		if (staged != null) staged.write(rawHeader);

		EncodedPayload encoded = new EncodedPayload(input, header.encodedLength(), staged);
		T value;
		ArtifactFingerprint hash;
		try {
			codecs.require(header.codec());
			try (DecodedPayload payload = new DecodedPayload(header, encoded, cancelled)) {
				value = reader.read(header, payload);
				hash = payload.finish();
			}
		} catch (ArtifactRejectedException | ArtifactCodecUnavailableException rejected) {
			// Preserve the byte-array decoder's framing/checksum precedence without retaining the encoded bytes.
			encoded.verifyChecksum(header.checksum());
			throw rejected;
		}
		encoded.verifyChecksum(header.checksum());
		if (!header.payloadHash().equals(hash)) {
			throw new ArtifactRejectedException("Hydrology artifact payload hash does not match");
		}
		return value;
	}

	/**
	 * Interprets the first {@link #HEADER_BYTES} bytes of an envelope and checks them against the key and the limits. Nothing of the
	 * payload is read: its checksum and hash stay unverified, so the caller needs another proof of whatever it goes on to use.
	 */
	public static Header parseHeader(byte[] rawHeader, ArtifactKey expected, ArtifactLimits limits) throws IOException {
		if (rawHeader.length < HEADER_BYTES) throw new ArtifactRejectedException("Hydrology artifact is truncated");
		ByteBuffer fields = ByteBuffer.wrap(rawHeader, 0, HEADER_BYTES);
		if (fields.getInt() != ArtifactEnvelope.MAGIC) throw new ArtifactRejectedException("Hydrology artifact magic is invalid");
		if (Short.toUnsignedInt(fields.getShort()) != ArtifactEnvelope.FORMAT_VERSION) throw new ArtifactRejectedException("Hydrology artifact format version is unsupported");
		ArtifactKind kind = ArtifactEnvelope.readKind(Byte.toUnsignedInt(fields.get()));
		CompressionCodec codec = ArtifactEnvelope.readCodec(Byte.toUnsignedInt(fields.get()));
		int semanticVersion = fields.getInt();
		byte[] fingerprint = new byte[ArtifactFingerprint.BYTE_LENGTH];
		fields.get(fingerprint);
		int uncompressedLength = fields.getInt();
		int encodedLength = fields.getInt();
		byte[] payloadHash = new byte[ArtifactFingerprint.BYTE_LENGTH];
		fields.get(payloadHash);
		Header header = new Header(expected, codec, uncompressedLength, encodedLength, ArtifactFingerprint.ofBytes(payloadHash), fields.getInt());
		ArtifactEnvelope.validateHeader(expected, kind, semanticVersion, fingerprint, uncompressedLength, encodedLength,
			limits.forArtifact(expected, codec));
		return header;
	}

	private static void transfer(InputStream payload, OutputStream output, int length) throws IOException {
		byte[] buffer = new byte[bufferSize(length)];
		int count;
		while ((count = payload.read(buffer)) != -1) {
			if (output != null) output.write(buffer, 0, count);
		}
	}

	private static ArtifactRejectedException badInflatedLength() {
		return new ArtifactRejectedException("DEFLATE artifact decoded length does not match its envelope");
	}

	private static ArtifactRejectedException badDeflateFrame() {
		return new ArtifactRejectedException("DEFLATE artifact frame is incomplete or has trailing data");
	}

	private static int bufferSize(long length) {
		return (int) Math.max(1, Math.min(BUFFER_BYTES, length));
	}

	/** A length-delimited view of a caller-owned stream. Its count does not depend on buffering or available(). */
	public static final class BoundedInput extends InputStream {
		private final InputStream input;
		private int remaining;

		public BoundedInput(InputStream input, int length) {
			this.input = Objects.requireNonNull(input);
			if (length < 0) throw new IllegalArgumentException("Negative input length");
			this.remaining = length;
		}

		public int remaining() {
			return this.remaining;
		}

		@Override
		public int read() throws IOException {
			if (this.remaining == 0) return -1;
			int value = this.input.read();
			if (value >= 0) this.remaining--;
			return value;
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			Objects.checkFromIndexSize(offset, length, buffer.length);
			if (length == 0) return 0;
			if (this.remaining == 0) return -1;
			int count = this.input.read(buffer, offset, Math.min(length, this.remaining));
			if (count > 0) this.remaining -= count;
			return count;
		}
	}

	private static final class BoundedOutput extends OutputStream {
		private final OutputStream output;
		private final long limit;
		private int count;

		private BoundedOutput(OutputStream output, long limit) {
			this.output = output;
			this.limit = limit;
		}

		@Override
		public void write(int value) throws IOException {
			this.requireSpace(1);
			this.output.write(value);
			this.count++;
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			Objects.checkFromIndexSize(offset, length, bytes.length);
			this.requireSpace(length);
			this.output.write(bytes, offset, length);
			this.count += length;
		}

		private void requireSpace(int length) throws IOException {
			if (length > this.limit - this.count) throw new IOException("Hydrology artifact exceeds configured limit");
		}
	}

	private static final class DecodedPayload extends InputStream {
		private final EncodedPayload encoded;
		private final BooleanSupplier cancelled;
		private final Inflater inflater;
		private final MessageDigest hash = ArtifactFingerprint.sha256();
		private final byte[] single = new byte[1];
		private int remaining;

		private DecodedPayload(Header header, EncodedPayload encoded, BooleanSupplier cancelled) throws IOException {
			this.encoded = encoded;
			this.cancelled = cancelled;
			this.remaining = header.uncompressedLength();
			this.inflater = switch (header.codec()) {
				case NONE -> {
					if (this.remaining != header.encodedLength()) {
						throw new ArtifactRejectedException("Uncompressed artifact length does not match its envelope");
					}
					yield null;
				}
				case DEFLATE -> new Inflater();
				case ZSTD -> throw new ArtifactCodecUnavailableException("Artifact codec is unavailable: " + header.codec());
			};
		}

		@Override
		public int read() throws IOException {
			return this.read(this.single, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(this.single[0]);
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			Objects.checkFromIndexSize(offset, length, buffer.length);
			if (length == 0) return 0;
			if (this.remaining == 0) return -1;
			this.checkCancelled();
			int capacity = Math.min(length, this.remaining);
			int count = this.inflater == null ? this.encoded.read(buffer, offset, capacity) : this.inflate(buffer, offset, capacity);
			if (count < 0) throw badInflatedLength();
			this.hash.update(buffer, offset, count);
			this.remaining -= count;
			return count;
		}

		private int inflate(byte[] buffer, int offset, int capacity) throws IOException {
			try {
				while (true) {
					int count = this.inflater.inflate(buffer, offset, capacity);
					if (count != 0) return count;
					if (this.inflater.finished()) return -1;
					this.checkCancelled();
					int available = this.inflater.needsInput() && !this.inflater.needsDictionary() ? this.encoded.read() : -1;
					if (available < 0) {
						if (this.remaining != 0) throw badInflatedLength();
						throw badDeflateFrame();
					}
					this.inflater.setInput(this.encoded.buffer, 0, available);
				}
			} catch (DataFormatException invalid) {
				throw new ArtifactRejectedException("DEFLATE artifact frame is invalid", invalid);
			}
		}

		private ArtifactFingerprint finish() throws IOException {
			this.checkCancelled();
			if (this.remaining != 0) throw new ArtifactRejectedException("Hydrology artifact left unread payload bytes");
			if (this.inflater != null) {
				if (this.inflate(this.single, 0, 1) != -1) throw badInflatedLength();
				if (this.inflater.getRemaining() != 0 || this.encoded.remaining != 0) throw badDeflateFrame();
			}
			return ArtifactFingerprint.ofBytes(this.hash.digest());
		}

		private void checkCancelled() {
			if (this.cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Hydrology artifact read cancelled");
		}

		@Override
		public void close() {
			if (this.inflater != null) this.inflater.end();
		}
	}

	private static final class EncodedPayload {
		private final InputStream input;
		private final OutputStream staged;
		private final CRC32C crc = new CRC32C();
		private final byte[] buffer;
		private int remaining;

		private EncodedPayload(InputStream input, int length, OutputStream staged) {
			this.input = input;
			this.staged = staged;
			this.buffer = new byte[bufferSize(length)];
			this.remaining = length;
		}

		private int read() throws IOException {
			return this.read(this.buffer, 0, this.buffer.length);
		}

		private int read(byte[] buffer, int offset, int length) throws IOException {
			if (this.remaining == 0) return -1;
			int count;
			do {
				count = this.input.read(buffer, offset, Math.min(length, this.remaining));
			} while (count == 0);
			if (count < 0) return -1;
			this.crc.update(buffer, offset, count);
			if (this.staged != null) this.staged.write(buffer, offset, count);
			this.remaining -= count;
			return count;
		}

		private void requireEnd() throws IOException {
			if (this.remaining != 0 || this.input.read() != -1) {
				throw new ArtifactRejectedException("Hydrology artifact is truncated or contains trailing data");
			}
		}

		private int checksum() {
			return (int) this.crc.getValue();
		}

		private void verifyChecksum(int expected) throws IOException {
			while (this.read() != -1) {
				// Decode may have failed early; the CRC covers the entire encoded frame.
			}
			this.requireEnd();
			if (this.checksum() != expected) throw new ArtifactRejectedException("Hydrology artifact checksum does not match");
		}
	}

	private static final class PositionalInput extends InputStream {
		private final FileChannel channel;
		private final byte[] single = new byte[1];
		private long position;

		private PositionalInput(FileChannel channel, long position) {
			this.channel = channel;
			this.position = position;
		}

		@Override
		public int read() throws IOException {
			return this.read(this.single, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(this.single[0]);
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			ByteBuffer bytes = ByteBuffer.wrap(buffer, offset, length);
			if (length == 0) return 0;
			int count;
			do {
				count = this.channel.read(bytes, this.position);
			} while (count == 0);
			if (count > 0) this.position += count;
			return count;
		}
	}
}
