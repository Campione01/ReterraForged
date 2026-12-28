package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.land;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.owns;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.ready;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.request;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyExplorationTest.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PlayHeap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;

@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LazyFluvialSuspensionTest {
	final AtomicReference<LandmassWorldSettings> settings = new AtomicReference<>(LandmassWorldSettings.defaults());
	final CooperativeSource source = new CooperativeSource();
	final List<Thread> askers = new ArrayList<>();
	LazyFluvialOverlay overlay;

	@AfterEach
	void close() throws InterruptedException {
		if (this.overlay != null) {
			this.overlay.close();
		}
		for (Thread asker : this.askers) {
			TestDeadlines.join(asker, 10, TimeUnit.SECONDS);
			assertFalse(asker.isAlive(), "a query survived overlay close");
		}
	}

	LazyFluvialOverlay overlay() {
		Exploration exploration = Exploration.inMemory(1).withSettings(this.settings::get).withWorkers(11, 3, 5);
		return this.overlay = new LazyFluvialOverlay(this.source.world.bitmap(), this.source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS, exploration);
	}

	private record Keeper(List<String> lines) implements LandmassKeeper, LandmassLog.Sink {
		@Override public void computationInfo(String line) { lines.add(line); }
		@Override public Kept recall(LandmassSource.Plan plan) { return null; }
		@Override public Kept refuse(LandmassSource.Plan plan, int budget, LandmassSource.Refused refusal) { throw new AssertionError(); }
		@Override public Kept keep(LandmassSource.Plan plan, int budget, LandmassSource.Computed computed, int workers)
				throws java.io.IOException, Conflict {
			return LandmassKeeper.inMemory().keep(plan, budget, computed, workers);
		}
	}

	@Test
	void waitingChunkPromotesOneIdleSolveAndItsLogShowsBothAllowances() throws Exception {
		var nodes = new long[16]; // A square just over the one square kilometre threshold for a start line.
		for (int i = 0; i < nodes.length; i++) nodes[i] = CoarseMask.pack(i % 4, i / 4);
		var land = this.source.world.add(new Land(1, nodes, -100, -100, 868, 868, 2.0));
		var control = new Control();
		this.source.controls.put(land.start, control);
		var lines = new java.util.concurrent.CopyOnWriteArrayList<String>();
		this.settings.set(this.settings.get().withFastMode(FastMode.FAST));
		var exploration = Exploration.inMemory(1).withKeeper(new Keeper(lines)).withSettings(this.settings::get).withWorkers(12, 4, 2);
		this.overlay = new LazyFluvialOverlay(this.source.world.bitmap(), this.source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS, exploration);
		long now = System.nanoTime();
		for (int i = 1; i <= IdleGenerationGate.REQUIRED_TICKS; i++) {
			this.overlay.completedIdleTick(i, now - (IdleGenerationGate.REQUIRED_TICKS - i) * 20_000_000L, 8_000_000L, 50_000_000L, 2);
		}
		request(this.overlay, land, LandmassPriority.IDLE);
		assertTrue(TestDeadlines.await(control.entered, 20, TimeUnit.SECONDS));
		assertEquals(1, lines.size());
		assertTrue(lines.getFirst().endsWith(" started mode=Quick attempt=1 for=idle workers=2"), lines::toString);
		var chunk = new java.util.concurrent.FutureTask<>(() -> owns(this.overlay, land));
		var asker = new Thread(chunk, "blocking-chunk");
		this.askers.add(asker);
		asker.start();
		await(() -> control.allowance.get() == 12, "the waiting chunk promotes the idle solve");
		control.finish.countDown();
		assertTrue(TestDeadlines.get(chunk, 20, TimeUnit.SECONDS));
		assertEquals(1, control.calls.get());
		assertEquals(2, lines.size());
		assertTrue(lines.getLast().endsWith(" endGrantedBytes=0 for=blocking workers=2..12"), lines::toString);
	}

	@Test
	void isletLogsOnlyTheEndWithTheLongestSuspensionAndItsOwnGrant() throws Exception {
		var heap = new PlayHeap(64L << 20);
		var clock = heap.clockNanos;
		var lines = new java.util.concurrent.CopyOnWriteArrayList<String>();
		var account = heap.account;
		var measured = new CooperativeSource() {
			@Override public HeapReservations reservations() { return account; }
			@Override public Outcome compute(Plan plan, Work work) {
				try (var held = account.open()) {
					held.admit(4L << 20, 4L << 20, 64L << 20, account.snapshot());
					clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
					heap.collector.collectForDiscovery(() -> 0L, 1L, () -> false);
					heap.collector.reread(() -> 0L, 1L);
					return super.compute(plan, work);
				}
			}
		};
		var land = measured.add(1, 0, 0);
		var control = measured.controls.get(land.start);
		var exploration = Exploration.inMemory(1).withKeeper(new Keeper(lines)).withSettings(this.settings::get);
		this.overlay = new LazyFluvialOverlay(measured.world.bitmap(), measured, LocalSeaRules.PROVISIONAL,
			SyntheticLandmasses.UNITS, exploration, 4, 4, clock::get);
		request(this.overlay, land, LandmassPriority.PREGENERATION);
		assertTrue(TestDeadlines.await(control.entered, 20, TimeUnit.SECONDS));
		this.settings.set(this.settings.get().withPaused(true));
		this.overlay.settingsChanged();
		await(() -> this.overlay.status().computing() == 0, "the coordinator suspended");
		assertTrue(lines.isEmpty());
		clock.addAndGet(TimeUnit.SECONDS.toNanos(7));
		this.settings.set(this.settings.get().withPaused(false));
		this.overlay.settingsChanged();
		await(() -> this.overlay.status().computing() == 1, "the same coordinator resumed");
		control.finish.countDown();
		await(() -> ready(this.overlay, land), "published");
		assertEquals(1, lines.size());
		assertTrue(lines.getFirst().contains("active=1.000s suspended=19.000s longest=memory/10.000s peakGrantedBytes=4194304 endGrantedBytes=0"), lines::toString);
	}

	@Test
	void queuedWorkReadsBothSettingsWhenAdmittedAndRetainsThemInFlight() throws Exception {
		Land land = this.source.add(1, 0, 0);
		Control control = this.source.controls.get(land.start);
		this.settings.set(this.settings.get().withPaused(true));
		LazyFluvialOverlay overlay = this.overlay();
		request(overlay, land, LandmassPriority.FAR_VIEW);
		await(() -> LazyExplorationTest.state(overlay, land) == ExplorationStatus.State.QUEUED, "the landmass is queued");
		assertEquals(0, control.calls.get());

		this.settings.set(this.settings.get().withFastMode(FastMode.FAST).withQuality(FluvialQuality.DETAILED).withPaused(false));
		overlay.settingsChanged();
		assertTrue(TestDeadlines.await(control.entered, 20, TimeUnit.SECONDS));
		assertEquals(ComputationProfile.FAST, control.work.profile());
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), control.work.nodeBudget());

		this.settings.set(this.settings.get().withFastMode(FastMode.STANDARD).withQuality(FluvialQuality.DRAFT));
		assertEquals(ComputationProfile.FAST, control.work.profile());
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), control.work.nodeBudget());
		control.finish.countDown();
		await(() -> ready(overlay, land), "the original computation finishes");
	}

	@Test
	void workForwardsSuspendLiveWorkersPriorityAndRetainsItsOriginalSettings() throws Exception {
		Land land = this.source.add(1, 0, 0);
		Control control = this.source.controls.get(land.start);
		LazyFluvialOverlay overlay = this.overlay();
		request(overlay, land, LandmassPriority.PREGENERATION);
		assertTrue(TestDeadlines.await(control.entered, 20, TimeUnit.SECONDS));
		await(() -> control.allowance.get() == 3, "the initial allowance reaches the source");
		LandmassSource.Work work = control.work;
		Thread originalThread = control.thread;
		assertEquals(3, work.workers());
		assertEquals(4, work.threadPriority());
		assertEquals(4, control.thread.getPriority());
		assertEquals(FluvialQuality.BALANCED.nodeBudget(), work.nodeBudget());
		assertEquals(ComputationProfile.STANDARD, work.profile());
		await(() -> status(overlay, land).computeMillis() > 0L, "the running body records elapsed time");
		ExplorationStatus.Entry beforePause = status(overlay, land);
		this.settings.set(this.settings.get().withPaused(true));
		overlay.settingsChanged();
		await(() -> overlay.status().computing() == 0 && status(overlay, land).state() == ExplorationStatus.State.QUEUED, "the source parks in place");
		ExplorationStatus.Entry suspended = status(overlay, land);
		assertSame(ExplorationStatus.State.QUEUED, suspended.state());
		assertEquals(0, suspended.workers());
		assertEquals(beforePause.stage(), suspended.stage());
		assertEquals(beforePause.progress(), suspended.progress());
		assertTrue(suspended.computeMillis() >= beforePause.computeMillis(), "suspension discarded the body's elapsed time");
		assertFalse(work.cancelled());
		assertEquals(0, work.checkpoint(false));
		assertEquals(1, control.calls.get());
		assertEquals(1, status(overlay, land).starts());
		this.settings.set(this.settings.get().withWorkers(2, 6).withQuality(FluvialQuality.DETAILED).withFastMode(FastMode.FAST));
		overlay.settingsChanged();
		overlay.idle(true);
		this.settings.set(this.settings.get().withPaused(false));
		overlay.settingsChanged();
		await(() -> control.allowance.get() == 6, "the existing source receives the live idle allowance");
		assertSame(work, control.work);
		assertSame(originalThread, control.thread);
		assertEquals(6, work.workers());
		assertEquals(FluvialQuality.BALANCED.nodeBudget(), work.nodeBudget(), "suspension restarted the budget selection");
		assertEquals(ComputationProfile.STANDARD, work.profile(), "suspension restarted the computation profile selection");
		ExplorationStatus.Entry resumed = status(overlay, land);
		assertSame(ExplorationStatus.State.COMPUTING, resumed.state());
		assertEquals("LIVE", resumed.stage());
		assertEquals(0.5, resumed.progress());
		assertEquals(1, resumed.starts());
		assertTrue(resumed.computeMillis() >= suspended.computeMillis(), "resumption restarted the body's elapsed time");
		control.finish.countDown();
		await(() -> ready(overlay, land), "the resumed source is published");
		assertTrue(owns(overlay, land));
		assertEquals(102.0, LazyFluvialOverlayTest.composed(overlay, 0, 0, 100.0), 0.0);
		assertEquals(1, control.calls.get());
		assertEquals(0, control.cancellations.get());
		assertEquals(0L, overlay.stats().flights().stream().filter(flight -> flight.result().equals("STOPPED")).count());
	}

	@Test
	void aBlockingQueryPreemptsOptedInArrivalAndResumesThatSameComputation() throws Exception {
		Land arrival = this.source.add(1, 0, 0), blocking = this.source.add(2, 40, 0);
		Control first = this.source.controls.get(arrival.start), second = this.source.controls.get(blocking.start);
		LazyFluvialOverlay overlay = this.overlay();
		request(overlay, arrival, LandmassPriority.ARRIVAL);
		assertTrue(TestDeadlines.await(first.entered, 20, TimeUnit.SECONDS));
		AtomicReference<Object> answer = new AtomicReference<>();
		Thread asker = new Thread(() -> {
			try {
				answer.set(owns(overlay, blocking));
			} catch (Throwable failure) {
				answer.set(failure);
			}
		}, "suspension-blocking-query");
		this.askers.add(asker);
		asker.start();
		assertTrue(TestDeadlines.await(second.entered, 20, TimeUnit.SECONDS));
		assertSame(ExplorationStatus.State.QUEUED, status(overlay, arrival).state());
		assertEquals(0, first.work.checkpoint(false));
		assertFalse(first.work.cancelled());
		assertEquals(11, second.work.workers());
		assertEquals(1, overlay.status().computing());
		second.finish.countDown();
		TestDeadlines.join(asker, 20, TimeUnit.SECONDS);
		assertEquals(Boolean.TRUE, answer.get());
		await(() -> status(overlay, arrival).state() == ExplorationStatus.State.COMPUTING, "arrival resumes after the blocking query");
		assertEquals(1, status(overlay, arrival).starts());
		first.finish.countDown();
		await(() -> ready(overlay, arrival), "arrival completes without a restart");
		assertEquals(1, first.calls.get());
		assertEquals(1, second.calls.get());
		assertEquals(0, first.cancellations.get());
	}

	@Test
	void closingAPausedOverlayCancelsTheParkedBodyBeforeClosingItsSource() throws Exception {
		Land land = this.source.add(1, 0, 0);
		Control control = this.source.controls.get(land.start);
		LazyFluvialOverlay overlay = this.overlay();
		request(overlay, land, LandmassPriority.FAR_VIEW);
		assertTrue(TestDeadlines.await(control.entered, 20, TimeUnit.SECONDS));
		this.settings.set(this.settings.get().withPaused(true));
		overlay.settingsChanged();
		await(() -> overlay.status().computing() == 0, "the source is suspended");
		ExplorationStatus.Entry suspended = status(overlay, land);
		assertSame(ExplorationStatus.State.QUEUED, suspended.state());
		assertEquals(0, suspended.workers());
		assertEquals("LIVE", suspended.stage());
		assertEquals(0.5, suspended.progress());
		assertTrue(suspended.computeMillis() >= 0L);
		overlay.close();
		assertTrue(this.source.closed);
		assertEquals(0L, control.exited.getCount());
		assertEquals(1, control.calls.get());
		assertEquals(1, control.cancellations.get());
		assertTrue(control.work.cancelled());
		assertThrows(CancellationException.class, () -> control.work.checkpoint(false));
	}

	private static final class Control {
		final CountDownLatch entered = new CountDownLatch(1), finish = new CountDownLatch(1), exited = new CountDownLatch(1);
		final AtomicInteger calls = new AtomicInteger(), allowance = new AtomicInteger(), cancellations = new AtomicInteger();
		volatile LandmassSource.Work work;
		volatile Thread thread;
	}

	private static class CooperativeSource implements LandmassSource {
		final SyntheticLandmasses world = new SyntheticLandmasses();
		final Map<Long, Control> controls = new ConcurrentHashMap<>();
		volatile boolean closed;

		Land add(int group, int gridX, int gridZ) {
			Land land = this.world.add(land(group, gridX, gridZ, 2.0));
			this.controls.put(land.start, new Control());
			return land;
		}

		@Override
		public boolean supportsInPlaceSuspension() {
			return true;
		}

		@Override
		public List<Plan> locate(int gridX, int gridZ) {
			return this.world.locate(gridX, gridZ);
		}

		@Override
		public Outcome compute(Plan plan, Work work) {
			Control control = this.controls.get(plan.start());
			control.calls.incrementAndGet();
			control.work = work;
			control.thread = Thread.currentThread();
			int[] retained = { 13, 21 };
			work.progress("LIVE", 0.5);
			control.entered.countDown();
			try {
				do {
					control.allowance.set(work.checkpoint(true));
					assertSame(control.thread, Thread.currentThread());
					assertEquals(34, retained[0] + retained[1]);
				} while (!control.finish.await(2L, TimeUnit.MILLISECONDS));
				return this.world.landOf(plan.start()).computed();
			} catch (CancellationException cancelled) {
				control.cancellations.incrementAndGet();
				throw cancelled;
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new CancellationException("interrupted");
			} finally {
				control.exited.countDown();
			}
		}

		@Override
		public void close() {
			for (Control control : this.controls.values()) {
				assertTrue(control.calls.get() == 0 || control.exited.getCount() == 0L, "the source closed while a body was suspended");
			}
			this.closed = true;
		}
	}
}
