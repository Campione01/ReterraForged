package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;

/**
 * The scheduler alone, with bodies that only record: which job runs next, what a waiting job does to background work, what a
 * pause holds, how many workers a job gets, and what closing does.
 */
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LandmassSchedulerTest {
	final List<String> order = new CopyOnWriteArrayList<>(), finished = new CopyOnWriteArrayList<>();
	final Map<String, Throwable> failures = new ConcurrentHashMap<>();
	final Map<String, Integer> workers = new ConcurrentHashMap<>();
	final AtomicInteger running = new AtomicInteger(), mostRunning = new AtomicInteger();
	LandmassScheduler scheduler;

	@AfterEach
	void close() {
		if (this.scheduler != null) {
			this.scheduler.close();
			assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER), "a job kept running after the scheduler was closed");
		}
	}

	LandmassScheduler scheduler(int concurrency) {
		return this.scheduler = new LandmassScheduler("test-landmass", concurrency, 12, 4, 8);
	}

	// A job that records its start, then waits for the gate (when it has one) and stops when told to.
	LandmassScheduler.Job submit(String name, LandmassPriority priority, CountDownLatch gate) {
		return this.scheduler.submit(priority, run -> {
			this.order.add(name);
			this.workers.put(name, run.workers());
			this.mostRunning.accumulateAndGet(this.running.incrementAndGet(), Math::max);
			try {
				while (gate != null && !gate.await(2L, TimeUnit.MILLISECONDS)) {
					if (run.cancelled()) {
						throw new CancellationException(name + " was told to stop");
					}
				}
				this.workers.put(name + " at its end", run.workers());
				this.finished.add(name);
			} finally {
				this.running.decrementAndGet();
			}
		}, failure -> this.failures.put(name, failure));
	}

	static void await(BooleanSupplier condition, String what) throws InterruptedException {
		TestDeadlines.await(condition, 20, TimeUnit.SECONDS, what);
	}

	@Test
	void theMostUrgentJobRunsFirstAndEqualsInTheOrderTheyCame() throws Exception {
		this.scheduler(1);
		CountDownLatch gate = new CountDownLatch(1);
		this.submit("first", LandmassPriority.BLOCKING, gate);
		await(() -> this.order.size() == 1, "the first job runs");
		this.submit("pregeneration 1", LandmassPriority.PREGENERATION, null);
		this.submit("ahead 1", LandmassPriority.START_AHEAD, null);
		this.submit("far view", LandmassPriority.FAR_VIEW, null);
		this.submit("arrival", LandmassPriority.ARRIVAL, null);
		this.submit("blocking", LandmassPriority.BLOCKING, null);
		this.submit("ahead 2", LandmassPriority.START_AHEAD, null);
		this.submit("pregeneration 2", LandmassPriority.PREGENERATION, null);
		assertEquals(7, this.scheduler.queued());
		assertEquals(List.of("first"), this.order, "a job someone waits for was stopped, or a second job ran beside it");
		gate.countDown();
		await(() -> this.finished.size() == 8, "every job finished");
		assertEquals(List.of("first", "blocking", "arrival", "ahead 1", "ahead 2", "far view", "pregeneration 1", "pregeneration 2"), this.order);
		assertEquals(1, this.mostRunning.get());
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void aPromotedJobMovesAheadAndAPriorityNeverFalls() throws Exception {
		this.scheduler(1);
		CountDownLatch gate = new CountDownLatch(1);
		this.submit("first", LandmassPriority.BLOCKING, gate);
		await(() -> this.order.size() == 1, "the first job runs");
		this.submit("one", LandmassPriority.PREGENERATION, null);
		LandmassScheduler.Job two = this.submit("two", LandmassPriority.PREGENERATION, null);
		LandmassScheduler.Job three = this.submit("three", LandmassPriority.PREGENERATION, null);
		this.scheduler.promote(three, LandmassPriority.BLOCKING);
		this.scheduler.promote(two, LandmassPriority.START_AHEAD);
		this.scheduler.promote(three, LandmassPriority.FAR_VIEW);
		assertSame(LandmassPriority.BLOCKING, three.priority());
		gate.countDown();
		await(() -> this.finished.size() == 4, "every job finished");
		assertEquals(List.of("first", "three", "two", "one"), this.order);
	}

	@Test
	void aWaitingJobStopsRunningBackgroundWorkWhichStartsOverLater() throws Exception {
		this.scheduler(1);
		CountDownLatch gate = new CountDownLatch(1);
		LandmassScheduler.Job ahead = this.submit("ahead", LandmassPriority.START_AHEAD, gate);
		await(() -> this.order.size() == 1, "the background job runs");
		this.submit("blocking", LandmassPriority.BLOCKING, null);
		await(() -> this.finished.contains("blocking"), "the blocking job ran although background work held the only slot");
		await(() -> this.order.size() == 3, "the stopped job starts over");
		assertEquals(List.of("ahead", "blocking", "ahead"), this.order);
		assertEquals(2, ahead.runs());
		assertFalse(this.finished.contains("ahead"));
		gate.countDown();
		await(() -> ahead.state() == LandmassScheduler.State.DONE, "the stopped job finishes");
		assertTrue(this.finished.contains("ahead"));
		assertEquals(1, this.mostRunning.get(), "the blocking job ran beside the job it stopped");
		assertTrue(this.failures.isEmpty(), "a job stopped for more urgent work was failed: " + this.failures);
		assertSame(LandmassScheduler.State.DONE, ahead.state());
	}

	@Test
	void aJobSomeoneWaitsForIsNeverStopped() throws Exception {
		this.scheduler(1);
		CountDownLatch gate = new CountDownLatch(1);
		LandmassScheduler.Job arrival = this.submit("arrival", LandmassPriority.ARRIVAL, gate);
		await(() -> this.order.size() == 1, "the first job runs");
		this.submit("blocking", LandmassPriority.BLOCKING, null);
		this.scheduler.limits(true, 4, 8);
		assertFalse(arrival.cancelled());
		assertEquals(1, this.scheduler.running());
		assertEquals(1, this.scheduler.queued());
		assertEquals(List.of("arrival"), this.order);
		gate.countDown();
		await(() -> this.finished.size() == 2, "both finished");
		assertEquals(1, arrival.runs());
	}

	@Test
	void aPauseHoldsBackgroundWorkAndNeverAJobSomeoneWaitsFor() throws Exception {
		this.scheduler(1);
		this.scheduler.limits(true, 4, 8);
		assertTrue(this.scheduler.paused());
		LandmassScheduler.Job ahead = this.submit("ahead", LandmassPriority.START_AHEAD, null);
		this.submit("far view", LandmassPriority.FAR_VIEW, null);
		this.submit("blocking", LandmassPriority.BLOCKING, null);
		this.submit("arrival", LandmassPriority.ARRIVAL, null);
		await(() -> this.finished.size() >= 2, "the jobs someone waits for ran during the pause");
		await(() -> this.scheduler.running() == 0, "the scheduler drains the permitted jobs and leaves the others queued");
		assertEquals(List.of("blocking", "arrival"), this.order, "background work ran during a pause");
		assertSame(LandmassScheduler.State.QUEUED, ahead.state());
		// Someone starts to wait for the paused job: it runs at once.
		this.scheduler.promote(ahead, LandmassPriority.BLOCKING);
		await(() -> this.finished.contains("ahead"), "a paused job ran once someone waited for it");
		assertFalse(this.finished.contains("far view"));
		this.scheduler.limits(false, 4, 8);
		await(() -> this.finished.contains("far view"), "background work went on after the pause");

		// A pause stops background work that is running, and the work starts over after it.
		CountDownLatch gate = new CountDownLatch(1);
		LandmassScheduler.Job running = this.submit("pregeneration", LandmassPriority.PREGENERATION, gate);
		await(() -> running.state() == LandmassScheduler.State.RUNNING, "the background job runs");
		this.scheduler.limits(true, 4, 8);
		await(() -> running.state() == LandmassScheduler.State.QUEUED, "the pause stopped the running background job");
		assertEquals(0, this.scheduler.running());
		assertEquals(1, running.runs(), "the job started again during the pause");
		this.scheduler.limits(false, 4, 8);
		await(() -> running.runs() == 2, "the job started over after the pause");
		gate.countDown();
		await(() -> this.finished.contains("pregeneration"), "the job finished");
		assertTrue(this.failures.isEmpty(), this.failures.toString());
	}

	@Test
	void theWorkersFollowWhoWaitsAndWhetherTheGameIsIdle() throws Exception {
		this.scheduler(1);
		this.submit("blocking", LandmassPriority.BLOCKING, null);
		this.submit("arrival", LandmassPriority.ARRIVAL, null);
		this.submit("ahead while busy", LandmassPriority.START_AHEAD, null);
		await(() -> this.finished.size() == 3, "three jobs finished");
		this.scheduler.idle(true);
		this.submit("ahead while idle", LandmassPriority.START_AHEAD, null);
		await(() -> this.finished.size() == 4, "four jobs finished");
		assertEquals(12, this.workers.get("blocking"));
		assertEquals(12, this.workers.get("arrival"));
		assertEquals(4, this.workers.get("ahead while busy"));
		assertEquals(8, this.workers.get("ahead while idle"));

		// A running background job that someone starts to wait for gets the waiting workers; so does a change of the limits.
		this.scheduler.idle(false);
		CountDownLatch gate = new CountDownLatch(1);
		LandmassScheduler.Job promoted = this.submit("promoted", LandmassPriority.FAR_VIEW, gate);
		await(() -> this.workers.containsKey("promoted"), "the job runs");
		assertEquals(4, this.workers.get("promoted"));
		this.scheduler.limits(false, 2, 6);
		assertEquals(2, promoted.workers());
		this.scheduler.idle(true);
		assertEquals(6, promoted.workers());
		this.scheduler.promote(promoted, LandmassPriority.BLOCKING);
		assertEquals(12, promoted.workers());
		gate.countDown();
		await(() -> this.finished.contains("promoted"), "the job finished");
		assertEquals(12, this.workers.get("promoted at its end"));
		assertEquals(1, promoted.runs(), "a promotion restarted the job");
	}

	@Test
	void theConcurrencyLimitIsASetting() throws Exception {
		this.scheduler(2);
		CountDownLatch gate = new CountDownLatch(1);
		for (int i = 1; i <= 4; i++) {
			this.submit("job " + i, LandmassPriority.BLOCKING, gate);
		}
		await(() -> this.order.size() == 2, "two jobs run");
		assertEquals(2, this.scheduler.running());
		assertEquals(2, this.scheduler.queued());
		this.scheduler.concurrency(3);
		await(() -> this.order.size() == 3, "a third job runs under a limit of three");
		this.scheduler.concurrency(1);
		assertEquals(3, this.scheduler.running(), "lowering the limit stopped a job");
		gate.countDown();
		await(() -> this.finished.size() == 4, "every job finished");
		assertEquals(3, this.mostRunning.get());
		assertEquals(1, this.scheduler.concurrency());
	}

	@Test
	void closingStopsRunningWorkThroughItsSignalAndFailsQueuedWork() throws Exception {
		this.scheduler(1);
		CountDownLatch never = new CountDownLatch(1);
		LandmassScheduler.Job running = this.submit("running", LandmassPriority.BLOCKING, never);
		await(() -> this.order.size() == 1, "the job runs");
		this.submit("queued", LandmassPriority.BLOCKING, null);
		assertFalse(running.cancelled());
		this.scheduler.close();
		assertTrue(this.scheduler.awaitQuiet(10000L * TestDeadlines.WATCHDOG_MULTIPLIER), "the running job did not stop when the scheduler closed");
		await(() -> this.failures.size() == 2, "both jobs were failed");
		assertTrue(running.cancelled());
		assertInstanceOf(LandmassUnavailableException.class, this.failures.get("running"));
		assertInstanceOf(LandmassUnavailableException.class, this.failures.get("queued"));
		assertEquals(List.of("running"), this.order, "a queued job started after the scheduler closed");
		assertTrue(this.finished.isEmpty());
		this.submit("late", LandmassPriority.BLOCKING, null);
		assertInstanceOf(LandmassUnavailableException.class, this.failures.get("late"));
		assertEquals(0, this.scheduler.running());
	}

	@Test
	void aFailingJobIsFailedOnceAndGivesItsSlotToTheNext() throws Exception {
		this.scheduler(1);
		AtomicInteger told = new AtomicInteger();
		IllegalStateException broken = new IllegalStateException("broken");
		LandmassScheduler.Job failing = this.scheduler.submit(LandmassPriority.START_AHEAD, run -> {
			throw broken;
		}, failure -> {
			told.incrementAndGet();
			this.failures.put("failing", failure);
		});
		this.submit("next", LandmassPriority.PREGENERATION, null);
		await(() -> this.finished.contains("next"), "the next job ran");
		assertSame(broken, this.failures.get("failing"));
		assertEquals(1, told.get());
		assertSame(LandmassScheduler.State.DONE, failing.state());
		// A cancellation nobody asked for is a failure like any other, not a reason to start over.
		LandmassScheduler.Job cancelling = this.scheduler.submit(LandmassPriority.START_AHEAD, run -> {
			throw new CancellationException("on its own");
		}, failure -> this.failures.put("cancelling", failure));
		await(() -> this.failures.containsKey("cancelling"), "the job was failed");
		assertInstanceOf(CancellationException.class, this.failures.get("cancelling"));
		assertEquals(1, cancelling.runs());
	}
}
