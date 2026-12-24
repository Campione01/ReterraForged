package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

@ExtendWith(TestDeadlines.class)
@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LandSamplersTest {
	private static final String NAME = "land-samplers-test";
	private static final int PRIORITY = Thread.NORM_PRIORITY - 1;

	@Test
	void lookAheadBuffersTheRingWithoutWaitingForBusySharedWorkers() {
		int limit = Math.min(3, HydrologyWorkers.capacity());
		var started = new CountDownLatch(limit);
		var release = new CountDownLatch(1);
		var finished = new CountDownLatch(limit + LandSamplers.PENDING_TILES);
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
				for (int i = 0; i < LandSamplers.PENDING_TILES; i++) samplers.execute(finished::countDown);
				assertThrows(RejectedExecutionException.class, () -> samplers.execute(() -> {}));
				assertEquals(limit + LandSamplers.PENDING_TILES, finished.getCount(),
					"pending tiles wait behind the source's worker allowance while the flood can keep submitting");
			} finally {
				release.countDown();
			}
			await(finished);
		}
	}

	@Test
	void rejectedTileIsSampledInlineAndCanBeOfferedAgain() {
		var counters = new LandSamplers.Counters();
		var regions = new GeodesicLandRegions();
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var probes = new AtomicInteger();
		TerrainSurfaceSampler direct = (x, z, out) -> {
			probes.incrementAndGet();
			out.set(1, 1, .25F, .5F, 0, 0);
		};
		try (var group = new LandSamplers(1, PRIORITY, NAME, counters)) {
			regions.samplingPool(group, 0);
			try {
				group.execute(() -> {
					entered.countDown();
					await(release);
				});
				await(entered);
				var queued = new LandSamplers.Task() {
					@Override public void run() { await(release); }
					@Override public void dropped() {}
				};
				for (int i = 0; i < LandSamplers.PENDING_TILES; i++) group.execute(queued);
				assertTrue(regions.gridLand(new LandGrid.Cursor(), 2, 3, direct, direct, new TerrainSurfaceSampler.Sample()));
				assertEquals(1, probes.get());
				assertEquals(1, counters.rejected());
				assertEquals(1, regions.landTiles());
				assertEquals(1, regions.landBits().peek(2, 3));
				assertEquals(-1, regions.landBits().peek(2, 4));
			} finally {
				regions.samplingPool(null, 0);
				release.countDown();
			}
		}
		var accepted = new AtomicInteger();
		regions.samplingPool(task -> {
			accepted.incrementAndGet();
			task.run();
		}, 0);
		assertTrue(regions.gridLand(new LandGrid.Cursor(), 2, 4, direct, direct, new TerrainSurfaceSampler.Sample()));
		assertEquals(1, accepted.get(), "a rejected handoff must clear the tile's requested flag");
	}

	@Test
	void aFloodCanPublishWhileASamplerHoldsTheDispatchLock() throws Exception {
		var locked = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var returned = new CountDownLatch(1);
		var sampled = new CountDownLatch(1);
		var failure = new AtomicReference<Throwable>();
		try (var samplers = new LandSamplers(1, PRIORITY, NAME)) {
			var leaves = LandSamplers.class.getDeclaredField("leaves");
			leaves.setAccessible(true);
			var lockField = HydrologyWorkers.WorkGroup.class.getDeclaredField("lock");
			lockField.setAccessible(true);
			var lock = (ReentrantLock) lockField.get(leaves.get(samplers));
			samplers.execute(() -> {
				lock.lock();
				try {
					locked.countDown();
					await(release);
				} finally {
					lock.unlock();
				}
			});
			Thread flood = Thread.ofPlatform().daemon().unstarted(() -> {
				try {
					samplers.execute(sampled::countDown);
				} catch (Throwable refused) {
					failure.set(refused);
				} finally {
					returned.countDown();
				}
			});
			try {
				await(locked);
				flood.start();
				assertTrue(TestDeadlines.await(returned, 5, TimeUnit.SECONDS), "publishing a tile must return while the sampler holds the lock");
				assertNull(failure.get(), "a busy sampler must not drop an otherwise admissible tile");
				assertTrue(lock.isLocked());
			} finally {
				release.countDown();
				TestDeadlines.join(flood, 10, TimeUnit.SECONDS);
			}
			await(sampled);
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
			TestDeadlines.join(closer, 10, TimeUnit.SECONDS);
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
			var tile = new LandSamplers.Task() {
				@Override public void run() { ran.set(true); }
				@Override public void dropped() { dropped.incrementAndGet(); }
			};
			for (int i = 0; i <= LandSamplers.PENDING_TILES; i++) samplers.execute(tile);
			assertTrue(samplers.close(TimeUnit.SECONDS.toNanos(1)));
			assertEquals(LandSamplers.PENDING_TILES + 1, dropped.get(), "close drops the shared leaf and the source backlog");
			assertFalse(ran.get());
			assertEquals(capacity, occupied.outstanding());
			try (var replacement = new LandSamplers(1, PRIORITY, NAME)) {
				for (int i = 0; i <= LandSamplers.PENDING_TILES; i++) replacement.execute(tile);
				assertTrue(replacement.close(TimeUnit.SECONDS.toNanos(1)));
			}
			assertEquals(2 * (LandSamplers.PENDING_TILES + 1), dropped.get(), "close restored the shared queue slots");
		} finally {
			release.countDown();
			occupied.awaitDrained();
		}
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
