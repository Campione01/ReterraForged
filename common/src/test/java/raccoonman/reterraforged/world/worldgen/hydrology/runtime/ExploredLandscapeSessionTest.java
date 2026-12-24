package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SolvedLandmasses.Land;

/**
 * A world's landscape that follows exploration ({@link ExploredLandscape}) over a real landmass store in a temporary folder: what it
 * reads at level start, what it opens instead of computing, what it logs when the server thread waits, how the player's settings
 * reach it, and what closing leaves behind.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ExploredLandscapeSessionTest {
	@TempDir
	Path temp;
	final List<String> info = new CopyOnWriteArrayList<>(), warn = new CopyOnWriteArrayList<>();
	final List<ExploredLandscape> landscapes = new ArrayList<>();
	final List<Thread> threads = new ArrayList<>();

	@AfterEach
	void close() throws InterruptedException {
		this.landscapes.forEach(ExploredLandscape::close);
		for (Thread thread : this.threads) {
			TestDeadlines.join(thread, 20, TimeUnit.SECONDS);
		}
	}

	Path world() {
		return this.temp.resolve("world");
	}

	LandmassStore store() throws Exception {
		if (!Files.exists(LandmassStore.directory(this.world()))) {
			StoreLandmasses.createEmptyStore(this.world());
		}
		return LandmassStore.open(this.world(), StoreLandmasses.identity(), this.warn::add);
	}

	ExploredLandscape open(LandmassSource source, CoarseLandBitmap bitmap, LandmassStore store) throws IOException {
		ExploredLandscape landscape = new ExploredLandscape(store, source, bitmap, StoreLandmasses.UNITS, FluvialQuality.BALANCED, 8, this.info::add, this.warn::add);
		this.landscapes.add(landscape);
		return landscape;
	}

	List<String> lines(String part) {
		return this.info.stream().filter(line -> line.contains(part)).toList();
	}

	// The raster and vectors of a landmass as a writer leaves them that dies before its entry is committed.
	void leaveFilesWithoutTheirEntry(PreparedLandmass prepared) throws Exception {
		Path elsewhere = this.temp.resolve("elsewhere-" + prepared.details().domainId());
		StoreLandmasses.createEmptyStore(elsewhere);
		LandmassEntry entry = LandmassStore.open(elsewhere, StoreLandmasses.identity(), this.warn::add).commit(prepared).entry();
		if (!Files.exists(LandmassStore.directory(this.world()))) {
			StoreLandmasses.createEmptyStore(this.world());
		}
		for (ArtifactKey key : List.of(entry.storedForm().raster(), entry.storedForm().vectors())) {
			Files.copy(LandmassStore.directory(elsewhere).resolve(key.fileName()), LandmassStore.directory(this.world()).resolve(key.fileName()));
		}
	}

	@Test
	void theOrphansAreReadAtLevelStartAndWhatTheStoreHasIsOpenedNotComputed() throws Exception {
		// The first session computes a landmass and commits it; the logged line names its stored form.
		SolvedLandmasses world = new SolvedLandmasses();
		Land kept = world.add(0);
		ExploredLandscape first = this.open(world, world.bitmap(), this.store());
		assertTrue(first.overlay().owns(kept.landX, kept.landZ));
		assertEquals(1, kept.computes.get());
		assertTrue(this.lines("REALISTIC landmass " + kept.id).stream().anyMatch(line -> line.contains("computed (BALANCED")
			&& line.contains("committed to the world's store") && line.contains(kept.prepared.storedFormHash().value())), this.info.toString());
		first.close();

		// Between the sessions a writer died and left the files of another landmass without their entry.
		SolvedLandmasses again = new SolvedLandmasses();
		Land keptAgain = again.add(0), orphaned = again.add(1);
		this.leaveFilesWithoutTheirEntry(orphaned.prepared);
		LandmassStore store = this.store();
		ExploredLandscape landscape = this.open(again, again.bitmap(), store);
		// Read when the landscape opened, before anything was looked up.
		assertEquals(List.of(orphaned.id), landscape.orphansAtOpen().stream().map(LandmassStore.Orphan::domainId).toList());
		assertTrue(this.warn.stream().anyMatch(line -> line.contains(orphaned.id) && line.contains("without an entry")), this.warn.toString());
		assertTrue(landscape.overlay().landmasses().isEmpty(), "opening located a landmass");

		LazyFluvialOverlay overlay = landscape.overlay();
		assertTrue(overlay.owns(keptAgain.landX, keptAgain.landZ));
		assertEquals(0, keptAgain.computes.get(), "a committed landmass was computed");
		assertEquals(1, this.lines("REALISTIC landmass " + kept.id + " at ").stream().filter(line -> line.contains("opened from the world's store (explored, BALANCED)")).count(),
			this.info.toString());
		// The orphan is completed by its computation.
		assertTrue(overlay.owns(orphaned.landX, orphaned.landZ));
		assertEquals(1, orphaned.computes.get());
		assertEquals(LandmassStore.State.COMMITTED, store.lookup(orphaned.id).state());
		assertTrue(store.orphans().isEmpty());
	}

	@Test
	void repeatedServerThreadLocationsAreRateLimitedWithoutLosingDiscoveries() throws Exception {
		AtomicInteger discoveries = new AtomicInteger();
		LandmassSource source = new LandmassSource() {
			@Override public boolean supportsCellDiscovery() { return true; }
			@Override public CellDiscovery discoverCell(int x, int z, int reach) {
				discoveries.incrementAndGet();
				return new CellDiscovery(List.of(), null);
			}
			@Override public List<Plan> locate(int x, int z) { throw new AssertionError("legacy lookup"); }
			@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("no landmass to solve"); }
		};
		ExploredLandscape landscape = this.open(source, new CoarseLandBitmap((x, z) -> false), this.store());
		landscape.attach(null);
		long start = System.nanoTime();
		for (int i = 0; i < 128; i++) {
			assertFalse(landscape.overlay().owns(i * CoarseLandBitmap.SPACING, 0));
		}
		long logLimit = 1 + TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
		assertEquals(128, discoveries.get());
		List<String> logged = this.lines("the server thread located ");
		assertFalse(logged.isEmpty(), "the first location still supplies a diagnostic");
		assertTrue(logged.size() <= logLimit, () -> logged.size() + " INFO lines for 128 locations, limit " + logLimit);
	}

	@Test
	void eachWaitOfTheServerThreadIsOneLineWithTheLandmassTheReasonAndTheDuration() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1);
		ExploredLandscape landscape = this.open(world, world.bitmap(), this.store());
		// This thread is the server thread of the test.
		landscape.attach(null);
		world.gate = new CountDownLatch(1);
		var release = this.duringFirstWait(landscape.overlay(), world.gate, "release", 300L, () -> {});
		assertTrue(landscape.overlay().owns(first.landX, first.landZ));
		TestDeadlines.get(release, 20, TimeUnit.SECONDS);
		List<String> waited = this.lines("the server thread waited");
		assertEquals(1, waited.size(), this.info.toString());
		String line = waited.get(0);
		assertTrue(line.contains("for landmass " + first.id + " at " + CoarseMask.unpackX(first.start) * 256 + ", " + CoarseMask.unpackZ(first.start) * 256), line);
		double seconds = Double.parseDouble(line.replaceAll(".*waited ([0-9.]+) s.*", "$1"));
		assertTrue(seconds >= 0.2, line);
		// No caller of the game is on this test's stack: the first frame outside ReTerraForged and the JDK, JUnit's, names it.
		assertTrue(line.contains(", for org.junit."), "the line names no caller: " + line);
		assertEquals(1, this.lines("the server thread located 1 landmass(es) around").size(), this.info.toString());
		assertEquals(1, landscape.serverThreadWaits());

		// Another thread's wait is not the server thread's.
		AtomicReference<Object> answer = new AtomicReference<>();
		Thread worker = new Thread(() -> answer.set(landscape.overlay().owns(second.landX, second.landZ)), "a-chunk-worker");
		this.threads.add(worker);
		worker.start();
		TestDeadlines.join(worker, 30, TimeUnit.SECONDS);
		assertEquals(Boolean.TRUE, answer.get());
		assertEquals(1, this.lines("the server thread waited").size(), this.info.toString());
		assertEquals(1, landscape.serverThreadWaits());
		// A decided landmass costs the server thread nothing to log.
		assertTrue(landscape.overlay().owns(first.landX, first.landZ));
		assertEquals(1, this.lines("the server thread waited").size());
	}

	@Test
	void theWatchdogOfADedicatedServerLeavesTheServerThreadsWaitsOutOfTheirTickAndSaysSoOnce() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1);
		ExploredLandscape landscape = this.open(world, world.bitmap(), this.store());
		// This thread is the server thread; the due time of the next tick names the tick the watchdog checks (an hour ahead, so no
		// reading at the real time is over the limit).
		long tick = System.nanoTime() + TimeUnit.HOURS.toNanos(1), max = TimeUnit.MILLISECONDS.toNanos(100);
		AtomicLong due = new AtomicLong(tick);
		landscape.attach(null, due::get);
		world.gate = new CountDownLatch(1);
		AtomicLong midWait = new AtomicLong(-1L);
		long begun = System.nanoTime();
		var watchdog = this.duringFirstWait(landscape.overlay(), world.gate, "watchdog", 300L,
			() -> midWait.set(landscape.watchdogGrace(tick, System.nanoTime(), max)));
		assertTrue(landscape.overlay().owns(first.landX, first.landZ));
		long spent = System.nanoTime() - begun;
		TestDeadlines.get(watchdog, 20, TimeUnit.SECONDS);
		assertTrue(midWait.get() >= TimeUnit.MILLISECONDS.toNanos(250), "a running wait was not left out: " + midWait.get());
		long waited = landscape.watchdogGrace(tick, System.nanoTime(), max);
		assertTrue(waited >= midWait.get() && waited <= spent, "the wait was left out as " + waited + " of " + spent);
		assertEquals(0L, landscape.watchdogGrace(tick + 1L, System.nanoTime(), max), "another tick got this tick's wait");
		assertEquals(List.of(), this.lines("the watchdog"), "a line before the tick went over max-tick-time");

		// Over max-tick-time by less than it waited: one line, with what an operator can do.
		assertEquals(waited, landscape.watchdogGrace(tick, tick + max + waited - 1L, max));
		assertEquals(waited, landscape.watchdogGrace(tick, tick + max + waited, max));
		List<String> said = this.lines("the watchdog");
		assertEquals(1, said.size(), this.info.toString());
		assertTrue(said.get(0).contains("does not count that time") && said.get(0).contains("max-tick-time 100 ms") && said.get(0).contains("pregenerate")
			&& said.get(0).contains("/locate, explorer maps or dolphins"), said.get(0));

		// Another thread's wait in the same tick is no wait of the server thread.
		world.gate = new CountDownLatch(1);
		AtomicReference<Object> answer = new AtomicReference<>();
		Thread worker = new Thread(() -> answer.set(landscape.overlay().owns(second.landX, second.landZ)), "a-chunk-worker");
		this.threads.add(worker);
		worker.start();
		try {
			await(() -> worker.getState() == Thread.State.WAITING && Arrays.stream(worker.getStackTrace())
				.anyMatch(frame -> frame.getClassName().equals(LazyFluvialOverlay.class.getName()) && frame.getMethodName().equals("awaitQuietly")),
				"the chunk worker waits for its landmass");
		} finally {
			world.gate.countDown();
		}
		TestDeadlines.join(worker, 30, TimeUnit.SECONDS);
		assertEquals(Boolean.TRUE, answer.get());
		assertEquals(waited, landscape.watchdogGrace(tick, System.nanoTime(), max), "a chunk worker's wait was left out of the server's tick");

		// A single-player game has no watchdog: nothing is left out.
		SolvedLandmasses alone = new SolvedLandmasses();
		Land only = alone.add(0);
		ExploredLandscape single = this.open(alone, alone.bitmap(), this.otherStore());
		single.attach(null);
		alone.gate = new CountDownLatch(1);
		var release = this.duringFirstWait(single.overlay(), alone.gate, "release", 0L, () -> {});
		assertTrue(single.overlay().owns(only.landX, only.landZ));
		TestDeadlines.get(release, 20, TimeUnit.SECONDS);
		assertEquals(0L, single.watchdogGrace(tick, tick + 10L * max, max));
	}

	private FutureTask<Void> duringFirstWait(LazyFluvialOverlay overlay, CountDownLatch gate, String name, long holdMillis, Runnable observe) {
		FutureTask<Void> task = new FutureTask<>(() -> {
			try {
				await(() -> overlay.stats().maxWaiting() == 1, "the landmass reader starts its first wait");
				// The duration assertions measure time after the observed wait begins.
				if (holdMillis > 0) Thread.sleep(holdMillis);
				observe.run();
			} finally {
				gate.countDown();
			}
			return null;
		});
		Thread observer = new Thread(task, name);
		this.threads.add(observer);
		observer.start();
		return task;
	}

	LandmassStore otherStore() throws Exception {
		Path other = this.temp.resolve("other-world");
		StoreLandmasses.createEmptyStore(other);
		return LandmassStore.open(other, StoreLandmasses.identity(), this.warn::add);
	}

	@Test
	void savedSettingsReachTheOverlayAtOnceAndTheNextComputation() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land first = world.add(0);
		LandmassStore store = this.store();
		ExploredLandscape landscape = this.open(world, world.bitmap(), store);
		landscape.saveSettings(store.settings().withPaused(true));
		assertTrue(landscape.overlay().status().paused(), "the pause did not reach the overlay");
		assertTrue(LandmassStore.open(this.world(), StoreLandmasses.identity(), this.warn::add).settings().paused(), "the settings were not saved");
		landscape.saveSettings(store.settings().withPaused(false).withQuality(FluvialQuality.DRAFT));
		assertFalse(landscape.overlay().status().paused());
		assertTrue(landscape.overlay().owns(first.landX, first.landZ));
		assertEquals(List.of(FluvialQuality.DRAFT.nodeBudget()), first.budgets, "the quality the player chose did not reach the computation");
		assertEquals(FluvialQuality.DRAFT.nodeBudget(), store.lookup(first.id).entry().nodeBudget());
	}

	@Test
	void closingStopsTheWorkFailsWhoWaitsAndLeavesNothingThatWaits() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		SyntheticLandmasses.Land background = world.add(LazyExplorationTest.land(1, 0, 0, 2.0)), waitedFor = world.add(LazyExplorationTest.land(2, 40, 0, 3.0));
		background.gate = new CountDownLatch(1);
		waitedFor.gate = new CountDownLatch(1);
		world.begun = new CountDownLatch(2);
		LandmassStore store = this.store();
		ExploredLandscape landscape = this.open(world, world.bitmap(), store);
		LazyFluvialOverlay overlay = landscape.overlay();
		overlay.concurrency(2);
		overlay.request(-50, -50, 50, 50, FluvialOverlay.Priority.START_AHEAD);
		AtomicReference<Object> answer = new AtomicReference<>();
		Thread waiting = new Thread(() -> {
			try {
				answer.set(LazyExplorationTest.owns(overlay, waitedFor));
			} catch (Throwable failure) {
				answer.set(failure);
			}
		}, "a-chunk-worker");
		this.threads.add(waiting);
		waiting.start();
		// The scheduler can report COMPUTING before the worker enters the source.
		assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), "both computation bodies must enter before close");
		await(() -> overlay.stats().maxWaiting() == 1, "the chunk worker waits for its computation");
		landscape.close();
		TestDeadlines.join(waiting, 20, TimeUnit.SECONDS);
		assertInstanceOf(LandmassUnavailableException.class, answer.get(), "the waiting thread was answered as if the landmass had been decided");
		assertEquals(1, background.stopped.get(), "the background computation was not told to stop");
		assertEquals(1, waitedFor.stopped.get(), "the waited-for computation was not told to stop");
		assertEquals(0, world.computing.get(), "a computation outlived the landscape");
		// Nothing waits afterwards: a query that needs an undecided landmass fails at once.
		assertThrows(LandmassUnavailableException.class, () -> LazyExplorationTest.owns(overlay, background));
		assertEquals(1, background.computes.get(), "the closed landscape started another computation");
		assertSame(LandmassStore.State.ABSENT, store.lookup(background.id()).state(), "a stopped landmass reached the store");
		assertEquals(1, this.lines("REALISTIC exploration of ").stream().filter(line -> line.contains("closed in")).count(), this.info.toString());
		landscape.close();
		assertEquals(1, this.lines("closed in").size(), "closing twice did it twice");
	}

	@Test
	void aQueuedBodyCannotEnterTheSourceOnceCloseBegins() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		SyntheticLandmasses.Land running = world.add(LazyExplorationTest.land(1, 0, 0, 2.0));
		SyntheticLandmasses.Land queued = world.add(LazyExplorationTest.land(2, 40, 0, 3.0));
		running.gate = new CountDownLatch(1);
		world.begun = new CountDownLatch(1);
		ExploredLandscape landscape = this.open(world, world.bitmap(), this.store());
		LazyFluvialOverlay overlay = landscape.overlay();
		overlay.concurrency(1);
		LazyExplorationTest.request(overlay, running, LandmassPriority.START_AHEAD);
		assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), "the first body must occupy the compute slot");
		LazyExplorationTest.request(overlay, queued, LandmassPriority.PREGENERATION);
		await(() -> overlay.screenActivity().queued() == 1, "the second request enters the scheduler queue");

		var scheduler = LazyFluvialOverlay.class.getDeclaredField("scheduler");
		scheduler.setAccessible(true);
		var lock = LandmassScheduler.class.getDeclaredField("lock");
		lock.setAccessible(true);
		Object schedulerLock = lock.get(scheduler.get(overlay));
		FutureTask<Void> close = new FutureTask<>(landscape::close, null);
		Thread closer = new Thread(close, "close-landscape");
		this.threads.add(closer);
		// Hold close between the overlay fence and the scheduler's queue drain. Free a slot in that interval.
		synchronized (schedulerLock) {
			closer.start();
			await(() -> Arrays.stream(closer.getStackTrace()).anyMatch(frame -> frame.getClassName().equals(LandmassScheduler.class.getName())
				&& frame.getMethodName().equals("close")), "close has set the overlay fence and reached the scheduler");
			overlay.concurrency(2);
		}
		TestDeadlines.get(close, 20, TimeUnit.SECONDS);
		assertEquals(0, queued.computes.get(), "a queued computation entered the source after close began");
		assertTrue(overlay.stats().flights().stream().anyMatch(flight -> flight.landmass() == queued.start && flight.result().equals("STOPPED")),
			"the queued flight did not reach the overlay's close fence");
	}
}
