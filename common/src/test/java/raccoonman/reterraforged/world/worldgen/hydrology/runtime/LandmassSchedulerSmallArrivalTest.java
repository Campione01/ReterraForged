package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;

@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LandmassSchedulerSmallArrivalTest {
	private final List<Throwable> failures = new CopyOnWriteArrayList<>();
	private LandmassScheduler scheduler;

	@AfterEach
	void close() {
		if (this.scheduler != null) {
			this.scheduler.close();
			assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		}
	}

	private void scheduler(int waitingWorkers, int processCapacity) {
		this.scheduler = new LandmassScheduler("test-small-arrival", 1, waitingWorkers, 1, 1, processCapacity);
	}

	private static void waitFor(LandmassScheduler.Run run, CountDownLatch gate) throws InterruptedException {
		while (!gate.await(2L, TimeUnit.MILLISECONDS)) run.checkpoint(false);
	}

	private void finished(CountDownLatch gate) {
		gate.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER));
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void twoSmallArrivalsStartTogetherWithinTheWorkerCap() throws Exception {
		this.scheduler(7, 5);
		CountDownLatch entered = new CountDownLatch(2), finish = new CountDownLatch(1);
		LandmassScheduler.Body hold = run -> {
			entered.countDown();
			waitFor(run, finish);
		};
		var first = this.scheduler.submitSmallArrival(true, hold, this.failures::add);
		assertEquals(2, first.workers(), "the initial arrival must leave room for a peer");
		var second = this.scheduler.submitSmallArrival(false, hold, this.failures::add);
		assertTrue(TestDeadlines.await(entered, 10L, TimeUnit.SECONDS), "the second small arrival entered");
		assertSame(LandmassPriority.ARRIVAL, first.priority());
		assertEquals(Thread.NORM_PRIORITY - 1, second.threadPriority());
		assertEquals(2, second.workers());
		assertTrue(first.workers() + second.workers() <= 5);

		var third = this.scheduler.submitSmallArrival(true, hold, this.failures::add);
		assertEquals(2, this.scheduler.running());
		assertSame(LandmassScheduler.State.QUEUED, third.state());
		this.finished(finish);
		assertEquals(1, third.runs());
	}

	@Test
	void ordinaryArrivalsAndBlockingWorkRetainSingleSlotOrder() throws Exception {
		this.scheduler(7, 5);
		CountDownLatch largeFinish = new CountDownLatch(1), smallFinish = new CountDownLatch(1), blockingFinish = new CountDownLatch(1);
		var large = this.scheduler.submit(LandmassPriority.ARRIVAL, run -> waitFor(run, largeFinish), this.failures::add);
		var small = this.scheduler.submitSmallArrival(false, run -> waitFor(run, smallFinish), this.failures::add);
		assertEquals(7, large.workers());
		assertSame(LandmassScheduler.State.QUEUED, small.state());
		largeFinish.countDown();
		await(() -> small.state() == LandmassScheduler.State.RUNNING, "the first small arrival starts");

		var earlier = this.scheduler.submitResumable(LandmassPriority.ARRIVAL, run -> { }, this.failures::add);
		var later = this.scheduler.submitSmallArrival(true, run -> { }, this.failures::add);
		assertSame(LandmassScheduler.State.QUEUED, earlier.state());
		assertSame(LandmassScheduler.State.QUEUED, later.state(), "an equal-priority arrival cannot pass an earlier ordinary one");

		var blocking = this.scheduler.submit(LandmassPriority.BLOCKING, run -> waitFor(run, blockingFinish), this.failures::add);
		assertSame(LandmassScheduler.State.QUEUED, blocking.state(), "the active legacy ARRIVAL keeps its waiting slot");
		smallFinish.countDown();
		await(() -> blocking.state() == LandmassScheduler.State.RUNNING && blocking.workers() == 7,
			"blocking claims the sole slot with its ordinary allowance");
		assertSame(LandmassScheduler.State.QUEUED, later.state());
		this.finished(blockingFinish);
	}

	@Test
	void heapPressureBlocksTheExtraSlot() {
		this.scheduler(7, 5);
		AtomicBoolean pressure = new AtomicBoolean(true);
		this.scheduler.idleAdmission(() -> 0, pressure::get);
		CountDownLatch finish = new CountDownLatch(1);
		var first = this.scheduler.submitSmallArrival(true, run -> waitFor(run, finish), this.failures::add);
		var second = this.scheduler.submitSmallArrival(true, run -> waitFor(run, finish), this.failures::add);
		assertSame(LandmassScheduler.State.RUNNING, first.state());
		assertSame(LandmassScheduler.State.QUEUED, second.state());
		pressure.set(false);
		this.scheduler.concurrency(1);
		assertSame(LandmassScheduler.State.RUNNING, second.state());
		this.finished(finish);
	}

	@Test
	void eitherWorkerCapCanKeepArrivalsSerial() {
		for (int[] limits : List.of(new int[] { 1, 5 }, new int[] { 7, 1 })) {
			this.scheduler(limits[0], limits[1]);
			CountDownLatch finish = new CountDownLatch(1);
			this.scheduler.submitSmallArrival(true, run -> waitFor(run, finish), this.failures::add);
			var second = this.scheduler.submitSmallArrival(true, run -> waitFor(run, finish), this.failures::add);
			assertSame(LandmassScheduler.State.QUEUED, second.state());
			assertEquals(1, this.scheduler.running());
			this.finished(finish);
			this.close();
		}
	}

	@Test
	void aQueuedBlockingJobWaitsForBothSmallArrivalsToDrain() throws Exception {
		this.scheduler(7, 5);
		CountDownLatch drainFirst = new CountDownLatch(1), drainSecond = new CountDownLatch(1), finish = new CountDownLatch(1);
		var first = this.scheduler.submitSmallArrival(true, run -> {
			waitFor(run, drainFirst);
			run.checkpoint(true);
		}, this.failures::add);
		var second = this.scheduler.submitSmallArrival(true, run -> {
			waitFor(run, drainSecond);
			run.checkpoint(true);
		}, this.failures::add);
		var blocking = this.scheduler.submitResumable(LandmassPriority.BLOCKING, run -> waitFor(run, finish), this.failures::add);
		assertSame(LandmassScheduler.State.SUSPENDING, first.state());
		assertSame(LandmassScheduler.State.SUSPENDING, second.state());
		assertSame(LandmassScheduler.State.QUEUED, blocking.state());
		drainFirst.countDown();
		await(() -> first.state() == LandmassScheduler.State.SUSPENDED, "the first arrival drains");
		assertSame(LandmassScheduler.State.QUEUED, blocking.state());
		drainSecond.countDown();
		await(() -> blocking.state() == LandmassScheduler.State.RUNNING, "blocking starts after both arrivals drain");
		assertEquals(2, this.scheduler.suspended());
		this.finished(finish);
		assertEquals(1, first.runs());
		assertEquals(1, second.runs());
	}

	@Test
	void withdrawnSmallArrivalsKeepTheirShareUntilThePeerDrains() throws Exception {
		this.scheduler(4, 6);
		this.scheduler.limits(false, 4, 4);
		CountDownLatch drain = new CountDownLatch(1), finish = new CountDownLatch(1);
		var first = this.scheduler.submitSmallArrival(true, run -> waitFor(run, finish), this.failures::add);
		var second = this.scheduler.submitSmallArrival(true, run -> {
			waitFor(run, drain);
			run.checkpoint(true);
		}, this.failures::add);
		this.scheduler.releaseArrival(first, LandmassPriority.PREGENERATION);
		this.scheduler.releaseArrival(second, LandmassPriority.PREGENERATION);
		assertSame(LandmassScheduler.State.RUNNING, first.state());
		assertSame(LandmassScheduler.State.SUSPENDING, second.state());
		assertEquals(2, first.checkpoint(false));
		assertEquals(2, second.workers());
		this.scheduler.limits(false, 1, 4);
		assertEquals(1, first.checkpoint(false), "a lower background cap still applies");
		this.scheduler.limits(false, 4, 4);
		assertEquals(2, first.checkpoint(false));
		drain.countDown();
		await(() -> second.state() == LandmassScheduler.State.SUSPENDED && first.workers() == 4,
			"the remaining background job receives the full allowance after drain");
		this.finished(finish);
		assertEquals(1, second.runs());
	}

	@Test
	void promotionDrainsTheOtherSmallArrivalBeforeRaisingTheGrant() throws Exception {
		this.scheduler(7, 5);
		CountDownLatch drain = new CountDownLatch(1), finish = new CountDownLatch(1);
		var first = this.scheduler.submitSmallArrival(true, run -> {
			waitFor(run, drain);
			run.checkpoint(true);
		}, this.failures::add);
		var promoted = this.scheduler.submitSmallArrival(true, run -> waitFor(run, finish), this.failures::add);
		this.scheduler.promote(promoted, LandmassPriority.BLOCKING);
		assertSame(LandmassScheduler.State.RUNNING, promoted.state());
		assertSame(LandmassScheduler.State.SUSPENDING, first.state());
		assertEquals(2, promoted.workers());
		drain.countDown();
		await(() -> first.state() == LandmassScheduler.State.SUSPENDED && promoted.workers() == 7,
			"the other arrival drains and the promoted job receives the full allowance");
		this.finished(finish);
		assertEquals(1, first.runs());
	}
}
