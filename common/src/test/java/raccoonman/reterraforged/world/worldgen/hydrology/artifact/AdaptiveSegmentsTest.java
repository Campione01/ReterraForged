package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.NamedArray;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Vectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFactsStreamTest;

import static org.junit.jupiter.api.Assertions.*;

class AdaptiveSegmentsTest {
	private static final Vectors VECTORS = new Vectors("c".repeat(RasterContainer.DOMAIN_ID_LENGTH),
		ArtifactFingerprint.hashUtf8("segment-raster"), List.of());
	private static final VectorsArtifactSerializer WIRE = new VectorsArtifactSerializer();

	private static byte[] digest(AdaptiveFacts facts) throws Exception {
		var hash = MessageDigest.getInstance("SHA-256");
		facts.writeTo(new DigestOutputStream(OutputStream.nullOutputStream(), hash));
		return hash.digest();
	}

	@Test
	void reassemblesTwoSegmentsWithoutChangingCanonicalContent() throws Exception {
		var original = AdaptiveFactsStreamTest.ownership(AdaptiveSegments.PAGE / 12 + 1);
		var encoded = AdaptiveSegments.CURRENT.serialize(new AdaptiveSegments.Value(VECTORS, original));
		var arrays = WIRE.deserialize(encoded).arrays();
		assertEquals(List.of(AdaptiveSegments.SIZE, AdaptiveSegments.PART + 0, AdaptiveSegments.PART + 1),
			arrays.stream().map(NamedArray::name).toList());
		assertEquals(original.encodedBytes(), ((long[]) arrays.getFirst().values())[0]);
		var grants = new java.util.ArrayList<Long>();
		var verifier = AdaptiveSegments.checking(original, grants::add);
		var checked = verifier.deserialize(encoded);
		assertFalse(verifier.different());
		assertSame(original, checked.facts());
		assertEquals(AdaptiveSegments.pageBytes(original.encodedBytes(), true), grants.getFirst());
		assertEquals(0L, grants.getLast());
		assertArrayEquals(encoded, verifier.serialize(checked));
		var restored = AdaptiveSegments.CURRENT.deserialize(encoded);
		assertArrayEquals(digest(original), digest(restored.facts()));
		assertArrayEquals(encoded, AdaptiveSegments.CURRENT.serialize(restored));
		assertThrows(IOException.class, () -> read(arrays.getFirst(), arrays.getLast(), arrays.get(1)));
	}

	@Test
	void pageBoundsIncludeBothArraysAndTheReadProbeAtComposition() throws IOException {
		var facts = AdaptiveFactsStreamTest.ownership(3);
		var value = new AdaptiveSegments.Value(VECTORS, facts);
		var grants = new java.util.ArrayList<Long>();
		var codec = AdaptiveSegments.checking(facts, grants::add);
		byte[] encoded = codec.serialize(value);
		codec.deserialize(encoded);
		long size = facts.encodedBytes();
		assertEquals(List.of(AdaptiveSegments.actualPageBytes(size, false), 0L,
			AdaptiveSegments.actualPageBytes(size, true), 0L), grants);
		for (boolean reading : new boolean[] {false, true}) {
			long bound = reading ? 33_685_616L : 33_685_600L;
			assertEquals(bound, AdaptiveSegments.aprioriPageBytes(reading));
			assertEquals(bound, AdaptiveSegments.actualPageBytes(AdaptiveSegments.PAGE, reading));
			assertEquals(bound, AdaptiveSegments.actualPageBytes(Integer.MAX_VALUE, reading));
			assertTrue(AdaptiveSegments.actualPageBytes(size, reading) < bound);
			assertEquals(0, AdaptiveSegments.actualPageBytes(0, reading));
			assertThrows(IllegalArgumentException.class, () -> AdaptiveSegments.actualPageBytes(-1, reading));
			assertThrows(IllegalArgumentException.class, () -> AdaptiveSegments.actualPageBytes(1L + Integer.MAX_VALUE, reading));
		}
	}

	@Test
	void rejectsLyingLengthsAndTrailingCompressedBytes() throws Exception {
		var facts = AdaptiveFactsStreamTest.ownership(3);
		var bytes = AdaptiveSegments.CURRENT.serialize(new AdaptiveSegments.Value(VECTORS, facts));
		var arrays = WIRE.deserialize(bytes).arrays();
		var part = arrays.getLast();
		for (long n : new long[] {0, facts.encodedBytes() - 1, facts.encodedBytes() + 1, 1L + Integer.MAX_VALUE}) {
			assertThrows(IOException.class, () -> read(new NamedArray(AdaptiveSegments.SIZE, new long[] {n}), part));
		}
		byte[] zlib = (byte[]) part.values();
		assertThrows(IOException.class, () -> read(arrays.getFirst(),
			new NamedArray(part.name(), Arrays.copyOf(zlib, zlib.length + 1))));
		assertThrows(IOException.class, () -> read(arrays.getFirst(), new NamedArray(part.name(), new byte[100_000])));
		assertThrows(IOException.class, () -> read(new NamedArray("adaptiveFacts", facts.encode())));
	}

	private static void read(NamedArray... arrays) throws IOException {
		var input = new Vectors(VECTORS.domainId(), VECTORS.rasterFingerprint(), List.of(arrays));
		AdaptiveSegments.CURRENT.deserialize(WIRE.serialize(input));
	}
}
