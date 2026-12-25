package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArtifactPersistenceContractTest {
	private static final ArtifactKey KEY = new ArtifactKey(ArtifactKind.DOMAIN, 1, ArtifactFingerprint.hashUtf8("persistence-contract"));
	private static final ArtifactLimits LIMITS = new ArtifactLimits(4L << 20, 4 << 20);
	private static final ArtifactSerializer<byte[]> BYTES = new TestSerializer(LIMITS.maximumUncompressedBytes());

	@TempDir
	Path scratch;

	@Test
	void usesCodecNeutralPreviewNamespace() throws IOException {
		HydrologyArtifactStore store = this.store();
		store.write(KEY, new byte[] {1, 3}, BYTES);
		assertEquals(this.scratch.resolve("v2"), store.directory(), "preview artifacts use namespace v2");
		assertEquals(KEY.fingerprint().value() + ".domain.rtfh", KEY.fileName(), "the name describes an envelope");
		assertTrue(Files.isRegularFile(store.directory().resolve(KEY.fileName())));
		assertTrue(ArtifactKey.isFileName(KEY.fileName()));
		assertFalse(ArtifactKey.isFileName(KEY.fingerprint().value() + ".domain.zst"));
		assertEquals(CompressionCodec.DEFLATE, store.verifyRequired(KEY, null).codec());
	}

	@Test
	void usesTypedStreamsAndRejectsOversizeBeforeRestoring() throws IOException {
		HydrologyArtifactStore store = this.store();
		byte[] input = new byte[135_791];
		new java.util.Random(412L).nextBytes(input);
		store.write(KEY, input, BYTES);
		assertArrayEquals(input, store.readRequired(KEY, BYTES));
		int[] restores = {0};
		var small = new TestSerializer(64) {
			@Override
			public byte[] readFrom(InputStream decoded, int length) throws IOException {
				restores[0]++;
				return super.readFrom(decoded, length);
			}
		};
		assertThrows(RequiredArtifactException.class, () -> store.readRequired(KEY, small), "the typed limit rejects the envelope");
		assertEquals(0, restores[0], "the length is rejected before invoking the typed restore");
		assertThrows(IOException.class, () -> store.write(KEY, input, small), "the typed limit also bounds the staged write");
		assertArrayEquals(input, store.readRequired(KEY, BYTES));
	}

	@Test
	void rejectsUnconsumedTypedPayload() throws IOException {
		var store = this.store();
		store.write(KEY, new byte[] {1, 2, 3}, BYTES);
		var prefixOnly = new TestSerializer(64) {
			@Override
			public byte[] readFrom(InputStream decoded, int length) throws IOException {
				return new byte[] {(byte) decoded.read()};
			}
		};
		var failure = assertThrows(RequiredArtifactException.class, () -> store.readRequired(KEY, prefixOnly),
			"consuming a valid prefix does not complete a typed restore");
		assertTrue(failure.getCause().getMessage().contains("left unread payload bytes"));
	}

	@Test
	void keepsPublishedBytesWhenReadbackChangesTheValue() throws IOException {
		HydrologyArtifactStore store = this.store();
		store.write(KEY, new byte[] {1}, BYTES);
		Path file = store.directory().resolve(KEY.fileName());
		byte[] original = Files.readAllBytes(file);
		var mismatching = new TestSerializer(64) {
			@Override
			public byte[] readFrom(InputStream decoded, int length) throws IOException {
				byte[] value = super.readFrom(decoded, length);
				value[0]++;
				return value;
			}
		};
		var failure = assertThrows(IOException.class, () -> store.write(KEY, new byte[] {2}, mismatching),
			"serializer readback must reproduce the staged payload");
		assertTrue(failure.getMessage().contains("did not round-trip"));
		assertArrayEquals(original, Files.readAllBytes(file));
	}

	@Test
	void keepsPublishedBytesWhenAtomicReplacementIsUnavailable() throws IOException {
		HydrologyArtifactStore store = this.store();
		store.write(KEY, new byte[] {1}, BYTES);
		Path file = store.directory().resolve(KEY.fileName());
		byte[] original = Files.readAllBytes(file);
		var refusing = new HydrologyArtifactStore(this.scratch, LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW, (source, target) -> {
				throw new AtomicMoveNotSupportedException(source.toString(), target.toString(), "fixture");
			});
		assertThrows(AtomicMoveNotSupportedException.class, () -> refusing.write(KEY, new byte[] {2}, BYTES),
			"a rejected atomic move must fail publication");
		assertArrayEquals(original, Files.readAllBytes(file));
	}

	@Test
	void revalidatesTheForcedImportBeforeReplacement() throws IOException {
		HydrologyArtifactStore store = this.store();
		store.write(KEY, new byte[] {1}, BYTES);
		Path file = store.directory().resolve(KEY.fileName());
		byte[] original = Files.readAllBytes(file);
		byte[] candidate = ArtifactEnvelope.encode(KEY, new byte[] {2}, new DeflateArtifactCompression(1), LIMITS);
		try (var input = new FilterInputStream(new ByteArrayInputStream(candidate)) {
			@Override
			public int read() throws IOException {
				int value = super.read();
				if (value < 0) {
					try (var files = Files.list(store.directory())) {
						Path staging = files.filter(path -> path.getFileName().toString().endsWith(".tmp")).findFirst().orElseThrow();
						try (var channel = FileChannel.open(staging, StandardOpenOption.WRITE)) {
							byte corrupt = (byte) (candidate[candidate.length - 1] ^ 1);
							channel.write(ByteBuffer.wrap(new byte[] {corrupt}), candidate.length - 1L);
						}
					}
				}
				return value;
			}
		}) {
			IOException failure = assertThrows(IOException.class, () -> store.importRequired(KEY, input),
				"the staged copy must verify before replacement");
			assertInstanceOf(ArtifactRejectedException.class, failure);
		}
		assertArrayEquals(original, Files.readAllBytes(file));
	}

	private HydrologyArtifactStore store() throws IOException {
		return new HydrologyArtifactStore(this.scratch, LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static class TestSerializer implements ArtifactSerializer<byte[]> {
		private final int maximumPayloadBytes;

		private TestSerializer(int maximumPayloadBytes) {
			this.maximumPayloadBytes = maximumPayloadBytes;
		}

		@Override
		public int maximumPayloadBytes() {
			return this.maximumPayloadBytes;
		}

		@Override
		public byte[] serialize(byte[] value) {
			throw new AssertionError("expected the streaming encoder");
		}

		@Override
		public byte[] deserialize(byte[] payload) {
			throw new AssertionError("expected the streaming decoder");
		}

		@Override
		public void writeTo(byte[] value, OutputStream output) throws IOException {
			output.write(value);
		}

		@Override
		public byte[] readFrom(InputStream input, int payloadLength) throws IOException {
			return input.readNBytes(payloadLength);
		}
	}
}
