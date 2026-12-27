package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.IdleGenerationGate.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead.Player;

class AheadBudgetTest {
	private static final long SECOND = 1_000_000_000L;
	private static final int VIEW = 12 * 16;
	private static final int NEED = VIEW + 1000;
	private static final CoarseMask COAST = CoarseMask.of(new long[] {CoarseMask.pack(0, 0)});

	private static final class Clock {
		volatile long now;

		void advance(int ticks) {
			this.now += ticks * SECOND / 20;
		}
	}

	@Test
	void marginAndWorkerLimitsApplyEvenAtRest() {
		var target = island(0, 0, 90);
		target.sample(List.of(new Player(-NEED, 0, 0, 0, VIEW)));
		assertEquals(0.0, target.seconds());
		target.sample(List.of(new Player(-NEED - 1, 0, 0, 0, VIEW)));
		assertEquals(Double.POSITIVE_INFINITY, target.seconds());
		target.sample(List.of(new Player(-NEED - 60 * 78, 0, 78, 0, VIEW)));
		assertEquals(60.0, target.seconds());
		target.sample(List.of(new Player(-NEED - 60 * 8, 0, 8, 0, VIEW), new Player(-100, 0, 78, 0, -1)));
		assertEquals(60.0, target.seconds());
		assertEquals(1, AheadBudget.workers(4, 4));
		assertEquals(2, AheadBudget.workers(8, 4));
		assertEquals(4, AheadBudget.workers(32, 4));
		assertEquals(1, AheadBudget.workers(32, 1));
	}

	private static void await(CountDownLatch latch) throws InterruptedException {
		assertTrue(TestDeadlines.await(latch, 3, TimeUnit.SECONDS));
	}

	private static AheadBudget island(int x, int z, int seconds) {
		return new AheadBudget(CoarseMask.of(1, new long[] {CoarseMask.pack(x, z)}), () -> false, now -> seconds <= 10);
	}

	private static List<Player> apart(int west, int east) {
		return List.of(new Player(NEED + west * 10, 0, -10, 0, VIEW), new Player(20000 - NEED - east * 10, 0, 10, 0, VIEW));
	}

	@Test
	void flightAt78KeepsTheDrainedBodyUntilTheIslandAheadFinishes() throws Exception {
		flight(false);
	}

	@Test
	void flightAt78ReleasesAndRestartsTheOldBodyWhenMemoryIsShort() throws Exception {
		flight(true);
	}

	private static void flight(boolean shortOfMemory) throws Exception {
		var clock = new Clock();
		var scheduler = new LandmassScheduler("flight", 1, 4, 2, 2, () -> clock.now);
		var pressure = new AtomicBoolean();
		var starts = new AtomicInteger();
		var entered = new CountDownLatch(1);
		var drain = new CountDownLatch(1);
		var reached = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		var resumed = new CountDownLatch(1);
		try {
			scheduler.idleAdmission(() -> 2, pressure::get);
			var big = island(256, 32512, 98);
			var small = island(41472, 36864, 60);
			var old = scheduler.submitAhead(LandmassPriority.IDLE, true, big, run -> {
				if (starts.incrementAndGet() == 1) {
					entered.countDown();
					drain.await();
					run.checkpoint(true);
				}
				resumed.countDown();
			}, failure -> { throw new AssertionError(failure); });
			await(entered);
			scheduler.submitAhead(LandmassPriority.IDLE, true, small, run -> {
				reached.countDown();
				finish.await();
			}, failure -> { throw new AssertionError(failure); });
			scheduler.approach(List.of(new Player(38000, 36864, -78, 0, VIEW)));
			assertEquals(2, old.checkpoint(false));
			clock.advance(20);
			pressure.set(shortOfMemory);
			scheduler.approach(List.of(new Player(41472 - NEED - 40 * 78, 36864, 78, 0, VIEW)));
			assertEquals(40.0, small.seconds(), 1e-9, "40 s to first tile, including the sea and the view");
			assertEquals(1, reached.getCount(), "the old batch must drain before another owner starts");
			drain.countDown();
			await(reached);
			assertNotNull(scheduler.idleCoordinator());
			assertEquals(shortOfMemory ? LandmassScheduler.State.QUEUED : LandmassScheduler.State.SUSPENDED, old.state());
			pressure.set(false);
			finish.countDown();
			await(resumed);
			assertEquals(shortOfMemory ? 2 : 1, starts.get());
		} finally {
			drain.countDown();
			finish.countDown();
			scheduler.close();
			assertTrue(scheduler.awaitQuiet(3000));
		}
	}

	@Test
	void twoPlayersNeedTenSecondsToChangeTheWaitingOrderInEitherDirection() throws Exception {
		var clock = new Clock();
		var scheduler = new LandmassScheduler("waiting", 1, 4, 2, 2, () -> clock.now);
		var first = new AtomicInteger();
		var ran = new CountDownLatch(2);
		try {
			scheduler.idleAdmission(() -> 2, () -> false);
			scheduler.limits(true, 2, 2);
			var west = island(0, 0, 90);
			var east = island(20000, 0, 90);
			scheduler.submitAhead(LandmassPriority.START_AHEAD, true, west, run -> {
				first.compareAndSet(0, 1);
				ran.countDown();
			}, failure -> { throw new AssertionError(failure); });
			scheduler.submitAhead(LandmassPriority.START_AHEAD, true, east, run -> {
				first.compareAndSet(0, 2);
				ran.countDown();
			}, failure -> { throw new AssertionError(failure); });
			scheduler.approach(apart(100, 91));
			assertTrue(west.rank() < east.rank());
			clock.advance(20);
			scheduler.approach(apart(100, 90));
			assertTrue(east.rank() < west.rank());
			clock.advance(20);
			scheduler.approach(apart(84, 90));
			scheduler.limits(false, 2, 2);
			await(ran);
			assertEquals(2, first.get());
		} finally {
			scheduler.close();
			assertTrue(scheduler.awaitQuiet(3000));
		}
	}

	@Test
	void runningNeedsThirtySecondsAndMoreThanTenLeft() throws Exception {
		var clock = new Clock();
		var scheduler = new LandmassScheduler("earlier", 1, 4, 2, 2, () -> clock.now);
		var work = new AtomicInteger(20);
		var drain = new CountDownLatch(1);
		var other = new CountDownLatch(1);
		var returned = new CountDownLatch(1);
		try {
			var west = new AheadBudget(COAST, () -> false, now -> work.get() <= 10);
			var running = scheduler.submitAhead(LandmassPriority.START_AHEAD, true, west, run -> {
				drain.await();
				run.checkpoint(true);
				returned.countDown();
			}, failure -> { throw new AssertionError(failure); });
			scheduler.submitAhead(LandmassPriority.START_AHEAD, true, island(20000, 0, 60),
				run -> other.countDown(), failure -> { throw new AssertionError(failure); });
			scheduler.approach(apart(60, 31));
			assertTrue(running.checkpoint(false) > 0);
			work.set(10);
			clock.advance(20);
			scheduler.approach(apart(60, 30));
			assertTrue(running.checkpoint(false) > 0);
			work.set(11);
			clock.advance(20);
			scheduler.approach(apart(60, 30));
			assertEquals(0, running.checkpoint(false));
			drain.countDown();
			await(other);
			await(returned);
		} finally {
			drain.countDown();
			scheduler.close();
			assertTrue(scheduler.awaitQuiet(3000));
		}
	}

	@Test
	void onlyInterruptionsLastingAtLeastASecondCountTowardsTheTwo() throws Exception {
		var clock = new Clock();
		var scheduler = new LandmassScheduler("twice", 1, 4, 2, 2, () -> clock.now);
		var entered = List.of(new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1));
		var drain = List.of(new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1));
		try {
			scheduler.idleAdmission(() -> 2, () -> false);
			var running = scheduler.submitAhead(LandmassPriority.START_AHEAD, true, island(0, 0, 60), run -> {
				for (int i = 0; i < 4; i++) {
					entered.get(i).countDown();
					drain.get(i).await();
					run.checkpoint(true);
				}
			}, failure -> { throw new AssertionError(failure); });
			for (int i = 0; i < 4; i++) {
				await(entered.get(i));
				clock.advance(20);
				scheduler.approach(List.of(new Player(15000, 0, 78, 0, VIEW)));
				var done = new CountDownLatch(1);
				int duration = i == 0 ? 19 : 20;
				scheduler.submitAhead(LandmassPriority.START_AHEAD, true, island(20000 + i * 256, 0, 30), run -> {
					clock.advance(duration);
					done.countDown();
				}, failure -> { throw new AssertionError(failure); });
				assertEquals(i < 3 ? 0 : AheadBudget.workers(AheadBudget.PROCESSORS, 2), running.checkpoint(false));
				drain.get(i).countDown();
				await(done);
			}
			assertEquals(1, running.runs());
		} finally {
			drain.forEach(CountDownLatch::countDown);
			scheduler.close();
			assertTrue(scheduler.awaitQuiet(3000));
		}
	}

	@Test
	void firstMinuteGetsThroughAnExhaustedIdleDuty() throws Exception {
		closedGateFlight(Reason.CPU_DUTY);
	}

	@Test
	void firstMinuteGetsThroughBadTicks() throws Exception {
		closedGateFlight(Reason.TICK_HEADROOM);
	}

	private static void closedGateFlight(Reason hold) throws Exception {
		var world = new SyntheticLandmasses();
		var behind = world.add(LazyExplorationTest.land(1, 1, 127, 1));
		var ahead = world.add(LazyExplorationTest.land(2, 162, 144, 1));
		var entered = new CountDownLatch(1);
		var drain = new CountDownLatch(1);
		var resumed = new CountDownLatch(1);
		var started = new CountDownLatch(1);
		var gate = new AtomicInteger();
		var source = new LandmassSource() {
			@Override public boolean supportsInPlaceSuspension() { return true; }
			@Override public List<Plan> locate(int x, int z) { return world.locate(x, z); }
			@Override public Outcome compute(Plan plan, Work work) {
				if (plan.start() == behind.start) {
					entered.countDown();
					try {
						drain.await();
					} catch (InterruptedException interrupted) {
						throw new AssertionError(interrupted);
					}
					work.checkpoint(true);
					resumed.countDown();
					return behind.computed();
				}
				gate.set(work.workers());
				started.countDown();
				return ahead.computed();
			}
		};
		var overlay = new LazyFluvialOverlay(world.bitmap(), source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS,
			Exploration.inMemory(1).withWorkers(4, 1, 2));
		try {
			int ticks = IdleGenerationGate.REQUIRED_TICKS;
			for (int i = 1; i <= ticks; i++) {
				overlay.completedIdleTick(i, System.nanoTime(), SECOND / 100, SECOND / 20, 2);
			}
			assertEquals(Reason.ELIGIBLE, overlay.idleDecision().reason());
			LazyExplorationTest.request(overlay, behind, LandmassPriority.IDLE);
			await(entered);
			if (hold == Reason.CPU_DUTY) {
				// Charge the real gate deterministically instead of burning CPU in the synthetic body.
				var field = LazyFluvialOverlay.class.getDeclaredField("idleGate");
				field.setAccessible(true);
				((IdleGenerationGate) field.get(overlay)).chargeCpu(System.nanoTime(), SECOND);
			}
			overlay.completedIdleTick(++ticks, System.nanoTime(), hold == Reason.TICK_HEADROOM ? SECOND / 15 : SECOND / 100, SECOND / 20, 2);
			assertEquals(hold, overlay.idleDecision().reason());
			new StartAhead(overlay).idlePlayers(List.of(new Player(38273, 36500, 78, 0, VIEW)));
			LandmassSchedulerTest.await(() -> overlay.pendingRequests() == 0, "player hints processed");
			assertEquals(2, world.locates.get(), "the locator must name 41472,36864 before the chunk asks");
			drain.countDown();
			await(started);
			assertEquals(1, gate.get(), "player's busy worker limit");
			assertEquals(1L, resumed.getCount(), "idle work still waits for headroom");
			var tick = new AtomicInteger(ticks);
			LandmassSchedulerTest.await(() -> {
				overlay.completedIdleTick(tick.incrementAndGet(), System.nanoTime(), SECOND / 100, SECOND / 20, 2);
				return resumed.getCount() == 0;
			}, "the original idle coordinator resumes");
		} finally {
			drain.countDown();
			overlay.close();
		}
	}

	@Test
	void aStationaryPlayerOnlyBypassesIdleWithinTheMarginAndWhileEnabled() throws Exception {
		var world = new SyntheticLandmasses();
		var near = world.add(LazyExplorationTest.land(1, 0, 0, 1));
		var far = world.add(LazyExplorationTest.land(2, 1, 0, 1));
		var settings = new AtomicReference<>(LandmassWorldSettings.defaults().withStartAheadBlocks(0));
		try (var overlay = world.overlay(LocalSeaRules.PROVISIONAL, Exploration.inMemory(1).withSettings(settings::get))) {
			var hints = new StartAhead(overlay);
			var standing = List.of(new Player(-NEED, 0, 0, 0, VIEW));
			hints.idlePlayers(standing);
			assertEquals(0, overlay.pendingRequests());
			settings.set(LandmassWorldSettings.defaults().withPaused(true));
			overlay.settingsChanged();
			hints.idlePlayers(standing);
			assertEquals(0, overlay.pendingRequests());
			assertEquals(0, world.locates.get());
			settings.set(LandmassWorldSettings.defaults());
			overlay.settingsChanged();
			hints.idlePlayers(standing);
			LandmassSchedulerTest.await(() -> overlay.pendingRequests() == 0 && near.computes.get() == 1, "inside the margin");
			assertEquals(0, far.computes.get());
		}
	}

	@Test
	void promotedQueuedWorkPreemptsIdleAndSuspendedIdleCanResumeAsStartAhead() throws Exception {
		var scheduler = new LandmassScheduler("promotion", 1, 4, 2, 2);
		var entered = new CountDownLatch(1);
		var drain = new CountDownLatch(1);
		var started = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		var resumed = new CountDownLatch(1);
		var allowance = new AtomicInteger(2);
		try {
			scheduler.idleAdmission(allowance::get, () -> false);
			var old = scheduler.submitAhead(LandmassPriority.IDLE, true, island(0, 0, 4), run -> {
				entered.countDown();
				drain.await();
				run.checkpoint(true);
				resumed.countDown();
			}, failure -> { throw new AssertionError(failure); });
			await(entered);
			var next = scheduler.submitAhead(LandmassPriority.IDLE, true, island(4000, 0, 20), run -> {
				started.countDown();
				finish.await();
			}, failure -> { throw new AssertionError(failure); });
			assertEquals(LandmassScheduler.State.QUEUED, next.state());
			scheduler.promote(next, LandmassPriority.START_AHEAD);
			assertEquals(0, old.checkpoint(false), "a different priority bypasses the ten-second finish rule");
			drain.countDown();
			await(started);
			assertEquals(LandmassScheduler.State.SUSPENDED, old.state());
			allowance.set(0);
			scheduler.promote(old, LandmassPriority.START_AHEAD);
			finish.countDown();
			await(resumed);
			assertEquals(1, old.runs());
		} finally {
			drain.countDown();
			finish.countDown();
			scheduler.close();
			assertTrue(scheduler.awaitQuiet(3000));
		}
	}

	@Test
	void aRunningIdleJobCanBePromotedTwice() throws Exception {
		var scheduler = new LandmassScheduler("ahead", 1, 4, 2, 2);
		var entered = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		var budget = island(0, 0, 90);
		try {
			scheduler.idleAdmission(() -> 2, () -> false);
			var job = scheduler.submitAhead(LandmassPriority.IDLE, true, budget, run -> {
				entered.countDown();
				finish.await();
			}, failure -> { throw new AssertionError(failure); });
			assertTrue(TestDeadlines.await(entered, 3, TimeUnit.SECONDS));
			assertNotNull(scheduler.idleCoordinator());
			scheduler.promote(job, LandmassPriority.START_AHEAD);
			assertNull(scheduler.idleCoordinator());
			assertEquals(AheadBudget.workers(AheadBudget.PROCESSORS, 2), job.workers());
			scheduler.promote(job, LandmassPriority.ARRIVAL);
			assertNull(scheduler.idleCoordinator());
			assertEquals(4, job.workers());
		} finally {
			finish.countDown();
			scheduler.close();
			assertTrue(scheduler.awaitQuiet(3000));
		}
	}
}
