package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

class TerrainScratchTest {
	private static final long GIB = 1L << 30;

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void closeRemovesOnlyItsPartialAttemptWhileAccountIsBusy(boolean local, @TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("partial"), ignored -> 32 * GIB);
		Path root = dir.resolve("cache/reterraforged/hydrology-scratch");
		try (var peer = scratch.open(17, true); var lease = scratch.openExact(29)) {
			assertNotNull(peer);
			assertNotNull(lease);
			lease.file.write(ByteBuffer.wrap(new byte[]{1}));
			Path partial = attempt(root, "s"), retained = attempt(root, "p");
			Path unrelated = Files.write(root.resolve("other.frames"), new byte[]{2});
			if (local) {
				var field = TerrainScratch.class.getDeclaredField("LOCAL_ACCOUNT");
				field.setAccessible(true);
				var lock = (ReentrantLock) field.get(null);
				assertTrue(lock.tryLock());
				try {
					var close = new FutureTask<Void>(() -> { lease.close(); return null; });
					Thread.startVirtualThread(close);
					close.get(5, TimeUnit.SECONDS);
					assertFalse(Files.exists(partial));
				} finally {
					lock.unlock();
				}
			} else {
				try (var account = FileChannel.open(root.resolve("account.lock"), StandardOpenOption.WRITE);
				     var guard = account.tryLock()) {
					assertNotNull(guard);
					lease.close();
					assertFalse(Files.exists(partial));
					assertTrue(guard.isValid());
				}
			}
			assertFalse(lease.file.isOpen());
			assertTrue(Files.exists(retained));
			assertTrue(peer.file.isOpen());
			assertEquals(2, Files.readAllBytes(unrelated)[0]);
			Files.write(partial, new byte[]{3});
			lease.close();
			assertEquals(3, Files.readAllBytes(partial)[0]);
		}
	}

	@Test
	void closePreservesAReplacementAtTheSamePath(@TempDir Path dir) throws IOException {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("replacement"), ignored -> 32 * GIB);
		Path root = dir.resolve("cache/reterraforged/hydrology-scratch");
		try (var lease = scratch.openExact(29)) {
			assertNotNull(lease);
			Path partial = attempt(root, "s");
			// An interrupted channel may already be closed when the island unwinds.
			lease.file.close();
			Files.move(partial, dir.resolve("original"));
			Files.write(partial, new byte[]{4});
			Files.setAttribute(partial, "basic:creationTime", java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L));
			lease.close();
			assertEquals(4, Files.readAllBytes(partial)[0]);
		}
	}

	static Path attempt(Path root, String kind) throws IOException {
		try (var files = Files.newDirectoryStream(root, "rtf-frame-v1-*-" + kind + ".frames")) {
			var attempts = files.iterator();
			Path file = attempts.next();
			assertFalse(attempts.hasNext());
			return file;
		}
	}

	@Test
	void refusesReservationsThatBreachTheFreeSpaceFloorOrQuarterLimit(@TempDir Path dir) throws IOException {
		var free = new AtomicLong(9 * GIB);
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("one"), ignored -> free.get());
		assertNull(scratch.open(GIB + 1, true), "reserve must leave eight GiB usable");
		free.set(11 * GIB);
		assertNull(scratch.open(3 * GIB, true), "new reserve may use at most a quarter of usable bytes");
		free.set(12 * GIB);
		assertNull(scratch.open(3 * GIB + 1, true), "island file cap applies before opening");
		try (var lease = scratch.open(3 * GIB, true)) {
			assertNotNull(lease);
			assertTrue(lease.canWrite(3 * GIB));
			free.set(11 * GIB - 1);
			assertFalse(lease.canWrite(3 * GIB), "recheck the free-space floor before writing");
		}
	}

	@Test
	void freeFloorChargesWrittenBytesAndOutstandingReservationsOnce(@TempDir Path dir) throws IOException {
		var free = new AtomicLong(32 * GIB);
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("floor"), ignored -> free.get());
		try (var height = scratch.open(257, true)) {
			assertNotNull(height);
			height.file.write(ByteBuffer.wrap(new byte[]{1}));
			long request = 8193;
			free.set(8 * GIB + 257 + request - 1);
			assertOnDemand(NativePublicationSurvey.MaterialReservation.reserve(scratch, request));
			free.incrementAndGet();
			try (var exact = scratch.openExact(request)) {
				assertNotNull(exact);
				assertEquals(request, exact.limit);
				assertTrue(exact.canWrite(request));
				assertFalse(exact.canWrite(request + 1));
				free.decrementAndGet();
				assertFalse(exact.canWrite(request));
			}
		}
	}

	@Test
	void exactDemandHonoursTheQuarterAndIslandLimits(@TempDir Path dir) throws IOException {
		var free = new AtomicLong(12 * GIB - 1);
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("quarter"), ignored -> free.get());
		try (var shortByOne = scratch.openExact(3 * GIB)) {
			assertNull(shortByOne);
		}
		free.incrementAndGet();
		try (var full = scratch.openExact(3 * GIB)) {
			assertNotNull(full);
			assertEquals(3 * GIB, full.limit);
		}
		free.set(32 * GIB);
		assertNull(scratch.openExact(0));
		assertNull(scratch.openExact(3 * GIB + 1));
	}

	@Test
	void fullRootStillAdmitsBothIslandSegmentsAndReturnsTheirCapacity(@TempDir Path dir) throws IOException {
		var one = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("first"), ignored -> 48 * GIB);
		var two = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("second"), ignored -> 48 * GIB);
		try (var heights = one.open(3 * GIB, true); var arcs = one.open(1, false)) {
			assertNotNull(heights);
			assertEquals(GIB, arcs.limit);
			assertNull(two.open(1, false));
			try (var epochs = new EpochWorkspace(one, 9_604_161, budget -> {}, () -> {}, bytes -> {})) {
				epochs.bind(870_174);
				assertEquals(2_053_570_560L, epochs.saddleReservation());
				try (var table = NativePublicationSurvey.MaterialReservation.reserve(one, 1_479_109_463L)) {
					assertNotNull(table);
					assertEquals(1_479_109_463L, table.chargedBytes());
					assertNull(two.openExact(3 * GIB));
				}
			}
			try (var first = two.openExact(3 * GIB); var second = one.openExact(3 * GIB)) {
				assertNotNull(first);
				assertNotNull(second);
				first.file.write(ByteBuffer.wrap(new byte[]{42}));
				assertNull(two.openExact(1));
				assertNull(one.open(1, false));
			}
		}
	}

	@Test
	void sharedQuarterIncludesPendingSegmentsAndFailedRechecksReleaseThem(@TempDir Path dir) throws IOException {
		var usable = new AtomicLong(32 * GIB);
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("shared"), ignored -> usable.get());
		try (var height = scratch.open(3 * GIB, true); var segment = scratch.openExact(2 * GIB)) {
			assertNotNull(height);
			assertNotNull(segment);
			segment.file.write(ByteBuffer.wrap(new byte[]{2}));
			usable.set(24 * GIB - 1);
			assertOnDemand(NativePublicationSurvey.MaterialReservation.reserve(scratch, GIB));
			assertNull(scratch.open(GIB, false));
			usable.incrementAndGet();
			var failing = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("peer"), ignored -> usable.getAndDecrement());
			assertNull(NativePublicationSurvey.MaterialReservation.reserve(failing, GIB));
			usable.set(24 * GIB);
			try (var retry = NativePublicationSurvey.MaterialReservation.reserve(scratch, GIB)) {
				assertNotNull(retry);
				usable.decrementAndGet();
				assertFalse(segment.canWrite(1));
			}
		}
	}

	private static void assertOnDemand(NativePublicationSurvey.MaterialReservation segment) throws IOException {
		try (var held = segment) {
			assertNull(held);
			var peak = new IslandPeak();
			peak.phase(IslandPeak.Phase.PUBLISH, GIB);
			peak.remaining(IslandPeak.Phase.PUBLISH, false, held != null);
			var account = new HeapReservations(AdmissionCollector.shared());
			try (var lease = account.open()) {
				var decision = lease.bind(new HeapReservations.Handoff(GIB, GIB, 0), peak.upper(),
					4 * GIB, account.snapshot(), false, peak.upper() >= GIB);
				assertFalse(decision.refused());
				assertFalse(decision.guaranteed());
			}
		}
	}

	@Test
	void twoWorldsShareDiskAndOnlyOneCanPrefill(@TempDir Path dir) throws IOException {
		var one = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("one"), ignored -> 32 * GIB);
		var two = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("two"), ignored -> 32 * GIB);
		try (var first = one.open(3 * GIB, true)) {
			assertNotNull(first);
			assertNull(two.open(1, true), "even a small prefill yields to the current owner");
			assertNull(two.open(GIB + 1, false));
			try (var demand = two.open(GIB, false)) {
				assertNotNull(demand);
				assertEquals(GIB, demand.limit, "demand uses only the unreserved root budget");
				assertNull(one.open(1, false), "live reservations consume the cap");
			}
		}
		try (var again = two.open(3 * GIB, true)) {
			assertNotNull(again, "the previous owner released the lease");
		}
	}

	@Test
	void reclaimsOnlyARecognizedUnlockedAttempt(@TempDir Path dir) throws IOException {
		var world = ArtifactFingerprint.hashUtf8("stale-world");
		var scratch = new TerrainScratch(dir, world, ignored -> 32 * GIB);
		Path root = Files.createDirectories(dir.resolve("cache/reterraforged/hydrology-scratch"));
		Path stale = root.resolve("rtf-frame-v1-" + world + "-" + "0".repeat(32) + "-" + (3 * GIB) + "-p.frames");
		Files.write(stale, new byte[] {1});
		Path unrelated = Files.write(root.resolve("retained.frames"), new byte[] {2});
		try (var replacement = scratch.open(3 * GIB, true)) {
			assertNotNull(replacement);
			assertFalse(Files.exists(stale), "a crash releases the file lock and permits reclaim");
			assertTrue(Files.isRegularFile(unrelated));
		}
	}
}
