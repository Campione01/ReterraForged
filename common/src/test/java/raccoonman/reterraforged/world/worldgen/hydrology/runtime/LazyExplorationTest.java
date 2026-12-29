package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests.Request;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Mode;

/**
 * How the lazy overlay explores, over hand-made landmasses kept in memory: what is asked for without waiting, which landmass is
 * computed next, what a pause and the player's settings do, what start-ahead names, what closing does, and what the status says.
 */
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LazyExplorationTest {
	static final LocalSeaRules RULES = LocalSeaRules.PROVISIONAL;
	final List<LazyFluvialOverlay> overlays = new ArrayList<>();
	final List<Thread> threads = new ArrayList<>();

	@AfterEach
	void close() throws InterruptedException {
		this.overlays.forEach(LazyFluvialOverlay::close);
		for (Thread thread : this.threads) {
			TestDeadlines.join(thread, 20, TimeUnit.SECONDS);
			assertFalse(thread.isAlive(), thread.getName() + " still waits after its overlay was closed");
		}
	}

	LazyFluvialOverlay keep(LazyFluvialOverlay overlay) {
		this.overlays.add(overlay);
		return overlay;
	}

	// A landmass of one coarse node at (gridX, gridZ) that owns the 201 x 201 blocks around the node.
	static Land land(int group, int gridX, int gridZ, double raise) {
		int x = gridX * 256, z = gridZ * 256;
		return new Land(group, SyntheticLandmasses.nodes(gridX, gridZ), x - 100, z - 100, x + 100, z + 100, raise);
	}

	static void request(LazyFluvialOverlay overlay, Land land, LandmassPriority priority) {
		int x = CoarseMask.unpackX(land.start) * 256, z = CoarseMask.unpackZ(land.start) * 256;
		overlay.request(x - 50, z - 50, x + 50, z + 50, priority);
	}

	static boolean ready(LazyFluvialOverlay overlay, Land land) {
		int x = CoarseMask.unpackX(land.start) * 256, z = CoarseMask.unpackZ(land.start) * 256;
		return overlay.ready(x - 50, z - 50, x + 50, z + 50);
	}

	static boolean owns(LazyFluvialOverlay overlay, Land land) {
		return overlay.owns(CoarseMask.unpackX(land.start) * 256, CoarseMask.unpackZ(land.start) * 256);
	}

	static ExplorationStatus.Entry status(LazyFluvialOverlay overlay, Land land) {
		return overlay.status().landmasses().stream().filter(entry -> entry.id().equals(land.id())).findFirst().orElse(null);
	}

	static ExplorationStatus.State state(LazyFluvialOverlay overlay, Land land) {
		ExplorationStatus.Entry entry = status(overlay, land);
		return entry == null ? null : entry.state();
	}

	// A thread that asks whether the landmass owns its own node, as a chunk would: it waits until the landmass is there.
	Thread asking(LazyFluvialOverlay overlay, Land land, AtomicReference<Object> answer) {
		Thread thread = new Thread(() -> {
			try {
				answer.set(owns(overlay, land));
			} catch (Throwable failure) {
				answer.set(failure);
			}
		}, "asking-" + this.threads.size());
		this.threads.add(thread);
		thread.start();
		return thread;
	}

	@Test
	void waitingModesApplyBeforeDiscoveryAndToEveryTargetUntilTheFlightStarts() throws Exception {
		var world = new SyntheticLandmasses();
		var centre = world.add(land(1, 0, 0, 2));
		var rim = world.add(land(2, 16, 0, 2));
		var outside = world.add(land(3, 16, 16, 2));
		var overlay = this.keep(world.overlay(RULES, 1));
		var quick = new Request(0, 0, 4096, HydrologySnapshot.FastMode.FAST);
		var full = new Request(0, 0, 0, HydrologySnapshot.FastMode.STANDARD);
		var pending = PregenerationRequests.NONE.with(quick).with(full)
			.with(new Request(4096, 4096, 0, HydrologySnapshot.FastMode.FAST));
		overlay.installManualRequests(pending);
		assertTrue(owns(overlay, centre), "the player arrived before the first manual scan");
		assertEquals(List.of(ComputationProfile.STANDARD), centre.profiles);

		var key = new RequestKey(0, 0, 4096);
		var scan = overlay.manualScan(key);
		assertTrue(scan.advance(Integer.MAX_VALUE, () -> true));
		assertEquals(List.of(centre.id(), rim.id()), scan.targets().stream().map(LazyFluvialOverlay.Landmass::id).toList());
		overlay.offerManual(scan.targets().getFirst(), key);
		rim.gate = new CountDownLatch(1);
		overlay.offerManual(scan.targets().getLast(), key);
		await(() -> !rim.profiles.isEmpty(), "the second target starts");
		overlay.installManualRequests(PregenerationRequests.NONE);
		rim.gate.countDown();
		assertTrue(owns(overlay, rim));
		assertEquals(List.of(ComputationProfile.FAST), rim.profiles);
		assertEquals(1, centre.computes.get());
		assertTrue(owns(overlay, outside));
		assertEquals(List.of(ComputationProfile.STANDARD), outside.profiles);
	}

	@Test
	void aRequestWaitsForNothingAndReadyAnswersFromMemoryAlone() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0));
		world.gate = new CountDownLatch(1);
		world.begun = new CountDownLatch(1);
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 1));
		assertFalse(ready(overlay, p), "nothing was asked for yet");
		assertEquals(0, world.locates.get(), "ready located a landmass");
		assertEquals(0L, overlay.bitmap().filledPages(), "ready sampled the terrain");
		request(overlay, p, LandmassPriority.FAR_VIEW);
		assertTrue(TestDeadlines.await(world.begun, 20, TimeUnit.SECONDS), "the request started no computation");
		assertFalse(ready(overlay, p), "ready before the landmass was computed");
		ExplorationStatus.Entry computing = status(overlay, p);
		assertSame(ExplorationStatus.State.COMPUTING, computing.state());
		assertSame(LandmassPriority.FAR_VIEW, computing.priority());
		assertTrue(world.computeThreads.get(p.start).startsWith("RTF-Fluvial-Landmass-"), world.computeThreads.get(p.start));
		world.gate.countDown();
		await(() -> ready(overlay, p), "the requested rectangle is ready");
		assertEquals(1, p.computes.get());
		// Nothing waited, and a query of the rectangle finds its cell settled.
		assertTrue(overlay.owns(0, 0));
		assertEquals(102.0, LazyFluvialOverlayTest.composed(overlay, 0, 0, 100.0), 0.0);
		assertTrue(overlay.stats().waits().isEmpty(), "a thread waited: " + overlay.stats().waits());
		assertEquals(0L, overlay.stats().cellsResolvedByPoint());
		assertEquals(1, p.computes.get());
		assertThrows(IllegalArgumentException.class, () -> overlay.request(0, 0, 10, 10, LandmassPriority.BLOCKING));
		// The open sea becomes ready once its coarse land was looked at, with nothing computed.
		assertFalse(overlay.ready(40000, 40000, 40100, 40100));
		overlay.request(40000, 40000, 40100, 40100, LandmassPriority.FAR_VIEW);
		await(() -> overlay.ready(40000, 40000, 40100, 40100), "the open sea is ready");
		assertEquals(1, world.computes());
	}

	@Test
	void aThreadThatWaitsGoesBeforeEverythingAskedForAheadAndStopsWhatIsRunning() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0)), q = world.add(land(2, 40, 0, 3.0)), r = world.add(land(3, 0, 40, 4.0)), s = world.add(land(4, -40, 0, 5.0));
		p.gate = new CountDownLatch(1);
		var settings = new AtomicReference<>(LandmassWorldSettings.defaults().withFastMode(FastMode.FAST));
		var exploration = Exploration.inMemory(1).withSettings(settings::get);
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, exploration));
		request(overlay, p, LandmassPriority.PREGENERATION);
		await(() -> world.order.size() == 1, "the pregeneration of P runs");
		request(overlay, q, LandmassPriority.PREGENERATION);
		await(() -> state(overlay, q) == ExplorationStatus.State.QUEUED, "Q is queued");
		request(overlay, r, LandmassPriority.START_AHEAD);
		await(() -> state(overlay, r) == ExplorationStatus.State.QUEUED, "R is queued");
		settings.set(settings.get().withFastMode(FastMode.STANDARD).withQuality(FluvialQuality.DETAILED));

		// A chunk needs S: it does not wait for P, which holds the only slot, nor for what was asked for before it.
		AtomicReference<Object> first = new AtomicReference<>();
		TestDeadlines.join(this.asking(overlay, s, first), 20, TimeUnit.SECONDS);
		assertEquals(Boolean.TRUE, first.get(), "the waiting thread was not served while background work held the slot");
		assertEquals(List.of(p.start, s.start), List.copyOf(world.order).subList(0, 2));
		assertEquals(1, p.stopped.get(), "the running background computation was not stopped");
		await(() -> world.order.size() == 4, "the work asked for ahead goes on");
		assertEquals(List.of(p.start, s.start, r.start, p.start), world.order, "start-ahead goes before pregeneration, and P started over");

		// A chunk needs Q, which is queued behind P: Q moves ahead and P gives way again.
		AtomicReference<Object> second = new AtomicReference<>();
		TestDeadlines.join(this.asking(overlay, q, second), 20, TimeUnit.SECONDS);
		assertEquals(Boolean.TRUE, second.get());
		await(() -> world.order.size() == 6, "P starts over once more");
		assertEquals(List.of(p.start, s.start, r.start, p.start, q.start, p.start), world.order);
		assertEquals(2, p.stopped.get());
		assertEquals(3, status(overlay, p).starts());
		p.gate.countDown();
		await(() -> ready(overlay, p), "P is computed in the end");
		assertEquals(1, world.mostComputing.get(), "two landmasses were computed at one time");
		assertEquals(3, p.computes.get());
		assertEquals(1, q.computes.get());
		assertEquals(1, r.computes.get());
		assertEquals(1, s.computes.get());
		assertEquals(List.of(ComputationProfile.FAST, ComputationProfile.FAST, ComputationProfile.FAST), p.profiles);
		int balanced = FluvialQuality.BALANCED.nodeBudget();
		assertEquals(List.of(balanced, balanced, balanced), p.budgets);
		assertEquals(List.of(ComputationProfile.STANDARD), q.profiles);
		assertEquals(List.of(FluvialQuality.DETAILED.nodeBudget()), q.budgets);
		assertEquals(104.0, LazyFluvialOverlayTest.composed(overlay, 0, 40 * 256, 100.0), 0.0);
		assertEquals(2, overlay.stats().waits().size(), "only the two asking threads waited");
		assertEquals(2L, overlay.stats().flights().stream().filter(flight -> flight.result().equals("STOPPED")).count());
	}

	@Test
	void aPauseHoldsWhatWasAskedForAheadAndNeverAThreadThatWaits() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0)), q = world.add(land(2, 40, 0, 3.0)), r = world.add(land(3, 0, 40, 4.0));
		AtomicReference<LandmassWorldSettings> settings = new AtomicReference<>(LandmassWorldSettings.defaults().withPaused(true));
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, Exploration.inMemory(1).withSettings(settings::get)));
		assertTrue(overlay.status().paused());
		request(overlay, p, LandmassPriority.START_AHEAD);
		await(() -> overlay.pendingRequests() == 0, "the locator has processed the request for P");
		assertEquals(ExplorationStatus.State.QUEUED, state(overlay, p));
		assertEquals(0, world.computes(), "background work ran during a pause");
		// A chunk on another landmass, and one on the paused landmass itself: both are served.
		assertTrue(owns(overlay, q));
		assertEquals(1, q.computes.get());
		assertTrue(owns(overlay, p), "a thread waited for a paused landmass and was not served");
		assertEquals(1, p.computes.get());
		request(overlay, r, LandmassPriority.PREGENERATION);
		await(() -> overlay.pendingRequests() == 0, "the locator has processed the request for R");
		assertEquals(ExplorationStatus.State.QUEUED, state(overlay, r));
		assertEquals(0, r.computes.get());
		settings.set(settings.get().withPaused(false));
		overlay.settingsChanged();
		await(() -> ready(overlay, r), "R is computed after the pause");
		assertFalse(overlay.status().paused());
	}

	@Test
	void theQualityIsReadWhenAComputationStartsAndTheWorkersFollowWhoWaits() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0)), q = world.add(land(2, 40, 0, 3.0)), r = world.add(land(3, 0, 40, 4.0)), s = world.add(land(4, -40, 0, 5.0));
		AtomicReference<LandmassWorldSettings> settings = new AtomicReference<>(LandmassWorldSettings.defaults());
		Exploration exploration = Exploration.inMemory(1).withSettings(settings::get).withPresetQuality(FluvialQuality.DRAFT).withWorkers(7, 3, 5);
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, exploration));
		assertSame(FluvialQuality.DRAFT, overlay.status().quality());
		assertTrue(owns(overlay, p));
		assertEquals(List.of(FluvialQuality.DRAFT.nodeBudget()), p.budgets, "the quality did not follow the preset's");
		assertEquals(List.of(7), p.workers, "a computation a thread waits for has the waiting workers");
		assertEquals(FluvialQuality.DRAFT.nodeBudget(), status(overlay, p).nodeBudget());
		assertSame(FluvialQuality.DRAFT, status(overlay, p).quality());

		// The player chooses another quality: only landmasses not yet computed get it.
		settings.set(settings.get().withQuality(FluvialQuality.DETAILED));
		request(overlay, q, LandmassPriority.START_AHEAD);
		await(() -> ready(overlay, q), "Q is computed");
		assertEquals(List.of(FluvialQuality.DETAILED.nodeBudget()), q.budgets);
		assertEquals(List.of(3), q.workers, "background work while the game is busy has the busy workers");
		assertSame(FluvialQuality.DETAILED, status(overlay, q).quality());
		assertSame(FluvialQuality.DRAFT, status(overlay, p).quality(), "a computed landmass changed its quality");
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), overlay.status().nodeBudget());

		overlay.idle(true);
		assertTrue(overlay.status().idle());
		request(overlay, r, LandmassPriority.FAR_VIEW);
		await(() -> ready(overlay, r), "R is computed");
		assertEquals(List.of(5), r.workers, "background work while the game is idle has the idle workers");

		// The player's own limits replace the defaults.
		settings.set(settings.get().withWorkers(2, 6));
		overlay.settingsChanged();
		request(overlay, s, LandmassPriority.PREGENERATION);
		await(() -> ready(overlay, s), "S is computed");
		assertEquals(List.of(6), s.workers);
	}

	@Test
	void startAheadAsksForTheLandAroundAPlayerAlongTheirWayAndAtATarget() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		// 1,024 blocks east of the player; 3,072 east, on the way; 3,072 south, off the way; and far away.
		Land near = world.add(land(1, 4, 0, 2.0)), onTheWay = world.add(land(2, 12, 0, 3.0)), aside = world.add(land(3, 0, 12, 4.0)), far = world.add(land(4, 200, 200, 5.0));
		AtomicReference<LandmassWorldSettings> settings = new AtomicReference<>(LandmassWorldSettings.defaults());
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, Exploration.inMemory(1).withSettings(settings::get).withWorkers(7, 3, 5)));
		StartAhead ahead = new StartAhead(overlay);
		assertEquals(2048, ahead.ringBlocks());

		for (int tick = 1; tick <= IdleGenerationGate.REQUIRED_TICKS; tick++) {
			overlay.completedIdleTick(tick, System.nanoTime(), 8_000_000L, 50_000_000L, 1);
		}
		ahead.idlePlayers(List.of(new StartAhead.Player(10.0, -20.0, 0.0, 0.0)));
		await(() -> state(overlay, near) == ExplorationStatus.State.READY && overlay.pendingRequests() == 0, "the land in the ring is computed");
		assertEquals(List.of(near.start), world.order, "a standing player asked for land beyond the ring");
		assertEquals(List.of(1), near.workers, "the ring uses the idle allowance");

		// Moving east at 5 blocks a second: the land 3,072 blocks ahead is asked for, the land as far to the side is not.
		ahead.idlePlayers(List.of(new StartAhead.Player(10.0, -20.0, 5.0, 0.0)));
		await(() -> state(overlay, onTheWay) == ExplorationStatus.State.READY && overlay.pendingRequests() == 0, "the land on the way is computed");
		assertEquals(List.of(near.start, onTheWay.start), world.order);
		assertNull(state(overlay, aside), "land off the player's way was located");

		// Finish the wider ring before the arrival closes idle admission.
		settings.set(settings.get().withStartAheadBlocks(4096));
		assertEquals(4096, ahead.ringBlocks());
		ahead.idlePlayers(List.of(new StartAhead.Player(10.0, -20.0, 0.0, 0.0)));
		await(() -> state(overlay, aside) == ExplorationStatus.State.READY && overlay.pendingRequests() == 0, "the land inside the wider ring is computed");

		// A teleport is decided: its target is computed like work someone waits for, before anyone does.
		far.gate = new CountDownLatch(1);
		ahead.target(200 * 256 + 300.0, 200 * 256 - 300.0, StartAhead.Reason.TELEPORT);
		await(() -> state(overlay, far) == ExplorationStatus.State.COMPUTING, "the target's land is being computed");
		ExplorationStatus.Entry arriving = status(overlay, far);
		assertSame(LandmassPriority.ARRIVAL, arriving.priority());
		assertEquals("TELEPORT", arriving.reason());
		assertEquals(7, arriving.workers());
		far.gate.countDown();
		await(() -> state(overlay, far) == ExplorationStatus.State.READY, "the target's land is computed");

		assertTrue(overlay.stats().waits().isEmpty(), "start-ahead made a thread wait");
		assertEquals(4, world.computes());
	}

	@Test
	void closingStopsARunningComputationThroughItsSignalAndFailsWhoWaits() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0)), q = world.add(land(2, 40, 0, 3.0)), r = world.add(land(3, 0, 40, 4.0));
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 1));
		assertTrue(owns(overlay, r));
		p.gate = new CountDownLatch(1);
		AtomicReference<Object> answer = new AtomicReference<>();
		Thread waiting = this.asking(overlay, p, answer);
		await(() -> p.running != null, "P is being computed");
		request(overlay, q, LandmassPriority.PREGENERATION);
		await(() -> state(overlay, q) == ExplorationStatus.State.QUEUED, "Q is queued");
		assertFalse(p.running.cancelled());
		overlay.close();
		TestDeadlines.join(waiting, 20, TimeUnit.SECONDS);
		assertFalse(waiting.isAlive(), "the waiting thread was left waiting");
		assertInstanceOf(LandmassUnavailableException.class, answer.get(), "the waiting thread was answered as if the landmass had been decided");
		assertEquals(1, p.stopped.get(), "the computation was not told to stop");
		assertEquals(0, world.computing.get(), "a computation outlived the overlay");
		assertEquals(0, q.computes.get(), "a queued computation started after the overlay closed");
		assertNull(overlay.landmasses().stream().filter(landmass -> landmass.start() == p.start).findFirst().orElseThrow().kept(), "a stopped landmass was decided");
		// What was resolved keeps answering; anything else fails and is not answered as open sea.
		assertTrue(owns(overlay, r));
		assertThrows(LandmassUnavailableException.class, () -> owns(overlay, p));
		request(overlay, q, LandmassPriority.PREGENERATION);
		assertEquals(0, overlay.pendingRequests());
	}

	@Test
	void theStatusNamesEveryLandmassAndWhatIsBecomingOfIt() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0)), toCome = world.add(land(1, 0, 20, 2.5)), refused = world.add(land(2, 40, 0, 3.0));
		Land planned = world.add(land(3, 0, 40, 4.0)), held = world.add(land(4, -40, 0, 5.0)), queued = world.add(land(5, 0, -40, 6.0));
		refused.mode = Mode.REFUSED_BY_THE_WORLD;
		planned.planRefusal = new LandmassSource.Refused("TOO_LARGE", "refused when it was located");
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, Exploration.inMemory(1).withWorkers(7, 3, 5)));
		assertTrue(overlay.status().landmasses().isEmpty());
		assertTrue(owns(overlay, p));
		assertFalse(owns(overlay, refused));
		assertFalse(owns(overlay, planned));
		held.gate = new CountDownLatch(1);
		request(overlay, held, LandmassPriority.START_AHEAD);
		await(() -> state(overlay, held) == ExplorationStatus.State.COMPUTING && status(overlay, held).progress() == 0.5, "the held landmass reports its progress");
		request(overlay, queued, LandmassPriority.PREGENERATION);
		await(() -> state(overlay, queued) == ExplorationStatus.State.QUEUED, "the last landmass is queued");

		ExplorationStatus status = overlay.status();
		assertEquals(6, status.landmasses().size());
		assertFalse(status.paused());
		assertEquals(1, status.concurrency());
		assertEquals(1, status.computing());
		assertEquals(1, status.queued());
		assertEquals(FluvialQuality.BALANCED.nodeBudget(), status.nodeBudget());

		ExplorationStatus.Entry ready = status(overlay, p);
		assertSame(ExplorationStatus.State.READY, ready.state());
		assertEquals(0, ready.startBlockX());
		assertEquals(1, ready.coarseNodes());
		assertEquals(1.0, ready.progress(), 0.0);
		assertSame(FluvialQuality.BALANCED, ready.quality());
		assertTrue(ready.computeMillis() >= 0L);
		assertFalse(ready.recalled());
		assertNull(ready.priority());
		assertNull(ready.refusalKind());

		assertSame(ExplorationStatus.State.TO_COME, state(overlay, toCome), "a landmass located with another and needed by nothing");
		assertEquals(0, toCome.computes.get());
		assertEquals(-1L, status(overlay, toCome).computeMillis());

		ExplorationStatus.Entry rivers = status(overlay, refused);
		assertSame(ExplorationStatus.State.LEGACY_RIVERS, rivers.state());
		assertEquals("NO_COASTAL_BASIN", rivers.refusalKind());
		assertEquals(FluvialQuality.BALANCED.nodeBudget(), rivers.nodeBudget());
		ExplorationStatus.Entry tooLarge = status(overlay, planned);
		assertSame(ExplorationStatus.State.LEGACY_RIVERS, tooLarge.state());
		assertEquals("TOO_LARGE", tooLarge.refusalKind());
		assertEquals("refused when it was located", tooLarge.refusalDetail());
		assertEquals(0, planned.computes.get());

		ExplorationStatus.Entry computing = status(overlay, held);
		assertSame(LandmassPriority.START_AHEAD, computing.priority());
		assertEquals("SYNTHETIC", computing.stage());
		assertEquals(3, computing.workers());
		assertEquals(1, computing.starts());
		assertTrue(computing.computeMillis() >= 0L);
		assertEquals(0, computing.nodeBudget(), "the budget of a landmass is known when it is decided");
		assertEquals(-40 * 256, computing.startBlockX());
		ExplorationStatus.Entry waiting = status(overlay, queued);
		assertSame(LandmassPriority.PREGENERATION, waiting.priority());
		assertEquals(0, waiting.starts());
		held.gate.countDown();
		await(() -> overlay.status().landmasses().stream().filter(entry -> entry.state() == ExplorationStatus.State.READY).count() == 3, "three landmasses are ready");
		assertEquals(0, overlay.status().computing() + overlay.status().queued());
	}

	@Test
	void theLandTemperatureIsKeptForTheLakeClimateRule() {
		SyntheticLandmasses world = new SyntheticLandmasses();
		world.add(land(1, 0, 0, 2.0));
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 1));
		assertNull(overlay.landTemperature());
		LandTemperature land = target -> 0.25F;
		overlay.bindLandTemperature(land);
		assertSame(land, overlay.landTemperature());
	}

	@Test
	void afterAFailureOfTheMachineOnlyAThreadThatWaitsTriesAgainAtOnce() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0));
		p.mode = Mode.UNAVAILABLE_ONCE;
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, 1));
		request(overlay, p, LandmassPriority.START_AHEAD);
		await(() -> p.computes.get() == 1 && state(overlay, p) == ExplorationStatus.State.TO_COME, "the computation failed and nothing is remembered");
		// Asked for ahead again, a moment later: the landmass is left alone, or a machine short of heap would compute in a loop.
		request(overlay, p, LandmassPriority.START_AHEAD);
		await(() -> overlay.pendingRequests() == 0, "the request was worked off");
		assertEquals(ExplorationStatus.State.TO_COME, state(overlay, p), "the repeat request must not enqueue computation");
		assertEquals(1, p.computes.get(), "a background request tried again at once");
		assertFalse(ready(overlay, p));
		assertTrue(owns(overlay, p), "a waiting thread was not served after an earlier failure");
		assertEquals(2, p.computes.get());
	}

	@Test
	void whatTheKeeperAlreadyHasIsNeverComputedAndDoesNotWaitBehindAComputation() throws Exception {
		SyntheticLandmasses world = new SyntheticLandmasses();
		Land p = world.add(land(1, 0, 0, 2.0)), q = world.add(land(2, 40, 0, 3.0));
		Set<String> recalls = ConcurrentHashMap.newKeySet();
		LandmassKeeper memory = LandmassKeeper.inMemory();
		LandmassKeeper keeper = new LandmassKeeper() {
			@Override
			public Kept recall(LandmassSource.Plan plan) {
				recalls.add(plan.id());
				return plan.id().equals(q.id()) ? new Kept(q.island(), null, false, true, FluvialQuality.FAST.nodeBudget(), "kept before", 1234L) : null;
			}

			@Override
			public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers) throws java.io.IOException, Conflict {
				return memory.keep(plan, nodeBudget, computed, workers);
			}

			@Override
			public Kept refuse(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Refused refusal) throws java.io.IOException, Conflict {
				return memory.refuse(plan, nodeBudget, refusal);
			}
		};
		LazyFluvialOverlay overlay = this.keep(world.overlay(RULES, Exploration.inMemory(1).withKeeper(keeper)));
		p.gate = new CountDownLatch(1);
		AtomicReference<Object> answer = new AtomicReference<>();
		this.asking(overlay, p, answer);
		await(() -> p.running != null, "P holds the only slot");
		// Q is kept already: its first touch opens it, although the one computation at a time is taken by a thread that waits.
		assertTrue(owns(overlay, q));
		assertEquals(103.0, LazyFluvialOverlayTest.composed(overlay, 40 * 256, 0, 100.0), 0.0);
		assertEquals(0, q.computes.get(), "a kept landmass was computed");
		assertNull(answer.get());
		ExplorationStatus.Entry kept = status(overlay, q);
		assertSame(ExplorationStatus.State.READY, kept.state());
		assertTrue(kept.recalled());
		assertSame(FluvialQuality.FAST, kept.quality());
		assertEquals(1234L, kept.bytes());
		assertEquals(-1L, kept.computeMillis());
		assertEquals(Set.of(p.id(), q.id()), recalls, "the keeper was not asked first");
		p.gate.countDown();
		await(() -> answer.get() != null, "P is computed");
		assertEquals(Boolean.TRUE, answer.get());
	}
}
