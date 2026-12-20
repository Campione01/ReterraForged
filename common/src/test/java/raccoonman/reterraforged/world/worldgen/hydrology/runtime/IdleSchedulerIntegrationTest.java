package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;

@Timeout(value = 30 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class IdleSchedulerIntegrationTest {
	@Test
	void aLocatorAndAnUrgentSolveBothTakeTheNextDrainedSlot() throws Exception {
		for (LandmassPriority priority : new LandmassPriority[] { LandmassPriority.BLOCKING, LandmassPriority.ARRIVAL }) {
			var scheduler = new LandmassScheduler("idle-gate", 1, 2, 1, 1);
			var landed = new CountDownLatch(1);
			var batch = new CountDownLatch(1);
			var urgentStarted = new CountDownLatch(1);
			var urgentResult = new CountDownLatch(1);
			var resumed = new CountDownLatch(1);
			var resumedAllowance = new AtomicInteger();
			try {
				scheduler.idleAdmission(() -> 1, () -> false);
				var background = scheduler.submitResumable(LandmassPriority.IDLE, run -> {
					landed.countDown();
					batch.await();
					resumedAllowance.set(run.checkpoint(true));
					resumed.countDown();
				}, failure -> { throw new AssertionError(failure); });
				assertTrue(TestDeadlines.await(landed, 3, TimeUnit.SECONDS));
				scheduler.foregroundLocation(true);
				assertEquals(0, background.checkpoint(false), "the urgent locator withdraws the next batch before finding a plan");
				scheduler.submitResumable(priority, run -> {
					urgentStarted.countDown();
					urgentResult.await();
				}, failure -> { throw new AssertionError(failure); });
				assertEquals(1L, urgentStarted.getCount(), "the admitted idle batch must drain before the urgent solve");
				batch.countDown();
				assertTrue(TestDeadlines.await(urgentStarted, 3, TimeUnit.SECONDS));
				assertEquals(LandmassScheduler.State.SUSPENDED, background.state());
				scheduler.foregroundLocation(false);
				urgentResult.countDown();
				assertTrue(TestDeadlines.await(resumed, 3, TimeUnit.SECONDS));
				assertEquals(1, resumedAllowance.get());
			} finally {
				batch.countDown();
				urgentResult.countDown();
				scheduler.close();
				assertTrue(scheduler.awaitQuiet(3000));
			}
		}
	}

	@Test
	void pauseDrainsAndUrgencyCanDiscardTheParkedPrecommitBody() throws Exception {
		var scheduler = new LandmassScheduler("idle-heap", 1, 2, 1, 1);
		var pressure = new AtomicBoolean();
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var stopped = new CountDownLatch(1);
		try {
			scheduler.idleAdmission(() -> 1, pressure::get);
			var background = scheduler.submitResumable(LandmassPriority.IDLE, run -> {
				entered.countDown();
				release.await();
				run.checkpoint(true);
			}, ignored -> stopped.countDown());
			assertTrue(TestDeadlines.await(entered, 3, TimeUnit.SECONDS));
			scheduler.limits(true, 1, 1);
			assertEquals(0, background.checkpoint(false));
			release.countDown();
			await(() -> background.state() == LandmassScheduler.State.SUSPENDED, "idle body drains while paused");
			assertFalse(background.cancelled(), "pause alone retains the solve");
			scheduler.foregroundLocation(true);
			pressure.set(true);
			scheduler.refreshIdle();
			assertTrue(TestDeadlines.await(stopped, 3, TimeUnit.SECONDS), "an urgent lookup under memory pressure can evict the speculative body");
			scheduler.foregroundLocation(false);
		} finally {
			release.countDown();
			scheduler.close();
			assertTrue(scheduler.awaitQuiet(3000));
		}
	}
}
