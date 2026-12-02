package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The shared account of flood workspaces: a workspace is admitted beside every other live one, nothing already allocated is
 * counted twice, a junior gives way to a senior and never the other way round, and a closed reservation is a release. The waits
 * are measured with the test's own clock: no test sleeps.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HeapReservationsTest {
	private static final long MIB = 1L << 20, SECOND = TimeUnit.SECONDS.toNanos(1);
	private static final HeapReservations.Snapshot NOTHING = HeapReservations.Snapshot.EMPTY;

	private static HeapReservations account() { return new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {})); }

	@Test
	void projectedLimitCountsMeasuredUseAndOnlyTheOutstandingPartOfLiveWorkspaces() {
		var free = new AtomicLong(1000 * MIB);
		var collections = new AtomicInteger();
		var reservations = new HeapReservations(new AdmissionCollector(System::nanoTime, collections::incrementAndGet),
			System::nanoTime, free.get(), free::get);
		try (var first = reservations.open(); var second = reservations.open()) {
			first.admitSolve(620 * MIB, 600 * MIB, 0, 20 * MIB, 1000 * MIB, NOTHING);
			free.set(550 * MIB);
			first.admitSolve(620 * MIB, 600 * MIB, 450 * MIB, 20 * MIB, 1000 * MIB, NOTHING);
			var baseline = reservations.snapshot();
			var refused = assertThrows(HeapReservations.Shortage.class,
				() -> second.admitSolve(220 * MIB, 200 * MIB, 0, 20 * MIB, free.get(), baseline));
			assertTrue(refused.othersInTheWay());
			assertEquals(0, second.bytes());
			second.admitSolve(200 * MIB, 180 * MIB, 0, 20 * MIB, free.get(), baseline);
			assertEquals(780 * MIB, reservations.reserved());
			assertEquals(450 * MIB, reservations.settled());
			assertFalse(reservations.underPressure());
			free.set(530 * MIB);
			assertTrue(reservations.underPressure(), "measured use plus both leases' pending bytes reaches exactly 80 percent");
			first.close();
			assertFalse(reservations.underPressure(), "the cancelled workspace no longer holds an outstanding claim");
		}
		assertEquals(0, reservations.live());
		assertEquals(0, collections.get(), "pressure status no more than samples heap use");
	}

	@Test
	void geometryGrowthRechecksTheProjectionAndSameSizeSettlesWithoutReadingHeap() {
		long initialFree = 1000 * MIB;
		var free = new AtomicLong(initialFree);
		var projectionReads = new AtomicInteger();
		var reservations = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime,
			initialFree, () -> {
				projectionReads.incrementAndGet();
				return free.get();
			});
		try (var geometry = reservations.open()) {
			geometry.admit(120 * MIB, 100 * MIB, initialFree, NOTHING);
			assertEquals(0, reservations.settled(), "the new workspace is not allocated yet");
			free.set(250 * MIB);
			geometry.admit(120 * MIB, 100 * MIB, initialFree, NOTHING);
			assertEquals(100 * MIB, reservations.settled());
			assertEquals(1, projectionReads.get(), "the existing reservation already covers the workspace");
			assertThrows(HeapReservations.Shortage.class, () -> geometry.admit(170 * MIB, 150 * MIB, initialFree, NOTHING));
			assertEquals(100 * MIB, geometry.bytes(), "a refused growth keeps the admitted workspace");
			assertEquals(2, projectionReads.get());
			free.set(300 * MIB);
			geometry.admit(170 * MIB, 150 * MIB, initialFree, NOTHING);
			assertEquals(150 * MIB, geometry.bytes());
			assertEquals(3, projectionReads.get(), "recovery is tested against the current projection");
		}
	}

	@Test
	void aSecondWorkspaceThatFitsOnlyAloneIsRefusedUntilTheFirstHasEnded() {
		var clock = new AtomicLong();
		var reads = new AtomicInteger();
		var closing = new AtomicReference<HeapReservations.Reservation>();
		// The clock is read once per turn of the wait: its third reading closes the reservation the waiter waits for.
		var reservations = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), () -> {
			if (reads.incrementAndGet() == 3 && closing.get() != null) closing.get().close();
			return clock.addAndGet(SECOND);
		});
		var first = reservations.open();
		var second = reservations.open();
		first.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING);
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> second.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING));
		assertTrue(shortage.othersInTheWay(), "alone it fits");
		assertEquals(600 * MIB, shortage.heldByOthers());
		assertEquals(0, second.bytes(), "a refused admission reserves nothing");
		assertFalse(reservations.awaitRoom(shortage, () -> false, 2 * SECOND), "the first still holds its workspace");
		// The first flood moves on to work with a smaller workspace; what it built is still live, so the second still waits.
		first.admit(100 * MIB, 50 * MIB, 1000 * MIB, NOTHING);
		assertFalse(reservations.awaitRoom(shortage, () -> false, 2 * SECOND), "the first has not ended");
		reads.set(0);
		closing.set(first);
		assertTrue(reservations.awaitRoom(shortage, () -> false, 3600 * SECOND), "the retry runs once the first has ended");
		second.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING);
		assertEquals(600 * MIB, reservations.reserved());
		assertEquals(600 * MIB, reservations.peakReserved(), "the two workspaces never were reserved together");
		second.close();
		assertEquals(0, reservations.reserved());
		assertEquals(0, reservations.live());
	}

	@Test
	void aRequestThatDoesNotFitAloneIsNotOthersInTheWay() {
		var reservations = account();
		var lone = reservations.open();
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> lone.admit(1100 * MIB, 1052 * MIB, 1000 * MIB, NOTHING));
		assertFalse(shortage.othersInTheWay());
		assertTrue(reservations.awaitRoom(shortage, () -> false, SECOND), "nobody to wait for");
		lone.close();
	}

	/** Review M2: what another flood had allocated before this lookup read free heap is inside that reading, and is not subtracted again. */
	@Test
	void whatWasAllocatedBeforeTheReadingIsNotCountedAgain() {
		var reservations = account();
		var flood = reservations.open();
		flood.admit(648 * MIB, 600 * MIB, 2000 * MIB, NOTHING);
		flood.admit(698 * MIB, 650 * MIB, 2000 * MIB, NOTHING);
		// A lookup begins now: its free-heap reading, 400 MiB, already lacks the 600 MiB the flood held before its latest step.
		var atReading = reservations.snapshot();
		var later = reservations.open();
		later.admit(300 * MIB, 252 * MIB, 400 * MIB, atReading);
		assertEquals(902 * MIB, reservations.reserved());
		// A lookup whose reading is older than both sees all of it as growth since.
		var earlier = reservations.open();
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> earlier.admit(300 * MIB, 252 * MIB, 400 * MIB, NOTHING));
		assertEquals(902 * MIB, shortage.heldByOthers(), "both workspaces count against the older reading");
	}

	/**
	 * A requirement over the lookup's reading is not refused outright when the reading lacks what another flood holds: without
	 * that flood it would fit, so it waits for it. Only a requirement that would not fit with every other flood gone names nobody.
	 */
	@Test
	void aRequirementThatFitsWithoutTheFloodInItsReadingWaitsForThatFlood() {
		var reservations = account();
		var flood = reservations.open();
		flood.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING);
		// The flood comes back with the same size: all of it is allocated.
		flood.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING);
		assertEquals(600 * MIB, reservations.settled());
		// A lookup begins now and reads the 400 MiB the flood left.
		var atReading = reservations.snapshot();
		var newcomer = reservations.open();
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> newcomer.admit(500 * MIB, 452 * MIB, 400 * MIB, atReading));
		assertTrue(shortage.othersInTheWay(), "it would fit the 1000 MiB the heap has without the flood");
		assertTrue(reservations.refusal(0, 500 * MIB, 400 * MIB, atReading).othersInTheWay(), "the same for a lookup that reserves nothing");
		assertFalse(reservations.refusal(0, 1100 * MIB, 400 * MIB, atReading).othersInTheWay(), "more than the heap has without the flood");
		assertFalse(reservations.refusal(0, 500 * MIB, 400 * MIB, NOTHING).othersInTheWay(), "a reading taken before the flood lacks nothing of it");
		flood.close();
		assertTrue(reservations.awaitRoom(shortage, () -> false, SECOND));
	}

	/**
	 * Review M2: an admitted flood is not discarded for its own growth when only younger floods are in its way. They are revoked
	 * while the senior still fits, before it needs their heap, and give way; the senior then grows into the room.
	 */
	@Test
	void aSeniorIsNotRefusedForItsJuniorsTheyGiveWayBeforeItNeedsTheirHeap() {
		var clock = new AtomicLong();
		var reservations = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), () -> clock.addAndGet(SECOND));
		var senior = reservations.open();
		var junior = reservations.open();
		senior.admit(148 * MIB, 100 * MIB, 1000 * MIB, NOTHING);
		junior.admit(348 * MIB, 300 * MIB, 1000 * MIB, NOTHING);
		assertNull(junior.revoked(), "both fit, and so do the senior's next steps");
		assertNull(senior.revoked());
		// The senior's growth fits beside the junior, but its next steps (three times its workspace) would not.
		senior.admit(448 * MIB, 400 * MIB, 1000 * MIB, NOTHING);
		assertEquals(700 * MIB, reservations.reserved(), "the senior grew beside its junior");
		var revoked = junior.revoked();
		assertNotNull(revoked, "the junior is asked to give way before the senior needs its heap");
		assertTrue(revoked.othersInTheWay());
		assertNull(senior.revoked(), "a senior is never asked to give way to a junior");
		assertThrows(HeapReservations.Shortage.class, () -> junior.admit(448 * MIB, 400 * MIB, 1000 * MIB, NOTHING), "a revoked reservation does not grow");
		assertFalse(reservations.awaitRoom(revoked, () -> false, 3 * SECOND), "the junior's retry waits for the senior to end");
		// The junior unwinds: it reports an empty workspace, and the senior has the room.
		junior.admit(0, 0, 1000 * MIB, NOTHING);
		assertNull(junior.revoked(), "it has given way");
		senior.admit(948 * MIB, 900 * MIB, 1000 * MIB, NOTHING);
		assertEquals(900 * MIB, reservations.reserved());
		senior.close();
		assertTrue(reservations.awaitRoom(revoked, () -> false, 3 * SECOND));
		junior.close();
	}

	@Test
	void aJuniorGivesWayToASeniorAndNeverRevokesIt() {
		var reservations = account();
		var senior = reservations.open();
		var junior = reservations.open();
		senior.admit(148 * MIB, 100 * MIB, 1000 * MIB, NOTHING);
		junior.admit(348 * MIB, 300 * MIB, 1000 * MIB, NOTHING);
		// The junior's own next steps would not fit beside the senior: that revokes nobody.
		junior.admit(748 * MIB, 700 * MIB, 1000 * MIB, NOTHING);
		assertNull(senior.revoked(), "the senior keeps what it holds");
		assertNull(junior.revoked());
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> junior.admit(948 * MIB, 900 * MIB, 1000 * MIB, NOTHING));
		assertTrue(shortage.othersInTheWay(), "refused for the senior's workspace");
		assertEquals(100 * MIB, shortage.heldByOthers());
		assertEquals(700 * MIB, junior.bytes(), "a refused growth keeps the old size");
		senior.close();
		junior.admit(948 * MIB, 900 * MIB, 1000 * MIB, NOTHING);
		junior.close();
	}

	/**
	 * Review 2, minor 2: a refusal carries the place of the lookup it refused, and the retry that takes it back is senior to
	 * every lookup that began after the refused one, so a third flood that began meanwhile gives way to the retry, not the
	 * other way round.
	 */
	@Test
	void aRetryKeepsThePlaceOfTheLookupThatWasRefused() {
		var reservations = account();
		var first = reservations.open();
		long refusedStamp = reservations.stamp();
		var refused = reservations.open(refusedStamp);
		first.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING);
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> refused.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING));
		assertEquals(refusedStamp, shortage.seniority(), "the refusal names the place of the lookup it refused");
		assertEquals(17, reservations.refusal(17, 1100 * MIB, 400 * MIB, NOTHING).seniority(), "a lookup without a reservation keeps its place too");
		refused.close();
		// A third lookup begins while the refused one waits for the first to end.
		var third = reservations.open();
		third.admit(348 * MIB, 300 * MIB, 1000 * MIB, NOTHING);
		first.close();
		var retry = reservations.open(shortage.seniority());
		long thirdStamp = reservations.ranks().get(0);
		assertEquals(java.util.List.of(thirdStamp, refusedStamp), reservations.ranks());
		assertTrue(thirdStamp > refusedStamp, "the third began after the refused lookup");
		// The retry grows beside the third, and its next steps would not fit beside it: the third, the younger, is asked to give way.
		retry.admit(448 * MIB, 400 * MIB, 1000 * MIB, NOTHING);
		var gaveWay = third.revoked();
		assertNotNull(gaveWay, "the lookup that began after the refused one did not give way to its retry");
		assertTrue(gaveWay.othersInTheWay());
		assertEquals(thirdStamp, gaveWay.seniority(), "the third keeps its own place for its retry");
		assertNull(retry.revoked(), "the retry gave way to a lookup that began after the one refused");
		retry.close();
		third.close();
	}

	/** Reviewer mutant R09: the wait for room ends at once when the source closes (cancelled) or the thread is interrupted. */
	@Test
	void theWaitForRoomEndsOnCancelAndOnInterrupt() {
		var clock = new AtomicLong();
		var reads = new AtomicInteger();
		var reservations = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), () -> {
			reads.incrementAndGet();
			return clock.addAndGet(SECOND);
		});
		var holder = reservations.open();
		holder.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING);
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> reservations.open().admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING));
		assertFalse(reservations.awaitRoom(shortage, () -> true, 20 * SECOND), "cancelled");
		assertTrue(reads.get() <= 2, "it did not wait out its bound: " + reads.get() + " clock readings");
		reads.set(0);
		Thread.currentThread().interrupt();
		try {
			assertFalse(reservations.awaitRoom(shortage, () -> false, 20 * SECOND), "interrupted");
			assertTrue(Thread.currentThread().isInterrupted(), "the interrupt is kept for the caller");
		} finally {
			Thread.interrupted();
		}
		assertTrue(reads.get() <= 2, "it did not wait out its bound: " + reads.get() + " clock readings");
		holder.close();
	}

	@Test
	void theWaitForRoomEndsAtItsBound() {
		var clock = new AtomicLong();
		var reads = new AtomicInteger();
		var reservations = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), () -> {
			reads.incrementAndGet();
			return clock.addAndGet(SECOND);
		});
		var holder = reservations.open();
		holder.admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING);
		var shortage = assertThrows(HeapReservations.Shortage.class, () -> reservations.open().admit(648 * MIB, 600 * MIB, 1000 * MIB, NOTHING));
		assertFalse(reservations.awaitRoom(shortage, () -> false, 5 * SECOND));
		assertTrue(reads.get() >= 5 && reads.get() <= 7, "five seconds of the clock: " + reads.get() + " readings");
		holder.close();
	}

	@Test
	void aReservationShrinksWithoutRefusalAndItsPeakIsTheRelease() {
		var clock = new AtomicLong(5L);
		var heap = new AtomicLong(10 * MIB);
		var afterCollection = new AtomicLong(10 * MIB);
		var collector = new AdmissionCollector(clock::get, () -> heap.set(afterCollection.get()));
		var reservations = new HeapReservations(collector);
		var other = reservations.open();
		var shrinking = reservations.open();
		shrinking.admit(548 * MIB, 500 * MIB, 1000 * MIB, NOTHING);
		other.admit(498 * MIB, 450 * MIB, 1000 * MIB, NOTHING);
		// The flood stopped for an older one: its workspace goes back even though the heap is now short.
		shrinking.admit(48 * MIB, 0, 10 * MIB, NOTHING);
		assertEquals(450 * MIB, reservations.reserved());
		other.close();
		// The collector's interval starts; the closed reservations then report their peaks.
		collector.reread(heap::get, 1);
		// That collection left 10 MiB: live data. Then the flood ends and its data is garbage.
		afterCollection.set(2000 * MIB);
		shrinking.close();
		clock.addAndGet(AdmissionCollector.FLOOR_NANOS);
		assertEquals(2000 * MIB, collector.reread(heap::get, 1000 * MIB), "the closed flood's 500 MiB peak is a large release");
		assertEquals(2, collector.collections());
	}

	/**
	 * Review M2: a lookup that only waits, or works within its scope's allowance, reports a workspace of a few kilobytes (the
	 * shared topology grows a little between two readings). Under one mebibyte that is no workspace: nothing is reserved.
	 */
	@Test
	void aWorkspaceUnderAMebibyteIsNotReserved() {
		var reservations = account();
		var lookup = reservations.open();
		lookup.admit(48 * MIB + 300_000, MIB - 1, 1000 * MIB, NOTHING);
		assertEquals(0, lookup.bytes());
		assertEquals(0, reservations.reserved());
		assertEquals(0, reservations.peakReserved());
		lookup.admit(49 * MIB, MIB, 1000 * MIB, NOTHING);
		assertEquals(MIB, reservations.reserved(), "a mebibyte is a workspace");
		// The flood stopped for another one and now only waits: what is left of its workspace is noise.
		lookup.admit(48 * MIB + 10_000, 10_000, 1000 * MIB, NOTHING);
		assertEquals(0, reservations.reserved());
		// A heap that holds another flood entirely is no obstacle to a lookup without a workspace.
		var flood = reservations.open();
		flood.admit(1000 * MIB, 952 * MIB, 1000 * MIB, NOTHING);
		lookup.admit(48 * MIB + 10_000, 10_000, 1000 * MIB, NOTHING);
		assertEquals(952 * MIB, reservations.reserved());
	}
}
