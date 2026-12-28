package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;

/**
 * The shared account of flood workspaces: a workspace is admitted beside every other live one, nothing already allocated is
 * counted twice, a junior gives way to a senior and never the other way round, and a closed reservation is a release. The waits
 * are measured with the test's own clock: no test sleeps.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HeapReservationsTest {
	private static final long MIB = 1L << 20, SECOND = TimeUnit.SECONDS.toNanos(1);
	private static final HeapReservations.Snapshot NOTHING = HeapReservations.Snapshot.EMPTY;

	private static HeapReservations account() { return new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {})); }

	@Test
	void onlyALiveDeficitWithinOneFifthOfTheRequestCanTriggerFinalCollection() {
		long max = 8L << 30, required = 500 * MIB + 3;
		long boundary = 400 * MIB + 3;
		var free = new AtomicLong(Origin.OTHER.headroom(max) + boundary);
		var ledger = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), () -> 0, max, free::get);
		try (var owner = ledger.open()) {
			Runnable request = () -> owner.admitSolve(required, required, 0, 0, max, NOTHING);
			var atLimit = assertThrows(HeapReservations.Shortage.class, request::run);
			assertEquals(boundary, atLimit.available());
			assertTrue(owner.nearMiss(atLimit));
			free.decrementAndGet();
			assertFalse(owner.nearMiss(assertThrows(HeapReservations.Shortage.class, request::run)));
			assertFalse(owner.nearMiss(owner.refusal(required, required - 1, NOTHING)), "fixed budget");
			assertEquals(0, ledger.reserved());
		}
	}

	@Test
	void idleOwnerSeesItsActualReferenceArrayUntilIndexRetirement() {
		var vm = java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
		int width = Boolean.parseBoolean(vm.getVMOption("UseCompressedOops").getValue()) ? 4 : 8;
		long max = 8L << 30, bytes = 8 * MIB;
		var free = new AtomicLong(max);
		var heap = new HeapReservations(new AdmissionCollector(() -> 0L, () -> {}), () -> 0L, max, free::get);
		try (var owner = heap.open()) {
			owner.admitSolve(bytes, bytes, 0, 0, max, NOTHING, 0, 0, true, 0,
				new raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.IndexCost(bytes, 0));
			var routes = new Object[65536];
			owner.liveWorkspace(true, new int[16], (Object) routes);
			free.set(Origin.OTHER.headroom(max) + bytes - 64 - routes.length * (long) width);
			assertTrue(heap.underPressureFor(Thread.currentThread()));
			free.incrementAndGet();
			assertFalse(heap.underPressureFor(Thread.currentThread()));
			assertTrue(heap.underPressure());
			owner.liveWorkspace(true, null);
			assertFalse(heap.underPressureFor(Thread.currentThread()));
		}
	}

	@Test
	void geometryIsNotChargedTwiceOrBorrowedToGuaranteeTheFuture() {
		long max = 8L << 30;
		long headroom = Origin.EDITOR.headroom(max);
		var free = new AtomicLong(headroom + 2968 * MIB);
		var account = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), () -> 0, max, free::get);
		try (var owner = account.open(Origin.EDITOR)) {
			var first = new HeapReservations.Handoff(5000 * MIB, 2936 * MIB, 2000 * MIB);
			var decision = owner.bind(first, 6600 * MIB, 5800 * MIB, NOTHING, false, true);
			assertFalse(decision.refused());
			assertFalse(decision.guaranteed());
			assertEquals(4968 * MIB, decision.reading().available());
			assertFalse(owner.bind(first, 5000 * MIB, 5800 * MIB, NOTHING, false, true).guaranteed());
			assertTrue(owner.bind(first, 6600 * MIB, 5000 * MIB - 1, NOTHING, false, true).refused());
			free.set(headroom + 2936 * MIB - 1);
			assertTrue(owner.bind(first, 6600 * MIB, 5800 * MIB, NOTHING, false, true).refused());
			free.set(headroom + 4600 * MIB);
			assertFalse(owner.bind(first, 6600 * MIB + 1, 6800 * MIB, NOTHING, false, true).guaranteed());
			assertTrue(owner.bind(first, 6600 * MIB, 6800 * MIB, NOTHING, false, true).guaranteed());
		}
	}

	@Test
	void liveRouteReferencesCreditOnlyThePhysicalSlotWidth() {
		assertEquals(4, HeapReservations.referenceBytes(true));
		assertEquals(8, HeapReservations.referenceBytes(false));
	}

	/** Between two admissions the account cannot tell what a solve has allocated from what the game has. */
	@Test
	void aMandatoryRequestBetweenTwoAdmissionsCountsAsPartOfTheFirst() {
		long max = 1000 * MIB;
		var free = new AtomicLong(900 * MIB);
		var account = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), () -> 0, max, free::get);
		try (var solve = account.open()) {
			// 900 MiB are free and 100 are held, so the whole workspace can have 800 MiB beside the reserve of 200.
			solve.admitSolve(600 * MIB, 600 * MIB, 100 * MIB, 0, max, NOTHING);
			free.set(500 * MIB);
			assertThrows(HeapReservations.Shortage.class, () -> solve.parts(201 * MIB, 0, 0, 0, max, NOTHING));
			assertThrows(HeapReservations.Shortage.class,
				() -> solve.withinRoom(() -> solve.parts(200 * MIB + 1, 0, 0, 0, max, NOTHING)));
			assertEquals(600 * MIB, account.reserved());
			solve.withinRoom(() -> solve.parts(200 * MIB, 0, 0, 0, max, NOTHING));
			assertEquals(800 * MIB, account.reserved());
			solve.parts(0, 0, 0, 0, max, NOTHING);

			// Now the solve names all of its 500 MiB, and the game has taken 150.
			free.set(350 * MIB);
			solve.admitSolve(650 * MIB, 650 * MIB, 100 * MIB, 0, max, NOTHING, 400 * MIB, 0);
			assertThrows(HeapReservations.Shortage.class, () -> solve.withinRoom(() -> solve.parts(1, 0, 0, 0, max, NOTHING)));

			// The game gives them back. The next strict request shows it.
			free.set(900 * MIB);
			solve.parts(MIB, 0, 0, 0, max, NOTHING);
			free.set(350 * MIB);
			assertThrows(HeapReservations.Shortage.class, () -> solve.parts(2 * MIB, 0, 0, 0, max, NOTHING), "strict without the mark");
			solve.withinRoom(() -> solve.parts(150 * MIB, 0, 0, 0, max, NOTHING));
			assertThrows(HeapReservations.Shortage.class, () -> solve.withinRoom(() -> solve.parts(150 * MIB + 1, 0, 0, 0, max, NOTHING)));
		}
	}

	@Test
	void theRoomThatASolveKeepsIsMissingForOthersOnly() {
		long max = 1000 * MIB;
		// The reserve is 200 MiB.
		var free = new AtomicLong(max);
		var account = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), () -> 0, max, free::get);
		try (var solve = account.open(); var other = account.open()) {
			solve.admitSolve(700 * MIB, 700 * MIB, 0, 0, max, NOTHING);
			solve.keep(true);
			solve.admitSolve(300 * MIB, 300 * MIB, 0, 0, max, NOTHING);
			assertEquals(700 * MIB, account.reserved());
			assertThrows(HeapReservations.Shortage.class, () -> other.admit(100 * MIB + (1 << 20), 100 * MIB + (1 << 20), max, NOTHING));
			other.admit(100 * MIB, 100 * MIB, max, NOTHING);

			// The game takes 300 MiB. Beside the other workspace 400 are left, too little for what is kept.
			free.set(700 * MIB);
			assertTrue(account.underPressure());
			assertFalse(account.underPressureFor(Thread.currentThread()));
			assertThrows(HeapReservations.Shortage.class, () -> solve.parts(100 * MIB + 1, 0, 0, 0, max, NOTHING));
			solve.parts(100 * MIB, 0, 0, 0, max, NOTHING);
			assertEquals(800 * MIB, account.reserved(), "a part has room in what is kept");
			assertThrows(HeapReservations.Shortage.class, () -> solve.admitSolve(301 * MIB, 301 * MIB, 0, 0, max, NOTHING));

			solve.keep(false);
			assertEquals(500 * MIB, account.reserved());
			free.set(max);
			other.admit(400 * MIB, 400 * MIB, max, NOTHING);
		}
	}

	@Test
	void whatASolveWasGrantedIsNoEvidenceAgainstItsNextStep() {
		long max = 1000 * MIB;
		var free = new AtomicLong(900 * MIB);
		var account = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), () -> 0, max, free::get);
		try (var solve = account.open()) {
			solve.admitSolve(600 * MIB, 600 * MIB, 100 * MIB, 0, max, NOTHING);
			record Case(long workspace, long free, int rounds, MemoryVerdict.Ground ground) {}
			for (var row : new Case[] {
				// The solve holds up to 600 MiB of the 700. The account knows of 100 and misses 450 of the other 600.
				new Case(700 * MIB, 350 * MIB, 2, null),
				new Case(790 * MIB, 350 * MIB, 1, null),
				new Case(790 * MIB, 350 * MIB, 2, MemoryVerdict.Ground.TWO_COLLECTIONS),
				new Case(790 * MIB, 289 * MIB, 1, MemoryVerdict.Ground.ONE_COLLECTION),
				new Case(801 * MIB, 350 * MIB, 0, MemoryVerdict.Ground.MAXIMUM_HEAP)}) {
				free.set(row.free);
				var refusal = assertThrows(HeapReservations.Shortage.class,
					() -> solve.admitSolve(row.workspace, row.workspace, 100 * MIB, 0, max, NOTHING));
				var earlier = new ArrayList<MemoryVerdict.Round>();
				for (int i = row.rounds; i > 0; i--) {
					long end = -20L * SECOND * (i - 1);
					refusal = account.refusedAfter(new AdmissionCollector.Reading(row.free, true, true, end), refusal, solve.bytes());
					earlier.add(refusal.need().round());
				}
				assertEquals(row.ground, account.ground(refusal.need(), earlier), row::toString);
			}
		}
	}

	@Test
	void savedBaselinesReleaseColumnsOnlyAfterSuccessfulRenewalOrClose() {
		var reservations = account();
		HeapReservations.Snapshot second;
		try (var owner = reservations.open()) {
			owner.admitSolve(8 * MIB, 8 * MIB, 0, 0, 8 * MIB, NOTHING, MIB, 0, true, MIB);
			owner.liveWorkspace(new int[8], new float[8]);
			var first = reservations.snapshot();
			assertTrue(first.hasLiveWorkspace());
			// A peer can retain a different published baseline for the same allocation window.
			HeapReservations.Snapshot peerBaseline;
			try (var peer = reservations.open()) {
				peer.admit(MIB, MIB, 16 * MIB, first);
				peerBaseline = reservations.snapshot();
				assertTrue(peerBaseline.hasLiveWorkspace());
			}
			assertThrows(HeapReservations.Shortage.class,
				() -> owner.admitSolve(9 * MIB, 9 * MIB, 0, 0, 8 * MIB, first, MIB, 0, true, MIB));
			assertTrue(first.hasLiveWorkspace());
			owner.admitSolve(8 * MIB, 8 * MIB, 0, 0, 8 * MIB, first, MIB, 0, true, MIB);
			assertFalse(first.hasLiveWorkspace());
			assertFalse(peerBaseline.hasLiveWorkspace());
			owner.liveWorkspace(new int[16]);
			second = reservations.snapshot();
			assertTrue(second.hasLiveWorkspace());
			assertFalse(peerBaseline.hasLiveWorkspace(), "an old baseline must not follow the new columns");
		}
		assertFalse(second.hasLiveWorkspace());
	}

	@Test
	void bindingProtectsOnlyItsOwnIslandAcrossRenewalsAndSeniorFloods() {
		long initial = 300 * MIB, upper = 600 * MIB, limit = 1000 * MIB;
		var free = new AtomicLong(limit);
		var ledger = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), () -> 0, limit, free::get);
		try (var senior = ledger.open(); var island = ledger.open(Origin.EDITOR)) {
			island.admitSolve(initial, initial, 0, 0, limit, NOTHING);
			free.set(100 * MIB + initial - 1);
			assertTrue(island.bind(initial, upper, 0, limit, NOTHING, true).refused());
			free.incrementAndGet();
			var uncertain = island.bind(initial, upper, 0, limit, NOTHING, false);
			assertFalse(uncertain.refused());
			assertFalse(uncertain.guaranteed());
			assertEquals(initial, island.bytes());
			free.set(100 * MIB + upper - 32 * MIB);
			assertTrue(island.bind(initial, upper, 32 * MIB, limit, NOTHING, true).guaranteed());
			assertEquals(upper, island.bytes());
			free.set(limit);
			assertThrows(HeapReservations.Shortage.class, () -> senior.admitFlood(401 * MIB, 401 * MIB, 0, limit, NOTHING));
			senior.admitFlood(150 * MIB, 150 * MIB, 0, limit, NOTHING);
			assertNull(island.revoked());
			free.set(0);
			island.admitSolve(initial, initial, 0, 0, 0, NOTHING);
			assertEquals(upper, island.bytes());
			island.handoffPublication(initial, 4 * MIB, 0, MIB, 0, NOTHING);
			island.retainedPages(5 * MIB);
			assertTrue(island.reservePublication(299 * MIB, 0, MIB, 0, NOTHING));
			assertFalse(island.reservePublication(1, 0, MIB, 0, NOTHING));
			island.handoffPublication(initial, 0, 0, MIB, 0, NOTHING);
			assertEquals(upper, island.bytes());
			assertEquals(750 * MIB, ledger.reserved());
		}
		assertEquals(0, ledger.reserved());
	}

	@Test
	void sourceLimitsApplyToForecastAndReservationAtTheSameByte() {
		long max = 8L << 30;
		var collector = new AdmissionCollector(() -> 0, () -> {});
		var reservations = new HeapReservations(collector, System::nanoTime, max, () -> max);
		for (var origin : Origin.values()) {
			long limit = origin == Origin.EDITOR ? 7_730_941_132L : 6_871_947_673L;
			assertEquals(limit, reservations.forecast(null, limit, max, NOTHING, origin, false).available());
			if (origin == Origin.EDITOR) assertEquals(limit, reservations.editorForecast(limit, true).available());
			assertEquals(max, origin.heapFor(limit));
			assertEquals(max + 1, origin.heapFor(limit + 1));
			try (var owner = reservations.open(origin)) {
				owner.admitSolve(limit, limit, 0, 0, max, NOTHING);
				var shortfall = assertThrows(HeapReservations.Shortage.class,
					() -> owner.admitSolve(limit + 1, limit + 1, 0, 0, max, NOTHING));
				assertEquals(limit, shortfall.available());
			}
		}
	}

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
	void editorAdviceUsesCurrentHeapAndOutstandingPeerBytesFromTheSameReading() {
		long max = 8L << 30;
		var free = new AtomicLong(max);
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		var account = new HeapReservations(collector, System::nanoTime, max, free::get);
		collector.reread(free::get, MIB);
		try (var peer = account.open()) {
			peer.admitSolve(200 * MIB, 200 * MIB, 80 * MIB, 0, max, NOTHING);
			free.set(max - 80 * MIB);
			long expected = 7_730_941_132L - 200 * MIB;
			assertEquals(expected, account.editorForecast(expected + 1, false).available());
			assertEquals(1, collector.collections());
			assertEquals(200 * MIB, account.reserved());
		}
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
	void restoreChecksTheWholeGrowthAndAllCurrentGrantsBesideTheReserve() {
		long max = 1000 * MIB, fixed = 350 * MIB;
		var clock = new AtomicLong();
		var account = new HeapReservations(new AdmissionCollector(clock::get, () -> {}), () -> clock.getAndAdd(SECOND), max, () -> max);
		try (var solve = account.open()) {
			solve.admitSolve(600 * MIB, 600 * MIB, 0, 0, max, NOTHING);
			HeapReservations.Shortage shortage;
			try (var lookup = account.open()) {
				lookup.admit(100 * MIB, 100 * MIB, max, NOTHING);
				shortage = assertThrows(HeapReservations.Shortage.class,
					() -> lookup.admitFlood(fixed, 350 * MIB, 50 * MIB, max, NOTHING));
			}
			assertEquals(300 * MIB, shortage.required());
			assertEquals(400 * MIB, shortage.need().bytes());
			var raw = new AtomicLong(fixed);
			var restore = new HeapReservations.Restore(fixed, raw::get, () -> true, null);
			solve.admitSolve(400 * MIB, 400 * MIB, 0, 0, max, NOTHING);
			try (var later = account.open()) {
				later.admit(MIB, MIB, max, NOTHING);
				assertFalse(account.awaitRoom(shortage, () -> false, 2 * SECOND, wait -> wait.getAsBoolean(), restore));
			}
			assertFalse(account.awaitRoom(shortage, () -> false, 2 * SECOND, wait -> wait.getAsBoolean(),
				new HeapReservations.Restore(400 * MIB + 1, () -> max, () -> true, null)), "the fixed need can be larger");
			raw.decrementAndGet();
			assertFalse(account.awaitRoom(shortage, () -> false, 2 * SECOND, wait -> wait.getAsBoolean(), restore), "raw reading short");
			raw.incrementAndGet();
			assertFalse(account.awaitRoom(shortage, () -> true, 2 * SECOND, wait -> wait.getAsBoolean(), restore));
			assertFalse(account.awaitRoom(shortage, () -> false, SECOND, wait -> wait.getAsBoolean(), restore), "deadline wins over room");
			assertTrue(account.awaitRoom(shortage, () -> false, 2 * SECOND, wait -> wait.getAsBoolean(), restore));
			assertEquals(400 * MIB, account.reserved(), "waking grants nothing");
		}
	}

	@Test
	void restoreLogEndsOnceOnCloseTimeoutOrCancellation() {
		for (String reason : java.util.List.of("blockers closed", "timeout", "cancelled")) {
			var heap = new PlayHeap(1000 * MIB);
			var account = heap.account;
			var events = new ArrayList<String>();
			try (var solve = account.open()) {
				solve.admitSolve(700 * MIB, 700 * MIB, 0, 0, 1000 * MIB, NOTHING);
				var shortage = account.refusal(0, 200 * MIB, 800 * MIB, NOTHING);
				var restore = new HeapReservations.Restore(200 * MIB, heap.freeBytes::get, () -> true, new HeapReservations.RestoreLog() {
					@Override public void restoreWaiting(long bytes, java.util.List<HeapReservations.Blocker> blockers) {
						assertFalse(Thread.holdsLock(account));
						events.add("start");
						heap.passSeconds(1);
						if (reason.equals("blockers closed")) solve.close();
					}
					@Override public void restoreWaitEnded(long nanos, String cause) {
						assertFalse(Thread.holdsLock(account));
						assertEquals(SECOND, nanos);
						events.add(cause);
					}
				});
				assertEquals(reason.equals("blockers closed"), account.awaitRoom(shortage,
					() -> !events.isEmpty() && reason.equals("cancelled"), SECOND, wait -> wait.getAsBoolean(), restore));
				assertEquals(java.util.List.of("start", reason), events);
			}
		}
	}

	@Test
	void restoreCannotPassAnOpenFloodAmongSolveBlockers() {
		long max = 1000 * MIB;
		var clock = new AtomicLong();
		var account = new HeapReservations(new AdmissionCollector(clock::get, () -> {}), () -> clock.getAndAdd(SECOND), max, () -> max);
		try (var solve = account.open(); var flood = account.open()) {
			solve.admitSolve(400 * MIB, 400 * MIB, 0, 0, max, NOTHING);
			flood.admit(300 * MIB, 300 * MIB, max, NOTHING);
			var shortage = account.refusal(0, 200 * MIB, 800 * MIB, NOTHING);
			flood.admit(MIB, MIB, max, NOTHING);
			var restore = new HeapReservations.Restore(200 * MIB, () -> max, () -> true, null);
			assertFalse(account.awaitRoom(shortage, () -> false, 2 * SECOND, wait -> wait.getAsBoolean(), restore));
			flood.close();
			assertTrue(account.awaitRoom(shortage, () -> false, 2 * SECOND, wait -> wait.getAsBoolean(), restore));
		}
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
