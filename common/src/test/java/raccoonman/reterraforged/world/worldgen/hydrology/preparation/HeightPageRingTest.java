package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

class HeightPageRingTest {
	private static TerrainScratch.Lease lease(Path dir, long limit) throws IOException {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("height-ring"), ignored -> 32L << 30);
		var lease = scratch.openHeightRing(limit, limit);
		assertNotNull(lease);
		return lease;
	}

	/** One page the way the pool sends it: into memory, then into the file. */
	private static boolean put(HeightPageRing ring, long key, long generation, boolean used, int[] bits, long[] valid)
			throws IOException {
		boolean taken = ring.put(key, generation, used, bits, valid);
		ring.flush();
		return taken;
	}

	/** One page the way the pool gets it from the file. The signed generation, 0 for a miss. */
	private static long take(HeightPageRing ring, long key, int[] bits, long[] valid) {
		var saved = ring.take(key);
		if (saved == null) return 0;
		try {
			if (ring.read(saved, bits, valid)) return saved.generation();
			ring.lost();
		} catch (IOException failure) {
			ring.lost();
			ring.disable(failure);
		}
		return 0;
	}

	@ParameterizedTest
	@ValueSource(ints = {96, 97})
	void formatBoundaryPreservesRawWordsAndTransfersOnlyOnce(int count, @TempDir Path dir) throws IOException {
		int[] bits = new int[1024], out = new int[1024];
		long[] valid = new long[16], mask = new long[16];
		Arrays.fill(mask, -1L);
		for (int i = 0; i < count; i++) {
			int column = (1023 + 257 * i) & 1023;
			valid[column >>> 6] |= 1L << (column & 63);
			bits[column] = i == 0 ? 0x80000000 : 0x7fc00000 + i;
		}
		boolean used = count == 97;
		int bytes = used ? 4352 : 544;
		long key = used ? Long.MIN_VALUE : 0;
		var lease = lease(dir, 4352);
		var ring = new HeightPageRing(lease, 100);
		try (ring) {
			assertEquals(4352, ring.reservedBytes());
			assertEquals(HeightPageRing.capacityBytes(4352, 8), ring.retainedBytes());
			assertTrue(put(ring, key, Long.MAX_VALUE, used, bits, valid));
			assertEquals(bytes, lease.file.size());
			assertEquals(bytes, ring.writtenBytes());
			assertEquals(used ? -Long.MAX_VALUE : Long.MAX_VALUE, take(ring, key, out, mask));
			assertArrayEquals(valid, mask);
			assertArrayEquals(bits, out);
			assertEquals(0, take(ring, key, out, mask));
			assertEquals(bytes, ring.readBytes());
			assertEquals(0, ring.livePages());
			assertEquals(0, ring.invalidatedPages());
		}
		assertFalse(lease.file.isOpen());
		assertEquals(0, ring.retainedBytes());
		assertEquals(0, ring.reservedBytes());
		assertEquals(bytes, ring.highWater());
	}

	@Test
	void mixedWrapsSkipTheTailAndRetireOnlyOverwrittenGenerations(@TempDir Path dir) throws IOException {
		int[] bits = new int[1024];
		long[] sparse = new long[16], dense = new long[16];
		sparse[0] = 1;
		Arrays.fill(dense, -1L);
		var scans = new AtomicInteger();
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("wrap"), ignored -> {
			scans.incrementAndGet();
			return 32L << 30;
		});
		var lease = scratch.openHeightRing(10 * 544 + 17, 10 * 544 + 17);
		assertNotNull(lease);
		try (var ring = new HeightPageRing(lease, 10)) {
			for (int i = 0; i < 3; i++) assertTrue(put(ring, i, i + 1, i == 1, bits, sparse));
			assertTrue(put(ring, -1, 4, true, bits, dense));
			assertEquals(4352, lease.file.size());
			assertEquals(1, ring.wraps());
			assertEquals(3, ring.retiredPages());
			for (int i = 0; i < 3; i++) assertEquals(0, take(ring, i, bits, sparse));
			for (int i = 0; i < 3; i++) assertTrue(put(ring, i, i + 5, false, bits, sparse));
			assertEquals(2, ring.wraps());
			assertEquals(5440, ring.highWater());
			assertEquals(4352 + 6 * 544, ring.writtenBytes());
			assertEquals(2, scans.get(), "one reservation and one growth admission");
			assertEquals(0, take(ring, -1, bits, sparse));
			assertEquals(4, ring.retiredPages());
			assertEquals(2, ring.evictedBeforeUse());
			assertEquals(0, ring.invalidatedPages());
			for (int i = 0; i < 3; i++) assertEquals(i + 5, take(ring, i, bits, sparse));
		}
	}

	@Test
	void reusesDirectoryHolesAndSeparatesReplacementFromCapacity(@TempDir Path dir) throws IOException {
		int[] bits = new int[1024];
		long[] valid = new long[16];
		valid[15] = Long.MIN_VALUE;
		var ring = new HeightPageRing(lease(dir, 8 * 544), 2);
		try (ring) {
			assertTrue(put(ring, 0, 1, false, bits, valid));
			assertTrue(put(ring, Long.MIN_VALUE, 2, true, bits, valid));
			assertEquals(1, take(ring, 0, bits, valid));
			assertTrue(put(ring, 0, 3, false, bits, valid));
			assertEquals(0, ring.retiredPages());
			assertTrue(put(ring, 1, 4, false, bits, valid));
			assertEquals(0, take(ring, Long.MIN_VALUE, bits, valid));
			assertTrue(put(ring, 0, 5, true, bits, valid));
			assertTrue(put(ring, 2, 6, false, bits, valid));
			assertEquals(0, take(ring, 1, bits, valid));
			assertEquals(-5, take(ring, 0, bits, valid));
			assertEquals(1, ring.livePages());
		}
		assertEquals(2, ring.retiredPages());
		assertEquals(1, ring.evictedBeforeUse());
		assertEquals(1, ring.invalidatedPages());
	}

	@Test
	void aTrimmedDirectoryKeepsItsOrderAndGrowsAgain(@TempDir Path dir) throws IOException {
		int[] bits = new int[1024];
		long[] valid = new long[16];
		valid[0] = 1;
		try (var ring = new HeightPageRing(lease(dir, 64 * 544), 64)) {
			for (int key = 0; key < 10; key++) assertTrue(put(ring, key, key + 1, false, bits, valid));
			assertEquals(4, take(ring, 3, bits, valid));
			long whole = ring.retainedBytes();
			ring.trim();
			assertTrue(ring.retainedBytes() < whole);
			for (int key = 10; key < 71; key++) assertTrue(put(ring, key, key + 1, false, bits, valid));
			assertEquals(whole, ring.retainedBytes());
			assertEquals(6, ring.retiredPages(), "the oldest pages make room, not the hole of page 3");
			assertEquals(0, take(ring, 6, bits, valid));
			for (int key = 7; key < 71; key++) assertEquals(key + 1, take(ring, key, bits, valid));
			assertEquals(0, ring.livePages());
		}
	}

	@Test
	void rejectsStaleHeadersAndDamagedMasksOrPayloadsBeforePublishing(@TempDir Path dir) throws IOException {
		int[] bits = new int[1024], out = new int[1024];
		long[] valid = new long[16], mask = new long[16];
		bits[0] = 99;
		valid[0] = 1;
		var lease = lease(dir, 544);
		try (var ring = new HeightPageRing(lease, 1)) {
			for (int offset : new int[] {0, 8, 16, 24, 32, 160}) {
				assertTrue(put(ring, 0, 7, false, bits, valid));
				var b = ByteBuffer.allocate(1);
				assertEquals(1, lease.file.read(b, offset));
				b.put(0, (byte) (b.get(0) ^ 2));
				assertEquals(1, lease.file.write(b.flip(), offset));
				assertEquals(0, take(ring, 0, out, mask));
				assertEquals(0, mask[0]);
				assertEquals(0, out[0]);
			}
			assertEquals(6, ring.invalidatedPages());
			assertEquals(0, ring.retiredPages());
			assertEquals(0, ring.evictedBeforeUse());
		}
	}

	@Test
	void shortReadDisablesLeaseAndInvalidatesDetachedAndRemainingPages(@TempDir Path dir) throws IOException {
		int[] bits = new int[1024];
		long[] valid = new long[16];
		valid[0] = 1;
		var lease = lease(dir, 1088);
		try (var ring = new HeightPageRing(lease, 2)) {
			assertTrue(put(ring, 0, 1, false, bits, valid));
			assertTrue(put(ring, 1, 2, true, bits, valid));
			lease.file.truncate(543);
			assertEquals(0, take(ring, 0, bits, valid));
			assertEquals(543, ring.readBytes());
			assertEquals(2, ring.invalidatedPages());
			assertEquals(0, ring.retiredPages());
			assertEquals(0, ring.reservedBytes());
			assertFalse(lease.file.isOpen());
		}
	}

	@Test
	void cancelledGrowthIsNotAnOptionalMiss(@TempDir Path dir) throws IOException {
		var scans = new AtomicInteger();
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("cancel"), ignored -> {
			if (scans.incrementAndGet() > 1) throw new CancellationException();
			return 32L << 30;
		});
		var lease = scratch.openHeightRing(544, 544);
		assertNotNull(lease);
		try (var ring = new HeightPageRing(lease, 1)) {
			long[] valid = new long[16];
			valid[0] = 1;
			assertThrows(CancellationException.class, () -> put(ring, 0, 1, false, new int[1024], valid));
			assertFalse(lease.file.isOpen());
			assertEquals(0, ring.writtenBytes());
			assertEquals(0, ring.livePages());
		}
	}

	@Test
	void aPageStaysReadableInMemoryUntilItsBlockIsNeeded(@TempDir Path dir) throws IOException {
		int[] bits = new int[1024], out = new int[1024];
		long[] valid = new long[16], mask = new long[16];
		Arrays.fill(valid, -1L);
		try (var ring = new HeightPageRing(lease(dir, 64 * 4352), 64)) {
			ring.hold(8); // four blocks of two pages
			for (int key = 0; key < 9; key++) {
				Arrays.fill(bits, 100 + key);
				assertTrue(ring.put(key, key + 1, key == 2, bits, valid));
				ring.flush();
				assertEquals((key + 1) / 2 * 2 * 4352, ring.writtenBytes(), "only full blocks");
			}
			// The ninth page took the block of the first two. Page 2 is in the file and in memory, page 8 only in memory.
			for (int key : new int[] {2, 8}) {
				var saved = ring.take(key);
				assertEquals(key == 2 ? -3 : 9, saved.generation());
				assertTrue(ring.copy(saved, out, mask));
				Arrays.fill(bits, 100 + key);
				assertArrayEquals(bits, out);
				assertArrayEquals(valid, mask);
				assertNull(ring.take(key));
			}
			assertEquals(0, ring.readBytes());
			var first = ring.take(0);
			assertFalse(ring.copy(first, out, mask));
			assertTrue(ring.read(first, out, mask));
			Arrays.fill(bits, 100);
			assertArrayEquals(bits, out);

			assertTrue(ring.put(9, 10, false, bits, valid));
			assertTrue(ring.put(10, 11, false, bits, valid));
			assertTrue(ring.finish(), "the half block too");
			assertEquals(11 * 4352, ring.writtenBytes());
			assertFalse(ring.put(11, 12, false, bits, valid), "no memory for further pages");
			assertEquals(11, take(ring, 10, out, mask));
			assertArrayEquals(bits, out);
		}
	}

	@Test
	void aBlockEndsWithTheRing(@TempDir Path dir) throws IOException {
		int[] bits = new int[1024], out = new int[1024];
		long[] valid = new long[16], mask = new long[16];
		Arrays.fill(valid, -1L);
		var lease = lease(dir, 3 * 4352);
		try (var ring = new HeightPageRing(lease, 8)) {
			ring.hold(8); // four blocks of two pages, the second one is half full at the end of the ring
			for (int key = 0; key < 4; key++) {
				Arrays.fill(bits, 100 + key);
				assertTrue(ring.put(key, key + 1, false, bits, valid));
			}
			assertTrue(ring.finish());
			assertEquals(lease.limit, lease.file.size(), "not a byte more than granted");
			assertEquals(4, take(ring, 3, out, mask), "page 3 has the place of page 0");
			assertArrayEquals(bits, out);
		}
	}

	@Test
	void aTakenPageIsAMissOnceYoungerOnesAreInItsPlace(@TempDir Path dir) throws IOException {
		int[] bits = new int[1024], out = new int[1024];
		long[] valid = new long[16], mask = new long[16];
		Arrays.fill(valid, -1L);
		try (var ring = new HeightPageRing(lease(dir, 2 * 4352), 8)) {
			for (int key = 0; key < 2; key++) {
				Arrays.fill(bits, 100 + key);
				assertTrue(put(ring, key, key + 1, false, bits, valid));
			}
			// Page 2 has the place of page 0, page 3 the one of page 1. Neither is in the file yet when page 0 is read.
			var first = ring.take(0);
			var second = ring.take(1);
			Arrays.fill(bits, 102);
			assertTrue(ring.put(2, 3, false, bits, valid));
			assertTrue(ring.read(first, out, mask));
			assertEquals(100, out[1023]);
			ring.flush();
			assertTrue(put(ring, 3, 4, false, bits, valid));
			Arrays.fill(out, 7);
			Arrays.fill(mask, 7);
			assertFalse(ring.read(second, out, mask));
			for (int word : out) assertEquals(7, word);
			for (long word : mask) assertEquals(7, word);
			assertEquals(4352, ring.readBytes(), "the place is known to be taken without reading it");
			assertEquals(0, ring.retiredPages());
			assertEquals(3, take(ring, 2, out, mask));
			assertArrayEquals(bits, out);
		}
	}
}
