package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;

import net.minecraft.core.BlockPos;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;
import raccoonman.reterraforged.server.hydrology.ManualPregenerationController;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Scope;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModeProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.FailureKind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PlayHeap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationWork;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.CellDiscovery;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.ExactOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Outcome;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Plan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Refused;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Work;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.Landmass;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;

@ExtendWith(TestDeadlines.class)
@Timeout(value = 45 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HydrologyBlockingPauseTest {
	private static final int SIZE = 16;
	private static final String UNOWNED = CellDiscovery.UNOWNED;

	@Test
	void evolutionPaceAfterTwoPausesMatchesUninterruptedWork() throws Exception {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var prep = CanonicalWorldFixture.preparation(preset, 42, () -> 2L << 30,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var identity = (LandmassPreparation.Resolved) prep.resolve(BlockPos.ZERO, work);
		var plan = (LandmassPreparation.Plan) prep.plan(identity.descriptor(), new LandmassPreparation.Named(FluvialQuality.DRAFT));
		var settings = prep.effectiveSettings(FluvialQuality.DRAFT.nodeBudget()).effective();
		var wall = new AtomicLong();
		var active = new AtomicLong();
		var expected = new AtomicReference<FluvialPreparationProgress>();
		var uninterrupted = FullModeProgress.forLandmass(plan, settings, 1, active::get, expected::set);
		var result = new CompletableFuture<FluvialPreparationProgress>();
		var scheduler = new LandmassScheduler("two-pauses", 1, 1, 1, 1, wall::get);
		try {
			var job = scheduler.submitResumable(LandmassPriority.PREGENERATION, run -> {
				var latest = new AtomicReference<FluvialPreparationProgress>();
				var resumed = FullModeProgress.forLandmass(plan, settings, 1, run::activeNanos, latest::set);
				// Feed both models the same progress at 0, 2, 5 and 9 active seconds. Neither receives an ETA.
				for (int sample = 0; sample <= 3; sample++) {
					if (sample >= 2) {
						scheduler.limits(true, 1, 1);
						run.checkpoint(true);
					}
					long step = sample == 0 ? 0 : TimeUnit.SECONDS.toNanos(sample + 1);
					wall.addAndGet(step);
					active.addAndGet(step);
					var event = new FluvialPreparationProgress(1, 1, FluvialPreparationProgress.Stage.EVOLUTION,
						sample / 10.0, sample / 10.0, TimeUnit.NANOSECONDS.toMillis(active.get()), -1);
					uninterrupted.accept(event);
					resumed.accept(event);
				}
				result.complete(latest.get());
			}, result::completeExceptionally);
			for (long seconds : new long[] {30, 180}) {
				await(() -> job.state() == LandmassScheduler.State.SUSPENDED, "scheduler acknowledged the pause");
				wall.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
				scheduler.limits(false, 1, 1);
			}
			var observed = TestDeadlines.get(result, 10, TimeUnit.SECONDS);
			assertEquals(1, job.runs());
			assertEquals(219, TimeUnit.NANOSECONDS.toSeconds(wall.get()));
			assertTrue(expected.get().estimatedRemainingMillis() > 1_000);
			assertEquals(expected.get().estimatedRemainingMillis(), observed.estimatedRemainingMillis());
			assertEquals(9_000, observed.elapsedMillis());
		} finally {
			scheduler.close();
		}
	}

	@ParameterizedTest(name = "active ETA with manual pause={0}")
	@ValueSource(booleans = {true, false})
	void pauseAndYieldChargeOnlyActiveTimeToTheEstimate(boolean pause) throws Exception {
		Land first = LazyFluvialOverlayTest.a(), second = LazyFluvialOverlayTest.b();
		Plan background = new Plan(first.id(), first.start, first.mask, null);
		Plan foreground = new Plan(second.id(), second.start, second.mask, null);
		Gate manual = new Gate(), blocking = new Gate();
		blocking.drain.countDown();
		var settings = new AtomicReference<>(LandmassWorldSettings.defaults());
		Source source = new Source((x, z) -> {
			if (x == 0 && z == 0) return owned(background);
			if (x == 64 && z == 0) return owned(foreground);
			return owned(null);
		}, (plan, work) -> plan.id().equals(first.id()) ? manual.compute(first, work) : blocking.compute(second, work));
		var wall = new AtomicLong();
		var exploration = Exploration.inMemory(1).withSettings(settings::get);
		try (var requests = Executors.newSingleThreadExecutor(); var overlay = new LazyFluvialOverlay(
				new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS,
				exploration, 16, 16, wall::get)) {
			try {
				var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
				overlay.offerManual(target);
				assertTrue(TestDeadlines.await(manual.entered, 10, TimeUnit.SECONDS));
				long modelStart = manual.work.activeNanos();
				assertEquals(605_000L, overlay.screenStatus(target).estimatedRemainingMillis());
				if (pause) {
					settings.set(settings.get().withPaused(true));
					overlay.settingsChanged();
				} else {
					requests.submit(() -> overlay.ownerStart(1024, 0));
				}
				await(() -> overlay.screenStatus(target).queueState() == HydrologySnapshot.QueueState.SUSPENDING,
					"the request alone does not suspend the solve");
				wall.addAndGet(TimeUnit.SECONDS.toNanos(1));
				assertEquals(604_000L, overlay.screenStatus(target).estimatedRemainingMillis(), "draining still takes work");
				manual.drain.countDown();
				await(() -> overlay.screenStatus(target).queueState() == HydrologySnapshot.QueueState.SUSPENDED,
					"the coordinator has handed back its slot");
				if (!pause) assertTrue(TestDeadlines.await(blocking.entered, 10, TimeUnit.SECONDS));
				wall.addAndGet(TimeUnit.SECONDS.toNanos(30));
				assertEquals(-1L, overlay.screenStatus(target).estimatedRemainingMillis());
				if (pause) {
					settings.set(settings.get().withPaused(false));
					overlay.settingsChanged();
				} else {
					blocking.finish.countDown();
				}
				assertTrue(TestDeadlines.await(manual.checkpointed, 10, TimeUnit.SECONDS));
				var resumed = overlay.screenStatus(target);
				assertEquals(31_000L, resumed.elapsedMillis());
				assertEquals(604_000L, resumed.estimatedRemainingMillis(), "suspension consumed no remaining work");
				wall.addAndGet(TimeUnit.SECONDS.toNanos(1));
				assertEquals(603_000L, overlay.screenStatus(target).estimatedRemainingMillis());
				assertEquals(TimeUnit.SECONDS.toNanos(2), manual.work.activeNanos() - modelStart,
					"the next speed sample includes only the drain and the resumed second");
				manual.finish.countDown();
				await(() -> !target.computing(), "the resumed body finished");
				assertEquals(32_000L, overlay.screenStatus(target).elapsedMillis());
			} finally {
				manual.drain.countDown();
				manual.finish.countDown();
				blocking.finish.countDown();
			}
		}
	}

	@Test
	void blockingTouchesPromoteQueuedAndSuspendedManualFlightsWhilePaused() throws Exception {
		Land first = LazyFluvialOverlayTest.a(), second = LazyFluvialOverlayTest.b();
		Plan firstPlan = new Plan(first.id(), first.start, first.mask, null);
		Plan secondPlan = new Plan(second.id(), second.start, second.mask, null);
		Gate firstGate = new Gate(), secondGate = new Gate();
		secondGate.drain.countDown();
		var settings = new AtomicReference<>(LandmassWorldSettings.defaults());
		Source source = new Source((x, z) -> {
			if (x == 0 && z == 0) return owned(firstPlan);
			if (x == 64 && z == 0) return owned(secondPlan);
			return owned(null);
		}, (plan, work) -> plan.id().equals(first.id()) ? firstGate.compute(first, work) : secondGate.compute(second, work));
		Exploration exploration = Exploration.inMemory(1).withSettings(settings::get).withWorkers(7, 2, 4);
		try (var requests = Executors.newSingleThreadExecutor(); var overlay = overlay(source, exploration)) {
			try {
				Landmass firstTarget = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
				Landmass secondTarget = manualTargets(overlay, new RequestKey(1024, 0, 0)).getFirst();
				assertEquals(0, firstGate.calls.get() + secondGate.calls.get());
				overlay.offerManual(firstTarget);
				assertTrue(TestDeadlines.await(firstGate.entered, 10, TimeUnit.SECONDS));
				overlay.offerManual(secondTarget);
				var active = overlay.screenStatus(firstTarget);
				assertEquals(HydrologySnapshot.Priority.PREGENERATION, active.priority());
				assertEquals(HydrologySnapshot.Stage.SAMPLING, active.stage());
				assertEquals(400, active.progressPermille());
				assertEquals(50, active.stageProgressPermille());
				assertTrue(active.estimatedRemainingMillis() >= 600_000 && active.estimatedRemainingMillis() <= 605_000);
				assertEquals(2, active.workers());
				assertEquals(FluvialQuality.BALANCED.nodeBudget(), active.nodeBudget());
				assertTrue(active.startedAtMillis() > 0L);
				assertEquals(-1L, active.finishedAtMillis());
				assertEquals(HydrologySnapshot.QueueState.WAITING_FOR_SLOT, overlay.screenStatus(secondTarget).queueState());
				assertEquals(0, overlay.screenStatus(secondTarget).nodeBudget());

				settings.set(settings.get().withPaused(true).withQuality(FluvialQuality.DETAILED));
				overlay.settingsChanged();
				int discovered = source.discoveries.get();
				assertFalse(overlay.manualScan(new RequestKey(2048, 0, 0)).advance(1, () -> true));
				assertEquals(discovered, source.discoveries.get());
				assertEquals(HydrologySnapshot.QueueState.SUSPENDING, overlay.screenStatus(firstTarget).queueState());

				var secondTouch = requests.submit(() -> { return overlay.ownerStart(1024, 0); });
				await(() -> overlay.screenStatus(secondTarget).priority() == HydrologySnapshot.Priority.BLOCKING,
					"first touch promotes its already queued manual flight");
				assertEquals(0, secondGate.calls.get(), "the unrelated running landmass still owns the slot until drain");
				firstGate.drain.countDown();
				assertTrue(TestDeadlines.await(secondGate.entered, 10, TimeUnit.SECONDS));
				assertTrue(overlay.screenActivity().paused());
				assertEquals(1, overlay.screenActivity().suspended());
				assertEquals(1, overlay.screenActivity().queued());
				assertEquals(HydrologySnapshot.QueueState.SUSPENDED, overlay.screenStatus(firstTarget).queueState());
				assertEquals(7, overlay.screenStatus(secondTarget).workers());
				assertEquals(FluvialQuality.DETAILED.nodeBudget(), overlay.screenStatus(secondTarget).nodeBudget());
				secondGate.finish.countDown();
				assertEquals(second.start, TestDeadlines.get(secondTouch, 10, TimeUnit.SECONDS).longValue());

				var firstTouch = requests.submit(() -> { return overlay.ownerStart(0, 0); });
				assertTrue(TestDeadlines.await(firstGate.checkpointed, 10, TimeUnit.SECONDS));
				var promoted = overlay.screenStatus(firstTarget);
				assertTrue(overlay.screenActivity().paused());
				assertEquals(HydrologySnapshot.Priority.BLOCKING, promoted.priority());
				assertEquals(HydrologySnapshot.State.COMPUTING, promoted.state());
				assertEquals(7, promoted.workers());
				assertEquals(FluvialQuality.BALANCED.nodeBudget(), promoted.nodeBudget(), "the suspended body keeps its captured budget");
				assertEquals(active.startedAtMillis(), promoted.startedAtMillis());
				firstGate.finish.countDown();
				assertEquals(first.start, TestDeadlines.get(firstTouch, 10, TimeUnit.SECONDS).longValue());
				var ready = overlay.screenStatus(firstTarget);
				assertEquals(HydrologySnapshot.State.READY, ready.state());
				assertEquals(HydrologySnapshot.Stage.READY, ready.stage());
				assertEquals(-1, ready.estimatedRemainingMillis());
				assertTrue(ready.elapsedMillis() >= promoted.elapsedMillis());
				assertTrue(ready.finishedAtMillis() > 0L);
				assertEquals(1, firstGate.calls.get());
				assertEquals(1, secondGate.calls.get());
			} finally {
				firstGate.drain.countDown();
				firstGate.finish.countDown();
				secondGate.finish.countDown();
			}
		}
	}

	@Test
	void blockingWaiterOnManualFastSolveRequiresAPermanentDecision() throws Exception {
		var island = plan(1, 0);
		var entered = new CountDownLatch(1);
		var finish = new CountDownLatch(1);
		var calls = new AtomicInteger();
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			calls.incrementAndGet();
			if (!work.profile().isFast()) {
				return CanonicalLandmassSource.refusal(LandmassPreparation.adaptiveRefusal(
					new AdaptiveDrainage.Refusal(Reason.UNCERTIFIED_TERMINAL, "no outlet")));
			}
			entered.countDown();
			try {
				assertTrue(TestDeadlines.await(finish, 15, TimeUnit.SECONDS));
			} catch (InterruptedException interrupted) {
				throw new AssertionError(interrupted);
			}
			throw LandmassUnavailableException.memory("FAST admission refused", SyntheticLandmasses.NEVER_FITS_BYTES, null);
		});
		try (var requests = Executors.newSingleThreadExecutor(); var overlay = overlay(source, Exploration.inMemory(1))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			overlay.offerManual(target);
			try {
				assertTrue(TestDeadlines.await(entered, 10, TimeUnit.SECONDS));
				var blocking = requests.submit(() -> overlay.ownerStart(0, 0));
				await(() -> overlay.screenStatus(target).priority() == HydrologySnapshot.Priority.BLOCKING, "the blocking waiter joined");
				finish.countDown();
				assertEquals(LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(blocking, 10, TimeUnit.SECONDS).longValue());
				assertEquals(2, calls.get());
				assertEquals(HydrologySnapshot.State.REFUSED, overlay.screenStatus(target).state());
				assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, overlay.screenStatus(target).reason());
			} finally {
				finish.countDown();
			}
		}
	}

	@Test
	void lateBlockingWaiterRetriesFastAfterTheManualFlightDeferredItsFailure() throws Exception {
		var island = plan(1, 0);
		var classifying = new CountDownLatch(1);
		var publish = new CountDownLatch(1);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		// failureReason walks the cause chain after solve has deferred FAST, before the state changes to Failed.
		var cause = new IOException("hold failure publication") {
			@Override public Throwable getCause() {
				classifying.countDown();
				try {
					publish.await();
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
				}
				return null;
			}
		};
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			attempts.add(work.profile());
			if (!work.profile().isFast()) {
				return CanonicalLandmassSource.refusal(LandmassPreparation.adaptiveRefusal(
					new AdaptiveDrainage.Refusal(Reason.UNCERTIFIED_TERMINAL, "no outlet")));
			}
			throw LandmassUnavailableException.memory("FAST admission refused", SyntheticLandmasses.NEVER_FITS_BYTES, cause);
		});
		try (var requests = Executors.newSingleThreadExecutor(); var overlay = overlay(source, Exploration.inMemory(1))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			try {
				overlay.offerManual(target);
				assertTrue(TestDeadlines.await(classifying, 10, TimeUnit.SECONDS));
				var blocking = requests.submit(() -> overlay.ownerStart(0, 0));
				await(() -> overlay.screenStatus(target).priority() == HydrologySnapshot.Priority.BLOCKING, "blocking joined before publication");
				publish.countDown();
				assertEquals(LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(blocking, 10, TimeUnit.SECONDS).longValue());
				assertEquals(List.of(ComputationProfile.STANDARD, ComputationProfile.FAST, ComputationProfile.FAST), attempts);
				assertEquals(HydrologySnapshot.State.REFUSED, overlay.screenStatus(target).state());
				assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, overlay.screenStatus(target).reason());
			} finally {
				publish.countDown();
			}
		}
	}

	@Test
	void exactManualScanUsesOwnedRowsAndStableDistanceOrder() {
		Plan sea = plan(1, 0), nearest = plan(4, 20), tied = plan(2, 10), farther = plan(3, 1), acrossRows = plan(5, 30), regular = plan(6, 1);
		String[] blocks = new String[SIZE * SIZE];
		Arrays.fill(blocks, UNOWNED);
		boolean[] suppression = new boolean[blocks.length];
		blocks[0] = sea.id();
		suppression[0] = true;
		blocks[2] = nearest.id();
		blocks[2 * SIZE] = tied.id();
		blocks[3] = farther.id();
		blocks[SIZE - 1] = acrossRows.id();
		blocks[SIZE] = acrossRows.id();
		ExactOwnership exact = ExactOwnership.fromBlocks(SIZE, blocks, suppression);
		Source source = new Source((x, z) -> {
			if (x == 0 && z == 0) return new CellDiscovery(List.of(sea, nearest, tied, farther, acrossRows), null, exact);
			if (x == 16 && z == 0) return new CellDiscovery(List.of(regular), null, ExactOwnership.constant(SIZE, null));
			return owned(null);
		}, (plan, work) -> { throw new AssertionError("discovery cannot solve a landmass"); });
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var held = overlay.manualScan(new RequestKey(0, 0, 0));
			assertFalse(held.advance(1, () -> false));
			assertEquals(0, source.discoveries.get());
			assertTrue(held.advance(1, () -> true));
			assertTrue(held.targets().isEmpty(), "a coarse SEA suppression owner is no manual target");
			assertEquals(List.of(nearest.id()), ids(manualTargets(overlay, new RequestKey(2, 0, 0))));
			assertEquals(List.of(acrossRows.id()), ids(manualTargets(overlay, new RequestKey(0, 1, 0))));
			assertTrue(manualTargets(overlay, new RequestKey(8, 0, 1)).isEmpty(), "a run across two rows is not a rectangular envelope");
			assertEquals(List.of(acrossRows.id(), tied.id(), nearest.id(), farther.id()), ids(manualTargets(overlay, new RequestKey(0, 0, 3))));
			assertEquals(4, overlay.screenKnownLandmasses(1, 9).size());
			assertEquals(1, overlay.screenKnownLandmasses(0, 1).size());
			assertEquals(nearest.id(), overlay.screenKnownLandmass(nearest.id()).id());
			assertTrue(manualTargets(overlay, new RequestKey(257, 0, 0)).isEmpty(), "regular plans must confirm an owned sample");
			assertEquals(List.of(regular.id()), ids(manualTargets(overlay, new RequestKey(255, 0, 1))));
		}
	}

	@ParameterizedTest
	@EnumSource(Reason.class)
	void adaptiveRefusalGeneratesATileWithLegacyRiversAndSurvivesReopen(Reason reason, @TempDir Path directory) throws Exception {
		var cause = new AdaptiveDrainage.Refusal(reason, "diagnostic independent of the fallback decision");
		assertPersistentFallback(directory, LandmassPreparation.adaptiveRefusal(cause), HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED);
	}

	@Test
	void reproducibleWorldLimitDuringSolveTriesFastBeforeCommittingLegacyRivers(@TempDir Path directory) throws Exception {
		var refusal = new LandmassPreparation.Refused(FailureKind.TOO_LARGE, Scope.WORLD, "fixed solve limit", null, null, null, null);
		assertPersistentFallback(directory, refusal, HydrologySnapshot.Reason.WORLD_REFUSAL);
	}

	@ParameterizedTest
	@CsvSource({
		"FULL_MODE_TOO_LARGE, FULL_MODE_TOO_LARGE",
		"TOO_LARGE_FOR_BUDGET, OVER_NODE_BUDGET",
		"NO_COASTAL_BASIN, NO_COASTAL_BASIN",
		"LAND_EXCLUDED, WORLD_REFUSAL",
		"ISLAND_NOT_ENCLOSED, OPEN_DOMAIN",
		"OCEAN_GUARD_BAND_UNPROVED, OPEN_DOMAIN"
	})
	void sizeAndFastRefusalsKeepLegacyRiversAfterReopen(FailureKind kind, HydrologySnapshot.Reason expected,
			@TempDir Path directory) throws Exception {
		var refusal = new LandmassPreparation.Refused(kind, Scope.MACHINE_OR_SESSION, "fixed domain", null, null, null, null);
		assertPersistentFallback(directory, refusal, expected);
	}

	private static void assertPersistentFallback(Path directory, LandmassPreparation.Refused refusal,
			HydrologySnapshot.Reason expected) throws Exception {
		TestContexts.bootstrapMinecraft();
		var calls = new AtomicInteger();
		var island = plan(1, 0);
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			assertEquals(calls.incrementAndGet() == 1 ? ComputationProfile.STANDARD : ComputationProfile.FAST, work.profile());
			work.progress("NETWORK", 0.8);
			return CanonicalLandmassSource.refusal(refusal);
		});
		StoreLandmasses.createEmptyStore(directory);
		var store = LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> { });
		var point = new RequestKey(0, 0, 0);
		try (var overlay = overlay(source, Exploration.stored(store, FluvialQuality.BALANCED, 1))) {
			var preset = TestContexts.preset();
			var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), (int) StoreLandmasses.SEED,
				TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true, overlay);
			try {
				context.cache.queueAtChunk(0, 0);
				assertTrue(Float.isFinite(context.cache.provideAtChunk(0, 0).lookup(0, 0).height));
			} finally {
				context.close();
			}
			assertLegacyRivers(overlay, point, false, expected);
			var target = manualTargets(overlay, point).getFirst();
			assertEquals(HydrologySnapshot.Stage.COMMITTING, overlay.screenStatus(target).stage());
			assertManualRefusal(overlay, target, point);
			assertEquals(2, calls.get(), "both profiles refused before committing legacy rivers");
			var lookup = store.lookup(island.id());
			assertEquals(LandmassStore.State.COMMITTED, lookup.state());
			assertFalse(lookup.entry().ready());
			assertEquals(refusal.kind().name(), lookup.entry().refusalKind());
			assertEquals(refusal.message(), lookup.entry().refusalDetail());
		}

		var reopened = LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> { });
		var next = new Source((x, z) -> owned(island), (plan, work) -> {
			throw new AssertionError("The committed refusal must be recalled without another solve");
		});
		try (var overlay = overlay(next, Exploration.stored(reopened, FluvialQuality.DRAFT, 1))) {
			assertLegacyRivers(overlay, point, true, expected);
			assertEquals(FluvialQuality.BALANCED.nodeBudget(), overlay.status().landmasses().getFirst().nodeBudget());
		}
	}

	private static void assertLegacyRivers(LazyFluvialOverlay overlay, RequestKey point, boolean recalled, HydrologySnapshot.Reason expected) {
		assertFalse(overlay.intersects(0, 0, 15, 15));
		assertFalse(overlay.owns(0, 0));
		assertFalse(overlay.suppressesLegacyRivers(LazyFluvialOverlayTest.cell(70), 0, 0));
		try (var lease = overlay.prepareArrival(0, 0, 15, 15)) {
			assertEquals(LazyFluvialOverlay.NO_OWNER, overlay.ownerStart(0, 0));
		}
		var target = manualTargets(overlay, point).getFirst();
		assertEquals(recalled, target.kept().recalled());
		var row = overlay.screenStatus(target);
		assertEquals(HydrologySnapshot.State.REFUSED, row.state());
		assertEquals(expected, row.reason());
		assertEquals(ExplorationStatus.State.LEGACY_RIVERS, overlay.status().landmasses().getFirst().state());
	}

	@Test
	void backgroundMemoryRetryRunsFromTicksWithoutAnotherRequest() throws InterruptedException {
		var land = LazyFluvialOverlayTest.a();
		var island = new Plan(land.id(), land.start, land.mask, null);
		var attempts = new AtomicInteger();
		var ordinals = new CopyOnWriteArrayList<Integer>();
		var wall = new AtomicLong();
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			ordinals.add(work.attemptNumber());
			if (attempts.incrementAndGet() < 3) throw LandmassUnavailableException.memory("busy", 4096L, null);
			return land.computed();
		});
		try (var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL,
				SyntheticLandmasses.UNITS, Exploration.inMemory(1), 16, 16, wall::get)) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			overlay.request(0, 0, 0, 0, LandmassPriority.START_AHEAD);
			for (int retry = 1; retry <= 2; retry++) {
				int count = retry;
				await(() -> attempts.get() == count && !target.computing(), "temporary memory refusal");
				wall.addAndGet(LazyFluvialOverlay.BACKGROUND_RETRY_NANOS << (retry - 1));
				overlay.completedIdleTick(20L * retry, System.nanoTime(), 8_000_000L, 50_000_000L, 1);
			}
			await(() -> target.kept() != null, "automatic memory retry");
			assertEquals(3, attempts.get());
			assertEquals(List.of(1, 2, 3), ordinals);
			assertEquals(HydrologySnapshot.State.READY, overlay.screenStatus(target).state());
		}
	}

	@Test
	void withdrawingARunningManualRetryLetsItReachItsOwnRefusalWithoutStartingQuick() throws Exception {
		var island = plan(1, 0);
		var wall = new AtomicLong();
		var attempts = new AtomicInteger();
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var running = new AtomicReference<LandmassSource.Work>();
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			if (attempts.incrementAndGet() == 3) {
				running.set(work);
				entered.countDown();
				try {
					assertTrue(TestDeadlines.await(release, 10, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					throw new AssertionError(interrupted);
				}
				work.checkpoint(true);
			}
			throw LandmassUnavailableException.memory("busy", SyntheticLandmasses.NEVER_FITS_BYTES, null);
		});
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var key = new RequestKey(0, 0, 0);
			var target = manualTargets(overlay, key).getFirst();
			var manual = manualRequest(overlay, target, wall);
			manual.enqueue(key, ignored -> {});
			manual.tick(false, () -> true);
			await(() -> !target.computing(), "first refusal");
			manual.tick(false, () -> true);
			wall.set(TimeUnit.SECONDS.toNanos(30));
			manual.tick(false, () -> true);
			try {
				assertTrue(TestDeadlines.await(entered, 10, TimeUnit.SECONDS));
				assertEquals(1, manual.cancel(key).affected());
				assertFalse(running.get().cancelled());
			} finally {
				release.countDown();
			}
			await(() -> !target.computing(), "withdrawn retry reached its memory refusal");
			assertEquals(3, attempts.get());
			assertNull(target.kept());
		}
	}

	private static ManualPregenerationController manualRequest(LazyFluvialOverlay overlay, Landmass target, AtomicLong wall) {
		return new ManualPregenerationController(new ManualStore(), ignored -> new ManualPregenerationController.Scan() {
			@Override public boolean advance(int cells, BooleanSupplier proceed) { return true; }
			@Override public List<ManualPregenerationController.Target> targets() {
				return List.of(new ManualPregenerationController.Target(() -> overlay.screenStatus(target),
					() -> overlay.offerManual(target), () -> overlay.withdrawManual(target)));
			}
		}, wall::get);
	}

	@Test
	void withdrawalKeepsTheRunningResultAndDropsTheQueuedLandmass() throws Exception {
		Land first = LazyFluvialOverlayTest.a(), second = LazyFluvialOverlayTest.b();
		var running = new Plan(first.id(), first.start, first.mask, null);
		var queued = new Plan(second.id(), second.start, second.mask, null);
		var gate = new Gate();
		var source = new Source((x, z) -> owned(x == 0 ? running : queued), (plan, work) -> {
			assertEquals(first.id(), plan.id(), "the withdrawn queue entry must not run");
			return gate.compute(first, work);
		});
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var key = new RequestKey(0, 0, 0);
			var target = manualTargets(overlay, key).getFirst();
			var waitingKey = new RequestKey(1024, 0, 0);
			var waiting = manualTargets(overlay, waitingKey).getFirst();
			var manual = manualRequest(overlay, target, new AtomicLong());
			var secondRequest = manualRequest(overlay, waiting, new AtomicLong());
			try {
				manual.enqueue(key, ignored -> {});
				manual.tick(false, () -> true);
				assertTrue(TestDeadlines.await(gate.entered, 10, TimeUnit.SECONDS));
				secondRequest.enqueue(waitingKey, ignored -> {});
				secondRequest.tick(false, () -> true);
				assertEquals(HydrologySnapshot.QueueState.WAITING_FOR_SLOT, overlay.screenStatus(waiting).queueState());
				assertEquals(0, secondRequest.cancel(waitingKey).affected());
				assertEquals(1, manual.cancel(key).affected());
				assertEquals(0, manual.pending().count());
				assertFalse(gate.work.cancelled());
			} finally {
				gate.drain.countDown();
				gate.finish.countDown();
			}
			await(() -> target.kept() != null, "the withdrawn running landmass was stored");
			assertEquals(HydrologySnapshot.State.READY, overlay.screenStatus(target).state());
			assertEquals(HydrologySnapshot.State.UNCOMPUTED, overlay.screenStatus(waiting).state());
			assertEquals(first.start, overlay.ownerStart(0, 0));
			assertEquals(1, gate.calls.get());
		}
	}

	@Test
	void backgroundFailureLeavesTheFirstManualAttemptAndAllThreeRetriesAvailable() throws InterruptedException {
		var land = LazyFluvialOverlayTest.a();
		var island = new Plan(land.id(), land.start, land.mask, null);
		var attempts = new AtomicInteger();
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			if (!work.profile().isFast() && attempts.incrementAndGet() == 5) return land.computed();
			throw LandmassUnavailableException.memory("heap unavailable", SyntheticLandmasses.NEVER_FITS_BYTES, null);
		});
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var key = new RequestKey(0, 0, 0);
			var target = manualTargets(overlay, key).getFirst();
			overlay.request(0, 0, 0, 0, LandmassPriority.PREGENERATION);
			await(() -> overlay.pendingRequests() == 0 && !target.computing(), "background failure");
			assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, overlay.screenStatus(target).state());
			var now = new AtomicLong();
			var offers = new ArrayList<Long>();
			var store = new ManualStore();
			var manual = new ManualPregenerationController(store, ignored -> new ManualPregenerationController.Scan() {
				@Override public boolean advance(int cells, BooleanSupplier proceed) { return true; }
				@Override public List<ManualPregenerationController.Target> targets() {
					return List.of(new ManualPregenerationController.Target(() -> overlay.screenStatus(target), () -> {
						offers.add(TimeUnit.NANOSECONDS.toSeconds(now.get()));
						overlay.offerManual(target);
					}));
				}
			}, now::get);
			var replies = new ArrayList<ManualPregenerationController.Outcome>();
			manual.enqueue(key, replies::add);
			for (long second : List.of(0L, 30L, 90L, 210L)) {
				int previous = offers.size();
				if (second != 0) {
					now.set(TimeUnit.SECONDS.toNanos(second) - 1);
					manual.tick(false, () -> true);
					assertEquals(previous, offers.size());
				}
				now.set(TimeUnit.SECONDS.toNanos(second));
				manual.tick(false, () -> true);
				assertEquals(previous + 1, offers.size(), "manual offer at " + second + " seconds");
				await(() -> !target.computing(), "manual attempt finished");
				manual.tick(false, () -> true);
			}
			assertEquals(List.of(0L, 30L, 90L, 210L), offers);
			assertEquals(List.of(new ManualPregenerationController.Outcome(Result.RETRY_PENDING, key, 0),
				new ManualPregenerationController.Outcome(Result.APPLIED, key, 1)), replies);
			assertEquals(0, manual.pending().count());
			assertTrue(store.saved.requests().isEmpty());
		}
	}

	private static final class ManualStore implements ManualPregenerationController.Store {
		PregenerationRequests saved = PregenerationRequests.NONE;
		@Override public PregenerationRequests load() { return this.saved; }
		@Override public void save(PregenerationRequests requests) { this.saved = requests; }
	}

	private static void assertManualRefusal(LazyFluvialOverlay overlay, Landmass target, RequestKey key) {
		var store = new ManualStore();
		var manual = new ManualPregenerationController(store, ignored -> new ManualPregenerationController.Scan() {
			@Override public boolean advance(int cells, BooleanSupplier proceed) { return true; }
			@Override public List<ManualPregenerationController.Target> targets() {
				return List.of(new ManualPregenerationController.Target(() -> overlay.screenStatus(target), () -> overlay.offerManual(target)));
			}
		}, System::nanoTime);
		var response = new AtomicReference<Result>();
		manual.enqueue(key, outcome -> response.set(outcome.code()));
		manual.tick(false, () -> true);
		assertEquals(Result.UNAVAILABLE, response.get());
		assertEquals(0, manual.pending().count());
		assertTrue(store.saved.requests().isEmpty());
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"native adaptive arc backing append failed: disk full",
		"native adaptive arc backing read failed: invalid adaptive arc record at edge 0",
		"native adaptive arc backing close failed: disk error",
		"adaptive arc backing is unavailable"
	})
	void crossingStorageFailureRemainsRetryable(String detail) throws InterruptedException {
		var calls = new AtomicInteger();
		var island = plan(1, 0);
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			calls.incrementAndGet();
			var failure = new AdaptiveDrainage.Refusal(Reason.UNCERTIFIED_CROSSING, detail);
			failure.initCause(new IOException(detail));
			return CanonicalLandmassSource.refusal(LandmassPreparation.adaptiveRefusal(failure));
		});
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			overlay.request(0, 0, 0, 0, LandmassPriority.ARRIVAL);
			await(() -> overlay.pendingRequests() == 0 && !target.computing(), "arrival preheating reports a storage failure");
			assertEquals(HydrologySnapshot.Reason.IO_ERROR, overlay.screenStatus(target).reason());
			assertEquals(1, calls.get());
			assertEquals(LazyFluvialOverlay.NO_OWNER, overlay.ownerStart(0, 0));
			assertEquals(3, calls.get(), "blocking demand retries full mode before trying FAST once");
			assertEquals(HydrologySnapshot.State.REFUSED, overlay.screenStatus(target).state());
		}
	}

	@Test
	void forecastOnlyArrivalFailureKeepsRivers() {
		var land = LazyFluvialOverlayTest.a();
		var island = new Plan(land.id(), land.start, land.mask, null);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var forecast = raccoonman.reterraforged.world.worldgen.hydrology.preparation.StoreHeapRefusalTest.forecastOnly();
		// A forecast counts what the heap holds at the moment and decides nothing. The need of the refused step under it does.
		forecast.initCause(LandmassUnavailableException.memory("lattice", SyntheticLandmasses.NEVER_FITS_BYTES, null));
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			attempts.add(work.profile());
			throw new LandmassUnavailableException("preview", forecast);
		});
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			overlay.prepareArrival(0, 0, 0, 0).close();
			assertEquals(List.of(ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
			assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, overlay.screenStatus(target).reason());
			assertEquals(HydrologySnapshot.State.REFUSED, overlay.screenStatus(target).state());
		}
	}

	private enum MemoryDemand { PREFETCH, IDLE, ARRIVAL, MANUAL, BLOCKING }

	@ParameterizedTest
	@EnumSource(MemoryDemand.class)
	void memoryRefusalRespectsDemand(MemoryDemand demand) throws InterruptedException {
		var land = LazyFluvialOverlayTest.a();
		var island = new Plan(land.id(), land.start, land.mask, null);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var available = new AtomicBoolean();
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			attempts.add(work.profile());
			if (available.get()) return land.computed();
			long required = SyntheticLandmasses.NEVER_FITS_BYTES + (work.profile().isFast() ? 2048L : 4096L);
			var account = HeapReservations.shared();
			var shortage = account.refusal(0, required, 0L, account.snapshot());
			if (work.profile().isFast()) throw new IllegalStateException("worker rejected allocation", shortage);
			throw shortage;
		});
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			switch (demand) {
				case PREFETCH -> overlay.request(0, 0, 0, 0, LandmassPriority.START_AHEAD);
				case IDLE -> {
					long now = System.nanoTime();
					int ticks = IdleGenerationGate.REQUIRED_TICKS;
					for (int tick = 1; tick <= ticks; tick++) {
						overlay.completedIdleTick(tick, now - (ticks - tick) * 20_000_000L, 8_000_000L, 50_000_000L, 1);
					}
					assertTrue(overlay.idleLookupDecision().eligible());
					overlay.request(0, 0, 0, 0, LandmassPriority.IDLE);
				}
				case MANUAL -> overlay.offerManual(target);
				case ARRIVAL -> overlay.prepareArrival(0, 0, 0, 0).close();
				case BLOCKING -> assertEquals(LazyFluvialOverlay.NO_OWNER, overlay.ownerStart(0, 0));
			}
			await(() -> overlay.pendingRequests() == 0 && !target.computing(), "memory refusal published");
			boolean speculative = demand == MemoryDemand.PREFETCH || demand == MemoryDemand.IDLE;
			assertEquals(speculative ? List.of(ComputationProfile.STANDARD) : List.of(ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
			var status = overlay.screenStatus(target);
			assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, status.reason());
			available.set(true);
			if (demand == MemoryDemand.BLOCKING || demand == MemoryDemand.ARRIVAL) {
				assertEquals(HydrologySnapshot.State.REFUSED, status.state());
				assertEquals("NOT_ENOUGH_MEMORY", target.refusal().kind());
				assertEquals(LazyFluvialOverlay.NO_OWNER, overlay.ownerStart(0, 0));
				assertEquals(2, attempts.size(), "the terrain decision is final");
			} else {
				assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, status.state());
				assertNull(target.kept());
				assertEquals(land.start, overlay.ownerStart(0, 0));
				assertEquals(speculative ? 2 : 3, attempts.size());
				assertEquals(ComputationProfile.STANDARD, attempts.getLast(), "a session shortage cannot pin FAST");
			}
		}
	}

	@Test
	void aReaderOutlivingEvictionKeepsItsArraysCharged() {
		var first = plan(1, 0);
		var second = plan(2, 1);
		var source = new Source((x, z) -> owned(x == 0 ? first : second), (plan, work) -> LazyFluvialOverlayTest.a().computed());
		var keeper = new LandmassKeeper() {
			@Override public boolean canRecallEvicted() { return true; }
			@Override public Kept recall(Plan plan) { return null; }
			@Override public Kept keep(Plan plan, int budget, LandmassSource.Computed computed, int workers) throws IOException, Conflict {
				return LandmassKeeper.inMemory().keep(plan, budget, computed, workers);
			}
			@Override public Kept refuse(Plan plan, int budget, Refused refusal) { throw new AssertionError(refusal); }
		};
		try (var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL,
				SyntheticLandmasses.UNITS, Exploration.inMemory(1).withKeeper(keeper), 1, 1)) {
			overlay.ownerStart(0, 0);
			var reader = overlay.screenKnownLandmass(first.id()).island();
			long bytes = overlay.readerMemory().residentBytes();
			assertTrue(bytes > 0);
			overlay.ownerStart(SIZE, 0);
			overlay.release();
			assertEquals(1, overlay.landmasses().size());
			assertEquals(bytes, overlay.readerMemory().residentBytes());
			assertEquals(bytes, overlay.readerMemory().retiredBytes());
			java.lang.ref.Reference.reachabilityFence(reader);
		}
	}

	@Test
	void readbackMustFitBeforeCommittingAnIsland(@TempDir Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(directory);
		var store = LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> {});
		var island = plan(1, 0);
		var land = KeeperPublicationTest.island(32);
		long required = KeeperPublicationTest.batchBytes(32);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			attempts.add(work.profile());
			return land;
		});
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		// The maximum heap itself is one byte short of the readback.
		source.reservations = CanonicalWorldFixture.reservations(collector, required - 1, () -> required - 1);
		var keeper = new StoredLandmassKeeper(store, 1, collector, () -> required - 1);
		try (var overlay = overlay(source, Exploration.inMemory(1).withKeeper(keeper))) {
			overlay.prepareArrival(0, 0, 0, 0).close();
			assertEquals(List.of(ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
			assertEquals(0, keeper.committed());
			assertEquals(1, keeper.refused());
			assertEquals("NOT_ENOUGH_MEMORY", store.lookup(island.id()).entry().refusalKind());
		}
	}

	/** The heap is one byte short of the opening, for the moment or by its maximum. */
	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void anIslandThatIsStoredButNotOpenedIsReadLikeAnyStoredOne(boolean roomComes, @TempDir Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(directory);
		var store = LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> {});
		var island = plan(1, 0);
		var land = KeeperPublicationTest.islandWithRuns();
		long opening = StoredLandmassKeeper.openingBytes(land, StoredFormFiles.RowsRoom.NONE);
		long maxHeap = roomComes ? 10 * opening : opening, reserve = Math.ceilDiv(maxHeap, 5);
		var heap = new PlayHeap(maxHeap);
		if (roomComes) heap.freeBytes.set(reserve + opening);
		assertTrue(StoredLandmassKeeper.publicationBytes(land, false) < heap.freeBytes.get() - reserve, "it can be written and checked");
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			attempts.add(work.profile());
			return land;
		});
		source.reservations = heap.account;
		var keeper = new StoredLandmassKeeper(store, 1, heap.collector, heap.freeBytes::get);
		var messages = new CopyOnWriteArrayList<String>();
		var outcomes = new CopyOnWriteArrayList<String>();
		var appender = new AbstractAppender("StoredButNotOpenedCapture", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				String text = event.getMessage().getFormattedMessage();
				if (text.contains("It is stored, but there is no memory to open it")) messages.add(text);
				if (text.contains("endGrantedBytes=")) outcomes.add(text);
			}
		};
		var logger = (Logger) LogManager.getLogger("ReTerraForged");
		Level level = logger.getLevel();
		appender.start();
		logger.addAppender(appender);
		logger.setLevel(Level.INFO);
		try (var players = Executors.newSingleThreadExecutor(); var overlay = overlay(source, Exploration.inMemory(1).withKeeper(keeper))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			var chunk = players.submit(() -> overlay.ownerStart(0, 0));
			if (roomComes) {
				await(() -> overlay.screenStatus(target).queueState() == HydrologySnapshot.QueueState.WAITING_FOR_MEMORY, "the chunk waits for the opening");
				assertFalse(chunk.isDone());
				assertEquals(1, keeper.committed());
				assertEquals(0, keeper.opened());
				assertTrue(store.lookup(island.id()).entry().ready());
				heap.freeBytes.incrementAndGet();
			}
			assertEquals(target.start(), TestDeadlines.get(chunk, 30, TimeUnit.SECONDS).longValue());
			assertEquals(ComputationProfile.STANDARD, target.kept().profile());
			assertEquals(land.storedFormHash().value(), target.kept().storedFormHash());
			assertEquals(List.of(ComputationProfile.STANDARD), attempts, "solved once");
			assertEquals(1, keeper.committed());
			assertEquals(1, keeper.opened());
			assertEquals(0, keeper.refused());
			assertEquals(0, heap.account.live());
		} finally {
			logger.removeAppender(appender);
			logger.setLevel(level);
			appender.stop();
		}
		assertEquals(1, messages.size(), messages::toString);
		assertTrue(messages.getFirst().contains("requiredBytes=" + (opening + 1)), messages::toString);
		assertEquals(1, outcomes.size(), outcomes::toString);
		assertTrue(outcomes.getFirst().contains("stored, not opened"), outcomes::toString);
	}

	@Test
	void publicationMemoryRefusalDoesNotReconsiderTheSolvedProfile() {
		var land = LazyFluvialOverlayTest.a();
		var island = new Plan(land.id(), land.start, land.mask, null);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var source = new Source((x, z) -> owned(island), (plan, work) -> {
			attempts.add(work.profile());
			return land.computed();
		});
		var shortage = LandmassUnavailableException.memory("Committed reader cannot fit", 8192L, null);
		var publication = new IOException("Could not reopen the committed entry", shortage);
		var committed = new AtomicReference<LandmassKeeper.Kept>();
		var keeper = new LandmassKeeper() {
			@Override public Kept recall(Plan plan) { return committed.get(); }

			@Override
			public Kept keep(Plan plan, int budget, LandmassSource.Computed computed, int workers) throws IOException, Conflict {
				committed.set(LandmassKeeper.inMemory().keep(plan, budget, computed, workers));
				throw publication;
			}

			@Override public Kept refuse(Plan plan, int budget, Refused refusal) {
				throw new AssertionError("A publication failure cannot change the solved terrain");
			}
		};
		try (var overlay = overlay(source, Exploration.inMemory(1).withKeeper(keeper))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			var failure = assertThrows(LandmassUnavailableException.class, () -> overlay.ownerStart(0, 0));
			assertTrue(failure.memoryRefusal());
			assertEquals(8192L, failure.requiredHeapBytes());
			assertSame(publication, failure.getCause());
			var status = overlay.screenStatus(target);
			assertEquals(HydrologySnapshot.Stage.COMMITTING, status.stage());
			assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, status.state());
			assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, status.reason());
			assertNull(target.kept());
			assertEquals(land.start, overlay.ownerStart(0, 0));
			assertSame(committed.get(), target.kept());
			assertEquals(List.of(ComputationProfile.STANDARD), attempts);
		}
	}

	@Test
	void backgroundHeapRefusalCoolsDownAndRetriesWithoutDowngrading() throws InterruptedException {
		Plan targetPlan = plan(1, 0);
		var tries = new AtomicInteger();
		Source source = new Source((x, z) -> owned(targetPlan), (plan, work) -> {
			assertEquals(ComputationProfile.STANDARD, work.profile());
			if (tries.incrementAndGet() == 1) {
				work.progress("SAMPLING", 0.25);
				var memory = new LandmassPreparation.MemoryRequirement(new LandmassPreparation.Budget(work.nodeBudget()), 4096L, 0L);
				return CanonicalLandmassSource.refusal(new LandmassPreparation.Refused(
					FailureKind.NOT_ENOUGH_MEMORY, Scope.MACHINE_OR_SESSION,
					"The mock heap cannot fit this attempt", null, memory, null, null));
			}
			return new Refused("TOO_LARGE_FOR_BUDGET", "The mock lattice cannot fit");
		});
		try (var overlay = overlay(source, Exploration.inMemory(1))) {
			var target = manualTargets(overlay, new RequestKey(0, 0, 0)).getFirst();
			overlay.request(0, 0, 0, 0, LandmassPriority.PREGENERATION);
			await(() -> overlay.pendingRequests() == 0 && !target.computing(), "the failed background attempt releases the flight");
			var failed = overlay.screenStatus(target);
			overlay.request(0, 0, 0, 0, LandmassPriority.PREGENERATION);
			await(() -> overlay.pendingRequests() == 0, "the locator processed the second request");
			assertFalse(target.computing(), "the normal background cooldown still applies");
			assertEquals(1, tries.get());
			assertNull(target.kept());
			assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, failed.state());
			assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, failed.reason());
			assertEquals(HydrologySnapshot.Stage.SAMPLING, failed.stage());
			assertEquals(250, failed.progressPermille());
			assertTrue(failed.finishedAtMillis() > 0L);
			assertEquals(ExplorationStatus.State.TO_COME, overlay.status().landmasses().getFirst().state());
			assertEquals(LazyFluvialOverlay.NO_OWNER, overlay.ownerStart(0, 0));
			var refused = overlay.screenStatus(target);
			assertEquals(HydrologySnapshot.State.REFUSED, refused.state());
			assertEquals(HydrologySnapshot.Reason.OVER_NODE_BUDGET, refused.reason());
			assertEquals(2, tries.get(), "the next blocking touch can try again immediately");
		}
	}

	private static List<String> ids(List<Landmass> landmasses) {
		return landmasses.stream().map(Landmass::id).toList();
	}

	private static List<Landmass> manualTargets(LazyFluvialOverlay overlay, RequestKey key) {
		var scan = overlay.manualScan(key);
		while (!scan.advance(2, () -> true)) {
			// Deliberately advance a bounded slice at a time.
		}
		return scan.targets();
	}

	private static Plan plan(int id, int gx) {
		long pack = CoarseMask.pack(gx, 0);
		return new Plan(String.format("%032x", id), pack, CoarseMask.of(new long[] {pack}), null);
	}

	private static CellDiscovery owned(Plan plan) {
		return new CellDiscovery(plan == null ? List.of() : List.of(plan), null, ExactOwnership.constant(SIZE, plan == null ? UNOWNED : plan.id()));
	}

	private static LazyFluvialOverlay overlay(Source source, Exploration exploration) {
		return new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LocalSeaRules.PROVISIONAL, SyntheticLandmasses.UNITS, exploration);
	}

	private static final class Gate {
		final CountDownLatch entered = new CountDownLatch(1), drain = new CountDownLatch(1), checkpointed = new CountDownLatch(1),
			finish = new CountDownLatch(1);
		final AtomicInteger calls = new AtomicInteger();
		Work work;

		Outcome compute(Land land, Work work) {
			this.work = work;
			this.calls.incrementAndGet();
			work.progress(new FluvialPreparationProgress(1, 1, FluvialPreparationProgress.Stage.SAMPLING,
				0.05, 0.4, 1000, 605_000, 600_000));
			this.entered.countDown();
			try {
				assertTrue(TestDeadlines.await(this.drain, 15, TimeUnit.SECONDS));
				work.checkpoint(true);
				this.checkpointed.countDown();
				assertTrue(TestDeadlines.await(this.finish, 15, TimeUnit.SECONDS));
				return land.computed();
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				throw new LandmassUnavailableException("Fake computation was interrupted", interrupted);
			}
		}
	}

	private static final class Source implements LandmassSource {
		final AtomicInteger discoveries = new AtomicInteger();
		private final BiFunction<Integer, Integer, CellDiscovery> cells;
		private final BiFunction<Plan, Work, Outcome> computation;
		HeapReservations reservations = HeapReservations.shared();

		Source(BiFunction<Integer, Integer, CellDiscovery> cells, BiFunction<Plan, Work, Outcome> computation) {
			this.cells = cells;
			this.computation = computation;
		}

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return SIZE; }
		@Override public boolean supportsInPlaceSuspension() { return true; }
		@Override public HeapReservations reservations() { return this.reservations; }
		@Override public List<Plan> locate(int gx, int gz) { throw new AssertionError("Exact scan uses cell discovery"); }

		@Override
		public CellDiscovery discoverCell(int x, int z, int reach) {
			this.discoveries.incrementAndGet();
			return this.cells.apply(x, z);
		}

		@Override
		public Outcome compute(Plan plan, Work work) {
			return this.computation.apply(plan, work);
		}
	}
}
