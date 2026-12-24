package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolverColumns;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.HeapAllowance.beforeProposalIncrement;

class ProposalHandoffTest {
	@Test
	void onlyTheGapBetweenTwoFundedProposalsCanDeferAllGrowth() {
		long full = Long.MAX_VALUE;
		assertEquals(full, beforeProposalIncrement(full, 0, 30, false));
		assertEquals(full, beforeProposalIncrement(full, 30, 30, false));
		assertEquals(full, beforeProposalIncrement(full, 7, 30, true));
		assertEquals(219_472_496, beforeProposalIncrement(219_472_496, 7, 30, false));
		long budget = 365L * 9_604_161, resident = budget - 1_440_981_992L;
		var window = FullModeWorkspace.Coarse.of(budget, resident, beforeProposalIncrement(full, 29, 30, false), true);
		assertEquals(budget, window.capacity());
		assertEquals(1_440_981_992L, window.deferred());
		assertEquals(0, window.liveLimit());
	}

	@Test
	void firstAllocationStillNeedsTheFullNextProposal() {
		long mib = 1L << 20;
		var free = new AtomicLong(70 * mib);
		var account = new HeapReservations(AdmissionCollector.shared(), System::nanoTime, 200 * mib, free::get);
		try (var owner = account.open()) {
			var base = account.snapshot();
			var gap = FullModeWorkspace.Coarse.of(100 * mib, 30 * mib,
				beforeProposalIncrement(Long.MAX_VALUE, 13, 30, false), true);
			owner.admitSolve(gap.capacity(), gap.capacity(), 30 * mib, 0, 120 * mib, base,
				gap.deferred(), 0, true, 0);
			assertEquals(100 * mib, account.reserved());
			assertEquals(30 * mib, account.settled());
			var next = FullModeWorkspace.Coarse.of(100 * mib, 30 * mib, 30 * mib + 1, true);
			var shortage = assertThrows(HeapReservations.Shortage.class, () -> owner.admitSolve(next.capacity(),
				next.capacity(), 30 * mib, 0, 120 * mib, base, next.deferred(), 0, true, next.liveLimit()));
			assertEquals(30 * mib + 1, shortage.required());
			free.incrementAndGet();
			owner.admitSolve(next.capacity(), next.capacity(), 30 * mib, 0, 120 * mib, base,
				next.deferred(), 0, true, next.liveLimit());
			assertTrue(account.underPressureFor(Thread.currentThread()));
		}
	}

	@Test
	void onlyTheExactSurveyCanExcludeTheFrozenInputFromNewAllocations() {
		long mib = 1L << 20;
		var free = new AtomicLong(90 * mib);
		var account = new HeapReservations(AdmissionCollector.shared(), System::nanoTime, 200 * mib, free::get);
		try (var owner = account.open()) {
			var base = account.snapshot();
			long columns = SolverColumns.published(100, HeapRegions.NONE), provider = 25 * mib - columns;
			long enter = LandmassPreparation.HeapAllowance.publicationHeld(provider, columns, 20 * mib, true);
			long exit = LandmassPreparation.HeapAllowance.publicationHeld(provider, columns, 20 * mib, false);
			assertEquals(45 * mib, enter);
			assertEquals(25 * mib, exit);
			owner.handoffPublication(100 * mib, 5 * mib, 0, 0, 150 * mib, base, enter, 0);
			assertEquals(100 * mib, account.reserved());
			assertEquals(0, account.settled());
			assertThrows(HeapReservations.Shortage.class, () -> owner.parts(1, 0, 0, 0, 150 * mib, base));
			assertThrows(HeapReservations.Shortage.class, () ->
				owner.handoffPublication(100 * mib, 0, 0, 0, 150 * mib, base, exit, 0));
			free.set(115 * mib);
			owner.handoffPublication(100 * mib, 0, 0, 0, 150 * mib, base, exit, 0);
		}
	}
}
