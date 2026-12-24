package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class HydrologyWorkersTest {
	@Test
	void leavesReserveAtLeastAQuarterAndAlwaysLeaveTwoWhenPossible() {
		assertEquals(1, HydrologyWorkers.capacity(1));
		assertEquals(1, HydrologyWorkers.capacity(3));
		assertEquals(2, HydrologyWorkers.capacity(4));
		assertEquals(6, HydrologyWorkers.capacity(8));
		assertEquals(6, HydrologyWorkers.capacity(9));
		assertEquals(12, HydrologyWorkers.capacity(16));
		assertEquals(16, HydrologyWorkers.capacity(64));
	}

	@Test
	void allOwnersShareOneBoundedQueueAndAColdOwnerCanReuseCancelledSlots() throws Exception {
		int capacity = HydrologyWorkers.capacity();
		var blockers = new HydrologyWorkers.WorkGroup(capacity);
		var release = new CountDownLatch(1);
		var entered = new CountDownLatch(capacity);
		var queued = new ArrayList<HydrologyWorkers.WorkGroup>();
		var next = new HydrologyWorkers.WorkGroup(1);
		var ran = new AtomicInteger();
		try {
			occupy(blockers, entered, release);
			for (int i = 0; i < HydrologyWorkers.QUEUE_CAPACITY; i++) {
				var owner = new HydrologyWorkers.WorkGroup(1);
				queued.add(owner);
				assertTrue(owner.tryExecute(Thread.NORM_PRIORITY, ran::incrementAndGet));
			}
			assertFalse(next.tryExecute(Thread.NORM_PRIORITY, ran::incrementAndGet));
			assertEquals(0, ran.get());
			for (var owner : queued) assertEquals(1, owner.queuedTasks());
			queued.getFirst().cancel();
			queued.getFirst().awaitDrained();
			assertTrue(next.tryExecute(Thread.NORM_PRIORITY, ran::incrementAndGet));
			for (var owner : queued) owner.cancel();
			release.countDown();
			next.awaitDrained();
			assertEquals(1, ran.get());
		} finally {
			release.countDown();
			blockers.awaitDrained();
			for (var owner : queued) {
				owner.cancel();
				owner.awaitDrained();
			}
			next.cancel();
			next.awaitDrained();
		}
	}

	@Test
	void cancellationWaitsForTheBodyAndPreservesTheCoordinatorInterrupt() throws Exception {
		var entered = new CountDownLatch(1);
		var requested = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var returned = new CountDownLatch(1);
		var bodyLeft = new AtomicBoolean();
		var callerInterrupted = new AtomicBoolean();
		var failure = new AtomicReference<Throwable>();
		try (var scheduler = HydrologyScheduler.production(1)) {
			Thread caller = Thread.ofPlatform().daemon().start(() -> {
				try {
					scheduler.forEach(0, 1, () -> false, (from, to) -> {
						entered.countDown();
						try {
							release.await();
						} catch (InterruptedException interrupted) {
							requested.countDown();
							await(release);
						} finally {
							bodyLeft.set(true);
						}
					});
				} catch (Throwable stopped) {
					failure.set(stopped);
				} finally {
					callerInterrupted.set(Thread.currentThread().isInterrupted());
					returned.countDown();
				}
			});
			try {
				await(entered);
				caller.interrupt();
				await(requested);
				TestDeadlines.await(() -> caller.getState() == Thread.State.WAITING || returned.getCount() == 0,
					10, TimeUnit.SECONDS, "the interrupted coordinator drains the body or returns prematurely");
				assertEquals(1L, returned.getCount(), "the body still owns state after it is interrupted");
			} finally {
				release.countDown();
				TestDeadlines.join(caller, 10, TimeUnit.SECONDS);
			}
			assertInstanceOf(CancellationException.class, failure.get());
			assertTrue(bodyLeft.get());
			assertTrue(callerInterrupted.get());
		}
	}

	@Test
	void nestedRowsAndRangesFinishOnTheOnlyAvailableSlotAndUseTheCapturedCpuObserver() throws Exception {
		int unavailable = HydrologyWorkers.capacity() - 1;
		var blockers = new HydrologyWorkers.WorkGroup(Math.max(1, unavailable));
		var release = new CountDownLatch(1);
		var entered = new CountDownLatch(unavailable);
		var outer = new HydrologyWorkers.WorkGroup(1);
		var visits = new ArrayList<Integer>();
		var nanos = new AtomicLong();
		var allowNested = new CountDownLatch(1);
		try (var scheduler = HydrologyScheduler.production(1)) {
			occupy(blockers, entered, release);
			HydrologyWorkers.Work work;
			try (var cpu = HydrologyWorkers.observeCpu(nanos::addAndGet)) {
				work = outer.trySubmit(Thread.NORM_PRIORITY, () -> {
					await(allowNested);
					Thread owner = Thread.currentThread();
					try (var rows = new RowParallel(2, SharedRowBatches.factory(PausedNestedControl.INSTANCE, null))) {
						rows.forTasks(2, row -> scheduler.forEach(0, 2, () -> false, (from, to) -> {
							assertSame(owner, Thread.currentThread());
							for (int i = from; i < to; i++) visits.add(row * 2 + i);
						}));
					}
					long start = System.nanoTime();
					while (System.nanoTime() - start < 5_000_000L) Thread.onSpinWait();
				});
			}
			assertNotNull(work);
			allowNested.countDown();
			assertTrue(work.awaitDrained(TimeUnit.NANOSECONDS.toMillis(TestDeadlines.nanos(10, TimeUnit.SECONDS))));
			assertNull(work.failure());
			assertEquals(List.of(0, 1, 2, 3), visits);
			long charged = nanos.get();
			assertTrue(charged > 0);
			var unrelated = outer.trySubmit(Thread.NORM_PRIORITY, () -> {});
			assertNotNull(unrelated);
			assertTrue(unrelated.awaitDrained(TimeUnit.NANOSECONDS.toMillis(TestDeadlines.nanos(10, TimeUnit.SECONDS))));
			assertEquals(charged, nanos.get(), "observer leaked into another scope");
		} finally {
			allowNested.countDown();
			release.countDown();
			outer.cancel();
			outer.awaitDrained();
			blockers.awaitDrained();
		}
	}

	private enum PausedNestedControl implements LiveSolveControl {
		INSTANCE;

		@Override public int checkpoint(boolean await) {
			assertFalse(await, "an admitted outer body must finish its nested work without parking");
			return 0;
		}

		@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) { }
	}

	private static void occupy(HydrologyWorkers.WorkGroup blockers, CountDownLatch entered, CountDownLatch release) {
		long count = entered.getCount();
		for (int i = 0; i < count; i++) {
			assertTrue(blockers.tryExecute(Thread.NORM_PRIORITY, () -> {
				entered.countDown();
				await(release);
			}));
		}
		await(entered);
	}

	private static void await(CountDownLatch latch) {
		try {
			assertTrue(TestDeadlines.await(latch, 10, TimeUnit.SECONDS));
		} catch (InterruptedException stopped) {
			Thread.currentThread().interrupt();
			throw new AssertionError(stopped);
		}
	}
}
