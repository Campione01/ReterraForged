package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveArcStorage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

class NativeAdaptiveArcStorageTest {
	@Test
	void displacedRecordsReloadExactlyAndAChangedDiskWordRefusesTheGraph(@TempDir Path dir) throws Exception {
		int page = 4 * AdaptiveArcStorage.READ_BLOCK_EDGES;
		var usable = new AtomicLong(32L << 30);
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("native adaptive arc words"), ignored -> usable.get());
		try (var raw = scratch.open(TerrainScratch.ISLAND_BYTES, true); var arcs = new NativeAdaptiveArcStorage(scratch, page)) {
			assertNotNull(raw);
			int block = arcs.readBlockEdges();
			int[] other = new int[page], geometry = new int[page];
			float[] elevation = new float[page];
			for (int start : new int[]{0, page}) {
				for (int i = 0; i < page; i++) {
					int edge = start + i;
					other[i] = other(edge);
					geometry[i] = geometry(edge);
					elevation[i] = Float.intBitsToFloat(elevationBits(edge));
				}
				assertTrue(arcs.append(start, other, geometry, elevation));
			}
			check(arcs, 0, block);
			check(arcs, page + 2 * block, block);
			check(arcs, block - 3, block + 19);
			check(arcs, 0, block);
			usable.set(TerrainScratch.FREE_FLOOR);
			assertFalse(arcs.append(2 * page, other, geometry, elevation));
			check(arcs, page - 5, 19);

			// Edit through the owning locked channel. A second handle must not bypass the attempt lock.
			var held = NativeAdaptiveArcStorage.class.getDeclaredField("lease");
			held.setAccessible(true);
			var lease = (TerrainScratch.Lease) held.get(arcs);
			assertEquals(1L << 30, lease.limit);
			int recordBytes = 8 + block * 12;
			assertEquals((2L * page / block) * recordBytes, lease.file.size());
			int badEdge = 2 * block + 17;
			long fileOffset = 2L * recordBytes + Integer.BYTES + 17 * 12;
			var bad = ByteBuffer.allocate(Integer.BYTES).putInt(other(badEdge) ^ 1).flip();
			while (bad.hasRemaining()) fileOffset += lease.file.write(bad, fileOffset);
			var corrupt = assertThrows(Refusal.class, () -> check(arcs, badEdge, 1));
			var unavailable = assertThrows(Refusal.class, () -> check(arcs, 0, 1));
			for (var failure : new Refusal[]{corrupt, unavailable}) {
				assertEquals(Reason.UNCERTIFIED_CROSSING, failure.reason());
				assertFalse(LandmassPreparation.adaptiveRefusal(failure).reproducible());
			}
		}
		try (var attempts = Files.newDirectoryStream(dir.resolve("cache/reterraforged/hydrology-scratch"), "*.frames")) {
			assertFalse(attempts.iterator().hasNext());
		}
	}

	@Test
	void isolatedSeeksReadShortRecordsAndSequentialMissesShareTransfers(@TempDir Path dir) {
		int page = 16 * AdaptiveArcStorage.READ_BLOCK_EDGES;
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("adaptive arc scan and seeks"), ignored -> 32L << 30);
		try (var arcs = new NativeAdaptiveArcStorage(scratch, page)) {
			int[] others = new int[page], geometry = new int[page];
			float[] elevations = new float[page];
			for (int i = 0; i < page; i++) {
				others[i] = other(i);
				geometry[i] = geometry(i);
				elevations[i] = Float.intBitsToFloat(elevationBits(i));
			}
			assertTrue(arcs.append(0, others, geometry, elevations));
			int[] seeks = {page - 17, 32, page / 2 + 9, 97, 5 * page / 8 + 23};
			for (int edge : seeks) check(arcs, edge, 1);
			int block = arcs.readBlockEdges();
			long seekBytes = arcs.readBytes();
			assertEquals((8L + 12L * block) * seeks.length, seekBytes);
			assertTrue(4 * seekBytes < (8L + 12L * AdaptiveArcStorage.READ_BLOCK_EDGES) * seeks.length);
			long calls = arcs.readCalls();
			for (int edge = 0; edge < page; edge += block) check(arcs, edge, block);
			assertEquals((8L + 12L * block) * (page / block), arcs.readBytes() - seekBytes);
			assertTrue(arcs.readCalls() - calls < page / block / 2);
		}
	}

	private static int other(int edge) { return Integer.rotateLeft(edge * 0x9e3779b9, 11); }

	@Test
	void packedTransferAuthenticatesEveryRecordIncludingAnUnrequestedNeighbor(@TempDir Path dir) throws Exception {
		int page = 4 * AdaptiveArcStorage.READ_BLOCK_EDGES;
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("packed adaptive arc records"), ignored -> 32L << 30);
		try (var arcs = new NativeAdaptiveArcStorage(scratch, page)) {
			int[] others = new int[page], geometries = new int[page];
			float[] elevations = new float[page];
			for (int i = 0; i < page; i++) {
				others[i] = other(i);
				geometries[i] = geometry(i);
				elevations[i] = Float.intBitsToFloat(elevationBits(i));
			}
			assertTrue(arcs.append(0, others, geometries, elevations));
			int block = arcs.readBlockEdges(), first = 4 * block, count = 8 * block;
			byte[] packed = new byte[count * 12];
			arcs.readPacked(first, count, packed);
			assertEquals(1, arcs.readCalls());
			assertEquals((count / block) * (8L + 12L * block), arcs.readBytes());
			var words = ByteBuffer.wrap(packed);
			for (int edge = first; edge < first + count; edge++) {
				assertEquals(other(edge), words.getInt());
				assertEquals(geometry(edge), words.getInt());
				assertEquals(elevationBits(edge), words.getInt());
			}
			var field = NativeAdaptiveArcStorage.class.getDeclaredField("lease");
			field.setAccessible(true);
			var lease = (TerrainScratch.Lease) field.get(arcs);
			int victim = first + 6 * block + 7;
			long offset = (long) (victim / block) * (8 + 12 * block) + 4 + 12L * (victim % block) + 8;
			var bad = ByteBuffer.allocate(4).putInt(elevationBits(victim) ^ 1).flip();
			while (bad.hasRemaining()) offset += lease.file.write(bad, offset);
			assertEquals(Reason.UNCERTIFIED_CROSSING, assertThrows(Refusal.class, () -> arcs.readPacked(first, count, packed)).reason());
			assertEquals(Reason.UNCERTIFIED_CROSSING, assertThrows(Refusal.class, () -> arcs.readPacked(0, block, packed)).reason());
		}
	}

	private static int geometry(int edge) { return edge * 37 ^ 0xd52340fb; }
	private static int elevationBits(int edge) {
		return switch (edge & 3) {
			case 0 -> 0x80000000;
			case 1 -> 0x7fc02185;
			case 2 -> 0x00000007;
			default -> Float.floatToRawIntBits(-edge * 0.125f);
		};
	}

	private static void check(NativeAdaptiveArcStorage arcs, int first, int length) {
		int[] other = new int[length], geometry = new int[length];
		float[] elevation = new float[length];
		arcs.read(first, other, geometry, elevation);
		for (int i = 0; i < length; i++) {
			assertEquals(other(first + i), other[i]);
			assertEquals(geometry(first + i), geometry[i]);
			assertEquals(elevationBits(first + i), Float.floatToRawIntBits(elevation[i]));
		}
	}
}
