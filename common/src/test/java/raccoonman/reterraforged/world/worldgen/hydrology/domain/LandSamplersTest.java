package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LandSamplersTest {
	private static final String NAME = "land-samplers-test";
	private static final int PRIORITY = Thread.NORM_PRIORITY - 1;

	@Test
	void lookAheadUsesSharedWorkersAndRefusesWhenItsAllowanceIsFull() throws Exception {
		int limit = Math.min(3, HydrologyWorkers.capacity());
		var started = new CountDownLatch(limit);
		var release = new CountDownLatch(1);
		var finished = new CountDownLatch(limit);
		try (var samplers = new LandSamplers(limit, PRIORITY, NAME)) {
			try {
				for (int i = 0; i < limit; i++) {
					samplers.execute(() -> {
						assertTrue(HydrologyWorkers.isWorker());
						assertTrue(Thread.currentThread().isDaemon());
						assertTrue(Thread.currentThread().getName().startsWith(NAME + "-"));
						assertEquals(PRIORITY, Thread.currentThread().getPriority());
						started.countDown();
						await(release);
						finished.countDown();
					});
				}
				await(started);
				assertThrows(RejectedExecutionException.class, () -> samplers.execute(() -> {}));
			} finally {
				release.countDown();
			}
			await(finished);
		}
	}

	@Test
	void closeStopsAnActiveBodyAndReportsAnIncompleteTimedDrain() throws Exception {
		var inside = new CountDownLatch(1);
		var interrupted = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var ended = new AtomicBoolean();
		var samplers = new LandSamplers(1, PRIORITY, NAME);
		Thread closer = new Thread(samplers::close, "land-samplers-closer");
		closer.setDaemon(true);
		try {
			samplers.execute(() -> {
				inside.countDown();
				try {
					release.await();
				} catch (InterruptedException stopped) {
					interrupted.countDown();
					await(release);
				}
				ended.set(true);
			});
			await(inside);
			assertFalse(samplers.close(0));
			await(interrupted);
			closer.start();
			assertTrue(closer.isAlive());
			assertThrows(RejectedExecutionException.class, () -> samplers.execute(() -> {}));
		} finally {
			release.countDown();
			closer.join(TimeUnit.SECONDS.toMillis(10));
			samplers.close();
		}
		assertFalse(closer.isAlive());
		assertTrue(ended.get(), "close returned only after the sampler's body ended");
	}

	@Test
	void closeDropsQueuedTilesWithoutWaitingForOtherOwners() {
		int capacity = HydrologyWorkers.capacity();
		var occupied = new HydrologyWorkers.WorkGroup(capacity);
		var started = new CountDownLatch(capacity);
		var release = new CountDownLatch(1);
		var ran = new AtomicBoolean();
		var dropped = new AtomicInteger();
		try (var samplers = new LandSamplers(1, PRIORITY, NAME)) {
			for (int i = 0; i < capacity; i++) {
				assertTrue(occupied.tryExecute(Thread.NORM_PRIORITY, () -> {
					started.countDown();
					await(release);
				}));
			}
			await(started);
			samplers.execute(new LandSamplers.Task() {
				@Override public void run() { ran.set(true); }
				@Override public void dropped() { dropped.incrementAndGet(); }
			});
			assertTrue(samplers.close(TimeUnit.SECONDS.toNanos(1)));
			assertEquals(1, dropped.get());
			assertFalse(ran.get());
			assertEquals(capacity, occupied.outstanding());
		} finally {
			release.countDown();
			occupied.awaitDrained();
		}
	}

	private static void await(CountDownLatch latch) {
		try {
			assertTrue(latch.await(10, TimeUnit.SECONDS));
		} catch (InterruptedException stopped) {
			Thread.currentThread().interrupt();
			throw new AssertionError(stopped);
		}
	}
}
