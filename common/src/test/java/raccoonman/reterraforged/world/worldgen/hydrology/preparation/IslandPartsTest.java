package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

class IslandPartsTest {
	// GraphAdmissionFixture reads the preset's registries even when no terrain is sampled.
	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void fastStackExcessIncludesAllSimultaneousColumnsAndRetiresWithoutRechecking() {
		int nodes = 73 * 73;
		long coarse = SolveBackends.FAST_BYTES_PER_NODE * (long) nodes;
		long traversal = FlowRouting.stackGrowthBytes(nodes) + 10L * Float.BYTES * nodes;
		long extra = traversal - coarse;
		long mask = arrayBytes(Long.BYTES * Math.ceilDiv((long) nodes, Long.SIZE));
		// The mask of the river heads, and the ocean of the network that goes before the writer builds its own.
		long ends = (RiverPieces.STARTS.on() ? mask : 0) + mask;
		try (var fixture = new GraphAdmissionFixture((34L << 20) + extra)) {
			var owner = (LandmassPreparation.HeapAllowance) fixture.publication();
			long base = fixture.reservations.reserved();
			var sink = owner.fastGrants(nodes);
			// The masks and the traversal pages take turns in the same window.
			assertEquals(base + ends, fixture.reservations.reserved());
			sink.accept(coarse - 1);
			assertEquals(base + ends, fixture.reservations.reserved());
			sink.accept(traversal);
			assertEquals(base + extra, fixture.reservations.reserved());
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> sink.accept(traversal + 1));
			fixture.free.set(0);
			sink.accept(0);
			assertEquals(base + ends, fixture.reservations.reserved());
		}
	}

	@Test
	void bootstrapCannotDebitAnExternalGenerationItNeverObtained() {
		try (var fixture = new GraphAdmissionFixture();
		     var window = new EpochWorkspace(null, 9_604_161, ignored -> {}, () -> {}, ignored -> {})) {
			var owner = (LandmassPreparation.HeapAllowance) fixture.publication();
			window.bind(12);
			assertEquals(2_548_681_184L + 45, owner.bootstrapNeed(45, window));
		}
	}

	@Test
	void releasedReplayFundsTheNextMandatoryPartAndFailedExchangeChangesNeitherAccount() {
		long mib = 1L << 20;
		try (var fixture = new GraphAdmissionFixture(35 * mib)) {
			var lease = (LandmassPreparation.HeapAllowance) fixture.publication();
			lease.handoff(1, () -> false);
			fixture.budget--; // the byte of the handoff is in the heap
			assertTrue(lease.reserve(mib, false));
			assertEquals(3 * mib, fixture.reservations.reserved());
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> lease.reserveRequired("table", mib + 1, mib));
			assertEquals(3 * mib, fixture.reservations.reserved());
			assertEquals(mib, lease.reserveRequired("table", 1, mib));
			assertEquals(2 * mib + 1, fixture.reservations.reserved());
			assertEquals(0, lease.reserveRequired("table", 2, mib));
			lease.allocated("table", 1);
			lease.releaseReserved("table", 2);
			assertEquals(2 * mib + 1, fixture.reservations.reserved());
			assertThrows(IllegalStateException.class, () -> lease.releaseReserved("table", 1));
			lease.retire("table", 1);
			assertEquals(2 * mib, fixture.reservations.reserved());
			assertEquals(3 * mib, fixture.reservations.peakReserved());
		}
	}

	@Test
	void liveGraphOverlapIsAdditionalToTheFloorButNeverChargesEntryTwice() {
		long mib = 1L << 20;
		long grant = LandmassPreparation.HeapAllowance.graphOverlap(8 * mib + 3296 + 25152 + 48, 3296, 25152, 48);
		assertEquals(8 * mib, grant);
		var heap = new HeapReservations(AdmissionCollector.shared());
		try (var owner = heap.open()) {
			var baseline = heap.snapshot();
			owner.admitSolve(48 * mib, 48 * mib, 0, 0, 70 * mib, baseline);
			owner.holdRollback(48 * mib);
			long total = 60 * mib + grant;
			assertThrows(HeapReservations.Shortage.class, () -> owner.admitSolve(total, total, grant, 0, 68 * mib - 1, baseline));
			owner.admitSolve(total, total, grant, 0, 68 * mib, baseline);
			assertEquals(68 * mib, heap.reserved());
		}
	}

	@Test
	void bootstrapChargesRetainedTraversalPagesOnce() {
		try (var fixture = new GraphAdmissionFixture()) {
			var owner = (LandmassPreparation.HeapAllowance) fixture.publication();
			var stack = owner.trackStack(raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting.Lease.NONE);
			stack.reserveRequired(3296);
			stack.allocated(3296);
			assertEquals(86912, 3296 + owner.bootstrapGrowth(86912));
			stack.retire(3296);
			assertEquals(86912, owner.bootstrapGrowth(86912));
		}
	}

	@Test
	void newPartsCannotSpendAnOpenRollbackFloor() {
		long mib = 1L << 20;
		var heap = new HeapReservations(AdmissionCollector.shared());
		try (var owner = heap.open()) {
			var start = heap.snapshot();
			owner.admitSolve(48 * mib, 48 * mib, 0, 0, 64 * mib, start);
			owner.holdRollback(48 * mib);
			owner.admitSolve(8 * mib, 8 * mib, 0, 0, 64 * mib, start);
			var denied = assertThrows(HeapReservations.Shortage.class, () -> owner.parts(17 * mib, 0, 0, 0, 64 * mib, start));
			assertEquals(65 * mib, denied.required());
			assertEquals(48 * mib, heap.reserved());
			owner.parts(16 * mib, 0, 0, 0, 64 * mib, start);
			assertEquals(64 * mib, heap.reserved());
			owner.holdRollback(0);
			assertEquals(24 * mib, heap.reserved());
		}
	}

	@Test
	void temporaryGraphDeferralIsPrivateAndExpiresWithTheRollbackWindow() {
		long mib = 1L << 20;
		var free = new AtomicLong(200 * mib);
		var heap = new HeapReservations(AdmissionCollector.shared(), System::nanoTime, 200 * mib, free::get);
		try (var owner = heap.open()) {
			owner.admitSolve(48 * mib, 48 * mib, 0, 0, 64 * mib, heap.snapshot());
			owner.holdRollback(48 * mib);
			owner.admitSolve(8 * mib, 8 * mib, 0, 0, 64 * mib, heap.snapshot());
			free.set(52 * mib);
			assertTrue(heap.underPressure());
			assertFalse(heap.underPressureFor(Thread.currentThread()));
			owner.holdRollback(0);
			assertFalse(heap.underPressure());
		}
	}

	@Test
	void rollbackCannotBeSpentByPeersDuringASmallerSynchronousGraphCall() {
		long mib = 1L << 20;
		var heap = new HeapReservations(AdmissionCollector.shared());
		try (var owner = heap.open(); var peer = heap.open()) {
			owner.admitSolve(48 * mib, 48 * mib, 4 * mib, 0, 64 * mib, heap.snapshot());
			owner.holdRollback(48 * mib);
			owner.admitSolve(8 * mib, 8 * mib, 0, 0, 64 * mib, heap.snapshot());
			assertEquals(48 * mib, heap.reserved());
			assertThrows(HeapReservations.Shortage.class, () ->
				peer.admitSolve(17 * mib, 17 * mib, 0, 0, 64 * mib, heap.snapshot()));
			owner.holdRollback(0);
			assertEquals(8 * mib, heap.reserved());
		}
	}

	@Test
	void allCoarseCallbacksReachOneOwner() {
		var paid = new AtomicLong();
		try (var account = new EpochWorkspace(null, 625, budget -> {}, () -> {}, paid::set)) {
			account.bind(17);
			assertEquals(17, account.donorBound(625));
			account.stackLease().reserveRequired(100);
			account.stackLease().allocated(100);
			account.reserveRequired(200);
			account.allocated(200);
			account.saddleLease().reserve(300);
			assertEquals(600, paid.get());
			assertEquals(600, account.live());
			account.stackLease().retire(100);
			account.saddleLease().release(300);
			account.retire(200);
			assertEquals(0, paid.get());
		}
	}

	@Test
	void listsOfTheStepsComeOnTopOfThePagesAndEndWithTheProposal() {
		var paid = new AtomicLong();
		try (var account = new EpochWorkspace(null, 625, budget -> {}, () -> assertEquals(100, paid.get()), bytes -> {
			if (bytes > 1_000) throw new IllegalStateException("no heap");
			paid.set(bytes);
		})) {
			account.bind(17);
			account.stackLease().reserveRequired(100);
			account.stackLease().allocated(100);
			account.kernelScratch(600);
			account.kernelScratch(-200);
			assertEquals(500, paid.get());
			assertThrows(IllegalStateException.class, () -> account.kernelScratch(501));
			// A refused list has left the account as it was.
			account.kernelScratch(500);
			assertEquals(1_000, paid.get());
			account.releaseRollback();
			account.stackLease().retire(100);
			assertEquals(0, paid.get());
		}
	}

	@Test
	void replacingAndTransferringNeverDropsOrRechargesLiveColumns() {
		long unit = 1L << 20;
		var heap = new HeapReservations(AdmissionCollector.shared());
		try (var owner = heap.open()) {
			var budget = new AtomicLong(32 * unit);
			owner.admitSolve(16 * unit, 16 * unit, 4 * unit, 0, budget.get(), heap.snapshot());
			var account = new IslandParts((key, bytes, live) ->
				owner.parts(bytes, live, 0, 0, budget.get(), heap.snapshot()));
			account.reserveRequired("old", 8 * unit);
			account.allocated("old", 8 * unit);
			assertThrows(HeapReservations.Shortage.class, () -> account.reserveRequired("new", 8 * unit + 1));
			assertEquals(24 * unit, heap.reserved());
			account.reserveRequired("new", 8 * unit);
			assertEquals(32 * unit, heap.reserved());
			assertThrows(IllegalStateException.class, () -> account.transfer("new", "output", 1));
			account.allocated("new", 8 * unit);
			account.retire("old", 8 * unit);
			budget.set(0);
			account.transfer("new", "output", 8 * unit);
			assertEquals(24 * unit, heap.reserved());
			assertEquals(4 * unit, heap.settled());
			assertEquals(8 * unit, account.live());
			assertEquals(8 * unit, account.bytes("output"));
			assertEquals(0, account.bytes("new"));
			assertThrows(IllegalStateException.class, () -> account.retire("new", 1));
			assertEquals(16 * unit, account.peak());
		}
		assertEquals(0, heap.reserved());
	}

	@Test
	void absoluteResizeDoesNotSumRepeatedNotificationsOrReleaseTheLeaseOnFailure() {
		var total = new AtomicLong();
		var parts = new IslandParts((name, bytes, live) -> total.set(bytes));
		parts.window("writer", 70);
		parts.window("writer", 72);
		assertEquals(72, total.get());
		parts.window("writer", 0);
		assertEquals(0, total.get());
	}
}
