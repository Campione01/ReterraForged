package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolverColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;

/**
 * The heap of a running game is full of garbage: 1 MiB is free. What the game's last collection has left decides about a request, and neither a
 * wait nor a collection is needed for one that fits beside it.
 */
class FullHeapAdmissionTest {
	private static final long MIB = 1L << 20, GIB = 1L << 30, MAX = 8L * GIB;
	private static final long RESERVE = Origin.OTHER.headroom(MAX), ALLOWANCE = 32L * MIB;
	/** What the game holds alive, and what one solve can have beside it and beside the reserve. */
	private static final long GAME = 2L * GIB, ROOM = MAX - RESERVE - GAME;

	private final PlayHeap heap = new PlayHeap(MAX);
	private final HeapReservations account = this.heap.account;
	private LandmassPreparation preparation;
	private LandmassPreparation.Plan plan;

	@BeforeEach
	void aFullHeap() {
		TestContexts.bootstrapMinecraft();
		this.heap.freeBytes.set(MIB);
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		this.preparation = new LandmassPreparation(preset, TestContexts.noise(preset), 42L, this.heap.freeBytes::get,
			() -> { throw new AssertionError("unexpected sampling"); }, this.heap.collector, Origin.OTHER);
		this.plan = (LandmassPreparation.Plan) this.preparation.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Budget(500_000));
	}

	private LandmassPreparation.HeapAllowance solve() { return this.preparation.new HeapAllowance(this.plan, this.account); }

	/** @param bytes with the allowance for small allocations */
	private static void admit(LandmassPreparation.HeapAllowance solve, long bytes) { solve.admit(bytes, bytes - ALLOWANCE); }

	private void assertNothingWaited() {
		assertEquals(0L, this.heap.clockNanos.get(), "a wait");
		assertEquals(0L, this.heap.collector.collections(), "a collection");
	}

	@Test
	void whatFitsBesideTheGameIsAdmittedAtOnce() {
		this.heap.marked(GAME);
		long part = 100L * MIB, page = 8L * MIB;
		try (var solve = solve()) {
			admit(solve, ROOM - part - page);
			solve.reserveRequired("part", part);
			assertTrue(solve.reserve(page));
			assertEquals(ROOM - ALLOWANCE, this.account.reserved());
			assertFalse(solve.reserve(1L, false), "nothing more, and an optional page does not wait");
			solve.release();
			solve.releaseReserved("part", part);
			admit(solve, ROOM);
			assertNothingWaited();

			// The reserve is there for what the game takes afterwards. A solve that stays within its reservation goes on until half of it is gone.
			this.heap.marked(GAME + RESERVE - RESERVE / 2L);
			admit(solve, ROOM);
			assertNothingWaited();
			this.heap.marked(GAME + RESERVE - RESERVE / 2L + 1L);
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> admit(solve, ROOM));
			assertEquals(SolveWait.LONGEST_NANOS, this.heap.clockNanos.get());
			assertEquals(ROOM - ALLOWANCE, this.account.reserved(), "a refused step takes nothing away");
		}
		assertEquals(0L, this.heap.collector.collections(), "background work never asks for a collection");
	}

	@Test
	void aSolveWaitsWhenTheGameReallyHoldsMore() {
		this.heap.marked(GAME);
		var lattice = GraphAdmissionFixture.materialFrame(false);
		long input = SolverColumns.INPUT * (long) lattice.nodes();
		var owner = new LandmassOwnership(this.plan.descriptor(), (x, z, sample) -> { throw new AssertionError("unexpected read"); }, () -> false);
		try (var solve = solve()) {
			solve.sampled(lattice, owner);
			// The next collection finds the sampled input as well. It belongs to the solve and not to the game.
			this.heap.marked(GAME + input);
			admit(solve, ROOM);
			assertNothingWaited();
			admit(solve, ROOM - GIB);

			this.heap.marked(GAME + input + 1L);
			this.heap.whileWaiting = () -> {
				if (this.heap.clockNanos.get() < TimeUnit.SECONDS.toNanos(100L)) return;
				this.heap.whileWaiting = () -> {};
				this.heap.marked(GAME + input);
			};
			admit(solve, ROOM);
			assertEquals(100L, TimeUnit.NANOSECONDS.toSeconds(this.heap.clockNanos.get()), "it goes on right after the collection that shows the room");
			assertEquals(ROOM - ALLOWANCE, this.account.reserved());
		}
		assertEquals(0L, this.heap.collector.collections());
	}

	@Test
	void moreWorkersForTheJoinsLeaveRoomForWhatTheJoinsMayAskLater() {
		this.heap.marked(GAME);
		var opening = new SpillWorkspacePlan(5L * MIB, 5L * MIB, 0L, 2L * MIB, 14L * MIB, 0L, 0L, 0L);
		var workers = new SpillWorkspacePlan(5L * MIB, 5L * MIB, 0L, 2L * MIB, 40L * MIB, 0L, 0L, 0L);
		var whole = new SpillWorkspacePlan(5L * MIB, 5L * MIB, 100L * MIB, 102L * MIB, 40L * MIB, 30L * MIB, 0L, 0L);
		var nothing = new SpillWorkspacePlan.Retained(0, 0, 0, 0, 0L, 0L, 0L);
		try (var solve = solve()) {
			admit(solve, ROOM - 282L * MIB + 1L);
			solve.spillWorkspace(opening);
			long before = this.account.reserved();
			assertFalse(solve.spillWorkspaceIfFree(workers, whole));
			assertEquals(before, this.account.reserved());
			admit(solve, ROOM - 282L * MIB);
			assertTrue(solve.spillWorkspaceIfFree(workers, whole));
			assertEquals(ROOM - ALLOWANCE - 230L * MIB, this.account.reserved(), "only the workers are taken now");
			solve.spillWorkspace(whole);
			assertEquals(ROOM - ALLOWANCE, this.account.reserved());
			solve.spillReleased(nothing, nothing);
			assertEquals(ROOM - ALLOWANCE - 282L * MIB, this.account.reserved());
			assertNothingWaited();
		}
	}

	/** The thread of a landmass in the scheduler. */
	private static final class Coordinator extends Thread implements AdmissionCollector.GraphCoordinator, HeapReservations.Holder {
		int slotLeft;
		private Throwable failure;

		Coordinator(Runnable body) { super(body); }

		void end() throws Throwable {
			this.setUncaughtExceptionHandler((thread, thrown) -> this.failure = thrown);
			this.start();
			this.join();
			if (this.failure != null) throw this.failure;
		}

		@Override public void awaitCollection(Runnable wait) {
			this.slotLeft++;
			wait.run();
		}
		@Override public void giveWay() {}
		/** It has been paused for another one. */
		@Override public boolean goesOn(boolean asked) { return false; }
	}

	private HeapReservations.Reservation paused(long bytes) {
		var opened = new java.util.concurrent.atomic.AtomicReference<HeapReservations.Reservation>();
		try {
			new Coordinator(() -> {
				opened.set(this.account.open());
				opened.get().admitSolve(bytes, bytes, 0L, 0L, MAX - GAME - RESERVE, this.account.snapshot());
			}).end();
		} catch (Throwable failure) {
			throw new AssertionError(failure);
		}
		return opened.get();
	}

	@Test
	void onlyAGraphStepLeavesItsSlotToTheLandmassInItsWay() throws Throwable {
		this.heap.freeBytes.set(MAX - GAME);
		var lattice = GraphAdmissionFixture.materialFrame(false);
		var owner = new LandmassOwnership(this.plan.descriptor(), (x, z, sample) -> { throw new AssertionError("unexpected read"); }, () -> false);
		long spare = 100L * MIB, step = 400L * MIB;
		new Coordinator(() -> {
			var self = (Coordinator) Thread.currentThread();
			try (var solve = solve()) {
				solve.sampled(lattice, owner);
				this.heap.freeBytes.addAndGet(-SolverColumns.INPUT * (long) lattice.nodes());
				var first = paused(ROOM - ALLOWANCE - this.account.reserved() - spare);
				this.heap.whileWaiting = () -> {
					if (this.heap.clockNanos.get() >= TimeUnit.SECONDS.toNanos(10L)) first.close();
				};
				solve.graphAdmission(lattice, () -> false).admit(step, 0L, 0L, AdaptiveDrainage.Allocation.RESUME, 0L, Long.MAX_VALUE);
				assertEquals(TimeUnit.SECONDS.toNanos(10L), this.heap.clockNanos.get(), "nothing is lost");
				int left = self.slotLeft;
				assertTrue(left > 0);

				try (var second = paused(ROOM - ALLOWANCE - this.account.reserved() - spare)) {
					long before = this.account.reserved();
					assertThrows(LandmassPreparation.HeapRefusal.class, () -> admit(solve, ROOM - second.bytes() + GIB));
					assertThrows(LandmassPreparation.HeapRefusal.class, () -> solve.reserveRequired("part", GIB));
					assertThrows(LandmassPreparation.HeapRefusal.class, () -> solve.reserve(GIB));
					assertEquals(before, this.account.reserved());
				}
				assertEquals(TimeUnit.SECONDS.toNanos(10L), this.heap.clockNanos.get(), "a step that stays in its slot does not wait there");
				assertEquals(left, self.slotLeft);
			} catch (FluvialPreparationRefusedException refused) {
				throw new AssertionError(refused);
			}
		}).end();
		assertEquals(0L, this.heap.collector.collections());
	}

	@Test
	void aRefusedSolveNamesTheRoomThatItHasLostOnItsWay() {
		long unnamed = 700L * MIB, step = ROOM - unnamed + MIB;
		this.heap.marked(GAME);
		MemoryNeed need;
		try (var solve = solve()) {
			admit(solve, GIB);
			// It holds arrays now that the account does not know.
			this.heap.marked(GAME + unnamed);
			need = assertThrows(LandmassPreparation.HeapRefusal.class, () -> admit(solve, step)).outcome().memory().need();
		}
		this.heap.marked(GAME);
		assertTrue(this.account.fits(need), "they have gone with it, and it would get as far as before");
		assertFalse(this.account.fits(need.again()));
		this.heap.marked(GAME - MIB);
		assertTrue(this.account.fits(need.again()));

		try (var solve = solve(); var other = this.account.open()) {
			admit(solve, GIB);
			other.admitSolve(GIB, GIB, 0L, 0L, MIB, this.account.snapshot());
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> admit(solve, ROOM));
			assertEquals(0L, refused.outcome().memory().need().lostBytes(), "what another one holds comes back");
		}
	}

	@Test
	void theEvidenceOnlyAdmits() {
		this.heap.marked(MAX - MIB);
		this.heap.freeBytes.set(RESERVE + GIB);
		try (var solve = solve()) {
			admit(solve, GIB);
			assertNothingWaited();
		}
		// Nobody measures the editor's heap with these figures.
		this.heap.marked(0L);
		this.heap.freeBytes.set(MIB);
		try (var editor = this.account.open(Origin.EDITOR); var game = this.account.open()) {
			assertThrows(HeapReservations.Shortage.class, () -> editor.admitSolve(GIB, GIB, 0L, 0L, MIB, this.account.snapshot()));
			game.admitSolve(GIB, GIB, 0L, 0L, MIB, this.account.snapshot());
		}
		this.account.forgetReadings();
		try (var other = this.account.open()) {
			assertThrows(HeapReservations.Shortage.class, () -> other.admitSolve(GIB, GIB, 0L, 0L, MIB, this.account.snapshot()), "another world");
		}
	}

	@Test
	void floodsAndWaitsSeeTheSameRoom() {
		this.heap.marked(GAME);
		long solve = 2L * GIB, rest = ROOM - solve;
		try (var running = this.account.open()) {
			running.admitSolve(solve, solve, 0L, 0L, MIB, this.account.snapshot());
			assertTrue(this.account.fits(new MemoryNeed(rest, true, true)));
			assertFalse(this.account.fits(new MemoryNeed(rest + 1L, true, true)));
			assertTrue(this.account.fitsAfterCollection(null, rest + RESERVE), "without the reserve, as a flood compares its reading");
			assertFalse(this.account.fitsAfterCollection(null, rest + RESERVE + 1L));
			assertFalse(this.account.underPressure(), "the scheduler has no reason to stop background work");
			try (var flood = this.account.open()) {
				flood.admit(rest, rest - ALLOWANCE, MIB, this.account.snapshot());
				assertThrows(HeapReservations.Shortage.class, () -> flood.admit(rest + 1L, rest + 1L - ALLOWANCE, MIB, this.account.snapshot()));
				assertFalse(this.account.underPressure());
				// Now the flood says that its arrays are there. The next collections find them, and the game has taken the allowance.
				flood.admit(rest, rest - ALLOWANCE, MIB, this.account.snapshot());
				this.heap.marked(GAME + rest - 1L);
				assertFalse(this.account.underPressure());
				this.heap.marked(GAME + rest);
				assertTrue(this.account.underPressure(), "the reserve is all that is left");
			}
		}
		assertNothingWaited();
	}

	/**
	 * Measured with a player on 8 GiB: the game held 2.2 GB. A huge landmass was computed ahead, and whenever the player reached a small one it
	 * had to start over. The figures are those of the largest admissions of both.
	 */
	@Test
	void aHugeLandmassGoesOnBesideASmallOne() {
		long game = 2_200_000_000L, first = 1_000_000_000L, huge = 2_810_000_000L, small = 290_000_000L, part = 40_000_000L;
		this.heap.marked(game);
		try (var ahead = solve(); var reached = solve()) {
			reached.waiter = () -> MemoryWaiter.CHUNK;
			admit(ahead, first);
			assertTrue(this.account.fits(new MemoryNeed(small, true, true)));
			admit(reached, small);
			admit(ahead, huge);
			reached.reserveRequired("part", part);
			admit(ahead, huge);
			assertFalse(this.account.underPressure());
			assertEquals(huge + small + part - 2L * ALLOWANCE, this.account.reserved());
		}
		assertNothingWaited();
	}
}
