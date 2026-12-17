package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.EnvelopeRef;

class LandmassCommitReceiptTest {
	private static final ArtifactFingerprint WORLD = ArtifactFingerprint.hashUtf8("sealed test world");
	private static final ArtifactFingerprint CONTENT = ArtifactFingerprint.hashUtf8("test payload");
	private static final String ID = "4".repeat(LandmassEntry.DOMAIN_ID_LENGTH);
	@TempDir Path directory;

	@Test
	void receiptBindsTheEntryAndAcceptsAnExactRetry() throws Exception {
		var entry = ready();
		var low = proof(1);
		var high = proof(2);
		var geometry = new ArrayList<>(List.of(high, low));
		var receipt = LandmassCommitReceipt.of(entry, geometry);
		geometry.clear();
		assertNull(LandmassCommitReceipt.read(this.directory, ID, WORLD));
		receipt.publish(this.directory);
		Path file = LandmassCommitReceipt.path(this.directory, ID);
		byte[] committed = Files.readAllBytes(file);
		var read = LandmassCommitReceipt.read(this.directory, ID, WORLD);
		assertEquals(receipt, read);
		assertEquals(List.of(low, high), read.geometry());
		read.requireEntry(entry);
		assertThrows(IOException.class, () -> read.requireEntry(null));
		assertThrows(IOException.class, () -> read.requireEntry(refusal("another status")));
		assertThrows(IOException.class, () -> read.requireEntry(ready(65)),
			"a same-status entry with a different digest must be refused");
		assertThrows(IOException.class, () -> LandmassCommitReceipt.read(this.directory, ID, CONTENT));
		String otherId = "5".repeat(LandmassEntry.DOMAIN_ID_LENGTH);
		Files.copy(file, LandmassCommitReceipt.path(this.directory, otherId));
		assertThrows(IOException.class, () -> LandmassCommitReceipt.read(this.directory, otherId, WORLD));
		LandmassCommitReceipt.of(entry, List.of(low, high)).publish(this.directory);
		var conflicting = LandmassCommitReceipt.of(entry, List.of(low));
		assertThrows(FileAlreadyExistsException.class, () -> conflicting.publish(this.directory));
		assertArrayEquals(committed, Files.readAllBytes(file));
	}

	@Test
	void readyRequiresGeometryAndRuntimeCanCarryMoreThanTheExportLimit() throws Exception {
		var entry = ready();
		assertThrows(IllegalArgumentException.class, () -> LandmassCommitReceipt.of(entry, List.of()));
		var geometry = proof(1);
		var duplicate = new EnvelopeRef(geometry.key(), geometry.codec(), geometry.encodedBytes(), geometry.decodedBytes(), WORLD);
		assertThrows(IllegalArgumentException.class, () -> LandmassCommitReceipt.of(entry, List.of(geometry, duplicate)));
		var refused = LandmassCommitReceipt.of(refusal("no basin"), List.of());
		assertEquals(LandmassEntry.Status.LEGACY_RIVERS, refused.status());
		assertEquals(List.of(), refused.geometry());
		var many = IntStream.range(0, CanonicalLandmassFile.MAXIMUM_V4_GEOMETRY_REFERENCES + 1).mapToObj(LandmassCommitReceiptTest::proof).toList();
		var receipt = LandmassCommitReceipt.of(entry, many);
		receipt.publish(this.directory);
		assertEquals(receipt, LandmassCommitReceipt.read(this.directory, ID, WORLD));
	}

	@Test
	void corruptedOrNoncanonicalBytesRefuseAReadAndCannotBeOverwritten() throws Exception {
		var receipt = LandmassCommitReceipt.of(ready(), List.of(proof(1), proof(2)));
		receipt.publish(this.directory);
		Path file = LandmassCommitReceipt.path(this.directory, ID);
		byte[] original = Files.readAllBytes(file);
		byte[] badHash = original.clone();
		badHash[badHash.length - 1] ^= 1;
		Files.write(file, badHash);
		assertThrows(IOException.class, () -> LandmassCommitReceipt.read(this.directory, ID, WORLD));
		assertThrows(IOException.class, () -> receipt.publish(this.directory));
		assertArrayEquals(badHash, Files.readAllBytes(file));

		int firstProof = original.length - ArtifactFingerprint.BYTE_LENGTH - 2 * EnvelopeRef.WIRE_BYTES;
		byte[] unsorted = original.clone();
		System.arraycopy(original, firstProof + EnvelopeRef.WIRE_BYTES, unsorted, firstProof, EnvelopeRef.WIRE_BYTES);
		System.arraycopy(original, firstProof, unsorted, firstProof + EnvelopeRef.WIRE_BYTES, EnvelopeRef.WIRE_BYTES);
		Files.write(file, withChecksum(unsorted));
		assertThrows(IOException.class, () -> LandmassCommitReceipt.read(this.directory, ID, WORLD));

		byte[] tooMany = original.clone();
		ByteBuffer.wrap(tooMany).putInt(firstProof - Integer.BYTES, LandmassCommitReceipt.MAXIMUM_GEOMETRY_REFERENCES + 1);
		Files.write(file, withChecksum(tooMany));
		assertThrows(IOException.class, () -> LandmassCommitReceipt.read(this.directory, ID, WORLD));

		byte[] future = original.clone();
		ByteBuffer.wrap(future).putInt(Integer.BYTES, LandmassCommitReceipt.VERSION + 1);
		Files.write(file, withChecksum(future));
		assertThrows(UnsupportedArtifactVersionException.class, () -> LandmassCommitReceipt.read(this.directory, ID, WORLD));
	}

	@Test
	void concurrentClashingPublishersKeepOneCompleteReceipt() throws Exception {
		var left = LandmassCommitReceipt.of(refusal("left"), List.of());
		var right = LandmassCommitReceipt.of(refusal("right"), List.of());
		var start = new CountDownLatch(1);
		try (var workers = Executors.newFixedThreadPool(2)) {
			var one = workers.submit(() -> publishAfter(start, left));
			var two = workers.submit(() -> publishAfter(start, right));
			start.countDown();
			boolean leftWon = TestDeadlines.get(one, 5, TimeUnit.SECONDS);
			boolean rightWon = TestDeadlines.get(two, 5, TimeUnit.SECONDS);
			assertNotEquals(leftWon, rightWon);
			assertEquals(leftWon ? left : right, LandmassCommitReceipt.read(this.directory, ID, WORLD));
		}
	}

	private boolean publishAfter(CountDownLatch start, LandmassCommitReceipt receipt) throws Exception {
		start.await();
		try {
			receipt.publish(this.directory);
			return true;
		} catch (FileAlreadyExistsException conflict) {
			return false;
		}
	}

	private static byte[] withChecksum(byte[] value) {
		int trailer = value.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] hash = ArtifactFingerprint.hash(Arrays.copyOf(value, trailer)).bytes();
		System.arraycopy(hash, 0, value, trailer, hash.length);
		return value;
	}

	private static EnvelopeRef proof(int index) {
		var key = new ArtifactKey(ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION, ArtifactFingerprint.parse("%064x".formatted(index)));
		return new EnvelopeRef(key, CompressionCodec.NONE, 32, 32, CONTENT);
	}

	private static LandmassEntry ready() {
		return ready(64);
	}

	private static LandmassEntry ready(int nodeBudget) {
		var raster = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, CONTENT);
		var vectors = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, CONTENT);
		var stored = new LandmassEntry.StoredFormRef(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.PROD_ALGORITHM_VERSION,
			raster, vectors, CONTENT, 32, CONTENT);
		return LandmassEntry.ready(WORLD, ID, LandmassEntry.Origin.EXPLORED, -1, nodeBudget, CoarseLand.of(256, new long[] { 0 }), stored,
			new LandmassEntry.Lattice(0, 0, 4, 4, 8), new LandmassEntry.OwnedBox(0, 0, 24, 24), true, new long[0]);
	}

	private static LandmassEntry refusal(String detail) {
		return LandmassEntry.legacyRivers(WORLD, ID, 64, CoarseLand.of(256, new long[] { 0 }), "NO_COASTAL_BASIN", detail);
	}
}
