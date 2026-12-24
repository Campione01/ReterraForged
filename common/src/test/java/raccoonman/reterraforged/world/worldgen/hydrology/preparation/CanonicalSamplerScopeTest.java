package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.SharedCache;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandSamplers;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalSamplerScope.Request;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics.DomainEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;

@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalSamplerScopeTest {
	private final SharedCache topology = new SharedCache(42, new IslandDomainFingerprint("a".repeat(64)));

	private WorkKey key(long seed) {
		var terrain = new ChangeSet.Terrain(seed, "overworld", "terrain", "registry", "coast", "sampler", 256);
		var id = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, "input", "settings", 1, 1, 1, 1);
		return new WorkKey("test", 7, id, "domain", 1, false);
	}

	@Test
	void rejectsMissingCoordinatorAndWrongWorldBeforeBinding() {
		var fixed = PreparationWork.fixed(2, 4, () -> false);
		assertThrows(IllegalArgumentException.class, () -> new Request(key(42), 0, fixed, "bad", null));
		var wrong = new Request(key(29), 2, fixed, "bad", null);
		assertThrows(IllegalArgumentException.class, () -> CanonicalSamplerScope.run(this.topology, wrong, check -> fail()));
		assertNull(bound());
	}

	@Test
	void shrinkPauseAndResumeRespectBothAllowancesAndKeepCompletedBits() throws Exception {
		var allowance = new AtomicInteger(9);
		var waits = new AtomicInteger();
		var dropped = new AtomicBoolean();
		var events = new ArrayList<DomainCost>();
		var coordinator = Thread.currentThread();
		var control = new LiveSolveControl() {
			@Override public boolean cancelled() { return false; }
			@Override public void progress(String stage, double fraction) {}
			@Override public int threadPriority() { return 4; }
			@Override public int checkpoint(boolean await) {
				if (!await) return allowance.get();
				assertSame(coordinator, Thread.currentThread());
				assertNull(bound());
				assertTrue(dropped.get(), "await must follow the last queued callback");
				waits.incrementAndGet();
				allowance.set(1);
				return 9; // The grant changed again before resumption.
			}
		};
		var request = new Request(key(42), 2, control, "slots", events::add);
		CanonicalSamplerScope.run(this.topology, request, check -> {
			check.run();
			var initial = bound();
			assertNotNull(initial);
			assertEquals(0, field(grid(), "ring"));
			this.topology.landBits().store(1, 1, true);
			allowance.set(1);
			check.run();
			assertNull(bound());
			assertThrows(RejectedExecutionException.class, () -> initial.execute(() -> {}));
			allowance.set(2);
			check.run();
			var next = bound();
			assertNotSame(initial, next);
			startBlocked(next, new AtomicBoolean());
			next.execute(new LandSamplers.Task() {
				@Override public void run() { fail("queued tile should be discarded"); }
				@Override public void dropped() { dropped.set(bound() == null); }
			});
			allowance.set(0);
			check.run();
			assertNull(bound(), "probe the current grant again after waiting");
			allowance.set(9);
			check.run();
			assertNotSame(next, bound());
			assertNotNull(bound());
			return null;
		});
		assertNull(bound());
		assertEquals(1, waits.get());
		assertEquals(1, this.topology.landBits().peek(1, 1));
		assertEquals(2, events.size());
		assertEquals(DomainEvent.START, events.getFirst().event());
		var done = events.getLast();
		assertEquals(DomainEvent.DRAINED, done.event());
		assertEquals(1, done.actualSlots());
		assertEquals(3, done.drains());
		assertEquals(1, done.discarded());
		assertTrue(done.discardedNanos() >= 0);
		assertTrue(done.drainNanos() >= done.discardedNanos());
		assertEquals(3, done.sample().generation());
	}

	@Test
	void aSmallerGrantReachesTheBoundGroupBetweenTwoOuterCheckpoints() throws Exception {
		assumeTrue(HydrologyWorkers.capacity() >= 2, "a grant can only shrink where there is more than one worker");
		var allowance = new AtomicInteger(3);
		var control = new LiveSolveControl() {
			@Override public boolean cancelled() { return false; }
			@Override public void progress(String stage, double fraction) {}
			@Override public int threadPriority() { return 4; }
			@Override public int checkpoint(boolean await) { return allowance.get(); }
		};
		CanonicalSamplerScope.run(this.topology, new Request(key(42), 3, control, "grant", null), check -> {
			check.run();
			var pool = bound();
			startBlocked(pool, new AtomicBoolean());
			for (int less : new int[] {2, 1, 0}) {
				allowance.set(less);
				assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {}), "allowance " + less);
			}
			allowance.set(3);
			var ran = new CountDownLatch(1);
			pool.execute(ran::countDown);
			assertTrue(await(ran));
			return null;
		});
		assertNull(bound());
	}

	private static boolean await(CountDownLatch latch) {
		try {
			return TestDeadlines.await(latch, 10, TimeUnit.SECONDS);
		} catch (InterruptedException interrupted) {
			throw new AssertionError(interrupted);
		}
	}

	@Test
	void cancellationDetachesBeforeInterruptAndDrainsBeforeReporting() {
		var stop = new AtomicBoolean();
		var endedUnbound = new AtomicBoolean();
		var events = new ArrayList<DomainCost>();
		var request = new Request(key(42), 2, PreparationWork.fixed(2, 4, stop::get), "cancel", event -> {
			if (event.event() == DomainEvent.FAILED) assertTrue(endedUnbound.get());
			events.add(event);
		});
		assertThrows(CancellationException.class, () -> CanonicalSamplerScope.run(this.topology, request, check -> {
			check.run();
			startBlocked(bound(), endedUnbound);
			stop.set(true);
			check.run();
			return null;
		}));
		assertNull(bound());
		assertEquals(DomainEvent.FAILED, events.getLast().event());
		assertTrue(events.getLast().sample().cancelled());
		assertEquals(1, events.getLast().drains());
	}

	@Test
	void discoveryRefusalRemainsTheOriginalExceptionWithTracingOff() {
		var request = new Request(key(42), 2, PreparationWork.fixed(2, 4, () -> false), "refused", null);
		var refused = new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.NO_LAND_NEAR_SPAWN, "fixture");
		var ended = new AtomicBoolean();
		var actual = assertThrows(FluvialPreparationRefusedException.class, () ->
			CanonicalSamplerScope.run(this.topology, request, check -> {
				check.run();
				startBlocked(bound(), ended);
				throw refused;
			}));
		assertSame(refused, actual);
		assertTrue(ended.get());
		assertNull(bound());
	}

	private void startBlocked(LandSamplers pool, AtomicBoolean endedUnbound) {
		var entered = new CountDownLatch(1);
		var block = new CountDownLatch(1);
		pool.execute(() -> {
			entered.countDown();
			try {
				block.await();
			} catch (InterruptedException stopping) {
				endedUnbound.set(bound() == null && HydrologyWorkers.isWorker());
			}
		});
		try {
			assertTrue(TestDeadlines.await(entered, 10, TimeUnit.SECONDS));
		} catch (InterruptedException interrupted) {
			throw new AssertionError(interrupted);
		}
	}

	private LandSamplers bound() { return (LandSamplers) field(grid(), "pool"); }
	private Object grid() { return field(field(this.topology, "regions"), "grid"); }
	private static Object field(Object target, String name) {
		try {
			var f = target.getClass().getDeclaredField(name);
			f.setAccessible(true);
			return f.get(target);
		} catch (ReflectiveOperationException failure) {
			throw new AssertionError(failure);
		}
	}
}
