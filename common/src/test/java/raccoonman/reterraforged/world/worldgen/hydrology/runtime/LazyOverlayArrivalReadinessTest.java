package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.server.hydrology.ArrivalReadiness;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay.ReadLease;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.FailureKind;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.CellDiscovery;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.ExactOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Outcome;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Plan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Refused;

@Timeout(value = 45 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LazyOverlayArrivalReadinessTest {
	private static final Refused WORLD_REFUSAL = new Refused("TOO_LARGE_FOR_BUDGET", "Fixture world decision");

	@Test
	void asksForTheCentralChunkFirstAndCountsDistinctColdOwners() throws Exception {
		Plan landing = plan(1), neighbour = plan(2);
		var first = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var solves = new CopyOnWriteArrayList<String>();
		var progress = new CopyOnWriteArrayList<LazyFluvialOverlay.ArrivalProgress>();
		var source = new Source((x, z) -> owned(x == 0 ? neighbour : landing), plan -> {
			solves.add(plan.id());
			first.countDown();
			try {
				assertTrue(TestDeadlines.await(release, 10, TimeUnit.SECONDS));
			} catch (InterruptedException cancelled) {
				throw new AssertionError(cancelled);
			}
			return WORLD_REFUSAL;
		});
		try (var overlay = overlay(source, new Keeper() { })) {
			var arrival = new FutureTask<>(() -> {
				try (var lease = overlay.prepareArrival(0, 0, 47, 0, progress::add)) {
					assertTrue(overlay.ready(0, 0, 47, 0));
				}
				return true;
			});
			Thread.ofPlatform().daemon().start(arrival);
			try {
				assertTrue(TestDeadlines.await(first, 10, TimeUnit.SECONDS));
				assertEquals(List.of(landing.id()), solves, "the landing chunk starts before the outer halo");
				await(() -> progress.contains(new LazyFluvialOverlay.ArrivalProgress(0, 2, -1)),
					"discovery can name the second owner while the landing solve is blocked");
				assertFalse(arrival.isDone());
			} finally {
				release.countDown();
			}
			assertTrue(TestDeadlines.get(arrival, 10, TimeUnit.SECONDS));
			assertEquals(List.of(landing.id(), neighbour.id()), solves);
			assertEquals(new LazyFluvialOverlay.ArrivalProgress(2, 2, 0), progress.getLast());
			var warm = new ArrayList<LazyFluvialOverlay.ArrivalProgress>();
			try (var lease = overlay.prepareArrival(0, 0, 47, 0, warm::add)) {
				assertEquals(new LazyFluvialOverlay.ArrivalProgress(0, 0, 0), warm.getLast());
			}
		}
	}

	@Test
	void arrivalDoesNotRetryASecondIslandThatFailedWhileWaitingForTheFirst() throws Exception {
		Plan first = plan(1), second = plan(2);
		var bothStarted = new CountDownLatch(2);
		var finishFirst = new CountDownLatch(1);
		var finishSecond = new CountDownLatch(1);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var memory = LandmassUnavailableException.memory("Second island FAST admission refused", 4096, null);
		var source = new Source((x, z) -> owned(x == 0 ? first : second), (plan, profile) -> {
			boolean landing = plan.id().equals(first.id());
			bothStarted.countDown();
			try {
				assertTrue(TestDeadlines.await(landing ? finishFirst : finishSecond, 30, TimeUnit.SECONDS));
			} catch (InterruptedException interrupted) {
				throw new AssertionError(interrupted);
			}
			if (landing) return WORLD_REFUSAL;
			attempts.add(profile);
			if (profile.isFast()) throw memory;
			return new Refused("FULL_MODE_TOO_LARGE", "Fixture STANDARD limit", FailureKind.FULL_MODE_TOO_LARGE);
		});
		// Give the two synthetic plans independent slots without relying on small-island sharing or host capacity.
		try (var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL,
				256, Exploration.inMemory(2).withWorkers(1, 1, 1))) {
			var arrival = new FutureTask<>(() -> {
				try (var lease = overlay.prepareArrival(0, 0, 31, 0)) {
					return true;
				}
			});
			Thread.ofPlatform().daemon().start(arrival);
			try {
				await(() -> bothStarted.getCount() == 0 && overlay.stats().maxWaiting() == 1,
					"arrival waits on the first of two running islands");
				var target = overlay.landmasses().getLast();
				assertEquals(second.id(), target.id());
				finishSecond.countDown();
				await(() -> overlay.screenStatus(target).state() == HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE,
					"the second island published its failure before the first finished");
				assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, overlay.screenStatus(target).reason());
				assertFalse(arrival.isDone());
			} finally {
				finishSecond.countDown();
				finishFirst.countDown();
			}
			var failed = assertThrows(ExecutionException.class, () -> TestDeadlines.get(arrival, 10, TimeUnit.SECONDS));
			var failure = assertInstanceOf(LandmassUnavailableException.class, failed.getCause());
			assertSame(memory, failure.getCause());
			assertEquals(WORLD_REFUSAL, overlay.landmasses().getFirst().refusal());
			assertEquals(List.of(ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
		}
	}

	@Test
	void waitsForAllFootprintCellsAndCoarseSeaDependenciesAndKeepsBothPagesPinned() {
		Plan west = plan(1), sea = plan(2), east = plan(3);
		var westCell = new CellDiscovery(List.of(west, sea), null, new ExactOwnership(16,
			new int[] {0, 15, 16}, new String[] {CellDiscovery.UNOWNED, west.id(), CellDiscovery.UNOWNED},
			new boolean[] {false, true, false}));
		Set<String> solved = ConcurrentHashMap.newKeySet();
		var source = new Source((x, z) -> x == 63 && z == 0 ? westCell : x == 64 && z == 0 ? owned(east) : owned(null), plan -> {
			solved.add(plan.id());
			return WORLD_REFUSAL;
		});
		try (var overlay = overlay(source, new Keeper() { })) {
			assertFalse(overlay.ready(1023, 0, 1024, 0));
			try (var lease = overlay.prepareArrival(1023, 0, 1024, 0)) {
				assertEquals(Set.of(west.id(), sea.id(), east.id()), solved);
				assertTrue(overlay.ready(1023, 0, 1024, 0));
				overlay.resolve(2048, 0, 2048, 0);
				assertTrue(overlay.ready(1023, 0, 1024, 0), "both pages must outlive pressure on the one-page cache");
			}
			assertFalse(overlay.ready(1023, 0, 1024, 0), "closing the lease allowed a pinned page to be retired");
		}
	}

	@Test
	void aPublishedDamagedDecisionIsUnavailableOnlyWhereItMatters() {
		Plan bad = plan(1);
		var cell = new CellDiscovery(List.of(bad), null, new ExactOwnership(16,
			new int[] {0, 1}, new String[] {bad.id(), CellDiscovery.UNOWNED}));
		var source = new Source((x, z) -> x == 0 && z == 0 ? cell : owned(null), plan -> {
			throw new AssertionError("The fixture provides a recalled decision");
		});
		var keeper = new Keeper() {
			@Override public Kept recall(Plan plan) {
				return new Kept(null, new Refused("STORE_CONFLICT", "Fixture damage"), true, true, 0, null, -1);
			}
		};
		try (var overlay = overlay(source, keeper)) {
			overlay.resolve(0, 0, 15, 15);
			assertTrue(overlay.ready(0, 0, 0, 0), "ordinary world reads keep their settled fallback");
			assertThrows(LandmassUnavailableException.class, () -> overlay.prepareArrival(0, 0, 0, 0));
			try (var lease = overlay.prepareArrival(1, 0, 1, 0)) {
				assertFalse(overlay.owns(1, 0));
			}
			overlay.resolve(2048, 0, 2048, 0);
			assertFalse(overlay.ready(0, 0, 0, 0), "the refused arrival released its pin");
		}
	}

	@Test
	void cancellationRestoresBothQueuedPrioritiesBeforeTheCoordinatorReturns() throws Exception {
		Plan far = plan(1), manual = plan(2), ahead = plan(3), blocker = plan(4);
		var plans = List.of(far, manual, ahead, blocker);
		var running = new CountDownLatch(1);
		var releaseSlot = new CompletableFuture<Void>();
		var bothRequested = new CountDownLatch(1);
		var releaseProgress = new CompletableFuture<Void>();
		var order = new CopyOnWriteArrayList<String>();
		var source = new Source((x, z) -> owned(plans.get(x)), (plan, profile) -> {
			if (plan.id().equals(blocker.id())) {
				running.countDown();
				releaseSlot.join();
				return WORLD_REFUSAL;
			}
			order.add(plan.id());
			if (!plan.id().equals(ahead.id()) && !profile.isFast()) {
				throw LandmassUnavailableException.memory("STANDARD admission refused", 4096, null);
			}
			return WORLD_REFUSAL;
		});
		try (var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL, 256, 1);
				var arrivals = new ArrivalReadiness<Integer, String>()) {
			var blocking = new FutureTask<>(() -> overlay.owns(48, 0));
			Thread.ofPlatform().daemon().start(blocking);
			try {
				assertTrue(TestDeadlines.await(running, 10, TimeUnit.SECONDS));
				overlay.request(0, 0, 0, 0, LandmassPriority.FAR_VIEW);
				await(() -> overlay.status().queued() == 1, "far view queued behind the real terrain read");
				assertTrue(arrivals.admit(1, "landing", 0, () -> overlay.prepareArrival(0, 0, 31, 0, progress -> {
					if (progress.landmassesNeeded() == 2) {
						bothRequested.countDown();
						releaseProgress.join();
					}
				})));
				assertTrue(TestDeadlines.await(bothRequested, 10, TimeUnit.SECONDS));
				var first = overlay.screenKnownLandmass(far.id());
				var second = overlay.screenKnownLandmass(manual.id());
				overlay.offerManual(second);
				overlay.request(32, 0, 32, 0, LandmassPriority.START_AHEAD);
				await(() -> overlay.status().queued() == 3, "both lookahead flights and the independent request are queued");
				assertEquals(HydrologySnapshot.Priority.ARRIVAL, overlay.screenStatus(first).priority());
				assertEquals(HydrologySnapshot.Priority.ARRIVAL, overlay.screenStatus(second).priority());

				assertTrue(arrivals.cancel(1));
				assertEquals(HydrologySnapshot.Priority.FAR_VIEW, overlay.screenStatus(first).priority());
				assertEquals(HydrologySnapshot.Priority.PREGENERATION, overlay.screenStatus(second).priority());
				releaseSlot.complete(null);
				assertFalse(TestDeadlines.get(blocking, 10, TimeUnit.SECONDS));
				await(() -> !first.computing() && !second.computing(), "the two shared requests finish while the callback is held");
				assertEquals(List.of(ahead.id(), far.id(), manual.id(), manual.id()), order,
					"the scheduler restores queue order and only the manual request retries with FAST");
				assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, overlay.screenStatus(first).state());
				assertEquals(WORLD_REFUSAL, second.refusal());
			} finally {
				releaseProgress.complete(null);
				releaseSlot.complete(null);
			}
		}
	}

	@Test
	void replacingOneDestinationRetainsTheOtherArrivalAndItsFallback() throws Exception {
		Plan land = plan(1);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var resume = new CompletableFuture<Void>();
		var source = new Source((x, z) -> owned(land), (plan, profile) -> {
			attempts.add(profile);
			resume.join();
			if (!profile.isFast()) throw LandmassUnavailableException.memory("STANDARD admission refused", 4096, null);
			return WORLD_REFUSAL;
		});
		try (var overlay = overlay(source, new Keeper() { }); var arrivals = new ArrivalReadiness<Integer, String>()) {
			try {
				assertTrue(arrivals.admit(1, "shared", 0, () -> overlay.prepareArrival(0, 0, 0, 0)));
				assertTrue(arrivals.admit(2, "shared", 0, () -> overlay.prepareArrival(0, 0, 0, 0)));
				await(() -> overlay.stats().maxWaiting() == 2, "both actors await the same flight");
				assertTrue(arrivals.admit(1, "replacement", 0, () -> ReadLease.NONE));
				assertEquals(LandmassPriority.ARRIVAL, overlay.status().landmasses().getFirst().priority());
				resume.complete(null);
				await(() -> arrivals.snapshot(2).state() == ArrivalReadiness.State.READY, "the second actor can still transfer");
				assertEquals(List.of(ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
			} finally {
				resume.complete(null);
			}
		}
	}

	@Test
	void interruptedWaitReleasesItsSingleVoteButKeepsTheSpeculativeArrivalHint() throws Exception {
		Plan land = plan(1);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var resume = new CompletableFuture<Void>();
		var source = new Source((x, z) -> owned(land), (plan, profile) -> {
			attempts.add(profile);
			resume.join();
			throw LandmassUnavailableException.memory("STANDARD admission refused", 4096, null);
		});
		try (var overlay = overlay(source, new Keeper() { })) {
			try {
				overlay.request(0, 0, 0, 0, LandmassPriority.ARRIVAL);
				await(() -> attempts.size() == 1, "a one-shot arrival hint is running");
				var arrival = new FutureTask<>(() -> overlay.prepareArrival(0, 0, 0, 0));
				var caller = Thread.ofPlatform().daemon().start(arrival);
				await(() -> overlay.stats().maxWaiting() == 1, "lookahead has progressed to the synchronous wait");
				caller.interrupt();
				var stopped = assertThrows(ExecutionException.class, () -> TestDeadlines.get(arrival, 10, TimeUnit.SECONDS));
				assertInstanceOf(CancellationException.class, stopped.getCause());
				assertEquals(LandmassPriority.ARRIVAL, overlay.status().landmasses().getFirst().priority());
				resume.complete(null);
				await(() -> !overlay.landmasses().getFirst().computing(), "the hint ends at the transient refusal");
				assertEquals(List.of(ComputationProfile.STANDARD), attempts);
			} finally {
				resume.complete(null);
			}
		}
	}

	@Test
	void withdrawnLookupsYieldToTheNextArrivalAndAllowBlockingTakeover() throws Exception {
		Plan background = plan(1), first = plan(2), blocking = plan(3), withdrawn = plan(4), next = plan(5);
		var plans = List.of(background, first, blocking, withdrawn, next);
		var reads = new CopyOnWriteArrayList<String>();
		var releaseBackground = new CompletableFuture<Void>();
		var releaseFirst = new CompletableFuture<Void>();
		var bothQueued = new CountDownLatch(1);
		var nextQueued = new CountDownLatch(1);
		var source = new Source((x, z) -> owned(plans.get(x)), plan -> { throw new AssertionError("Recall provides the decision"); });
		var keeper = new Keeper() {
			@Override public Kept recall(Plan plan) {
				reads.add(plan.id());
				if (plan.id().equals(background.id())) releaseBackground.join();
				if (plan.id().equals(first.id())) releaseFirst.join();
				return this.refuse(plan, 0, WORLD_REFUSAL);
			}
		};
		try (var overlay = overlay(source, keeper); var arrivals = new ArrivalReadiness<Integer, String>()) {
			try {
				overlay.request(0, 0, 0, 0, LandmassPriority.FAR_VIEW);
				await(() -> reads.contains(background.id()), "the background locator is busy");
				assertTrue(arrivals.admit(1, "first", 0, () -> overlay.prepareArrival(16, 0, 16, 0)));
				await(() -> reads.contains(first.id()), "the arrival locator is busy");
				assertTrue(arrivals.admit(2, "cancelled", 0, () -> overlay.prepareArrival(32, 0, 63, 0, progress -> {
					if (progress.landmassesNeeded() == 2) bothQueued.countDown();
				})));
				assertTrue(TestDeadlines.await(bothQueued, 10, TimeUnit.SECONDS));
				assertTrue(arrivals.cancel(2));
				var pending = overlay.screenKnownLandmass(withdrawn.id());
				assertEquals(HydrologySnapshot.Priority.PREGENERATION, overlay.screenStatus(pending).priority());
				assertTrue(arrivals.admit(3, "next", 0, () -> overlay.prepareArrival(64, 0, 64, 0, progress -> nextQueued.countDown())));
				assertTrue(TestDeadlines.await(nextQueued, 10, TimeUnit.SECONDS));
				releaseFirst.complete(null);
				await(() -> arrivals.snapshot(3).state() == ArrivalReadiness.State.READY, "the next arrival bypassed both withdrawals");
				assertEquals(List.of(background.id(), first.id(), next.id()), reads);

				var real = new FutureTask<>(() -> overlay.owns(32, 0));
				Thread.ofPlatform().daemon().start(real);
				assertFalse(TestDeadlines.get(real, 10, TimeUnit.SECONDS));
				assertEquals(List.of(background.id(), first.id(), next.id(), blocking.id()), reads);
				releaseBackground.complete(null);
				await(() -> !pending.computing(), "the remaining lookup completed on the background worker");
				assertEquals(WORLD_REFUSAL, pending.refusal());
				assertEquals(List.of(background.id(), first.id(), next.id(), blocking.id(), withdrawn.id()), reads);
			} finally {
				releaseFirst.complete(null);
				releaseBackground.complete(null);
			}
		}
	}

	@Test
	void interruptionLeavesTheKeeperRecallAndRealWorldWaitRunning() throws Exception {
		var recallEntered = new CountDownLatch(1);
		var releaseRecall = new CountDownLatch(1);
		var recallInterrupted = new AtomicBoolean();
		var arrivalInterrupted = new AtomicBoolean();
		var calls = new AtomicInteger();
		Plan land = plan(1);
		var source = new Source((x, z) -> owned(land), plan -> { throw new AssertionError("Recall provides the decision"); });
		var keeper = new Keeper() {
			@Override public Kept recall(Plan plan) throws IOException {
				calls.incrementAndGet();
				recallEntered.countDown();
				try {
					assertTrue(TestDeadlines.await(releaseRecall, 20, TimeUnit.SECONDS));
				} catch (InterruptedException cancelled) {
					recallInterrupted.set(true);
					throw new IOException(cancelled);
				}
				return this.refuse(plan, 0, WORLD_REFUSAL);
			}
		};
		try (var overlay = overlay(source, keeper)) {
			var arrival = new FutureTask<>(() -> {
				try (var lease = overlay.prepareArrival(0, 0, 0, 0)) {
					return true;
				} finally {
					arrivalInterrupted.set(Thread.currentThread().isInterrupted());
					assertFalse(FluvialQueryOrigin.isArrival());
				}
			});
			Thread caller = Thread.ofPlatform().daemon().start(arrival);
			var real = new FutureTask<>(() -> overlay.owns(0, 0));
			try {
				assertTrue(TestDeadlines.await(recallEntered, 10, TimeUnit.SECONDS));
				assertEquals(LandmassPriority.ARRIVAL, overlay.status().landmasses().getFirst().priority());
				Thread.ofPlatform().daemon().start(real);
				await(() -> overlay.stats().maxWaiting() == 2, "both callers joined the same arrival flight");
				assertEquals(LandmassPriority.BLOCKING, overlay.status().landmasses().getFirst().priority());
				caller.interrupt();
				var stopped = assertThrows(ExecutionException.class, () -> TestDeadlines.get(arrival, 10, TimeUnit.SECONDS));
				assertInstanceOf(CancellationException.class, stopped.getCause());
				assertTrue(arrivalInterrupted.get());
				assertEquals(LandmassPriority.BLOCKING, overlay.status().landmasses().getFirst().priority());
				assertFalse(real.isDone());
				assertFalse(recallInterrupted.get());
			} finally {
				releaseRecall.countDown();
			}
			assertFalse(TestDeadlines.get(real, 10, TimeUnit.SECONDS));
			assertEquals(1, calls.get());
		}
	}

	private static Plan plan(int n) {
		long node = CoarseMask.pack(n, 0);
		return new Plan(String.format("%032x", n), node, CoarseMask.of(new long[] {node}), null);
	}

	private static CellDiscovery owned(Plan owner) {
		return new CellDiscovery(owner == null ? List.of() : List.of(owner), null,
			ExactOwnership.constant(16, owner == null ? CellDiscovery.UNOWNED : owner.id()));
	}

	private static LazyFluvialOverlay overlay(Source source, LandmassKeeper keeper) {
		return new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL,
			256, Exploration.inMemory(1).withKeeper(keeper), 1, 1);
	}

	private record Source(BiFunction<Integer, Integer, CellDiscovery> discovery,
			BiFunction<Plan, ComputationProfile, Outcome> solve) implements LandmassSource {
		Source(BiFunction<Integer, Integer, CellDiscovery> discovery, Function<Plan, Outcome> solve) {
			this(discovery, (plan, profile) -> solve.apply(plan));
		}

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return 16; }
		@Override public CellDiscovery discoverCell(int x, int z, int reach) { return this.discovery.apply(x, z); }
		@Override public List<Plan> locate(int x, int z) { throw new AssertionError("The fixture needs exact discovery"); }
		@Override public Outcome compute(Plan plan, Work work) { return this.solve.apply(plan, work.profile()); }
	}

	private abstract static class Keeper implements LandmassKeeper {
		@Override public boolean canRecallEvicted() { return true; }
		@Override public Kept recall(Plan plan) throws IOException { return null; }
		@Override public Kept keep(Plan plan, int budget, LandmassSource.Computed computed, int workers) {
			throw new AssertionError("The fixture finishes with world decisions");
		}
		@Override public Kept refuse(Plan plan, int budget, Refused refusal) {
			return new Kept(null, refusal, false, false, budget, null, 0);
		}
	}
}
