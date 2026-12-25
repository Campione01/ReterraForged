package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LandmassSchedulerSuspensionTest {
	final LandmassScheduler scheduler = new LandmassScheduler("test-suspended-landmass", 1, 12, 4, 8);
	final Map<String, Throwable> failures = new ConcurrentHashMap<>();

	@AfterEach
	void close() {
		this.scheduler.close();
		assertTrue(this.scheduler.awaitQuiet(10000L), "a started body survived close");
	}

	LandmassScheduler.Job submit(String name, LandmassPriority priority, LandmassScheduler.Body body) {
		return this.scheduler.submitResumable(priority, body, failure -> this.failures.put(name, failure));
	}

	static void gate(LandmassScheduler.Run run, CountDownLatch gate) throws InterruptedException {
		while (!gate.await(2L, TimeUnit.MILLISECONDS)) {
			run.checkpoint(false);
		}
	}

	@Test
	void pauseRetainsTheBodyThreadArraysProgressAndLiveAllowance() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1), resumed = new CountDownLatch(1), finish = new CountDownLatch(1);
		AtomicReference<Thread> before = new AtomicReference<>(), after = new AtomicReference<>();
		AtomicReference<int[]> retained = new AtomicReference<>();
		AtomicInteger allowance = new AtomicInteger();
		LandmassScheduler.Job job = this.submit("retained", LandmassPriority.PREGENERATION, run -> {
			int[] values = { 2, 3, 5, 7 };
			retained.set(values);
			before.set(Thread.currentThread());
			run.progress("BAND", 0.375);
			entered.countDown();
			gate(run, drained);
			allowance.set(run.checkpoint(true));
			after.set(Thread.currentThread());
			assertSame(values, retained.get());
			values[2] += values[0];
			resumed.countDown();
			gate(run, finish);
		});
		assertTrue(entered.await(20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 4, 8);
		assertSame(LandmassScheduler.State.SUSPENDING, job.state());
		assertTrue(this.scheduler.hasRunningSolves(), "an undrained solve is still working");
		assertEquals(0, job.checkpoint(false));
		assertEquals(1, this.scheduler.running());
		assertEquals(0, this.scheduler.suspended());
		assertFalse(job.cancelled());
		drained.countDown();
		await(() -> job.state() == LandmassScheduler.State.SUSPENDED, "the drained body parks");
		assertFalse(this.scheduler.hasRunningSolves(), "a suspended solve does not count as active work");
		assertEquals(0, this.scheduler.running());
		assertEquals(1, this.scheduler.suspended());
		assertEquals(1, this.scheduler.queued());
		assertFalse(this.scheduler.awaitQuiet(20L), "a parked body was considered finished");
		assertEquals("BAND", job.stage());
		assertEquals(0.375, job.fraction());
		this.scheduler.limits(true, 2, 6);
		this.scheduler.idle(true);
		assertEquals(0, job.checkpoint(false));
		this.scheduler.limits(false, 2, 6);
		assertTrue(resumed.await(20, TimeUnit.SECONDS));
		assertTrue(this.scheduler.hasRunningSolves(), "a resumed body counts again");
		assertSame(before.get(), after.get());
		assertArrayEquals(new int[] { 2, 3, 7, 7 }, retained.get());
		assertEquals(6, allowance.get());
		assertEquals(6, job.checkpoint(false));
		assertEquals(1, job.runs());
		assertEquals("BAND", job.stage());
		assertEquals(0.375, job.fraction());
		finish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L));
		assertFalse(this.scheduler.hasRunningSolves(), "a completed solve no longer counts");
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void aHigherPriorityCannotUseTheSlotBeforeDrainAcknowledgement() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1), urgentEntered = new CountDownLatch(1), urgentFinish = new CountDownLatch(1);
		List<String> order = new CopyOnWriteArrayList<>();
		LandmassScheduler.Job low = this.submit("low", LandmassPriority.PREGENERATION, run -> {
			Thread original = Thread.currentThread();
			int[] values = { 19 };
			order.add("low start");
			entered.countDown();
			gate(run, drained);
			run.checkpoint(true);
			assertSame(original, Thread.currentThread());
			assertEquals(19, values[0]);
			order.add("low resume");
		});
		assertTrue(entered.await(20, TimeUnit.SECONDS));
		this.submit("urgent", LandmassPriority.BLOCKING, run -> {
			order.add("urgent");
			urgentEntered.countDown();
			gate(run, urgentFinish);
		});
		assertSame(LandmassScheduler.State.SUSPENDING, low.state());
		assertEquals(0, low.checkpoint(false));
		assertEquals(1L, urgentEntered.getCount(), "pre-emption released an undrained slot");
		assertEquals(1, this.scheduler.running());
		assertEquals(List.of("low start"), order);
		drained.countDown();
		assertTrue(urgentEntered.await(20, TimeUnit.SECONDS));
		assertSame(LandmassScheduler.State.SUSPENDED, low.state());
		assertEquals(1, this.scheduler.running());
		assertEquals(1, this.scheduler.suspended());
		assertFalse(low.cancelled());
		urgentFinish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L));
		assertEquals(List.of("low start", "urgent", "low resume"), order);
		assertEquals(1, low.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void concurrentPreemptionsReserveEachDrainingSlotOnlyOnce() throws Exception {
		this.scheduler.concurrency(2);
		CountDownLatch entered = new CountDownLatch(2), drainLow = new CountDownLatch(1), drainMiddle = new CountDownLatch(1);
		CountDownLatch blockingEntered = new CountDownLatch(1), arrivalEntered = new CountDownLatch(1), urgentFinish = new CountDownLatch(1);
		AtomicInteger active = new AtomicInteger(), mostActive = new AtomicInteger();
		LandmassScheduler.Job low = this.submit("low", LandmassPriority.PREGENERATION,
			run -> countedBody(run, entered, drainLow, active, mostActive));
		LandmassScheduler.Job middle = this.submit("middle", LandmassPriority.FAR_VIEW,
			run -> countedBody(run, entered, drainMiddle, active, mostActive));
		assertTrue(entered.await(20, TimeUnit.SECONDS));
		this.submit("arrival", LandmassPriority.ARRIVAL, run -> {
			mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
			try {
				arrivalEntered.countDown();
				gate(run, urgentFinish);
			} finally {
				active.decrementAndGet();
			}
		});
		assertSame(LandmassScheduler.State.SUSPENDING, low.state());
		assertSame(LandmassScheduler.State.RUNNING, middle.state());
		this.submit("blocking", LandmassPriority.BLOCKING, run -> {
			mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
			try {
				blockingEntered.countDown();
				gate(run, urgentFinish);
			} finally {
				active.decrementAndGet();
			}
		});
		assertSame(LandmassScheduler.State.SUSPENDING, middle.state());
		assertEquals(2, this.scheduler.running());
		drainLow.countDown();
		assertTrue(blockingEntered.await(20, TimeUnit.SECONDS));
		assertEquals(1L, arrivalEntered.getCount(), "one drained slot admitted two jobs");
		assertSame(LandmassScheduler.State.SUSPENDING, middle.state());
		assertEquals(2, this.scheduler.running());
		drainMiddle.countDown();
		assertTrue(arrivalEntered.await(20, TimeUnit.SECONDS));
		assertEquals(2, this.scheduler.suspended());
		assertEquals(2, this.scheduler.running());
		urgentFinish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L));
		assertEquals(2, mostActive.get());
		assertEquals(0, active.get());
		assertEquals(1, low.runs());
		assertEquals(1, middle.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	private static void countedBody(LandmassScheduler.Run run, CountDownLatch entered, CountDownLatch drained, AtomicInteger active,
		AtomicInteger mostActive) throws InterruptedException {
		mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
		try {
			entered.countDown();
			gate(run, drained);
		} finally {
			active.decrementAndGet();
		}
		run.checkpoint(true);
		mostActive.accumulateAndGet(active.incrementAndGet(), Math::max);
		active.decrementAndGet();
	}

	@Test
	void everyStrictlyHigherPriorityPreemptsButEqualPriorityDoesNot() throws Exception {
		this.scheduler.idleAdmission(() -> 1, () -> false);
		LandmassPriority[] priorities = LandmassPriority.values();
		for (int i = 1; i < priorities.length; i++) {
			CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1);
			List<String> order = new CopyOnWriteArrayList<>();
			LandmassScheduler.Job first = this.submit("first " + i, priorities[i], run -> {
				order.add("first start");
				entered.countDown();
				gate(run, drained);
				run.checkpoint(true);
				order.add("first resume");
			});
			assertTrue(entered.await(20, TimeUnit.SECONDS));
			this.submit("equal " + i, priorities[i], run -> order.add("equal"));
			assertSame(LandmassScheduler.State.RUNNING, first.state(), "an equal priority pre-empted " + priorities[i]);
			assertTrue(first.checkpoint(false) > 0);
			this.submit("higher " + i, priorities[i - 1], run -> order.add("higher"));
			assertSame(LandmassScheduler.State.SUSPENDING, first.state(), "a higher priority did not pre-empt " + priorities[i]);
			drained.countDown();
			await(() -> order.size() == 4, "all priorities finish");
			assertTrue(this.scheduler.awaitQuiet(10000L));
			assertEquals(List.of("first start", "higher", "first resume", "equal"), order);
			assertEquals(1, first.runs());
		}
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void blockingIsNeverPausedAndArrivalOptInIsNotPauseImmune() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), finish = new CountDownLatch(1);
		LandmassScheduler.Job blocking = this.submit("blocking", LandmassPriority.BLOCKING, run -> {
			entered.countDown();
			while (!finish.await(2L, TimeUnit.MILLISECONDS)) {
				assertEquals(12, run.checkpoint(true));
			}
		});
		assertTrue(entered.await(20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 2, 6);
		LandmassScheduler.Job arrival = this.submit("arrival", LandmassPriority.ARRIVAL, run -> assertEquals(12, run.checkpoint(true)));
		assertSame(LandmassScheduler.State.RUNNING, blocking.state());
		assertEquals(12, blocking.checkpoint(false));
		assertFalse(blocking.cancelled());
		finish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L));
		assertSame(LandmassScheduler.State.QUEUED, arrival.state());
		assertEquals(0, arrival.runs());
		this.scheduler.promote(arrival, LandmassPriority.BLOCKING);
		await(() -> arrival.state() == LandmassScheduler.State.DONE, "a promoted blocking job runs during the pause");
		assertEquals(1, arrival.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void promotionWithdrawsAnUnacknowledgedSuspension() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1);
		List<String> order = new CopyOnWriteArrayList<>();
		LandmassScheduler.Job first = this.submit("first", LandmassPriority.PREGENERATION, run -> {
			entered.countDown();
			gate(run, drained);
			assertEquals(12, run.checkpoint(true));
			order.add("first");
		});
		assertTrue(entered.await(20, TimeUnit.SECONDS));
		this.submit("arrival", LandmassPriority.ARRIVAL, run -> order.add("arrival"));
		assertSame(LandmassScheduler.State.SUSPENDING, first.state());
		this.scheduler.promote(first, LandmassPriority.BLOCKING);
		assertSame(LandmassScheduler.State.RUNNING, first.state());
		assertEquals(12, first.checkpoint(false));
		drained.countDown();
		await(() -> order.size() == 2, "both jobs finish");
		assertEquals(List.of("first", "arrival"), order);
		assertEquals(1, first.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void promotingAParkedBodyToBlockingResumesItDuringPause() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), drained = new CountDownLatch(1);
		AtomicReference<Thread> original = new AtomicReference<>();
		LandmassScheduler.Job job = this.submit("promoted", LandmassPriority.ARRIVAL, run -> {
			original.set(Thread.currentThread());
			entered.countDown();
			gate(run, drained);
			assertEquals(12, run.checkpoint(true));
			assertSame(original.get(), Thread.currentThread());
		});
		assertTrue(entered.await(20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 2, 6);
		assertSame(LandmassScheduler.State.SUSPENDING, job.state());
		drained.countDown();
		await(() -> job.state() == LandmassScheduler.State.SUSPENDED, "arrival suspends in cooperative mode");
		this.scheduler.promote(job, LandmassPriority.BLOCKING);
		assertTrue(this.scheduler.awaitQuiet(10000L));
		assertSame(LandmassScheduler.State.DONE, job.state());
		assertEquals(1, job.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void resumptionsAndNewJobsSharePriorityThenSubmissionOrder() throws Exception {
		this.scheduler.concurrency(2);
		CountDownLatch entered = new CountDownLatch(2), drained = new CountDownLatch(1);
		List<String> order = new CopyOnWriteArrayList<>();
		LandmassScheduler.Job earlierLow = this.submit("earlier low", LandmassPriority.PREGENERATION, run -> {
			entered.countDown();
			gate(run, drained);
			run.checkpoint(true);
			order.add("earlier low");
		});
		LandmassScheduler.Job earlierHigh = this.submit("earlier high", LandmassPriority.FAR_VIEW, run -> {
			entered.countDown();
			gate(run, drained);
			run.checkpoint(true);
			order.add("earlier high");
		});
		assertTrue(entered.await(20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 4, 8);
		drained.countDown();
		await(() -> this.scheduler.suspended() == 2, "both existing bodies park");
		this.scheduler.concurrency(1);
		this.submit("later low", LandmassPriority.PREGENERATION, run -> order.add("later low"));
		this.submit("later high", LandmassPriority.FAR_VIEW, run -> order.add("later high"));
		this.submit("most urgent", LandmassPriority.START_AHEAD, run -> order.add("most urgent"));
		assertEquals(5, this.scheduler.queued());
		this.scheduler.limits(false, 4, 8);
		await(() -> order.size() == 5, "every queued or suspended job finishes");
		assertEquals(List.of("most urgent", "earlier high", "later high", "earlier low", "later low"), order);
		assertEquals(1, earlierLow.runs());
		assertEquals(1, earlierHigh.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void aWorkerMayPollButCannotAcknowledgeTheCoordinatorsDrain() throws Exception {
		CountDownLatch entered = new CountDownLatch(1), finish = new CountDownLatch(1);
		LandmassScheduler.Job job = this.submit("coordinator", LandmassPriority.PREGENERATION, run -> {
			entered.countDown();
			gate(run, finish);
		});
		assertTrue(entered.await(20, TimeUnit.SECONDS));
		this.scheduler.limits(true, 4, 8);
		assertEquals(0, job.checkpoint(false));
		assertThrows(IllegalStateException.class, () -> job.checkpoint(true));
		assertEquals(1, this.scheduler.running());
		assertEquals(0, this.scheduler.suspended());
		finish.countDown();
		assertTrue(this.scheduler.awaitQuiet(10000L));
		assertEquals(1, job.runs());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void closeWakesAllStartedBodiesAndQuietWaitsForTheirCleanup() throws Exception {
		this.scheduler.concurrency(2);
		CountDownLatch entered = new CountDownLatch(2), drained = new CountDownLatch(1), cleaning = new CountDownLatch(2), cleanup = new CountDownLatch(1);
		LandmassScheduler.Job parked = this.submit("parked", LandmassPriority.PREGENERATION, run -> {
			entered.countDown();
			try {
				gate(run, drained);
				run.checkpoint(true);
			} finally {
				cleaning.countDown();
				assertTrue(cleanup.await(20, TimeUnit.SECONDS));
			}
		});
		LandmassScheduler.Job running = this.submit("running", LandmassPriority.BLOCKING, run -> {
			entered.countDown();
			try {
				gate(run, new CountDownLatch(1));
			} finally {
				cleaning.countDown();
				assertTrue(cleanup.await(20, TimeUnit.SECONDS));
			}
		});
		try {
			assertTrue(entered.await(20, TimeUnit.SECONDS));
			this.scheduler.limits(true, 4, 8);
			drained.countDown();
			await(() -> parked.state() == LandmassScheduler.State.SUSPENDED, "the first body parks");
			LandmassScheduler.Job queued = this.submit("queued", LandmassPriority.ARRIVAL, run -> { });
			this.scheduler.close();
			assertTrue(cleaning.await(20, TimeUnit.SECONDS), "close did not wake the parked coordinator");
			assertTrue(parked.cancelled());
			assertTrue(running.cancelled());
			assertThrows(CancellationException.class, () -> parked.checkpoint(false));
			assertFalse(this.scheduler.awaitQuiet(20L), "quiet ignored cleanup of a started body");
			assertSame(LandmassScheduler.State.DONE, queued.state());
			assertEquals(0, queued.runs());
			LandmassScheduler.Job late = this.submit("late", LandmassPriority.BLOCKING, run -> { });
			assertEquals(0, late.runs());
		} finally {
			cleanup.countDown();
		}
		assertTrue(this.scheduler.awaitQuiet(10000L));
		await(() -> this.failures.size() == 4, "each closed job is failed");
		this.failures.values().forEach(failure -> assertInstanceOf(LandmassUnavailableException.class, failure));
		assertEquals(0, this.scheduler.running());
		assertEquals(0, this.scheduler.suspended());
		assertEquals(1, parked.runs());
		assertEquals(1, running.runs());
	}

	@Test
	void unsolicitedCancellationFailsTheResumableBodyOnce() throws Exception {
		AtomicInteger told = new AtomicInteger();
		LandmassScheduler.Job job = this.scheduler.submitResumable(LandmassPriority.PREGENERATION, run -> {
			throw new CancellationException("unsolicited");
		}, failure -> {
			this.failures.put("cancelled", failure);
			told.incrementAndGet();
		});
		await(() -> told.get() == 1, "the cancellation is reported");
		assertInstanceOf(CancellationException.class, this.failures.get("cancelled"));
		assertSame(LandmassScheduler.State.DONE, job.state());
		assertEquals(1, job.runs());
		assertEquals(0, this.scheduler.queued());
	}

	@Test
	void javaThreadPriorityIsExplicitOrFourAndNotTheLandmassPriority() throws Exception {
		AtomicInteger explicit = new AtomicInteger(), standard = new AtomicInteger();
		LandmassScheduler.Job lowThreadPriority = this.scheduler.submitResumable(LandmassPriority.BLOCKING, 2, run -> {
			assertEquals(2, run.threadPriority());
			assertEquals(12, run.checkpoint(true));
			explicit.set(Thread.currentThread().getPriority());
		}, failure -> this.failures.put("explicit", failure));
		LandmassScheduler.Job defaultThreadPriority = this.submit("default", LandmassPriority.PREGENERATION, run -> {
			assertEquals(4, run.threadPriority());
			standard.set(Thread.currentThread().getPriority());
		});
		await(() -> defaultThreadPriority.state() == LandmassScheduler.State.DONE, "both priority checks finish");
		assertEquals(2, explicit.get());
		assertEquals(4, standard.get());
		assertSame(LandmassPriority.BLOCKING, lowThreadPriority.priority());
		assertThrows(IllegalArgumentException.class,
			() -> this.scheduler.submitResumable(LandmassPriority.BLOCKING, 0, run -> { }, failure -> { }));
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}
}
