package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.NamedArray;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFactsStreamTest;

class VectorStreamLimitsTest {
	private static final ArtifactCompressionRegistry CODECS = HydrologyArtifactCodecs.production();
	private static final VectorsArtifactSerializer SERIALIZER = new VectorsArtifactSerializer();
	private static final ArtifactKey KEY = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
		ArtifactFingerprint.hashUtf8("compressed-vector-limits"));

	@Test
	void allPrimitiveArraysKeepTheScalarBlocksAndCompressedFile(@TempDir Path directory) throws IOException {
		int n = (32 << 10) + 11;
		int[] ints = new int[n];
		short[] shorts = new short[n];
		float[] floats = new float[n];
		double[] doubles = new double[n];
		long[] longs = new long[n];
		for (int i = 0; i < n; i++) {
			ints[i] = i * -104729;
			shorts[i] = (short) ints[i];
			floats[i] = i % 2 == 0 ? i * -0.25f : i;
			doubles[i] = i % 2 == 0 ? i * -0.125 : i;
			longs[i] = ((long) ints[i] << 32) | i;
		}
		floats[1] = Float.intBitsToFloat(0xffc01234);
		doubles[n - 1] = Double.longBitsToDouble(0x7ff8000012345678L);
		var vectors = new VectorsArtifactSerializer.Vectors("c".repeat(RasterContainer.DOMAIN_ID_LENGTH),
			ArtifactFingerprint.hashUtf8("raster"), List.of(new NamedArray("indices", ints), new NamedArray("empty", new long[0]),
				new NamedArray("shorts", shorts), new NamedArray("depth", floats), new NamedArray("bytes", new byte[2 * n]),
				new NamedArray("heights", doubles), new NamedArray("keys", longs)));
		var scalar = new Blocks();
		var bulk = new Blocks();
		int capacity = 64 << 10;
		try (var reference = new DataOutputStream(new BufferedOutputStream(scalar, capacity));
				var output = VectorBuffer.dataOutput(new VectorBuffer(bulk, capacity))) {
			SERIALIZER.writeArrays(vectors, reference, 0);
			SERIALIZER.writeArrays(vectors, output, 0);
			assertEquals(reference.size(), output.size());
			assertEquals(scalar.lengths, bulk.lengths);
		}
		assertEquals(scalar.lengths, bulk.lengths);
		assertArrayEquals(scalar.toByteArray(), bulk.toByteArray());

		var value = new AdaptiveSegments.Value(vectors, AdaptiveFactsStreamTest.ownership(3));
		var deflate = CODECS.require(CompressionCodec.DEFLATE);
		byte[] expected = ArtifactEnvelope.encode(KEY, AdaptiveSegments.CURRENT.serialize(value), deflate, ArtifactLimits.TEST);
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.TEST, CODECS, CompressionCodec.DEFLATE);
		store.write(KEY, value, AdaptiveSegments.checking(value.facts(), StoredFormFiles.GrantObserver.NONE));
		assertArrayEquals(expected, Files.readAllBytes(store.directory().resolve(KEY.fileName())));
	}

	@Test
	void failedBlockKeepsTheScalarCountAndCause() {
		var failure = new IOException("sink rejected the block");
		var sink = new OutputStream() {
			@Override public void write(int b) throws IOException { throw failure; }
		};
		var vectors = new VectorsArtifactSerializer.Vectors("c".repeat(RasterContainer.DOMAIN_ID_LENGTH),
			ArtifactFingerprint.hashUtf8("raster"), List.of(new NamedArray("heights", new double[100])));
		var scalar = new DataOutputStream(new BufferedOutputStream(sink, 257));
		var bulk = VectorBuffer.dataOutput(new VectorBuffer(sink, 257));
		assertSame(failure, assertThrows(IOException.class, () -> SERIALIZER.writeArrays(vectors, scalar, 0)));
		assertSame(failure, assertThrows(IOException.class, () -> SERIALIZER.writeArrays(vectors, bulk, 0)));
		assertEquals(scalar.size(), bulk.size());
	}

	private static final class Blocks extends ByteArrayOutputStream {
		final List<Integer> lengths = new ArrayList<>();

		@Override public void write(byte[] bytes, int offset, int length) {
			this.lengths.add(length);
			super.write(bytes, offset, length);
		}
	}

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
