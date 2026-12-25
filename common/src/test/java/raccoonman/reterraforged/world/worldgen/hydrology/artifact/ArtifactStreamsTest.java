package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32C;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArtifactStreamsTest {
	private static final int KIND = 6;
	private static final int CODEC = 7;
	private static final int DECODED_LENGTH = 44;
	private static final int ENCODED_LENGTH = 48;
	private static final int PAYLOAD_HASH = 52;
	private static final int CHECKSUM = 84;
	private static final ArtifactCompressionRegistry CODECS = HydrologyArtifactCodecs.production();
	private static final ArtifactLimits LIMITS = ArtifactLimits.TEST;
	private static final ArtifactKey KEY = key(ArtifactKind.DOMAIN, "stream-test");
	private static final ArtifactSerializer<byte[]> BYTES = new ArtifactSerializer<>() {
		@Override
		public byte[] serialize(byte[] value) {
			return value;
		}

		@Override
		public byte[] deserialize(byte[] payload) {
			return payload;
		}
	};

	@TempDir
	Path temp;

	@Test
	void preservesLegacyEnvelopeBytesAndKindNames() throws IOException {
		ArtifactKey key = new ArtifactKey(ArtifactKind.HYDROLOGY, 42,
			ArtifactFingerprint.parse("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"));
		byte[] payload = {0x61, 0x62, 0x63};
		byte[] expected = HexFormat.of().parseHex(
			"52544648000103000000002a" +
			"000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f" +
			"0000000300000003" +
			"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" +
			"364b3fb7616263");
		assertEquals(88, ArtifactStreams.HEADER_BYTES);
		assertArrayEquals(expected, ArtifactEnvelope.encode(key, payload, CODECS.require(CompressionCodec.NONE), LIMITS));
		assertArrayEquals(payload, ArtifactEnvelope.decode(expected, key, CODECS, LIMITS));
		assertEquals(key, ArtifactStreams.verify(new ByteArrayInputStream(expected), key, CODECS, LIMITS).key());

		List<String> extensions = List.of("domain", "flow", "hydro", "manifest", "fluvial", "evolution", "raster", "vectors");
		for (int i = 0; i < extensions.size(); i++) {
			ArtifactKind kind = ArtifactKind.fromId(i + 1);
			assertEquals(i + 1, kind.id());
			assertEquals(extensions.get(i), kind.extension());
			assertTrue(key(kind, "kind-name").fileName().endsWith("." + extensions.get(i) + ".rtfh"));
		}
	}

	@Test
	void streamingAndLegacyAgreeForEmptyAndMultiBufferPayloads() throws IOException {
		byte[] large = new byte[2 * 1024 * 1024 + 13];
		new Random(71).nextBytes(large);
		for (CompressionCodec codec : List.of(CompressionCodec.NONE, CompressionCodec.DEFLATE)) {
			for (byte[] payload : List.of(new byte[0], large)) {
				byte[] envelope = encode(codec, payload);
				TestInput input = new TestInput(envelope);
				try (ByteArrayOutputStream decoded = new ByteArrayOutputStream()) {
					ArtifactStreams.Header header = ArtifactStreams.verify(input, KEY, CODECS, LIMITS, decoded);
					assertEquals(KEY, header.key());
					assertEquals(codec, header.codec());
					assertEquals(payload.length, header.uncompressedLength());
					assertEquals(envelope.length - ArtifactStreams.HEADER_BYTES, header.encodedLength());
					assertEquals(ArtifactFingerprint.hash(payload), header.payloadHash());
					assertEquals(ByteBuffer.wrap(envelope).getInt(CHECKSUM), header.checksum());
					assertArrayEquals(payload, decoded.toByteArray());
					assertArrayEquals(payload, ArtifactEnvelope.decode(envelope, KEY, CODECS, LIMITS));
					assertEquals(envelope.length, input.bytesRead());
					assertFalse(input.closed);
				}
			}
		}
	}

	@Test
	void finishesUncompressedEnvelopeAndVerifiesChannelPositionally() throws IOException {
		byte[] payload = new byte[1024 * 1024 + 1];
		new Random(17).nextBytes(payload);
		ArtifactKey raster = key(ArtifactKind.RASTER, "raster");
		Path file = this.temp.resolve("raster");
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			channel.position(ArtifactStreams.HEADER_BYTES);
			ByteBuffer content = ByteBuffer.wrap(payload);
			while (content.hasRemaining()) channel.write(content);
			channel.position(17);
			ArtifactStreams.finishUncompressed(channel, raster, LIMITS);
			assertEquals(17, channel.position());
			assertEquals(raster, ArtifactStreams.verify(channel, raster, CODECS, LIMITS).key());
			assertEquals(17, channel.position());
		}
		assertArrayEquals(ArtifactEnvelope.encode(raster, payload, CODECS.require(CompressionCodec.NONE), LIMITS), Files.readAllBytes(file));
		assertEquals(CompressionCodec.NONE, ArtifactStreams.verify(file, raster, CODECS, LIMITS).codec());
	}

	@Test
	void rejectsMutatedHeadersTruncationAndOuterTrailingDataLikeLegacy() throws IOException {
		for (CompressionCodec codec : List.of(CompressionCodec.NONE, CompressionCodec.DEFLATE)) {
			byte[] envelope = encode(codec, new byte[] {5, 4, 3, 2, 1});
			assertRejected(flip(envelope, 0), CODECS, "magic");
			assertRejected(flip(envelope, 5), CODECS, "format version");
			assertRejected(withByte(envelope, KIND, ArtifactKind.HYDROLOGY.id()), CODECS, "identity");
			assertRejected(withByte(envelope, KIND, 99), CODECS, "kind is unknown");
			assertRejected(withByte(envelope, CODEC, 99), CODECS, "codec is unknown");
			assertRejected(flip(envelope, 11), CODECS, "identity");
			assertRejected(flip(envelope, 12), CODECS, "fingerprint");
			assertRejected(withInt(envelope, DECODED_LENGTH, LIMITS.maximumUncompressedBytes() + 1), CODECS, "decoded length");
			assertRejected(withInt(envelope, ENCODED_LENGTH, -1), CODECS, "encoded length");
			assertRejected(withInt(envelope, ENCODED_LENGTH, (int) LIMITS.maximumEncodedBytes() + 1), CODECS, "encoded length");
			assertRejected(withInt(envelope, ENCODED_LENGTH, envelope.length - ArtifactStreams.HEADER_BYTES - 1), CODECS, "trailing data");
			assertRejected(flip(envelope, PAYLOAD_HASH), CODECS, "payload hash");
			assertRejected(flip(envelope, CHECKSUM), CODECS, "checksum");
			assertRejected(flip(envelope, ArtifactStreams.HEADER_BYTES), CODECS, "checksum");
			for (int length : new int[] {0, 5, ArtifactStreams.HEADER_BYTES - 1, ArtifactStreams.HEADER_BYTES, envelope.length - 1}) {
				assertRejected(Arrays.copyOf(envelope, length), CODECS, "truncated");
			}
			assertRejected(Arrays.copyOf(envelope, envelope.length + 1), CODECS, "trailing data");
		}
	}

	@Test
	void crcAndDecodedHashIndependentlyRejectDamagedPayloads() throws IOException {
		byte[] envelope = encode(CompressionCodec.NONE, new byte[] {3, 5, 8});
		byte[] encoded = {3, 5, 9};
		assertRejected(flip(envelope, envelope.length - 1), CODECS, "checksum");
		assertRejected(withEncoded(envelope, encoded), CODECS, "payload hash");
		assertRejected(withInt(envelope, DECODED_LENGTH, 2), CODECS, "length does not match");
	}

	@Test
	void validatesExactDeflateLengthsAndRejectsExtraOrIncompleteFramesWithValidCrc() throws IOException {
		byte[] envelope = encode(CompressionCodec.DEFLATE, new byte[4 * 1024]);
		byte[] frame = Arrays.copyOfRange(envelope, ArtifactStreams.HEADER_BYTES, envelope.length);
		assertRejected(withInt(envelope, DECODED_LENGTH, 4095), CODECS, "decoded length does not match");
		assertRejected(withInt(envelope, DECODED_LENGTH, 4097), CODECS, "decoded length does not match");
		assertRejected(withEncoded(envelope, Arrays.copyOf(frame, frame.length + 1)), CODECS, "frame is incomplete or has trailing data");
		assertRejected(withEncoded(envelope, Arrays.copyOf(frame, frame.length - 1)), CODECS, "frame is incomplete or has trailing data");
		byte[] concatenated = Arrays.copyOf(frame, 2 * frame.length);
		System.arraycopy(frame, 0, concatenated, frame.length, frame.length);
		assertRejected(withEncoded(envelope, concatenated), CODECS, "frame is incomplete or has trailing data");
		byte[] damaged = flip(frame, 0);
		assertRejected(withEncoded(envelope, damaged), CODECS, "frame is invalid");
	}

	@Test
	void rejectsUnavailableCodecsLikeLegacyWithoutMistakingCorruptionForUnavailability() throws IOException {
		byte[] envelope = encode(CompressionCodec.NONE, new byte[] {7});
		byte[] reserved = withByte(envelope, CODEC, CompressionCodec.ZSTD.id());
		assertRejected(reserved, CODECS, ArtifactCodecUnavailableException.class, "ZSTD");
		assertRejected(flip(reserved, CHECKSUM), CODECS, "checksum");
		assertRejected(encode(CompressionCodec.DEFLATE, new byte[] {7}), HydrologyArtifactCodecs.noneOnly(),
			ArtifactCodecUnavailableException.class, "DEFLATE");
	}

	@Test
	void verifiedImportAndExportCopyBytesAndRejectWithoutPublishing() throws IOException {
		HydrologyArtifactStore store = preview(this.temp.resolve("cache"));
		byte[] payload = new byte[1024 * 1024 + 3];
		new Random(51).nextBytes(payload);
		assertEquals(CompressionCodec.NONE, store.write(KEY, payload, BYTES, CompressionCodec.NONE));
		assertArrayEquals(encode(CompressionCodec.NONE, payload), Files.readAllBytes(path(store, KEY)));
		assertThrows(ArtifactCodecUnavailableException.class, () -> store.write(KEY, payload, BYTES, CompressionCodec.ZSTD));
		assertEquals(CompressionCodec.DEFLATE, store.write(KEY, payload, BYTES));

		byte[] envelope = Files.readAllBytes(path(store, KEY));
		TestInput input = new TestInput(envelope);
		HydrologyArtifactStore imported = preview(this.temp.resolve("imported"));
		imported.importRequired(KEY, input);
		assertFalse(input.closed);
		assertArrayEquals(envelope, Files.readAllBytes(path(imported, KEY)));
		assertArrayEquals(payload, imported.readRequired(KEY, BYTES));
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		imported.exportRequired(KEY, output);
		assertArrayEquals(envelope, output.toByteArray());

		byte[] bad = flip(envelope, PAYLOAD_HASH);
		assertThrows(RequiredArtifactException.class, () -> imported.importRequired(KEY, new TestInput(bad)));
		assertArrayEquals(envelope, Files.readAllBytes(path(imported, KEY)));
		try (var files = Files.list(imported.directory())) {
			assertEquals(List.of(path(imported, KEY)), files.toList());
		}
		Files.write(path(imported, KEY), bad);
		output.reset();
		assertThrows(RequiredArtifactException.class, () -> imported.exportRequired(KEY, output));
		assertEquals(0, output.size());
		assertArrayEquals(bad, Files.readAllBytes(path(imported, KEY)));
	}

	@Test
	void importBoundsReadAndCleansFailedStaging() throws IOException {
		HydrologyArtifactStore store = new HydrologyArtifactStore(this.temp.resolve("small"), new ArtifactLimits(40, 64), CODECS,
			CompressionCodec.NONE);
		TestInput oversized = new TestInput(encode(CompressionCodec.NONE, new byte[41]));
		assertThrows(RequiredArtifactException.class, () -> store.importRequired(KEY, oversized));
		assertEquals(ArtifactStreams.HEADER_BYTES, oversized.bytesRead());

		byte[] valid = encode(CompressionCodec.NONE, new byte[40]);
		TestInput trailing = new TestInput(Arrays.copyOf(valid, valid.length + 20));
		assertThrows(RequiredArtifactException.class, () -> store.importRequired(KEY, trailing));
		assertEquals(valid.length + 1, trailing.bytesRead());
		try (var files = Files.list(store.directory())) {
			assertEquals(0, files.count());
		}
	}

	@Test
	void worldModeNeverRepairsTouchesRemovesOrRecomputes() throws IOException {
		Path root = this.temp.resolve("world");
		HydrologyArtifactStore world = new HydrologyArtifactStore(root, LIMITS, CODECS, CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.WORLD);
		assertFalse(Files.exists(root));
		HydrologyArtifactStore writable = preview(root);
		byte[] payload = {9, 2};
		writable.write(KEY, payload, BYTES);
		Path file = path(world, KEY);
		setMtime(file, 1_600_000_000_000L);
		FileTime unchanged = Files.getLastModifiedTime(file);
		assertArrayEquals(payload, world.read(KEY, BYTES).orElseThrow());
		assertEquals(unchanged, Files.getLastModifiedTime(file));

		byte[] bad = flip(Files.readAllBytes(file), CHECKSUM);
		Files.write(file, bad);
		setMtime(file, 1_600_000_000_000L);
		assertTrue(world.read(KEY, BYTES).isEmpty());
		assertThrows(RequiredArtifactException.class, () -> world.readRequired(KEY, BYTES));
		AtomicBoolean computed = new AtomicBoolean();
		assertThrows(IllegalStateException.class, () -> world.readThrough(KEY, BYTES, () -> {
			computed.set(true);
			return payload;
		}, Runnable::run));
		assertFalse(computed.get());
		assertThrows(IllegalStateException.class, () -> world.write(KEY, payload, BYTES));
		assertThrows(IllegalStateException.class, () -> world.write(KEY, payload, BYTES, CompressionCodec.NONE));
		assertThrows(IllegalStateException.class, () -> world.importRequired(KEY, new TestInput(bad)));
		assertThrows(IllegalStateException.class, () -> world.writeRaster(key(ArtifactKind.RASTER, "world"), null, null));
		assertThrows(IllegalStateException.class, world::createStaging);
		assertFalse(world.remove(KEY));
		assertEquals(0, world.clear());
		world.enforceQuota(0);
		world.discard();
		assertEquals(unchanged, Files.getLastModifiedTime(file));
		assertArrayEquals(bad, Files.readAllBytes(file));
		assertTrue(writable.read(KEY, BYTES).isEmpty());
		assertFalse(Files.exists(file));
	}

	@Test
	void previewPinsSurviveLruAndClearAndCountAgainstQuota() throws IOException {
		HydrologyArtifactStore store = preview(this.temp.resolve("pinned"));
		ArtifactKey ready = key(ArtifactKind.MANIFEST, "ready");
		ArtifactKey old = key(ArtifactKind.RASTER, "old");
		ArtifactKey recent = key(ArtifactKind.VECTORS, "recent");
		store.write(ready, new byte[] {1}, BYTES, CompressionCodec.NONE);
		store.write(old, new byte[] {2}, BYTES, CompressionCodec.NONE);
		store.write(recent, new byte[] {3}, BYTES, CompressionCodec.NONE);
		setMtime(path(store, ready), 1_600_000_000_000L);
		setMtime(path(store, old), 1_600_000_001_000L);
		setMtime(path(store, recent), 1_600_000_002_000L);
		store.setPins(Set.of(ready));

		store.enforceQuota(Files.size(path(store, ready)) + Files.size(path(store, recent)));
		assertTrue(Files.exists(path(store, ready)));
		assertFalse(Files.exists(path(store, old)));
		assertTrue(Files.exists(path(store, recent)));
		store.enforceQuota(Files.size(path(store, ready)));
		assertFalse(Files.exists(path(store, recent)));
		assertFalse(store.remove(ready));
		store.enforceQuota(0);
		assertTrue(Files.exists(path(store, ready)));
		store.write(old, new byte[] {2}, BYTES);
		assertEquals(1, store.clear());
		assertTrue(Files.exists(path(store, ready)));
		store.setPins(Set.of());
		assertEquals(1, store.clear());
		assertFalse(Files.exists(path(store, ready)));
	}

	private static void assertRejected(byte[] envelope, ArtifactCompressionRegistry codecs, String reason) {
		assertRejected(envelope, codecs, ArtifactRejectedException.class, reason);
	}

	private static void assertRejected(byte[] envelope, ArtifactCompressionRegistry codecs, Class<? extends IOException> failure, String reason) {
		IOException legacy = assertThrows(failure, () -> ArtifactEnvelope.decode(envelope, KEY, codecs, LIMITS), reason);
		IOException streamed = assertThrows(failure, () -> ArtifactStreams.verify(new TestInput(envelope), KEY, codecs, LIMITS), reason);
		assertEquals(legacy.getClass(), streamed.getClass());
		assertTrue(streamed.getMessage().contains(reason), streamed::getMessage);
	}

	private static byte[] encode(CompressionCodec codec, byte[] payload) throws IOException {
		return ArtifactEnvelope.encode(KEY, payload, CODECS.require(codec), LIMITS);
	}

	private static byte[] withInt(byte[] envelope, int offset, int value) {
		byte[] mutated = envelope.clone();
		ByteBuffer.wrap(mutated).putInt(offset, value);
		return mutated;
	}

	private static byte[] withByte(byte[] envelope, int offset, int value) {
		byte[] mutated = envelope.clone();
		mutated[offset] = (byte) value;
		return mutated;
	}

	private static byte[] flip(byte[] envelope, int offset) {
		return withByte(envelope, offset, envelope[offset] ^ 1);
	}

	private static byte[] withEncoded(byte[] envelope, byte[] encoded) {
		byte[] mutated = Arrays.copyOf(envelope, ArtifactStreams.HEADER_BYTES + encoded.length);
		CRC32C checksum = new CRC32C();
		checksum.update(encoded, 0, encoded.length);
		ByteBuffer.wrap(mutated).putInt(ENCODED_LENGTH, encoded.length).putInt(CHECKSUM, (int) checksum.getValue());
		System.arraycopy(encoded, 0, mutated, ArtifactStreams.HEADER_BYTES, encoded.length);
		return mutated;
	}

	private static ArtifactKey key(ArtifactKind kind, String name) {
		return new ArtifactKey(kind, 1, ArtifactFingerprint.hashUtf8(name));
	}

	private static HydrologyArtifactStore preview(Path root) throws IOException {
		return new HydrologyArtifactStore(root, LIMITS, CODECS, CompressionCodec.DEFLATE);
	}

	private static Path path(HydrologyArtifactStore store, ArtifactKey key) {
		return store.directory().resolve(key.fileName());
	}

	private static void setMtime(Path path, long millis) throws IOException {
		Files.setLastModifiedTime(path, FileTime.fromMillis(millis));
	}

	private static final class TestInput extends ByteArrayInputStream {
		private boolean closed;

		private TestInput(byte[] bytes) {
			super(bytes);
		}

		@Override
		public synchronized int read(byte[] bytes, int offset, int length) {
			assertTrue(length <= 1024 * 1024, "Verifier requested an unbounded read");
			return super.read(bytes, offset, Math.min(length, 23_123));
		}

		private int bytesRead() {
			return this.pos;
		}

		@Override
		public void close() {
			this.closed = true;
		}
	}
}
