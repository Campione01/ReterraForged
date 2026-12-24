package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VectorStreamLimitsTest {
	private static final ArtifactCompressionRegistry CODECS = HydrologyArtifactCodecs.production();
	private static final VectorsArtifactSerializer SERIALIZER = new VectorsArtifactSerializer();
	private static final ArtifactKey KEY = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
		ArtifactFingerprint.hashUtf8("compressed-vector-limits"));

	@Test
	void onlyCurrentDeflateVectorsGetTheLargerPreviewLimit() throws IOException {
		var preview = ArtifactLimits.PREVIEW;
		assertEquals(384L << 20, preview.maximumEncodedBytes());
		assertEquals(768 << 20, preview.maximumUncompressedBytes());
		var vectors = preview.forArtifact(KEY, CompressionCodec.DEFLATE);
		assertEquals(1 << 30, vectors.maximumUncompressedBytes());
		assertEquals(preview.maximumEncodedBytes(), vectors.maximumEncodedBytes());
		var strict = new ArtifactLimits(preview.maximumEncodedBytes(), preview.maximumUncompressedBytes());
		assertEquals(strict, strict.forArtifact(KEY, CompressionCodec.DEFLATE));
		assertEquals(strict, preview.forArtifact(KEY, CompressionCodec.NONE));
		assertEquals(strict, preview.forArtifact(KEY, CompressionCodec.ZSTD));
		assertEquals(strict, preview.forArtifact(new ArtifactKey(ArtifactKind.DOMAIN, KEY.semanticVersion(), KEY.fingerprint()),
			CompressionCodec.DEFLATE));
		assertEquals(strict, preview.forArtifact(new ArtifactKey(KEY.kind(), KEY.semanticVersion() + 1, KEY.fingerprint()),
			CompressionCodec.DEFLATE));

		// Exercise the real header boundary without allocating a GiB or treating a header as proof of its body.
		byte[] frame = ArtifactStreams.encode(KEY, vectors(new byte[32]), SERIALIZER, CODECS.require(CompressionCodec.DEFLATE), preview);
		var header = ArtifactStreams.verify(new ByteArrayInputStream(frame), KEY, CODECS, preview);
		int decoded = vectors.maximumUncompressedBytes();
		int encoded = Math.toIntExact(preview.maximumEncodedBytes());
		byte[] exact = headerWithLengths(header, decoded, encoded);
		assertEquals(decoded, ArtifactStreams.parseHeader(exact, KEY, preview).uncompressedLength());
		assertThrows(ArtifactRejectedException.class, () -> ArtifactStreams.parseHeader(exact, KEY, strict));
		assertThrows(ArtifactRejectedException.class, () -> ArtifactStreams.parseHeader(headerWithLengths(header, decoded + 1, encoded), KEY, preview));
		assertThrows(ArtifactRejectedException.class, () -> ArtifactStreams.parseHeader(headerWithLengths(header, decoded, encoded + 1), KEY, preview));
	}

	@Test
	void writersAndReadersHonorExactBoundsAndPreserveTheEnvelope(@TempDir Path directory) throws IOException {
		byte[] facts = new byte[128 * 1024 + 37];
		for (int i = 0; i < facts.length; i++) facts[i] = (byte) i;
		var vectors = vectors(facts);
		var deflate = CODECS.require(CompressionCodec.DEFLATE);
		byte[] payload = SERIALIZER.serialize(vectors);
		byte[] reference = ArtifactEnvelope.encode(KEY, payload, deflate, ArtifactLimits.TEST);
		int encoded = reference.length - ArtifactStreams.HEADER_BYTES;
		var exact = new ArtifactLimits(encoded, payload.length - 1, payload.length);

		assertArrayEquals(reference, ArtifactStreams.encode(KEY, vectors, SERIALIZER, deflate, exact));
		var store = new HydrologyArtifactStore(directory, exact, CODECS, CompressionCodec.DEFLATE);
		store.write(KEY, vectors, SERIALIZER);
		assertArrayEquals(reference, Files.readAllBytes(store.directory().resolve(KEY.fileName())));
		assertArrayEquals(facts, (byte[]) store.readRequired(KEY, SERIALIZER).arrays().getFirst().values());
		assertEquals(payload.length, store.verifyRequired(KEY, null).uncompressedLength());

		for (var shortLimit : List.of(new ArtifactLimits(encoded, payload.length - 1),
				new ArtifactLimits(encoded - 1, payload.length - 1, payload.length))) {
			assertThrows(IOException.class, () -> ArtifactStreams.encode(KEY, vectors, SERIALIZER, deflate, shortLimit));
			assertThrows(ArtifactRejectedException.class, () -> ArtifactStreams.readVerified(new ByteArrayInputStream(reference),
				KEY, CODECS, shortLimit, SERIALIZER, header -> {}));
		}
		assertThrows(IOException.class, () -> ArtifactEnvelope.encode(KEY, payload, deflate, exact));
		assertThrows(ArtifactRejectedException.class, () -> ArtifactEnvelope.decode(reference, KEY, CODECS, exact));
	}

	@Test
	void vectorAllowanceStillHonorsASmallerSerializerLimit() throws IOException {
		var vectors = vectors(new byte[128]);
		byte[] payload = SERIALIZER.serialize(vectors);
		var deflate = CODECS.require(CompressionCodec.DEFLATE);
		byte[] frame = ArtifactStreams.encode(KEY, vectors, SERIALIZER, deflate, ArtifactLimits.PREVIEW);
		var smaller = new ArtifactSerializer<byte[]>() {
			@Override public int maximumPayloadBytes() { return payload.length - 1; }
			@Override public byte[] serialize(byte[] value) { return value; }
			@Override public byte[] deserialize(byte[] value) { return value; }
		};
		assertThrows(IOException.class, () -> ArtifactStreams.encode(KEY, payload, smaller, deflate, ArtifactLimits.PREVIEW));
		assertThrows(ArtifactRejectedException.class, () -> ArtifactStreams.readVerified(new ByteArrayInputStream(frame), KEY, CODECS,
			ArtifactLimits.PREVIEW, smaller, header -> {}));
	}

	private static byte[] headerWithLengths(ArtifactStreams.Header header, int decoded, int encoded) {
		return ArtifactStreams.headerBytes(new ArtifactStreams.Header(header.key(), header.codec(), decoded, encoded,
			header.payloadHash(), header.checksum()));
	}

	private static VectorsArtifactSerializer.Vectors vectors(byte[] facts) {
		return new VectorsArtifactSerializer.Vectors("c".repeat(RasterContainer.DOMAIN_ID_LENGTH), ArtifactFingerprint.hashUtf8("raster"),
			List.of(new VectorsArtifactSerializer.NamedArray("adaptiveFacts", facts)));
	}
}
