package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32C;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.PreparedInput;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.SubgridStats;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationLattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;

class PreparedInputsArtifactTest {
	private static final int HEADER_BYTES = 70;
	private static final int KEY_BYTES = 37;
	private static final PreparationLattice LATTICE = new PreparationLattice(-32, 48, 16, 3, 3, true);

	@Test
	void streamsAllSampledValuesAndTransfersFreshArraysAfterAdmission() throws Exception {
		for (BoundaryMode boundary : BoundaryMode.values()) {
			PreparedInput original = sample(boundary);
			var admitted = new AtomicInteger();
			var codec = new PreparedInputsArtifact(LATTICE.nodes(), (lattice, workspace) -> {
				assertEquals(LATTICE, lattice);
				assertTrue(workspace > 0);
				admitted.incrementAndGet();
			});
			byte[] payload = codec.serialize(PreparedInputsArtifact.Data.capture(original));
			assertEquals(0, admitted.get());
			var input = new FilterInputStream(new ByteArrayInputStream(payload)) {
				@Override public int available() { return 0; }
				@Override public int read(byte[] bytes, int offset, int length) throws IOException {
					return super.read(bytes, offset, Math.min(length, 5));
				}
			};
			var decoded = codec.readFrom(input, payload.length);
			assertEquals(1, admitted.get());
			assertEquals(List.of(), decoded.geometryKeys());
			assertArrayEquals(payload, codec.serialize(decoded));
			var restored = decoded.toPreparedInput(List.of());
			assertThrows(IOException.class, () -> decoded.toPreparedInput(List.of()));
			assertEquals(original.lattice(), restored.lattice());
			assertEquals(original.boundaryMode(), restored.boundaryMode());
			assertEquals(original.landNodes(), restored.landNodes());
			assertEquals(original.seaLevel(), restored.seaLevel());
			assertEquals(original.unitsPerNormalized(), restored.unitsPerNormalized());
			assertEquals(original.growthSteps(), restored.growthSteps());
			assertEquals(original.attempts(), restored.attempts());
			assertEquals(original.subgridStats(), restored.subgridStats());
			assertArrayEquals(original.elevation(), restored.elevation());
			assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(restored.elevation()[0]));
			assertArrayEquals(original.kind(), restored.kind());
			assertArrayEquals(original.owned(), restored.owned());
			assertArrayEquals(original.erodibility(), restored.erodibility());
			assertArrayEquals(original.rain(), restored.rain());
			assertArrayEquals(original.riverContinents(), restored.riverContinents());
			assertNotSame(original.elevation(), restored.elevation());
			assertNotSame(original.owned(), restored.owned());
		}
	}

	@Test
	void validatesShapeAndCountsBeforeAdmissionAndPropagatesTheRefusalBeforeReadingArrays() throws Exception {
		byte[] payload = payload();
		var refused = new IOException("fixture refused the restore");
		var denying = new PreparedInputsArtifact(LATTICE.nodes(), (lattice, workspace) -> { throw refused; });
		var headerOnly = new ByteArrayInputStream(Arrays.copyOf(payload, HEADER_BYTES));
		assertSame(refused, assertThrows(IOException.class, () -> denying.readFrom(headerOnly, payload.length)));

		var admissions = new AtomicInteger();
		var insufficient = new PreparedInputsArtifact(LATTICE.nodes() - 1, (lattice, workspace) -> admissions.incrementAndGet());
		assertThrows(ArtifactRejectedException.class, () -> insufficient.deserialize(payload));
		var codec = new PreparedInputsArtifact(LATTICE.nodes(), (lattice, workspace) -> admissions.incrementAndGet());
		byte[] impossibleWidth = payload.clone();
		ByteBuffer.wrap(impossibleWidth).putInt(5 * Integer.BYTES, Integer.MAX_VALUE);
		assertThrows(ArtifactRejectedException.class, () -> codec.deserialize(impossibleWidth));
		byte[] excessiveRefs = payload.clone();
		ByteBuffer.wrap(excessiveRefs).putShort(HEADER_BYTES - Short.BYTES, (short) 4097);
		assertThrows(ArtifactRejectedException.class, () -> codec.deserialize(excessiveRefs));
		assertThrows(ArtifactRejectedException.class, () -> codec.deserialize(Arrays.copyOf(payload, payload.length + 1)));
		assertThrows(ArtifactRejectedException.class, () -> codec.deserialize(Arrays.copyOf(payload, payload.length - 1)));
		assertEquals(0, admissions.get());
	}

	@Test
	void preservesOrderedCurrentGeometryKeysAndRejectsMissingWrongKindOrDuplicateReferences() throws Exception {
		byte[] payload = payload();
		int firstNode = HEADER_BYTES + 2 * Long.BYTES;
		byte[] withRefs = new byte[payload.length + 2 * KEY_BYTES];
		System.arraycopy(payload, 0, withRefs, 0, firstNode);
		System.arraycopy(payload, firstNode, withRefs, firstNode + 2 * KEY_BYTES, payload.length - firstNode);
		ByteBuffer frame = ByteBuffer.wrap(withRefs);
		frame.putShort(HEADER_BYTES - Short.BYTES, (short) 2).position(firstNode);
		ArtifactKey first = geometryKey("base"), second = geometryKey("attached islet");
		writeRef(frame, second);
		writeRef(frame, first);
		var codec = codec();
		var decoded = codec.deserialize(withRefs);
		assertEquals(List.of(second, first), decoded.geometryKeys());
		assertArrayEquals(withRefs, codec.serialize(decoded));
		assertThrows(IOException.class, () -> decoded.toPreparedInput(List.of()));
		byte[] wrongKind = withRefs.clone();
		wrongKind[firstNode] = (byte) ArtifactKind.VECTORS.id();
		assertThrows(ArtifactRejectedException.class, () -> codec.deserialize(wrongKind));
		byte[] duplicated = withRefs.clone();
		System.arraycopy(duplicated, firstNode, duplicated, firstNode + KEY_BYTES, KEY_BYTES);
		assertThrows(ArtifactRejectedException.class, () -> codec.deserialize(duplicated));
	}

	@Test
	void rejectsAnEnvelopeWithAValidCrcAndTheWrongDecodedDigest() throws Exception {
		var codec = codec();
		var key = new ArtifactKey(ArtifactKind.PREPARED_INPUT, PreparedInputsArtifact.SEMANTIC_VERSION, ArtifactFingerprint.hashUtf8("fixture prepared input"));
		var codecs = HydrologyArtifactCodecs.production();
		byte[] envelope = ArtifactEnvelope.encode(key, payload(), codecs.require(CompressionCodec.NONE), ArtifactLimits.TEST);
		assertEquals(LATTICE, ArtifactStreams.readVerified(new ByteArrayInputStream(envelope), key, codecs, ArtifactLimits.TEST, codec, header -> { }).lattice());
		envelope[envelope.length - 1] ^= 1; // A finite change to the last rain value.
		CRC32C crc = new CRC32C();
		crc.update(envelope, ArtifactStreams.HEADER_BYTES, envelope.length - ArtifactStreams.HEADER_BYTES);
		ByteBuffer.wrap(envelope).putInt(ArtifactStreams.HEADER_BYTES - Integer.BYTES, (int) crc.getValue());
		var rejected = assertThrows(ArtifactRejectedException.class, () ->
			ArtifactStreams.readVerified(new ByteArrayInputStream(envelope), key, codecs, ArtifactLimits.TEST, codec, header -> { }));
		assertEquals("Hydrology artifact payload hash does not match", rejected.getMessage());
	}

	private static PreparedInput sample(BoundaryMode boundary) {
		float[] elevation = { -0.0f, 31.0f, 34.0f, 37.0f, 67.5f, 72.25f, 41.0f, 46.0f, 69.5f };
		float[] rock = { 0.25f, 1.0f, 1.3f, 1.0f, 2.2f, 1.6f, 1.0f, 0.6f, 0.25f };
		float[] rain = { 1.0f, 0.25f, 2.0f, 1.0f, 0.7f, 0.8f, 0.9f, 1.0f, 1.5f };
		byte[] kind = new byte[LATTICE.nodes()], owned = new byte[LATTICE.nodes()];
		kind[4] = kind[5] = HydrologyInput.LAND;
		kind[8] = boundary == BoundaryMode.LEGACY_CUT ? HydrologyInput.OUTSIDE : HydrologyInput.UNOWNED_LAND;
		owned[0] = owned[4] = owned[5] = 1;
		return new PreparedInput(LATTICE, elevation, kind, owned, rock, rain, new long[] { -22L, 31L }, 2, 62.0f, 256,
			boundary, 3, 2, List.of(), new SubgridStats(6, 4, 3, 1));
	}

	private static byte[] payload() throws IOException {
		return codec().serialize(PreparedInputsArtifact.Data.capture(sample(BoundaryMode.OWNED_DIVIDE)));
	}

	private static PreparedInputsArtifact codec() {
		return new PreparedInputsArtifact(LATTICE.nodes(), (lattice, workspace) -> { });
	}

	private static ArtifactKey geometryKey(String name) {
		return new ArtifactKey(ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION, ArtifactFingerprint.hashUtf8(name));
	}

	private static void writeRef(ByteBuffer frame, ArtifactKey key) {
		frame.put((byte) key.kind().id()).putInt(key.semanticVersion()).put(key.fingerprint().bytes());
	}
}
