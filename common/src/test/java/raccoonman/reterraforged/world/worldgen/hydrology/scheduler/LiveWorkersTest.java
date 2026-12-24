package raccoonman.reterraforged.world.worldgen.hydrology.scheduler;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;

@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LiveWorkersTest {
	/** Zero is a pause. An awaiting call resumes with the given allowance, or reports a cancellation. */
	private static final class Live implements LiveWorkers.Allowance {
		private final AtomicInteger bodies = new AtomicInteger();
		private volatile int allowance = 3;
		private volatile boolean cancelled, cancelDuringPause;
		private int awaited;

		@Override public int checkpoint(boolean await) {
			if (await) {
				this.awaited++;
				assertEquals(0, this.bodies.get(), "a leaf was still at work when the coordinator parked");
				if (this.cancelDuringPause) this.cancelled = true;
				this.allowance = 3;
			}
			if (this.cancelled) throw new CancellationException("stopped");
			return this.allowance;
		}
	}

	/** Works until it is asked to stop, like a long encoding. */
	private static Runnable polling(LiveWorkers workers, Live live, CountDownLatch entered, CountDownLatch left) {
		return () -> {
			live.bodies.incrementAndGet();
			entered.countDown();
			while (workers.mayGoOn()) Thread.onSpinWait();
			live.bodies.decrementAndGet();
			left.countDown();
		};
	}

	@Test
	void theCoordinatorCountsAndALoweredAllowanceSendsLeavesBack() throws Exception {
		var live = new Live();
		try (var scheduler = HydrologyScheduler.production(4)) {
			var workers = new LiveWorkers(scheduler, live);
			var entered = new CountDownLatch(2);
			var left = new CountDownLatch(2);
			assertTrue(workers.tryStart(polling(workers, live, entered, left)));
			assertTrue(workers.tryStart(polling(workers, live, entered, left)));
			assertFalse(workers.tryStart(() -> { }), "two leaves and the coordinator are three threads");
			assertTrue(TestDeadlines.await(entered, 10L, TimeUnit.SECONDS));
			live.allowance = 1;
			assertTrue(TestDeadlines.await(left, 10L, TimeUnit.SECONDS));
			assertFalse(workers.tryStart(() -> { }));
			assertEquals(0, live.awaited);
		}
	}

	@Test
	void aPauseWaitsForTheLeavesAndOnlyCancelsWhenItIsCancelled() throws Exception {
		var live = new Live();
		try (var scheduler = HydrologyScheduler.production(4)) {
			var workers = new LiveWorkers(scheduler, live);
			workers.pausePoint();
			assertEquals(0, live.awaited, "no pause was requested");
			for (int round = 1; round <= 2; round++) {
				var entered = new CountDownLatch(1);
				start(workers, polling(workers, live, entered, new CountDownLatch(1)));
				assertTrue(TestDeadlines.await(entered, 10L, TimeUnit.SECONDS));
				live.allowance = 0;
				workers.pausePoint();
				assertEquals(round, live.awaited);
			}
			live.allowance = 0;
			live.cancelDuringPause = true;
			assertEquals("stopped", assertThrows(CancellationException.class, workers::pausePoint).getMessage());
			// Work that is cancelled without a pause ends at the cancellation points of its owner.
			assertDoesNotThrow(workers::pausePoint);
			assertFalse(workers.tryStart(() -> { }));
			assertEquals(3, live.awaited);
			live.cancelled = false;
			var again = new CountDownLatch(1);
			start(workers, again::countDown);
			assertTrue(TestDeadlines.await(again, 10L, TimeUnit.SECONDS), "a failed pause does not keep later leaves away");
			assertSame(4, workers.workers());
		}
	}

	/** The slot of a leaf is free shortly after its body, so an immediate request can still find it taken. */
	private static void start(LiveWorkers workers, Runnable leaf) {
		while (!workers.tryStart(leaf)) Thread.onSpinWait();
	}
}
