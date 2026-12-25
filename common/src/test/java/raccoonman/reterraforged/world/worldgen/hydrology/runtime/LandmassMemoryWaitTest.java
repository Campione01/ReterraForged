package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;
import raccoonman.reterraforged.server.hydrology.ManualPregenerationController;
import raccoonman.reterraforged.server.hydrology.MemoryRefusalNotice;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay.Outlook;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryNeed;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryVerdict;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryWaiter;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PlayHeap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.CellDiscovery;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.ExactOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Outcome;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Plan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Work;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.Landmass;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;

/** A shortage of the moment leaves a landmass open for a player who waits. Only a certain one is written into the world. */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LandmassMemoryWaitTest {
	private static final long SEED = 42L, MAX_HEAP = 1L << 30;
	/** Both modes of the island need 97 MiB beside the reserve. They lack 92 MiB here, less than a tenth of the maximum heap, and 202 MiB there. */
	private static final long SLIGHTLY_SHORT = Math.ceilDiv(MAX_HEAP, 5) + (5L << 20), FAR_TOO_SHORT = 100L << 20;
	private static final int CELL = 16, SECOND_X = 1024;

	/** The real source and preparation of one small island at the origin. A test sets the heap once the island is located, if it is. */
	private static final class CanonicalIsland implements AutoCloseable {
		final PlayHeap heap;
		final AtomicInteger solves = new AtomicInteger();
		final LazyFluvialOverlay overlay;
		/** Null when nothing has been located yet. */
		final Landmass landmass;

		CanonicalIsland(FastMode mode) { this(mode, new PlayHeap(MAX_HEAP), true); }

		CanonicalIsland(FastMode mode, PlayHeap heap, boolean located) {
			this.heap = heap;
			TestContexts.bootstrapMinecraft();
			var preset = TestContexts.preset();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			CanonicalWorldFixture.Land island = (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160;
			var source = new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, island, new AtomicInteger()),
				CanonicalWorldFixture.preparation(preset, SEED, heap.freeBytes::get, island, this.solves, heap.collector), heap.freeBytes::get,
				heap.collector, heap.account);
			var settings = LandmassWorldSettings.defaults().withFastMode(mode);
			this.overlay = new LazyFluvialOverlay(source.bitmap(), source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS,
				Exploration.inMemory(1).withPresetQuality(FluvialQuality.DRAFT).withSettings(() -> settings));
			this.landmass = located ? this.locate() : null;
		}

		Landmass locate() {
			var scan = this.overlay.manualScan(new RequestKey(0, 0, 0));
			assertTrue(scan.advance(1, () -> true));
			return scan.targets().getFirst();
		}

		/** Returns once the refused landmass waits for memory. */
		<T> Future<T> waiting(ExecutorService players, Callable<T> request) throws InterruptedException {
			var answer = players.submit(request);
			await(() -> this.landmass.kept() != null || this.waits(), "the refused landmass waits");
			assertNull(this.landmass.kept(), "a shortage of the moment was kept for good");
			return answer;
		}

		boolean waits() { return this.overlay.screenStatus(this.landmass).queueState() == HydrologySnapshot.QueueState.WAITING_FOR_MEMORY; }

		long chunk() { return this.overlay.ownerStart(0, 0); }

		@Override public void close() { this.overlay.close(); }
	}

	@ParameterizedTest
	@EnumSource(value = FastMode.class, names = {"STANDARD", "FAST"})
	void aLandmassWaitsForTheWorkspaceInItsWayAndIsComputedAfterIt(FastMode mode) throws Exception {
		try (var players = Executors.newSingleThreadExecutor(); var world = new CanonicalIsland(mode); var other = world.heap.account.open()) {
			long held = 800L << 20;
			other.admit(held, held, MAX_HEAP, world.heap.account.snapshot());
			var chunk = world.waiting(players, world::chunk);
			assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, world.overlay.screenStatus(world.landmass).reason());
			assertEquals(Outlook.OPEN, FluvialOverlay.outlook(world.overlay, 0, 0, 0, 0));
			assertFalse(chunk.isDone());
			assertEquals(0, world.solves.get());

			other.close();
			assertEquals(world.landmass.start(), TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			assertEquals(mode == FastMode.FAST ? ComputationProfile.FAST : ComputationProfile.STANDARD, world.landmass.kept().profile());
			assertEquals(1, world.solves.get());
			assertEquals(0L, world.heap.collector.collections());
			assertEquals(Outlook.DECIDED, FluvialOverlay.outlook(world.overlay, 0, 0, 0, 0));
		}
	}

	@ParameterizedTest
	@EnumSource(value = FastMode.class, names = {"STANDARD", "FAST"})
	void garbageDelaysNeitherTheSearchForALandmassNorItsComputation(FastMode mode) {
		var heap = new PlayHeap(MAX_HEAP);
		try (var world = new CanonicalIsland(mode, heap, false)) {
			heap.freeBytes.set(1L << 20);
			heap.marked(200L << 20);
			assertEquals(world.chunk(), world.locate().start());
			assertEquals(mode == FastMode.FAST ? ComputationProfile.FAST : ComputationProfile.STANDARD, world.locate().kept().profile());
			assertEquals(1, world.solves.get());
			assertEquals(0L, heap.clockNanos.get(), "nothing has waited");
			assertEquals(0L, heap.collector.collections());
		}
	}

	/**
	 * Measured with a player on 8 GiB: the game held 2.2 GB, a huge landmass was computed ahead, and each small one that the player reached made
	 * it start over.
	 */
	@ParameterizedTest
	@EnumSource(value = LandmassPriority.class, names = {"PREGENERATION", "IDLE"})
	void aHugeLandmassGoesOnWhileThePlayerReachesASmallOne(LandmassPriority priority) throws Exception {
		var heap = new PlayHeap(8L << 30);
		var account = heap.account;
		var runs = new CopyOnWriteArrayList<String>();
		var holding = new CountDownLatch(1);
		var reached = new CountDownLatch(1);
		Land ahead = LazyFluvialOverlayTest.a(), wanted = LazyFluvialOverlayTest.b();
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay(account, (land, work) -> {
			runs.add(land.id());
			boolean huge = land.id().equals(ahead.id());
			long bytes = huge ? 2_810_000_000L : 290_000_000L;
			try (var workspace = account.open()) {
				workspace.admit(bytes, bytes, heap.freeBytes.get(), account.snapshot());
				holding.countDown();
				while (huge && reached.getCount() > 0L) {
					work.checkpoint(true);
					LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
				}
				return land.computed();
			}
		})) {
			heap.freeBytes.set(1L << 20);
			heap.marked(2_200_000_000L);
			if (priority == LandmassPriority.IDLE) idle(overlay);
			overlay.request(0, 0, 0, 0, priority);
			assertTrue(TestDeadlines.await(holding, 20, TimeUnit.SECONDS));
			var chunk = players.submit(() -> overlay.ownerStart(SECOND_X, 0));
			assertEquals(wanted.start, TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			reached.countDown();
			await(() -> overlay.ready(0, 0, 0, 0), "the huge landmass is computed as well");
			assertEquals(List.of(ahead.id(), wanted.id()), runs);
			assertEquals(0L, heap.collector.collections());
		}
	}

	/** The server has been idle for long enough. */
	private static void idle(LazyFluvialOverlay overlay) {
		long now = System.nanoTime();
		int ticks = IdleGenerationGate.REQUIRED_TICKS;
		for (int tick = 1; tick <= ticks; tick++) {
			overlay.completedIdleTick(tick, now - (ticks - tick) * 20_000_000L, 8_000_000L, 50_000_000L, 1);
		}
	}

	@Test
	void anArrivalEndsWithTheGamesRiversWhenNothingIsLeftAfterACollection() throws Exception {
		try (var players = Executors.newSingleThreadExecutor(); var world = new CanonicalIsland(FastMode.STANDARD)) {
			// There is no garbage. It is too little for either mode, although the maximum heap would do.
			world.heap.freeBytes.set(FAR_TOO_SHORT);
			var arrival = world.waiting(players, () -> {
				world.overlay.prepareArrival(0, 0, 0, 0).close();
				return true;
			});
			world.heap.passSeconds(3L);
			assertTrue(TestDeadlines.get(arrival, 30, TimeUnit.SECONDS));
			assertEquals("NOT_ENOUGH_MEMORY", world.landmass.refusal().kind());
			assertEquals(1L, world.heap.collector.collections(), "one explicit collection settles both modes");
			assertEquals(0, world.solves.get());
		}
	}

	@Test
	void aRequestByHandIsUnavailableOnlyAfterItsLastTryAndLeavesTheLandmassOpen() throws Exception {
		try (var world = new CanonicalIsland(FastMode.STANDARD)) {
			world.heap.freeBytes.set(FAR_TOO_SHORT);
			var collectedAtSeconds = new CopyOnWriteArrayList<Long>();
			world.heap.collection = () -> collectedAtSeconds.add(TimeUnit.NANOSECONDS.toSeconds(world.heap.clockNanos.get()));
			var manual = new ManualPregenerationController(new ManualPregenerationController.Store() {
				@Override public PregenerationRequests load() { return PregenerationRequests.NONE; }
				@Override public void save(PregenerationRequests requests) {}
			}, key -> new ManualPregenerationController.Scan() {
				@Override public boolean advance(int cells, BooleanSupplier proceed) { return true; }
				@Override public List<ManualPregenerationController.Target> targets() {
					return List.of(new ManualPregenerationController.Target(() -> world.overlay.screenStatus(world.landmass),
						() -> world.overlay.offerManual(world.landmass)));
				}
			}, world.heap.clockNanos::get);
			var replies = new ArrayList<Result>();
			manual.enqueue(new RequestKey(0, 0, 0), outcome -> replies.add(outcome.code()));
			for (long secondsUntilTheTry : List.of(0L, 30L, 60L, 120L)) {
				world.heap.passSeconds(secondsUntilTheTry);
				manual.tick(false, () -> true);
				await(() -> !world.landmass.computing() || world.waits(), "the landmass is refused");
				if (world.waits()) world.heap.passSeconds(3L);
				await(() -> !world.landmass.computing(), "a collection has shown that it does not fit");
				manual.tick(false, () -> true);
			}
			assertEquals(List.of(Result.RETRY_PENDING, Result.UNAVAILABLE), replies);
			assertEquals(List.of(3L, 96L, 219L), collectedAtSeconds, "the second try still knows what the first collection has shown");
			assertNull(world.landmass.kept(), "a request decides nothing for good");
			assertEquals(0, world.solves.get());

			world.heap.freeBytes.set(MAX_HEAP);
			assertEquals(world.landmass.start(), world.chunk());
			assertEquals(ComputationProfile.STANDARD, world.landmass.kept().profile());
		}
	}

	@Test
	void aRequestByHandWaitsFiveMinutesAtMostForMemoryThatOthersHold() throws Exception {
		try (var world = new CanonicalIsland(FastMode.STANDARD); var other = world.heap.account.open()) {
			long held = 800L << 20;
			other.admit(held, held, MAX_HEAP, world.heap.account.snapshot());
			world.overlay.offerManual(world.landmass);
			await(world::waits, "the request waits");
			world.heap.passSeconds(300L);
			await(() -> !world.landmass.computing(), "the longest wait is over");
			assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, world.overlay.screenStatus(world.landmass).state());
			assertNull(world.landmass.kept());
			assertEquals(0L, world.heap.collector.collections(), "a collection would show nothing");
		}
	}

	/** What there is room for once the arrival has left. In the last case another one comes while the full mode is tried again. */
	private enum AfterTheArrival { BOTH_MODES, THE_SIMPLER_MODE, ANOTHER_ARRIVAL }

	@ParameterizedTest
	@EnumSource
	void aRequestByHandKeepsNothingOfAStepDownForAnArrivalThatHasLeft(AfterTheArrival room) throws Exception {
		var heap = new PlayHeap(MAX_HEAP);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var triedAgain = new CountDownLatch(1);
		var refuse = new CountDownLatch(room == AfterTheArrival.ANOTHER_ARRIVAL ? 1 : 0);
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay(heap.account, (land, work) -> {
			attempts.add(work.profile());
			if (attempts.size() == 3) {
				triedAgain.countDown();
				while (refuse.getCount() > 0L && !work.cancelled()) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
				// By then the first collection is too old to say anything.
				if (room == AfterTheArrival.ANOTHER_ARRIVAL) heap.passSeconds(61L);
			}
			long bytes = (work.profile().isFast() ? 97L : 500L) << 20;
			var need = new MemoryNeed(bytes, true, true);
			if (heap.account.fits(need)) return land.computed();
			throw LandmassUnavailableException.memory("Too little memory", bytes, need, null);
		})) {
			var scan = overlay.manualScan(new RequestKey(0, 0, 0));
			assertTrue(scan.advance(1, () -> true));
			var landmass = scan.targets().getFirst();
			BooleanSupplier waits = () -> overlay.screenStatus(landmass).queueState() == HydrologySnapshot.QueueState.WAITING_FOR_MEMORY;
			heap.freeBytes.set(SLIGHTLY_SHORT);
			overlay.offerManual(landmass);
			await(waits, "the request waits for memory");
			var arrival = arrive(players, overlay);
			heap.passSeconds(3L);
			await(() -> attempts.size() == 2 && waits.getAsBoolean(), "the landmass has stepped down for the arrival, and the simpler mode waits");
			arrival.cancel(true);
			TestDeadlines.get(players.submit(() -> {}), 30, TimeUnit.SECONDS);

			heap.freeBytes.set(room == AfterTheArrival.BOTH_MODES ? MAX_HEAP : SLIGHTLY_SHORT + (200L << 20));
			var expected = new ArrayList<>(List.of(ComputationProfile.STANDARD, ComputationProfile.FAST, ComputationProfile.STANDARD));
			if (room == AfterTheArrival.ANOTHER_ARRIVAL) {
				assertTrue(TestDeadlines.await(triedAgain, 20, TimeUnit.SECONDS));
				heap.collection = () -> heap.freeBytes.set(MAX_HEAP);
				var next = arrive(players, overlay);
				refuse.countDown();
				TestDeadlines.get(next, 30, TimeUnit.SECONDS);
				expected.add(ComputationProfile.STANDARD);
			}
			await(() -> !landmass.computing(), "the landmass is settled, or the request has failed for now");
			assertEquals(expected, attempts, "the last one is what the world keeps, if it was solved");
			assertEquals(room != AfterTheArrival.THE_SIMPLER_MODE, landmass.kept() != null);
		}
	}

	/** Returns once the arrival waits for the landmass at the origin. */
	private static Future<?> arrive(ExecutorService players, LazyFluvialOverlay overlay) throws InterruptedException {
		var joined = new CountDownLatch(1);
		var arrival = players.submit(() -> overlay.prepareArrival(0, 0, 0, 0, progress -> joined.countDown()).close());
		assertTrue(TestDeadlines.await(joined, 20, TimeUnit.SECONDS));
		return arrival;
	}

	@ParameterizedTest
	@EnumSource(value = LandmassPriority.class, names = {"START_AHEAD", "FAR_VIEW", "PREGENERATION", "IDLE"})
	void workThatNoPlayerHasAskedForNeverCollects(LandmassPriority priority) throws Exception {
		try (var world = new CanonicalIsland(FastMode.STANDARD)) {
			world.heap.freeBytes.set(SLIGHTLY_SHORT);
			world.heap.collection = () -> world.heap.freeBytes.set(MAX_HEAP);
			if (priority == LandmassPriority.IDLE) idle(world.overlay);
			world.overlay.request(0, 0, 0, 0, priority);
			await(() -> world.overlay.screenStatus(world.landmass).state() == HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, "the work is given up for now");
			assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, world.overlay.screenStatus(world.landmass).reason());
			assertEquals(0L, world.heap.collector.collections());
			assertNull(world.landmass.kept());
		}
	}

	@Test
	void theGarbageThatTheGamesOwnCollectionsLeaveDecidesNothing() throws Exception {
		try (var players = Executors.newSingleThreadExecutor(); var world = new CanonicalIsland(FastMode.STANDARD)) {
			world.heap.freeBytes.set(FAR_TOO_SHORT);
			world.heap.collection = () -> world.heap.freeBytes.set(MAX_HEAP);
			var chunk = world.waiting(players, world::chunk);
			// The game has marked its whole heap and still counts nearly all of it as used, by its own collections alone.
			world.heap.marked(MAX_HEAP - FAR_TOO_SHORT);
			world.heap.passSeconds(20L);
			assertEquals(world.landmass.start(), TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			assertEquals(ComputationProfile.STANDARD, world.landmass.kept().profile());
			assertEquals(1L, world.heap.collector.collections());
		}
	}

	@Test
	void aServerThatStandsStillCollectsAfterThreeSecondsAndTwentyLaterASmallShortageIsCertain() throws Exception {
		try (var players = Executors.newSingleThreadExecutor(); var world = new CanonicalIsland(FastMode.STANDARD)) {
			world.heap.freeBytes.set(SLIGHTLY_SHORT);
			world.heap.collector.serverThread(Thread.currentThread());
			var chunk = world.waiting(players, world::chunk);
			world.heap.passSeconds(3L);
			await(() -> world.heap.secondsUntilRound(MemoryWaiter.SERVER) == 20L, "the first collection has ended");
			world.heap.passSeconds(20L);
			assertEquals(LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			assertEquals(2L, world.heap.collector.collections(), "the first alone decides nothing");
			assertEquals("NOT_ENOUGH_MEMORY", world.landmass.refusal().kind());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void aWaitEndsAlthoughNoCollectionCompletes(boolean garbage) throws Exception {
		try (var players = Executors.newSingleThreadExecutor(); var world = new CanonicalIsland(FastMode.STANDARD)) {
			world.heap.freeBytes.set(FAR_TOO_SHORT);
			// As with -XX:+DisableExplicitGC: only the game's own collections free anything, and they take a while to get to it.
			world.heap.completes = false;
			world.heap.provoked = allocated -> {
				if (garbage && allocated > MAX_HEAP / 4L) world.heap.freeBytes.set(MAX_HEAP);
			};
			world.heap.collector.serverThread(Thread.currentThread());
			var chunk = world.waiting(players, world::chunk);
			world.heap.passSeconds(3L);
			long owner = TestDeadlines.get(chunk, 30, TimeUnit.SECONDS);
			if (garbage) {
				assertEquals(world.landmass.start(), owner);
				assertEquals(ComputationProfile.STANDARD, world.landmass.kept().profile());
				assertEquals(1L, world.heap.collector.collections());
			} else {
				assertEquals(LazyFluvialOverlay.NO_OWNER, owner);
				assertEquals("NOT_ENOUGH_MEMORY", world.landmass.refusal().kind());
				assertEquals(2L, world.heap.collector.collections());
			}
		}
	}

	/** What the collections for a lookup leave, and how many seconds after its refusal they begin. */
	private enum LookupRounds {
		ROOM(3L), TOO_LITTLE(3L, 23L), NOBODY_KNOWS(3L, 15L);

		final List<Long> beginAtSeconds;

		LookupRounds(Long... beginAtSeconds) { this.beginAtSeconds = List.of(beginAtSeconds); }
	}

	@ParameterizedTest
	@EnumSource
	void theServersOwnLookupWaitsByTheSameRules(LookupRounds rounds) {
		var heap = new PlayHeap(MAX_HEAP);
		try (var world = new CanonicalIsland(FastMode.STANDARD, heap, false)) {
			heap.freeBytes.set(1L << 20);
			heap.collector.serverThread(Thread.currentThread());
			// Without an announced end, short-lived arrays go on for ten seconds after the two in which it could have come.
			heap.completes = rounds != LookupRounds.NOBODY_KNOWS;
			var beganAtSeconds = new ArrayList<Long>();
			heap.collection = () -> {
				beganAtSeconds.add(TimeUnit.NANOSECONDS.toSeconds(heap.clockNanos.get()));
				if (rounds == LookupRounds.ROOM) heap.freeBytes.set(MAX_HEAP);
			};
			if (rounds == LookupRounds.ROOM) assertEquals(world.chunk(), world.locate().start());
			else assertTrue(assertThrows(LandmassUnavailableException.class, world::chunk).memoryRefusal());
			assertEquals(rounds.beginAtSeconds, beganAtSeconds);
		}
	}

	/** What a running solve has reported when the server stops, and what becomes of it. */
	private enum AtTheStop {
		SOON(0.5, 9_000L, true, true), SOON_BY_A_WRONG_ESTIMATE(0.5, 9_000L, true, false), LATER(0.95, 60_000L, false, false),
		NEARLY_DONE(0.95, FluvialPreparationProgress.ETA_ESTIMATING, true, true), HALF_DONE(0.5, FluvialPreparationProgress.ETA_ESTIMATING, false, false);

		final FluvialPreparationProgress progress;
		final boolean goesOn, finished;

		AtTheStop(double fraction, long remainingMillis, boolean goesOn, boolean finished) {
			this.progress = new FluvialPreparationProgress(1, 1, FluvialPreparationProgress.Stage.EVOLUTION, 0.5, fraction, 1_000L, remainingMillis);
			this.goesOn = goesOn;
			this.finished = finished;
		}
	}

	@ParameterizedTest
	@EnumSource
	void aStoppingServerWaitsOnlyForASolveThatIsNearlyDoneAndAtMostTenSeconds(AtTheStop solve) throws Exception {
		var heap = new PlayHeap(MAX_HEAP);
		var reported = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay(heap.account, (land, work) -> {
			work.progress(solve.progress);
			reported.countDown();
			while (finish.getCount() > 0L && !work.cancelled()) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
			return land.computed();
		})) {
			var chunk = players.submit(() -> overlay.ownerStart(0, 0));
			assertTrue(TestDeadlines.await(reported, 20, TimeUnit.SECONDS), "the landmass is being solved");
			var landmass = overlay.landmasses().getFirst();
			for (int pass = 0; pass < ServerStop.LAST_STEPS_PASS; pass++) overlay.serverStopPass();
			if (solve.goesOn) {
				heap.passSeconds(9L);
				overlay.serverStopPass();
				assertTrue(landmass.computing());
				assertFalse(chunk.isDone());
				if (solve.finished) {
					finish.countDown();
				} else {
					heap.passSeconds(1L);
					overlay.serverStopPass();
				}
			}
			assertEquals(solve.finished ? landmass.start() : LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			assertEquals(solve.finished, landmass.kept() != null);
			assertEquals(!solve.finished, overlay.leftLandmassesOut());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void aStoppingServerWaitsForNoMemoryAndDecidesNothing(boolean farTooShort) throws Exception {
		try (var players = Executors.newSingleThreadExecutor(); var world = new CanonicalIsland(FastMode.STANDARD)) {
			world.heap.freeBytes.set(farTooShort ? FAR_TOO_SHORT : SLIGHTLY_SHORT);
			var chunk = world.waiting(players, world::chunk);
			for (int pass = 0; pass < ServerStop.LAST_STEPS_PASS; pass++) world.overlay.serverStopPass();
			assertEquals(LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue(), "a failed step would keep the server from saving");
			assertTrue(world.overlay.leftLandmassesOut());
			assertNull(world.landmass.kept(), "a player who quits decides nothing");
			assertEquals(Outlook.OPEN, FluvialOverlay.outlook(world.overlay, 0, 0, 0, 0));
			assertEquals(LazyFluvialOverlay.NO_OWNER, world.chunk(), "no other step waits for it again");
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void aStoppingServerKeepsQuickRiversOnlyWhenTheMaximumHeapIsTooSmall(boolean maximumHeap) throws Exception {
		var heap = new PlayHeap(MAX_HEAP);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var quick = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay(heap.account, (land, work) -> {
			attempts.add(work.profile());
			if (!work.profile().isFast()) {
				long bytes = maximumHeap ? MAX_HEAP : 400L << 20;
				var round = new MemoryVerdict.Round(300L << 20, heap.account.nanoTime(), true);
				throw LandmassUnavailableException.memory("Too little after a collection", bytes, new MemoryNeed(bytes, true, true, round, false, 0L), null);
			}
			work.progress("STORED_FORM", 0.95);
			quick.countDown();
			while (finish.getCount() > 0L && !work.cancelled()) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
			return land.computed();
		})) {
			var chunk = players.submit(() -> overlay.ownerStart(0, 0));
			assertTrue(TestDeadlines.await(quick, 20, TimeUnit.SECONDS), "the player's landmass has stepped down in play");
			var landmass = overlay.landmasses().getFirst();
			heap.freeBytes.set(FAR_TOO_SHORT);
			overlay.serverStopping();
			finish.countDown();
			if (maximumHeap) {
				assertEquals(landmass.start(), TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			} else {
				for (int pass = 0; pass < ServerStop.LAST_STEPS_PASS; pass++) overlay.serverStopPass();
				assertEquals(LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
				assertNull(landmass.kept(), "the player may come back with more memory");
			}
			assertEquals(List.of(ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
		}
	}

	@Test
	void aLandmassWhoseWaitIsOverGoesOnBeforeTheOthersAreAsked() throws Exception {
		var scheduler = new LandmassScheduler("rooms", 1, 1, 1, 1);
		var refusal = LandmassUnavailableException.memory("The heap is full", 1L, null);
		var runs = new AtomicInteger();
		var goesOn = new CountDownLatch(1);
		var wentOnMeanwhile = new CompletableFuture<Boolean>();
		try {
			scheduler.submitResumable(LandmassPriority.BLOCKING, run -> {
				if (runs.getAndIncrement() == 0) throw new LandmassScheduler.Parked(() -> true, refusal);
				goesOn.countDown();
			}, wentOnMeanwhile::completeExceptionally);
			// The answer for this one takes as long as a round of collections.
			scheduler.submitResumable(LandmassPriority.BLOCKING, run -> {
				throw new LandmassScheduler.Parked(() -> {
					try {
						wentOnMeanwhile.complete(TestDeadlines.await(goesOn, 10, TimeUnit.SECONDS));
					} catch (InterruptedException closed) {
						wentOnMeanwhile.completeExceptionally(closed);
					}
					return false;
				}, refusal);
			}, wentOnMeanwhile::completeExceptionally);
			assertTrue(TestDeadlines.get(wentOnMeanwhile, 30, TimeUnit.SECONDS));
		} finally {
			scheduler.close();
		}
	}

	@Test
	void whatOneWorldHasShownAboutTheHeapEndsWithIt() {
		var heap = new PlayHeap(MAX_HEAP);
		var need = new MemoryNeed(97L << 20, true, true);
		try (var world = new CanonicalIsland(FastMode.STANDARD, heap, true)) {
			heap.freeBytes.set(FAR_TOO_SHORT);
			assertNotNull(heap.account.makeRoom(need, () -> MemoryWaiter.ARRIVAL, Long.MAX_VALUE));
			assertTrue(heap.account.certain(need));
		}
		assertFalse(heap.account.certain(need), "that world has closed");
		heap.passSeconds(60L);
		assertNotNull(heap.account.makeRoom(need, () -> MemoryWaiter.ARRIVAL, Long.MAX_VALUE));
		assertTrue(heap.account.certain(need));
		heap.freeBytes.set(MAX_HEAP);
		try (var next = new CanonicalIsland(FastMode.STANDARD, heap, true)) {
			heap.freeBytes.set(FAR_TOO_SHORT);
			assertFalse(heap.account.certain(need), "another world has opened");
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void whatNeverFitsIsGivenUpInTheBackgroundAndDecidedForAPlayer(boolean forecast) throws Exception {
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		long bytes = SyntheticLandmasses.NEVER_FITS_BYTES;
		try (var overlay = overlay((land, work) -> {
			attempts.add(work.profile());
			var need = new MemoryNeed(bytes, forecast, false, null, forecast && work.background(), 0L);
			throw LandmassUnavailableException.memory("More than the maximum heap", bytes, need, null);
		})) {
			assertEquals(Outlook.OPEN, FluvialOverlay.outlook(overlay, 0, 0, 0, 0));
			overlay.request(0, 0, 0, 0, LandmassPriority.START_AHEAD);
			await(() -> FluvialOverlay.outlook(overlay, 0, 0, 0, 0) == Outlook.GIVEN_UP, "background work gives the landmass up");
			var landmass = overlay.landmasses().getFirst();
			assertNull(landmass.kept(), "nobody waited for a decision");
			assertEquals(List.of(ComputationProfile.STANDARD), attempts);
			assertEquals(Outlook.OPEN, FluvialOverlay.outlook(overlay, 0, 0, SECOND_X, 0), "what is still open keeps the whole rectangle open");

			assertEquals(LazyFluvialOverlay.NO_OWNER, overlay.ownerStart(0, 0));
			assertEquals(List.of(ComputationProfile.STANDARD, ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
			assertEquals("NOT_ENOUGH_MEMORY", landmass.refusal().kind());
			assertEquals(Outlook.DECIDED, FluvialOverlay.outlook(overlay, 0, 0, 0, 0));

			var notice = new MemoryRefusalNotice();
			UUID first = new UUID(0L, 1L), second = new UUID(0L, 2L);
			assertTrue(notice.due(first, overlay.residentStatusAt(0, 0)));
			assertFalse(notice.due(first, overlay.residentStatusAt(0, 0)), "one line per player, landmass and session");
			assertTrue(notice.due(second, overlay.residentStatusAt(0, 0)));
			assertFalse(notice.due(first, overlay.residentStatusAt(SECOND_X, 0)), "nobody has asked for that landmass");
		}
	}

	/** Who asks for a landmass, and whether that is background work. */
	private enum Asked {
		AHEAD(true), A_FAR_VIEW(true), BY_HAND(false), A_CHUNK(false), AN_ARRIVAL(false);

		final boolean background;

		Asked(boolean background) { this.background = background; }

		void ask(LazyFluvialOverlay overlay) {
			switch (this) {
				case AHEAD -> overlay.request(0, 0, 0, 0, LandmassPriority.START_AHEAD);
				case A_FAR_VIEW -> {
					try (var scope = FluvialQueryOrigin.farView()) {
						overlay.ownerStart(0, 0);
					}
				}
				case BY_HAND -> {
					var scan = overlay.manualScan(new RequestKey(0, 0, 0));
					assertTrue(scan.advance(1, () -> true));
					overlay.offerManual(scan.targets().getFirst());
				}
				case A_CHUNK -> overlay.ownerStart(0, 0);
				case AN_ARRIVAL -> overlay.prepareArrival(0, 0, 0, 0).close();
			}
		}
	}

	@ParameterizedTest
	@EnumSource
	void onlyWhatNobodyWaitsForIsHeldToItsForecast(Asked asked) throws Exception {
		var heap = new PlayHeap(MAX_HEAP);
		var wall = new AtomicLong();
		var attempts = new AtomicInteger();
		var forecast = new MemoryNeed(300L << 20, true, true, null, true, 0L);
		heap.freeBytes.set(Math.ceilDiv(MAX_HEAP, 5) + forecast.bytes() - 1L);
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay(heap.account, wall, LandmassWorldSettings::defaults, (land, work) -> {
			attempts.incrementAndGet();
			if (!work.background() || heap.account.fits(forecast)) return land.computed();
			throw LandmassUnavailableException.memory("No room until the first routing", forecast.bytes(), forecast, null);
		})) {
			var question = players.submit(() -> asked.ask(overlay));
			if (asked == Asked.A_FAR_VIEW) {
				assertTrue(assertThrows(ExecutionException.class, () -> TestDeadlines.get(question, 30, TimeUnit.SECONDS)).getCause()
					instanceof LandmassUnavailableException);
			} else {
				TestDeadlines.get(question, 30, TimeUnit.SECONDS);
			}
			await(() -> attempts.get() == 1 && !overlay.landmasses().getFirst().computing(), "the landmass has had its turn");
			var landmass = overlay.landmasses().getFirst();
			assertEquals(asked.background, landmass.kept() == null);
			if (!asked.background) return;

			assertEquals(Outlook.OPEN, FluvialOverlay.outlook(overlay, 0, 0, 0, 0));
			tenMinutes(overlay, wall);
			var again = players.submit(() -> Asked.A_FAR_VIEW.ask(overlay));
			assertThrows(ExecutionException.class, () -> TestDeadlines.get(again, 30, TimeUnit.SECONDS));
			assertEquals(1, attempts.get(), "there is no more room than before");
			heap.freeBytes.incrementAndGet();
			overlay.completedIdleTick(1000L, System.nanoTime(), 8_000_000L, 50_000_000L, 1);
			await(() -> landmass.kept() != null, "the landmass is computed");
			assertEquals(2, attempts.get());
		}
	}

	/** What brings back a landmass that background work has computed half and lost. */
	private enum AfterTheLoss { MORE_ROOM, ANOTHER_MODE, A_PLAYER }

	/** Measured on 4 GiB: a landmass had room at its start, was refused in the middle, and seemed to fit again as soon as it had gone. */
	@ParameterizedTest
	@EnumSource
	void backgroundWorkDoesNotLoseTheSameLandmassAgainAndAgain(AfterTheLoss next) throws Exception {
		var heap = new PlayHeap(MAX_HEAP);
		var wall = new AtomicLong();
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var settings = new AtomicReference<>(LandmassWorldSettings.defaults().withFastMode(FastMode.STANDARD));
		long mib = 1L << 20, step = 300L * mib, lost = 200L * mib;
		heap.freeBytes.set(Math.ceilDiv(MAX_HEAP, 5) + step + lost - mib);
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay(heap.account, wall, settings::get, (land, work) -> {
			attempts.add(work.profile());
			if (attempts.size() > 1) return land.computed();
			throw LandmassUnavailableException.memory("It holds more than it has named", step, new MemoryNeed(step, true, true, null, false, lost), null);
		})) {
			overlay.request(0, 0, 0, 0, LandmassPriority.PREGENERATION);
			await(() -> attempts.size() == 1 && !overlay.landmasses().getFirst().computing(), "the landmass is refused");
			assertTrue(heap.account.fits(new MemoryNeed(step, true, true)));
			tenMinutes(overlay, wall);
			assertEquals(1, attempts.size());

			var landmass = overlay.landmasses().getFirst();
			if (next == AfterTheLoss.MORE_ROOM) heap.freeBytes.addAndGet(mib);
			if (next == AfterTheLoss.ANOTHER_MODE) settings.set(settings.get().withFastMode(FastMode.FAST));
			if (next == AfterTheLoss.A_PLAYER) {
				assertEquals(landmass.start(), TestDeadlines.get(players.submit(() -> overlay.ownerStart(0, 0)), 30, TimeUnit.SECONDS).longValue());
			} else {
				overlay.completedIdleTick(1000L, System.nanoTime(), 8_000_000L, 50_000_000L, 1);
			}
			await(() -> landmass.kept() != null, "the landmass is computed");
			assertEquals(List.of(ComputationProfile.STANDARD,
				next == AfterTheLoss.ANOTHER_MODE ? ComputationProfile.FAST : ComputationProfile.STANDARD), attempts);
		}
	}

	@Test
	void backgroundWorkLeavesALandmassThatHasExhaustedTheHeapToThePlayer() throws Exception {
		var heap = new PlayHeap(MAX_HEAP);
		var wall = new AtomicLong();
		var attempts = new AtomicInteger();
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay(heap.account, wall, LandmassWorldSettings::defaults, (land, work) -> {
			if (attempts.incrementAndGet() == 1) throw new OutOfMemoryError("Java heap space");
			return land.computed();
		})) {
			overlay.request(0, 0, 0, 0, LandmassPriority.PREGENERATION);
			await(() -> attempts.get() == 1 && !overlay.landmasses().getFirst().computing(), "the solve has failed");
			tenMinutes(overlay, wall);
			assertEquals(1, attempts.get(), "although the whole heap is free");
			long owner = TestDeadlines.get(players.submit(() -> overlay.ownerStart(0, 0)), 30, TimeUnit.SECONDS);
			assertEquals(overlay.landmasses().getFirst().start(), owner);
			assertEquals(2, attempts.get());
		}
	}

	/** The server ticks, and the landmass at the origin is asked for ahead again and again. */
	private static void tenMinutes(LazyFluvialOverlay overlay, AtomicLong wall) throws InterruptedException {
		for (int minute = 1; minute <= 10; minute++) {
			wall.addAndGet(TimeUnit.MINUTES.toNanos(1L));
			overlay.completedIdleTick(20L * minute, System.nanoTime(), 8_000_000L, 50_000_000L, 1);
			overlay.request(0, 0, 0, 0, LandmassPriority.PREGENERATION);
			await(() -> overlay.pendingRequests() == 0, "the request has been looked at");
		}
	}

	@Test
	void aPausedBackgroundHolderGivesItsMemoryToAPlayerAndIsComputedAgain() throws Exception {
		System.gc();
		var account = HeapReservations.shared();
		long reserve = Math.ceilDiv(Runtime.getRuntime().maxMemory(), 5);
		// One landmass fits beside everything alive in this JVM, two do not.
		long need = (AdmissionCollector.freeHeap() - reserve) / 5 * 3;
		var runs = new CopyOnWriteArrayList<String>();
		var holding = new CountDownLatch(1);
		Land background = LazyFluvialOverlayTest.a(), wanted = LazyFluvialOverlayTest.b();
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay((land, work) -> {
			runs.add(land.id());
			try (var workspace = account.open()) {
				workspace.admit(need, need, AdmissionCollector.freeHeap(), account.snapshot());
				if (runs.size() == 1) {
					holding.countDown();
					for (;;) {
						work.checkpoint(true);
						LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
					}
				}
				return land.computed();
			}
		})) {
			overlay.request(0, 0, 0, 0, LandmassPriority.PREGENERATION);
			assertTrue(TestDeadlines.await(holding, 20, TimeUnit.SECONDS));
			var chunk = players.submit(() -> overlay.ownerStart(SECOND_X, 0));
			assertEquals(wanted.start, TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			await(() -> overlay.ready(0, 0, 0, 0), "the displaced landmass is computed again");
			assertEquals(background.start, overlay.ownerStart(0, 0));
			assertEquals(List.of(background.id(), wanted.id(), wanted.id(), background.id()), runs);
		}
	}

	@Test
	void neitherACommitNorWorkForAPlayerGivesWay() throws Exception {
		var account = new HeapReservations(new AdmissionCollector(() -> 0L, () -> {}));
		var held = new CountDownLatch(4);
		var finish = new CountDownLatch(1);
		var runs = new CopyOnWriteArrayList<String>();
		var ended = new CountDownLatch(3);
		var scheduler = new LandmassScheduler("give-way", 3, 1, 1, 1);
		record Kind(String name, LandmassPriority priority, boolean commits) {}
		try {
			for (var kind : List.of(new Kind("player", LandmassPriority.BLOCKING, false), new Kind("commit", LandmassPriority.PREGENERATION, true),
					new Kind("background", LandmassPriority.PREGENERATION, false))) {
				scheduler.submitResumable(kind.priority(), run -> {
					try (var workspace = account.open()) {
						workspace.admit(2L << 20, 2L << 20, MAX_HEAP, account.snapshot());
						if (kind.commits()) run.beginCommit();
						runs.add(kind.name());
						held.countDown();
						while (!finish.await(1L, TimeUnit.MILLISECONDS)) if (!kind.commits()) run.checkpoint(true);
					}
					ended.countDown();
				}, failure -> runs.add(kind.name() + " failed: " + failure));
			}
			await(() -> runs.size() == 3, "all three hold memory");
			account.askForRoom();
			assertTrue(TestDeadlines.await(held, 20, TimeUnit.SECONDS), "the background work starts over");
			finish.countDown();
			assertTrue(TestDeadlines.await(ended, 20, TimeUnit.SECONDS));
			assertEquals(4, runs.size(), runs::toString);
			assertEquals("background", runs.getLast());
		} finally {
			finish.countDown();
			scheduler.close();
		}
	}

	private static LazyFluvialOverlay overlay(BiFunction<Land, Work, Outcome> computation) { return overlay(HeapReservations.shared(), computation); }

	private static LazyFluvialOverlay overlay(HeapReservations account, BiFunction<Land, Work, Outcome> computation) {
		return new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false),
			new TwoLandmasses(LazyFluvialOverlayTest.a(), LazyFluvialOverlayTest.b(), account, computation), LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS,
			Exploration.inMemory(1));
	}

	private static LazyFluvialOverlay overlay(HeapReservations account, AtomicLong wall, Supplier<LandmassWorldSettings> settings,
			BiFunction<Land, Work, Outcome> computation) {
		return new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false),
			new TwoLandmasses(LazyFluvialOverlayTest.a(), LazyFluvialOverlayTest.b(), account, computation), LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS,
			Exploration.inMemory(1).withSettings(settings), 16, 16, wall::get);
	}

	/** Every cell belongs to one of two landmasses, the second from {@link #SECOND_X} on. */
	private record TwoLandmasses(Land first, Land second, HeapReservations reservations, BiFunction<Land, Work, Outcome> computation)
			implements LandmassSource {
		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return CELL; }
		@Override public boolean supportsInPlaceSuspension() { return true; }
		@Override public List<Plan> locate(int gridX, int gridZ) { throw new AssertionError("Discovery goes by cells"); }

		@Override public CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks) {
			Land land = cellX < SECOND_X / CELL ? this.first : this.second;
			return new CellDiscovery(List.of(new Plan(land.id(), land.start, land.mask, null)), null, ExactOwnership.constant(CELL, land.id()));
		}

		@Override public Outcome compute(Plan plan, Work work) {
			return this.computation.apply(plan.start() == this.first.start ? this.first : this.second, work);
		}
	}
}
