package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class PublicationMemoryTest {
	private static final long MIB = 1L << 20;
	private static final long MARGIN = 32 * MIB, GEOMETRY = 8 * MIB;
	private static final HeapReservations.Snapshot EMPTY = HeapReservations.Snapshot.EMPTY;

	@Test
	@org.junit.jupiter.api.parallel.ResourceLock(org.junit.jupiter.api.parallel.Resources.SYSTEM_PROPERTIES)
	void absoluteGrantTracksOverlappingNamedPartsOnSuccessAndRefusal() {
		String property = "rtf.fluvial.memoryMetrics";
		String old = System.setProperty(property, "true");
		try (var fixture = new GraphAdmissionFixture(138 * MIB)) {
			var account = (LandmassPreparation.HeapAllowance) fixture.publication();
			account.handoff(1, () -> false);
			account.reserveRequired("table", 40 * MIB);
			account.allocated("table", 40 * MIB);
			fixture.budget -= 40 * MIB + 1; // the table and the byte of the handoff are in the heap
			assertTrue(account.reserve(64 * MIB, true));
			account.mandatoryPublicationGrant(64 * MIB, "GENERATE");
			assertEquals(138 * MIB, account.publicationGrantPeak());
			assertEquals(138 * MIB, account.grantedPeak());
			assertFalse(account.reserve(1, true));
			account.mandatoryPublicationGrant(64 * MIB + 1, "MATERIAL");
			assertEquals(138 * MIB + 1, account.deniedPeak());
			assertEquals(138 * MIB + 1, account.publicationGrantPeak());
			assertFalse(account.reserve(2, false));
			assertEquals(138 * MIB + 1, account.deniedPeak());
		} finally {
			if (old == null) System.clearProperty(property);
			else System.setProperty(property, old);
		}
	}

	@Test
	void retryHasToReacquireTheCoarseEnvelopeBeforeAllocatingAnySecondAttemptArray() {
		try (var fixture = new GraphAdmissionFixture(100 * MIB)) {
			var owner = (LandmassPreparation.HeapAllowance) fixture.publication();
			long before = fixture.reservations.reserved();
			fixture.budget -= MIB; // the graph that the retry keeps is in the heap
			var refusal = assertThrows(LandmassPreparation.HeapRefusal.class,
				() -> owner.restoreAttempt(68 * MIB + 1, MIB));
			assertEquals(100 * MIB + 1, refusal.outcome().memory().requiredBytes());
			assertEquals(before, fixture.reservations.reserved());
			owner.restoreAttempt(68 * MIB, MIB);
			assertEquals(68 * MIB, fixture.reservations.reserved());
		}
	}

	@Test
	@org.junit.jupiter.api.parallel.ResourceLock(org.junit.jupiter.api.parallel.Resources.SYSTEM_PROPERTIES)
	void necessaryGrantIncludesTheCurrentHandoffAndIgnoresDisabledDiagnostics() {
		String property = "rtf.fluvial.memoryMetrics";
		String old = System.getProperty(property);
		try {
			for (boolean enabled : new boolean[]{false, true}) {
				System.setProperty(property, Boolean.toString(enabled));
				try (var fixture = new GraphAdmissionFixture()) {
					var account = (LandmassPreparation.HeapAllowance) fixture.publication();
					account.handoff(1, () -> false);
					account.mandatoryPublicationGrant(7, "MEASURE");
					assertEquals(enabled ? MARGIN + GraphAdmissionFixture.HELD + 7 : 0, account.publicationGrantPeak());
					account.handoff(0, () -> false);
					account.adaptive(4 * MIB);
					account.handoff(1, () -> false);
					account.mandatoryPublicationGrant(2, "GENERATE");
					assertEquals(enabled ? MARGIN + 4 * MIB + 2 : 0, account.publicationGrantPeak());
				}
			}
		} finally {
			if (old == null) System.clearProperty(property);
			else System.setProperty(property, old);
		}
	}

	@Test
	void bothSurveyHandoffsCheckTheNewWindowBeforePublishingIt() throws Exception {
		try (var fixture = GraphAdmissionFixture.materialEpoch()) {
			fixture.beforePublication();
			var owner = Thread.currentThread();
			assertFalse(fixture.reservations.underPressureFor(owner));
			var before = fixture.reservations.snapshot();
			var memory = fixture.publication();
			long material = GraphAdmissionFixture.PUBLICATION_MATERIAL;
			assertThrows(CancellationException.class, () -> memory.handoff(material, () -> true));
			assertSame(before, fixture.reservations.snapshot());
			var denied = assertThrows(LandmassPreparation.HeapRefusal.class, () -> memory.handoff(material, () -> false));
			assertEquals(GraphAdmissionFixture.HANDOFF + MARGIN, denied.outcome().memory().requiredBytes());
			assertSame(before, fixture.reservations.snapshot());
			assertEquals(1, fixture.collector.collections(), "the interval still applies");
			fixture.switchPublication(true, () -> false);
			assertEquals(2, fixture.collector.collections());
			assertFalse(fixture.reservations.underPressureFor(owner));
			assertFalse(memory.reserve(1), "the prior staged credit cannot overlap held material");
			var entered = fixture.reservations.snapshot();
			var exit = assertThrows(LandmassPreparation.HeapRefusal.class, () -> memory.handoff(0, () -> false));
			assertEquals(denied.outcome().memory().requiredBytes() + material, exit.outcome().memory().requiredBytes());
			assertSame(entered, fixture.reservations.snapshot());
			assertFalse(fixture.reservations.underPressureFor(owner));
		}
	}

	@Test
	void afterAWaitAMandatoryGrantCountsAsPartOfTheHandoff() throws Exception {
		try (var fixture = GraphAdmissionFixture.materialEpoch()) {
			fixture.beforePublication();
			fixture.switchPublication(true, () -> false);
			var memory = fixture.publication();
			fixture.free.addAndGet(8 * MIB);
			assertTrue(memory.reserve(1, true));
			// Product columns that the account does not know. The rest of the handoff still has its room.
			fixture.free.addAndGet(-100 * MIB);
			assertFalse(memory.reserve(8 * MIB - 1, true), "no grant before the heap has been read again");
			memory.measure(8 * MIB);
			assertFalse(memory.reserve(8 * MIB, true), "the handoff had eight MiB to spare");
			assertFalse(memory.reserve(8 * MIB - 1, false), "an optional grant has to fit now");
			assertTrue(memory.reserve(8 * MIB - 1, true));
			memory.release();
			fixture.free.addAndGet(100 * MIB);
			fixture.switchPublication(true, () -> false);
			assertTrue(memory.reserve(1, true));
			fixture.free.addAndGet(-100 * MIB);
			assertFalse(memory.reserve(1, true), "the next handoff begins without a wait");
		}
	}

	@Test
	void completedGraphCountsBeforeTheFirstPublicationGrantEvenWhenDenied() {
		long headroom = 400 * MIB, original = 1000 * MIB, completed = 128 * MIB, budget = 1500 * MIB;
		var free = new AtomicLong(headroom + 990 * MIB);
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime,
			2000 * MIB, free::get);
		try (var solve = account.open()) {
			solve.admitSolve(original + MARGIN, original, 0, MARGIN, budget, EMPTY, completed, completed);
			assertFalse(account.underPressure(), "872 MiB pending before any grant");
			assertFalse(solve.reservePublication(90 * MIB, GEOMETRY, MARGIN, budget, EMPTY));
			assertFalse(account.underPressure(), "the first denied grant must not change pending work");
			solve.releasePublication(original);
			assertFalse(account.underPressure());
			assertEquals(0, account.settled());
			assertEquals(original, account.reserved());
			solve.admitSolve(original + MARGIN, original, 0, MARGIN, budget, EMPTY, completed, 0);
			assertTrue(account.underPressure(), "a transient overlap is not a completed graph");
		}
	}

	@Test
	void allocatedHeightPagesAreNotPendingAtTheFirstWorkerCheckpoint() {
		long headroom = 400 * MIB, original = 1000 * MIB, completed = 128 * MIB, budget = 1500 * MIB;
		long initialFree = headroom + 990 * MIB;
		var free = new AtomicLong(initialFree);
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime,
			2000 * MIB, free::get);
		try (var solve = account.open(); var rows = new RowParallel(1)) {
			solve.admitSolve(original + MARGIN, original, 0, MARGIN, budget, EMPTY, completed, completed);
			var memory = new PublicationMemory() {
				@Override public boolean reserve(long bytes) {
					return solve.reservePublication(bytes, GEOMETRY, MARGIN, budget, EMPTY);
				}
				@Override public void retainedPages(long bytes) {
					solve.retainedPages(bytes);
				}
				@Override public void release() {
					solve.releasePublication(original);
				}
			};
			// Simulate the heap drop independently of the page credit reported by the survey.
			long material = 32 * MIB;
			long masks = 600L * 256 * (Long.BYTES + Integer.BYTES);
			long heights = 600L * 16_380 * Float.BYTES;
			try (var scan = new NativePublicationSurvey(Size.blocks(3, 1), 1, null, bounds -> true, rows,
				SolveControl.NONE, memory, 44 * MIB, () -> {
					free.set(initialFree - material - masks - heights);
					assertFalse(account.underPressure(), "the 39,312,000 B of held heights must not be counted twice");
					return (page, check) -> assertEquals(16_380, page.values.length);
				}, (x, z) -> { throw new AssertionError("unexpected scalar read"); })) {
				scan.retainedMaterial(material);
				for (int tile = 0; tile < 600; tile++) {
					for (int z = 1; z <= 126; z++) {
						for (int x = 1; x <= 126; x++) scan.request(128 * tile + x, z);
					}
				}
				free.set(initialFree - material - masks);
				scan.prepare();
				assertEquals(39_312_000, initialFree - material - masks - free.get());
				assertTrue(memory.reserve(MIB), "a later projection sees the same held pages");
				assertFalse(account.underPressure());
				assertEquals(0, account.settled(), "no page credit for other reservations");
			}
			free.set(headroom + original - completed);
			assertTrue(account.underPressure(), "returned pages cannot reduce the remaining solve reservation");
		}
	}

	@Test
	void dryPageRetirementIsConsumedOnReuseAndCannotFundANewGrant() {
		long headroom = 400 * MIB, original = 1000 * MIB;
		var free = new AtomicLong(2000 * MIB);
		var account = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), () -> 0, free.get(), free::get);
		try (var solve = account.open()) {
			var owner = Thread.currentThread();
			solve.admitSolve(original + MARGIN, original, 0, MARGIN, free.get(), EMPTY);
			solve.retainedPages(40 * MIB);
			free.set(headroom + original - 40 * MIB + 1);
			solve.retainedPages(0);
			assertFalse(account.underPressureFor(owner));
			assertTrue(account.underPressure());
			assertFalse(solve.reservePublication(1, 0, MARGIN, 2000 * MIB, EMPTY));
			solve.retainedPages(20 * MIB);
			assertFalse(account.underPressureFor(owner));
			free.decrementAndGet();
			assertTrue(account.underPressureFor(owner), "the reused 20 MiB cannot stay retired");
			solve.releasePublication(original);
			free.set(headroom + original);
			assertTrue(account.underPressureFor(owner));
		}
	}

	@Test
	void idlePublicationCannotSuspendItselfAtTheNextCheckpoint() {
		long headroom = 400 * MIB;
		var free = new AtomicLong(headroom + 1016 * MIB);
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime,
			2000 * MIB, free::get);
		try (var solve = account.open()) {
			long original = 1000 * MIB, completed = 128 * MIB, budget = 1500 * MIB;
			solve.admitSolve(original + MARGIN, original, 0, MARGIN, budget, EMPTY, completed, completed);
			assertFalse(account.underPressure());
			assertTrue(solve.reservePublication(25 * MIB, GEOMETRY, MARGIN, budget, EMPTY));
			assertEquals(1025 * MIB, solve.bytes());
			assertEquals(0, account.settled(), "retired graph memory must not be credited to peers");
			assertFalse(account.underPressure(), "the idle checkpoint must see only 897 MiB pending");

			free.set(headroom + 898 * MIB);
			assertFalse(solve.reservePublication(MIB, GEOMETRY, 0, budget, EMPTY));
			assertFalse(account.underPressure(), "declining another tile must not change pending work");
			free.set(headroom + 897 * MIB);
			assertTrue(account.underPressure(), "real pressure still suspends idle work");
			solve.releasePublication(original);
			assertFalse(account.underPressure(), "returning scratch reduces pending work by 25 MiB");
			free.set(headroom + 872 * MIB);
			assertTrue(account.underPressure(), "the remaining reservation still counts at the limit");
		}
		assertFalse(account.underPressure());
	}

	@Test
	void idleCheckpointAfterPublicationKeepsTheCreditUntilReadmission() {
		long headroom = 400 * MIB, original = 1000 * MIB, completed = 128 * MIB, budget = 1500 * MIB;
		var free = new AtomicLong(headroom + 1016 * MIB);
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime,
			2000 * MIB, free::get);
		try (var solve = account.open()) {
			solve.admitSolve(original + MARGIN, original, 0, MARGIN, budget, EMPTY, completed, completed);
			assertTrue(solve.reservePublication(25 * MIB, GEOMETRY, MARGIN, budget, EMPTY));
			free.set(headroom + 990 * MIB);
			solve.releasePublication(original);
			assertFalse(account.underPressure(), "after material compilation only 872 MiB can still be allocated");
			assertEquals(original, account.reserved());
			assertEquals(0, account.settled(), "other work cannot borrow the retired payload");
			assertThrows(HeapReservations.Shortage.class,
				() -> solve.admitSolve(original + MARGIN, original, 0, MARGIN, budget, EMPTY));
			assertFalse(account.underPressure(), "a refused admission leaves the current lease intact");
			free.set(headroom + original + MARGIN);
			solve.admitSolve(original + MARGIN, original, 0, MARGIN, budget, EMPTY);
			free.set(headroom + 990 * MIB);
			assertTrue(account.underPressure(), "even a same-size readmission replaces the old credit");
		}
		assertFalse(account.underPressure());
	}

	@Test
	void onlyPendingAllocationsCountAgainstMeasuredHeapAndGrantsSurviveADeniedIncrement() {
		var free = new AtomicLong(1000 * MIB);
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var account = new HeapReservations(collector, System::nanoTime, free.get(), free::get);
		try (var peer = account.open(); var solve = account.open()) {
			peer.admitSolve(132 * MIB, 100 * MIB, 60 * MIB, MARGIN, 1000 * MIB, EMPTY);
			var baseline = account.snapshot();
			long budget = 940 * MIB;
			solve.admitSolve(640 * MIB, 600 * MIB, 50 * MIB, MARGIN, budget, baseline, 400 * MIB, 400 * MIB);
			free.set(490 * MIB);
			// 490 free - 200 VM headroom - 40 pending peer - (600 - 50 - 400) pending solve - 32 margin.
			var before = account.snapshot();
			assertFalse(solve.reservePublication(68 * MIB + 1, GEOMETRY, MARGIN, budget, baseline));
			assertSame(before, account.snapshot());
			assertTrue(solve.reservePublication(20 * MIB, GEOMETRY, MARGIN, budget, baseline));
			assertTrue(solve.reservePublication(48 * MIB, GEOMETRY, MARGIN, budget, baseline));
			assertFalse(solve.reservePublication(1, GEOMETRY, MARGIN, budget, baseline));
			assertEquals(668 * MIB, solve.bytes());
			assertEquals(768 * MIB, account.reserved());
			assertEquals(110 * MIB, account.settled(), "completed graph payload is never promised to a peer");

			free.set(0);
			solve.releasePublication(600 * MIB);
			assertEquals(600 * MIB, solve.bytes());
			assertEquals(700 * MIB, account.reserved());
			assertEquals(110 * MIB, account.settled());
			assertEquals(768 * MIB, account.peakReserved());
			assertThrows(HeapReservations.Shortage.class,
				() -> solve.admitSolve(140 * MIB, 100 * MIB, 50 * MIB, MARGIN, budget, baseline));
			free.set(1000 * MIB);
			solve.admitSolve(140 * MIB, 100 * MIB, 50 * MIB, MARGIN, budget, baseline);
			free.set(331 * MIB);
			assertFalse(solve.reservePublication(10 * MIB, GEOMETRY, MARGIN, budget, baseline), "the old 400 MiB credit cannot follow a smaller solve");
			free.set(1000 * MIB);
			assertTrue(solve.reservePublication(10 * MIB, GEOMETRY, MARGIN, budget, baseline));
			assertEquals(110 * MIB, solve.bytes(), "next attempt uses the smaller current reservation");
			solve.releasePublication(100 * MIB);
		}
		assertEquals(0, account.live());
		assertEquals(0, account.reserved());
		assertEquals(0, collector.collections());
	}

	@Test
	void completedGraphNeverIncreasesTheFixedBudgetOrDisplacesAYoungerPeer() {
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}));
		try (var solve = account.open(); var peer = account.open()) {
			peer.admitSolve(132 * MIB, 100 * MIB, 60 * MIB, MARGIN, 1000 * MIB, EMPTY);
			var baseline = account.snapshot();
			long budget = 700 * MIB;
			solve.admitSolve(640 * MIB, 600 * MIB, 50 * MIB, MARGIN, budget, baseline, 400 * MIB, 400 * MIB);
			// The original reading already excluded 60 of the peer's 100 MiB. Only 20 MiB remain.
			assertFalse(solve.reservePublication(Long.MAX_VALUE, GEOMETRY, MARGIN, budget, baseline));
			assertFalse(solve.reservePublication(20 * MIB + 1, GEOMETRY, MARGIN, budget, baseline));
			assertEquals(600 * MIB, solve.bytes());
			assertTrue(solve.reservePublication(20 * MIB, GEOMETRY, MARGIN, budget, baseline));
			assertNull(peer.revoked());
			solve.releasePublication(600 * MIB);
			assertEquals(700 * MIB, account.reserved());
		}
	}

	@Test
	void revocationAndCancellationStillUnwindTheSolve() {
		var cancelled = new CancellationException();
		var free = new AtomicLong(1000 * MIB);
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime, free.get(), () -> {
			if (free.get() == 0) throw cancelled;
			return free.get();
		});
		try (var senior = account.open(); var solve = account.open()) {
			long budget = 1000 * MIB;
			senior.admit(132 * MIB, 100 * MIB, budget, EMPTY);
			solve.admitSolve(240 * MIB, 200 * MIB, 20 * MIB, MARGIN, budget, EMPTY);
			assertTrue(solve.reservePublication(50 * MIB, GEOMETRY, MARGIN, budget, EMPTY));
			free.set(0);
			assertSame(cancelled, assertThrows(CancellationException.class,
				() -> solve.reservePublication(1, GEOMETRY, MARGIN, budget, EMPTY)));
			free.set(budget);
			senior.admit(432 * MIB, 400 * MIB, budget, EMPTY);
			assertThrows(HeapReservations.Shortage.class,
				() -> solve.reservePublication(1, GEOMETRY, MARGIN, budget, EMPTY));
			solve.releasePublication(200 * MIB);
			assertNotNull(solve.revoked());
			assertEquals(200 * MIB, solve.bytes());
		}
	}
}
