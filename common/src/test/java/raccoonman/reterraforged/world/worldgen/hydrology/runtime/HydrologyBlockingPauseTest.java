package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.CellDiscovery;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.ExactOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Outcome;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Plan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Refused;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Work;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.Landmass;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;

@Timeout(value = 45, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HydrologyBlockingPauseTest {
	private static final int SIZE = 16;
	private static final String UNOWNED = CellDiscovery.UNOWNED;

	@Test
	void blockingTouchesPromoteQueuedAndSuspendedManualFlightsWhilePaused() throws Exception {
		Land first = LazyFluvialOverlayTest.a(), second = LazyFluvialOverlayTest.b();
		Plan firstPlan = new Plan(first.id(), first.start, first.mask, null);
		Plan secondPlan = new Plan(second.id(), second.start, second.mask, null);
		Gate firstGate = new Gate(), secondGate = new Gate();
		secondGate.drain.countDown();
		var settings = new AtomicReference<>(LandmassWorldSettings.defaults());
		Source source = new Source((x, z) -> {
			if (x == 0 && z == 0) return owned(firstPlan);
			if (x == 64 && z == 0) return owned(secondPlan);
			return owned(null);
		}, (plan, work) -> plan.id().equals(first.id()) ? firstGate.compute(first, work) : secondGate.compute(second, work));
		Exploration exploration = Exploration.inMemory(1).withSettings(settings::get).withWorkers(7, 2, 4);
		try (var requests = Executors.newSingleThreadExecutor(); var overlay = overlay(source, exploration)) {
			try {
				Landmass firstTarget = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
				Landmass secondTarget = manualTargets(overlay, new RequestKey(1024, 0, 0)).getFirst();
				assertEquals(0, firstGate.calls.get() + secondGate.calls.get());
				overlay.offerManual(firstTarget);
				assertTrue(firstGate.entered.await(10, TimeUnit.SECONDS));
				overlay.offerManual(secondTarget);
				var active = overlay.screenStatus(firstTarget);
				assertEquals(HydrologySnapshot.Priority.PREGENERATION, active.priority());
				assertEquals(HydrologySnapshot.Stage.SAMPLING, active.stage());
				assertEquals(400, active.progressPermille());
				assertEquals(2, active.workers());
				assertEquals(FluvialQuality.BALANCED.nodeBudget(), active.nodeBudget());
				assertTrue(active.startedAtMillis() > 0L);
				assertEquals(-1L, active.finishedAtMillis());
				assertEquals(HydrologySnapshot.QueueState.WAITING_FOR_SLOT, overlay.screenStatus(secondTarget).queueState());
				assertEquals(0, overlay.screenStatus(secondTarget).nodeBudget());

				settings.set(settings.get().withPaused(true).withQuality(FluvialQuality.DETAILED));
				overlay.settingsChanged();
				int discovered = source.discoveries.get();
				assertFalse(overlay.manualScan(new RequestKey(2048, 0, 0)).advance(1, () -> true));
				assertEquals(discovered, source.discoveries.get());
				assertEquals(HydrologySnapshot.QueueState.SUSPENDING, overlay.screenStatus(firstTarget).queueState());

				var secondTouch = requests.submit(() -> { return overlay.ownerStart(1024, 0); });
				await(() -> overlay.screenStatus(secondTarget).priority() == HydrologySnapshot.Priority.BLOCKING,
					"first touch promotes its already queued manual flight");
				assertEquals(0, secondGate.calls.get(), "the unrelated running landmass still owns the slot until drain");
				firstGate.drain.countDown();
				assertTrue(secondGate.entered.await(10, TimeUnit.SECONDS));
				assertTrue(overlay.screenActivity().paused());
				assertEquals(1, overlay.screenActivity().suspended());
				assertEquals(1, overlay.screenActivity().queued());
				assertEquals(HydrologySnapshot.QueueState.SUSPENDED, overlay.screenStatus(firstTarget).queueState());
				assertEquals(7, overlay.screenStatus(secondTarget).workers());
				assertEquals(FluvialQuality.DETAILED.nodeBudget(), overlay.screenStatus(secondTarget).nodeBudget());
				secondGate.finish.countDown();
				assertEquals(second.start, secondTouch.get(10, TimeUnit.SECONDS).longValue());

				var firstTouch = requests.submit(() -> { return overlay.ownerStart(0, 0); });
				assertTrue(firstGate.checkpointed.await(10, TimeUnit.SECONDS));
				var promoted = overlay.screenStatus(firstTarget);
				assertTrue(overlay.screenActivity().paused());
				assertEquals(HydrologySnapshot.Priority.BLOCKING, promoted.priority());
				assertEquals(HydrologySnapshot.State.COMPUTING, promoted.state());
				assertEquals(7, promoted.workers());
				assertEquals(FluvialQuality.BALANCED.nodeBudget(), promoted.nodeBudget(), "the suspended body keeps its captured budget");
				assertEquals(active.startedAtMillis(), promoted.startedAtMillis());
				firstGate.finish.countDown();
				assertEquals(first.start, firstTouch.get(10, TimeUnit.SECONDS).longValue());
				var ready = overlay.screenStatus(firstTarget);
				assertEquals(HydrologySnapshot.State.READY, ready.state());
				assertEquals(HydrologySnapshot.Stage.READY, ready.stage());
				assertTrue(ready.elapsedMillis() >= promoted.elapsedMillis());
				assertTrue(ready.finishedAtMillis() > 0L);
				assertEquals(1, firstGate.calls.get());
				assertEquals(1, secondGate.calls.get());
			} finally {
				firstGate.drain.countDown();
				firstGate.finish.countDown();
				secondGate.finish.countDown();
			}
		}
	}

	@Test
	void exactManualScanUsesOwnedRowsAndStableDistanceOrder() {
		Plan sea = plan(1, 0), nearest = plan(4, 20), tied = plan(2, 10), farther = plan(3, 1), acrossRows = plan(5, 30), regular = plan(6, 1);
		String[] blocks = new String[SIZE * SIZE];
		Arrays.fill(blocks, UNOWNED);
		boolean[] suppression = new boolean[blocks.length];
		blocks[0] = sea.id();
		suppression[0] = true;
		blocks[2] = nearest.id();
		blocks[2 * SIZE] = tied.id();
		blocks[3] = farther.id();
		blocks[SIZE - 1] = acrossRows.id();
		blocks[SIZE] = acrossRows.id();
		ExactOwnership exact = ExactOwnership.fromBlocks(SIZE, blocks, suppression);
		Source source = new Source((x, z) -> {
			if (x == 0 && z == 0) return new CellDiscovery(List.of(sea, nearest, tied, farther, acrossRows), null, exact);
			if (x == 16 && z == 0) return new CellDiscovery(List.of(regular), null, ExactOwnership.constant(SIZE, null));
			return owned(null);
		}, (plan, work) -> { throw new AssertionError("discovery cannot solve a landmass"); });
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var held = overlay.manualScan(new RequestKey(0, 0, 0));
			assertFalse(held.advance(1, () -> false));
			assertEquals(0, source.discoveries.get());
			assertTrue(held.advance(1, () -> true));
			assertTrue(held.targets().isEmpty(), "a coarse SEA suppression owner is no manual target");
			assertEquals(List.of(nearest.id()), ids(manualTargets(overlay, new RequestKey(2, 0, 0))));
			assertEquals(List.of(acrossRows.id()), ids(manualTargets(overlay, new RequestKey(0, 1, 0))));
			assertTrue(manualTargets(overlay, new RequestKey(8, 0, 1)).isEmpty(), "a run across two rows is not a rectangular envelope");
			assertEquals(List.of(acrossRows.id(), tied.id(), nearest.id(), farther.id()), ids(manualTargets(overlay, new RequestKey(0, 0, 3))));
			assertEquals(4, overlay.screenKnownLandmasses(1, 9).size());
			assertEquals(1, overlay.screenKnownLandmasses(0, 1).size());
			assertEquals(nearest.id(), overlay.screenKnownLandmass(nearest.id()).id());
			assertTrue(manualTargets(overlay, new RequestKey(257, 0, 0)).isEmpty(), "regular plans must confirm an owned sample");
			assertEquals(List.of(regular.id()), ids(manualTargets(overlay, new RequestKey(255, 0, 1))));
		}
	}

	@Test
	void aTransientHeapRefusalStaysRetryableAndDistinctFromTheWorldRefusal() {
		Plan targetPlan = plan(1, 0);
		var tries = new AtomicInteger();
		Source source = new Source((x, z) -> owned(targetPlan), (plan, work) -> {
			if (tries.incrementAndGet() == 1) {
				work.progress("SAMPLING", 0.25);
				throw LandmassUnavailableException.memory("The mock heap cannot fit this attempt", 4096L, null);
			}
			return new Refused("TOO_LARGE_FOR_BUDGET", "The mock lattice cannot fit");
		});
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			assertThrows(LandmassUnavailableException.class, () -> overlay.ownerStart(0, 0));
			var failed = overlay.screenStatus(target);
			assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, failed.state());
			assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, failed.reason());
			assertEquals(HydrologySnapshot.Stage.SAMPLING, failed.stage());
			assertEquals(250, failed.progressPermille());
			assertTrue(failed.finishedAtMillis() > 0L);
			assertEquals(ExplorationStatus.State.TO_COME, overlay.status().landmasses().getFirst().state());
			assertEquals(LazyFluvialOverlay.NO_OWNER, overlay.ownerStart(0, 0));
			var refused = overlay.screenStatus(target);
			assertEquals(HydrologySnapshot.State.REFUSED, refused.state());
			assertEquals(HydrologySnapshot.Reason.OVER_NODE_BUDGET, refused.reason());
			assertEquals(2, tries.get(), "the next blocking touch can try again immediately");
		}
	}

	private static List<String> ids(List<Landmass> landmasses) {
		return landmasses.stream().map(Landmass::id).toList();
	}

	private static List<Landmass> manualTargets(LazyFluvialOverlay overlay, RequestKey key) {
		var scan = overlay.manualScan(key);
		while (!scan.advance(2, () -> true)) {
			// Deliberately advance a bounded slice at a time.
		}
		return scan.targets();
	}

	private static Plan plan(int id, int gx) {
		long pack = CoarseMask.pack(gx, 0);
		return new Plan(String.format("%032x", id), pack, CoarseMask.of(new long[] {pack}), null);
	}

	private static CellDiscovery owned(Plan plan) {
		return new CellDiscovery(plan == null ? List.of() : List.of(plan), null, ExactOwnership.constant(SIZE, plan == null ? UNOWNED : plan.id()));
	}

	private static LazyFluvialOverlay overlay(Source source, Exploration exploration) {
		return new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS, exploration);
	}

	private static final class Gate {
		final CountDownLatch entered = new CountDownLatch(1), drain = new CountDownLatch(1), checkpointed = new CountDownLatch(1),
			finish = new CountDownLatch(1);
		final AtomicInteger calls = new AtomicInteger();

		Outcome compute(Land land, Work work) {
			this.calls.incrementAndGet();
			work.progress("SAMPLING", 0.4);
			this.entered.countDown();
			try {
				assertTrue(this.drain.await(15, TimeUnit.SECONDS));
				work.checkpoint(true);
				this.checkpointed.countDown();
				assertTrue(this.finish.await(15, TimeUnit.SECONDS));
				return land.computed();
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new LandmassUnavailableException("Fake computation was interrupted", interrupted);
			}
		}
	}

	private static final class Source implements LandmassSource {
		final AtomicInteger discoveries = new AtomicInteger();
		private final BiFunction<Integer, Integer, CellDiscovery> cells;
		private final BiFunction<Plan, Work, Outcome> computation;

		Source(BiFunction<Integer, Integer, CellDiscovery> cells, BiFunction<Plan, Work, Outcome> computation) {
			this.cells = cells;
			this.computation = computation;
		}

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return SIZE; }
		@Override public boolean supportsInPlaceSuspension() { return true; }
		@Override public List<Plan> locate(int gx, int gz) { throw new AssertionError("Exact scan uses cell discovery"); }

		@Override
		public CellDiscovery discoverCell(int x, int z, int reach) {
			this.discoveries.incrementAndGet();
			return this.cells.apply(x, z);
		}

		@Override
		public Outcome compute(Plan plan, Work work) {
			return this.computation.apply(plan, work);
		}
	}
}
