package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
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

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.CellDiscovery;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.ExactOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Outcome;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Plan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Refused;

@Timeout(value = 45, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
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
				assertTrue(release.await(10, TimeUnit.SECONDS));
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
				assertTrue(first.await(10, TimeUnit.SECONDS));
				assertEquals(List.of(landing.id()), solves, "the landing chunk starts before the outer halo");
				await(() -> progress.contains(new LazyFluvialOverlay.ArrivalProgress(0, 2, -1)),
					"discovery can name the second owner while the landing solve is blocked");
				assertFalse(arrival.isDone());
			} finally {
				release.countDown();
			}
			assertTrue(arrival.get(10, TimeUnit.SECONDS));
			assertEquals(List.of(landing.id(), neighbour.id()), solves);
			assertEquals(new LazyFluvialOverlay.ArrivalProgress(2, 2, 0), progress.getLast());
			var warm = new ArrayList<LazyFluvialOverlay.ArrivalProgress>();
			try (var lease = overlay.prepareArrival(0, 0, 47, 0, warm::add)) {
				assertEquals(new LazyFluvialOverlay.ArrivalProgress(0, 0, 0), warm.getLast());
			}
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
					assertTrue(releaseRecall.await(20, TimeUnit.SECONDS));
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
				assertTrue(recallEntered.await(10, TimeUnit.SECONDS));
				assertEquals(LandmassPriority.ARRIVAL, overlay.status().landmasses().getFirst().priority());
				Thread.ofPlatform().daemon().start(real);
				await(() -> overlay.stats().maxWaiting() == 2, "both callers joined the same arrival flight");
				assertEquals(LandmassPriority.BLOCKING, overlay.status().landmasses().getFirst().priority());
				caller.interrupt();
				var stopped = assertThrows(ExecutionException.class, () -> arrival.get(10, TimeUnit.SECONDS));
				assertInstanceOf(CancellationException.class, stopped.getCause());
				assertTrue(arrivalInterrupted.get());
				assertFalse(real.isDone());
				assertFalse(recallInterrupted.get());
			} finally {
				releaseRecall.countDown();
			}
			assertFalse(real.get(10, TimeUnit.SECONDS));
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

	private record Source(BiFunction<Integer, Integer, CellDiscovery> discovery, Function<Plan, Outcome> solve) implements LandmassSource {
		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return 16; }
		@Override public CellDiscovery discoverCell(int x, int z, int reach) { return this.discovery.apply(x, z); }
		@Override public List<Plan> locate(int x, int z) { throw new AssertionError("The fixture needs exact discovery"); }
		@Override public Outcome compute(Plan plan, Work work) { return this.solve.apply(plan); }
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
