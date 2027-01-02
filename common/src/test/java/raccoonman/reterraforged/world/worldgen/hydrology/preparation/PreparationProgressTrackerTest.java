package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.ETA_ESTIMATING;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CancellationException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.MemoryDecision;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeEvolutionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

@NativeEvolutionFixture
class PreparationProgressTrackerTest {
	private static FullModePreparationEstimate.Schedule owner() {
		var work = new FullModePreparationEstimate.Workload(new PreparationLattice(-2304, -5376, 12, 3265, 2897, true),
			OptionalLong.of(11_039), 256, OptionalLong.empty());
		return FullModePreparationEstimate.schedule(work, 30, RunoffProfile.CLIMATE_REDISTRIBUTED_V1, 16, FluvialQuality.BALANCED);
	}

	@Test
	void memoryDecisionSurvivesCanonicalRelayCheckpointsAndPublicationUntilTheNextIsland() {
		var plan = fixedSeconds(2072);
		var lattice = plan.estimate().workload().lattice();
		var editor = new Probe(16);
		editor.plan(lattice, lattice);
		editor.tracker.fullMode(List.of(plan, plan), 0);
		var island = new PreparationProgressTracker(editor.tracker::relay, 1, editor.clock::get);
		island.planned(List.of(lattice));
		island.island(0, lattice);
		island.update(Stage.CONDITIONING, 0.35);
		var before = editor.last();
		assertEquals(MemoryDecision.UNKNOWN, before.memoryDecision());
		assertTrue(before.suffixMillis() > 0);
		int events = editor.events.size();
		island.memoryDecision(MemoryDecision.ON_DEMAND);
		assertEquals(events + 1, editor.events.size(), "publish at the graph decision without waiting for a stage change");
		assertEquals(before.withMemoryDecision(MemoryDecision.ON_DEMAND), editor.last());
		assertEquals(MemoryDecision.ON_DEMAND, editor.last().memoryDecision());
		island.memoryDecision(MemoryDecision.ON_DEMAND);
		assertEquals(events + 1, editor.events.size());
		editor.clock.addAndGet(1_000_000_000L);
		assertTrue(island.checkpoint());
		assertEquals(MemoryDecision.ON_DEMAND, editor.last().memoryDecision());
		island.update(Stage.EVOLUTION, 0.5);
		island.update(Stage.RECALCULATING, 0);
		editor.clock.addAndGet(1_000_000_000L);
		assertTrue(editor.tracker.checkpoint());
		assertEquals(Stage.RECALCULATING, editor.last().stage());
		assertEquals(MemoryDecision.ON_DEMAND, editor.last().memoryDecision());
		editor.step(Stage.SERIALIZING, 1, 1);
		editor.step(Stage.VERIFYING, 1, 1);
		assertEquals(MemoryDecision.ON_DEMAND, editor.last().memoryDecision());

		editor.tracker.finishIsland();
		editor.tracker.island(1, lattice);
		editor.step(Stage.SAMPLING, 0, 1);
		assertEquals(MemoryDecision.UNKNOWN, editor.last().memoryDecision());
		island.island(0, lattice);
		island.update(Stage.CONDITIONING, 0.8);
		assertEquals(MemoryDecision.UNKNOWN, editor.last().memoryDecision());
		island.memoryDecision(MemoryDecision.ON_DEMAND);
		island.memoryDecision(MemoryDecision.GUARANTEED);
		int upgraded = editor.events.size();
		island.memoryDecision(MemoryDecision.ON_DEMAND);
		assertEquals(upgraded, editor.events.size());
		editor.tracker.relay(editor.last().withMemoryDecision(MemoryDecision.ON_DEMAND));
		assertEquals(2, editor.last().islandIndex(), "the local solver reports island 1 for each invocation");
		assertEquals(MemoryDecision.GUARANTEED, editor.last().memoryDecision());
		editor.step(Stage.MANIFEST, 1, 1);
		editor.step(Stage.READY, 1, 1);
		assertEquals(MemoryDecision.GUARANTEED, editor.last().memoryDecision());
	}

	@Test
	void legacyProgressDefaultsToUnknownAndAFirstDecisionMayPrecedeTheStage() {
		var old = new FluvialPreparationProgress(1, 1, Stage.CONDITIONING, 0.4, 0.2, 200, 800);
		var timed = new FluvialPreparationProgress(1, 2, Stage.CONDITIONING, 0.4, 0.2, 200, 800, 600);
		assertEquals(MemoryDecision.UNKNOWN, old.memoryDecision());
		assertEquals(MemoryDecision.UNKNOWN, timed.memoryDecision());
		assertEquals(timed, timed.withMemoryDecision(MemoryDecision.ON_DEMAND).withMemoryDecision(MemoryDecision.UNKNOWN));
		assertThrows(IllegalArgumentException.class, () -> timed.withMemoryDecision(null));
		var probe = new Probe(1);
		probe.tracker.memoryDecision(MemoryDecision.GUARANTEED);
		assertTrue(probe.events.isEmpty());
		probe.step(Stage.CONDITIONING, 0, 1);
		assertEquals(MemoryDecision.GUARANTEED, probe.last().memoryDecision());
	}

	@Test
	void fullModeKeepsLaterPhasesAndLearnsEpochSpeedEvenAfterTheFirstDeadline() {
		var plan = owner();
		var probe = new Probe(16);
		probe.plan(plan.estimate().workload().lattice());
		probe.tracker.fullMode(List.of(plan), 0);
		probe.step(Stage.LATTICE, 1, 8_000);
		assertEquals(Math.round(plan.estimate().wallSeconds().unmeasuredSeconds() * 1000) - 8_000, probe.last().estimatedRemainingMillis());
		probe.step(Stage.SAMPLING, 1, 21_000);
		assertTrue(probe.last().estimatedRemainingMillis() > 1_800_000);
		probe.step(Stage.CONDITIONING, 0.35, 150_000);
		probe.step(Stage.CONDITIONING, 0.80, 280_000);
		assertTrue(probe.last().estimatedRemainingMillis() > 1_700_000);
		probe.step(Stage.EVOLUTION, 0, 40_000);
		double each = PreparationProgressTracker.islandErosionFraction() / 30;
		probe.step(Stage.EVOLUTION, each, 23_000);
		long early = probe.last().estimatedRemainingMillis();
		probe.step(Stage.EVOLUTION, 2 * each, 100_000);
		assertTrue(probe.last().estimatedRemainingMillis() > early, "a slower commit revises the deadline");
		probe.step(Stage.EVOLUTION, 30 * each, 1_600_000);
		assertTrue(probe.last().estimatedRemainingMillis() >= plan.publication() * 1000);
		probe.step(Stage.STORED_FORM, 0, 4_000);
		probe.step(Stage.STORED_FORM, 0.75, 150_000);
		assertTrue(probe.last().estimatedRemainingMillis() > 800_000, "the survey has not finished");
		probe.clock.addAndGet(1_500_000_000_000L);
		assertTrue(probe.tracker.checkpoint());
		assertTrue(probe.last().estimatedRemainingMillis() > 0);
		probe.step(Stage.READY, 1, 1);
		assertEquals(0, probe.last().estimatedRemainingMillis());
	}

	@Test
	void remainingCoversLaterIslandsOnlyWhenTheTimeBudgetAllowsDispatch() {
		var first = owner();
		double initial = first.estimate().wallSeconds().unmeasuredSeconds();
		for (int budget : new int[] {0, 60}) {
			var model = new FullModeProgress(List.of(first, first), budget);
			model.update(Stage.LATTICE, 1, 0);
			assertEquals(Math.round(initial * (budget == 0 ? 2000 : 1000)), model.remaining(0));
			model.island(1, 5_000);
			model.update(Stage.SAMPLING, 0, 5_000);
			assertEquals(Math.round(initial * 1000), model.remaining(5_000));
		}
	}

	@Test
	void timedDispatchReconsidersTheNextIslandAndReservesRoomForIt() {
		var first = fixedSeconds(2072);
		var second = fixedSeconds(1800);
		var probe = new Probe(16);
		var lattice = first.estimate().workload().lattice();
		probe.plan(lattice, lattice);
		probe.tracker.fullMode(List.of(first, second), 1800);
		probe.step(Stage.LATTICE, 1, 0);
		assertEquals(1, probe.last().islandCount());
		assertEquals(2_072_000, probe.last().estimatedRemainingMillis());
		probe.step(Stage.STORED_FORM, 0.75, 1_500_000);
		assertTrue(probe.last().totalProgress() < 0.55);
		probe.step(Stage.VERIFYING, 0, 190_000);
		assertEquals(2, probe.last().islandCount(), "the faster solve makes another start possible");
		assertEquals(1_800_000, probe.last().suffixMillis());
		probe.step(Stage.VERIFYING, 1, 10_000);
		var verified = probe.last();
		assertEquals(1_800_000, verified.estimatedRemainingMillis());
		assertTrue(verified.totalProgress() < 0.55);
		probe.tracker.finishIsland();
		probe.tracker.island(1, lattice);
		probe.step(Stage.CONDITIONING, 0.5, 60_000);
		assertTrue(probe.last().totalProgress() > verified.totalProgress());
		assertEquals(2, probe.last().islandIndex());
		probe.step(Stage.VERIFYING, 1, 1_740_000);
		assertEquals(0.98, probe.last().totalProgress());
	}

	@Test
	void elapsedOnlyCheckRemovesUnstartedWorkAtTheBudgetBoundary() {
		var first = fixedSeconds(2072);
		var lattice = first.estimate().workload().lattice();
		var probe = new Probe(16);
		probe.plan(lattice, lattice);
		probe.tracker.fullMode(List.of(first, fixedSeconds(1800)), 2100);
		probe.step(Stage.LATTICE, 1, 0);
		assertEquals(2, probe.last().islandCount());
		probe.step(Stage.VERIFYING, 0, 2_090_000);
		assertEquals(1_800_000, probe.last().suffixMillis());
		probe.clock.addAndGet(10_000_000_000L);
		assertTrue(probe.tracker.checkpoint());
		assertEquals(1, probe.last().islandCount());
		assertEquals(0, probe.last().suffixMillis());
		assertTrue(probe.last().estimatedRemainingMillis() < 10_000);
		probe.step(Stage.VERIFYING, 1, 1_000);
		assertEquals(1_000, probe.last().estimatedRemainingMillis());
	}

	private static FullModePreparationEstimate.Schedule fixedSeconds(int total) {
		var reference = owner().estimate();
		var time = new FullModePreparationEstimate.WallSeconds(total, total, total);
		var estimate = new FullModePreparationEstimate.Estimate(reference.workload(), 30, reference.runoff(),
			reference.surfaceBasis(), reference.modeledEvaluationsPerEpoch(), time);
		return new FullModePreparationEstimate.Schedule(estimate, 100, 300, total - 900, 600);
	}

	@Test
	void packedRetryHasItsOwnClockAndMovesThroughTheRemainingBar() {
		var plan = fixedSeconds(2072);
		var probe = new Probe(16);
		probe.plan(plan.estimate().workload().lattice());
		probe.tracker.fullMode(List.of(plan), 0);
		probe.step(Stage.CONDITIONING, 1, 300_000);
		probe.step(Stage.EVOLUTION, 1, 1_172_000);
		probe.step(Stage.STORED_FORM, 0.998, 580_000);
		double first = probe.last().totalProgress();
		assertTrue(first > 0.90);
		probe.step(Stage.RECALCULATING, 0, 1_000);
		assertEquals(Stage.RECALCULATING, probe.last().stage());
		assertEquals(first, probe.last().totalProgress(), 1e-12);
		assertEquals(0.0, probe.last().stageProgress(), 1e-12);
		assertEquals(1_973_000, probe.last().estimatedRemainingMillis(), "the completed census is reused");
		probe.step(Stage.EXCLUSION, 0, 0);
		probe.step(Stage.CONDITIONING, 0.5, 101_000);
		var second = probe.last();
		assertEquals(Stage.RECALCULATING, second.stage());
		assertEquals(1_872_000, second.estimatedRemainingMillis(), "time spent in the rejected solve is not a rate sample");
		assertTrue(second.totalProgress() > first);
		assertTrue(second.stageProgress() > 0 && second.stageProgress() < 0.1);
		probe.clock.addAndGet(1_000_000_000L);
		assertTrue(probe.tracker.checkpoint());
		assertEquals(second.stageProgress(), probe.last().stageProgress());
		probe.step(Stage.EVOLUTION, 0.5, 510_000);
		assertTrue(probe.last().totalProgress() > second.totalProgress());
		probe.step(Stage.STORED_FORM, 1.0, 1_100_000);
		assertEquals(Stage.RECALCULATING, probe.last().stage());
		assertEquals(1.0, probe.last().stageProgress(), 1e-12);
		assertTrue(probe.last().totalProgress() < 0.98);
		probe.step(Stage.SERIALIZING, 0.0, 0);
		assertEquals(Stage.SERIALIZING, probe.last().stage());
		probe.step(Stage.VERIFYING, 1, 100);
		assertEquals(0.98, probe.last().totalProgress(), 1e-12);
	}

	@Test
	void serializingProtectsTheTimeForVerificationAcrossSilentCheckpoints() {
		var plan = fixedSeconds(2072);
		var probe = new Probe(16);
		probe.plan(plan.estimate().workload().lattice());
		probe.tracker.fullMode(List.of(plan), 0);
		probe.step(Stage.NETWORK, 0, 0);
		probe.step(Stage.SERIALIZING, 0, 582_000);
		assertEquals(6_000, probe.last().suffixMillis());
		assertEquals(18_000, probe.last().estimatedRemainingMillis());
		probe.clock.addAndGet(60_000_000_000L);
		assertTrue(probe.tracker.checkpoint());
		assertEquals(6_000, probe.last().suffixMillis());
		assertEquals(6_600, probe.last().estimatedRemainingMillis());
	}

	@Test
	void nativeBandsAdvanceAfterEachCompletedStripIncludingPartialEdges() {
		var lattice = new PreparationLattice(-128, -128, 16, 33, 33, true);
		var probe = new Probe(2);
		probe.plan(lattice);
		probe.tracker.fullMode(List.of(owner()), 0);
		var control = new SolveControlAdapter(() -> false, probe.tracker::update);
		var progress = new NativeCensusProgress(SharedRowBatches.factory(control, null), control, lattice);
		progress.begin();
		try (var rows = new RowParallel(2, progress, control)) {
			for (int i = 0; i < 3; i++) {
				rows.forRows(8, (from, to) -> {});
				rows.forTasks(2, task -> {});
			}
			progress.finish();
			rows.forRows(8, (from, to) -> {});
		}
		assertEquals(List.of(0.0, NativeCensusProgress.CONTROLS, 0.24, 0.74, 1.0), probe.events.stream().map(FluvialPreparationProgress::stageProgress).toList());
		assertTrue(probe.events.stream().allMatch(e -> e.stage() == Stage.CENSUS && e.estimatedRemainingMillis() > 0));
		assertTrue(probe.last().totalProgress() > probe.events.getFirst().totalProgress());
	}

	@Test
	void everyRoundOverTheControlGridMakesAStepBeforeTheFirstBand() {
		var lattice = new PreparationLattice(-128, -128, 16, 33, 33, true);
		var probe = new Probe(2);
		probe.plan(lattice);
		probe.tracker.fullMode(List.of(owner()), 0);
		var control = new SolveControlAdapter(() -> false, probe.tracker::update);
		var progress = new NativeCensusProgress(SharedRowBatches.factory(control, null), control, lattice);
		progress.begin();
		int rounds = 40;
		try (var rows = new RowParallel(2, progress, control)) {
			for (int i = 0; i < rounds; i++) {
				if (i % 2 == 0) rows.forTasks(2, task -> {});
				else rows.forLanes(2, 2, (lane, task) -> {});
			}
			rows.forRows(8, (from, to) -> {});
		}
		assertEquals(1 + rounds + 1, probe.events.size());
		for (int i = 1; i < probe.events.size(); i++) {
			assertTrue(probe.events.get(i).stageProgress() > probe.events.get(i - 1).stageProgress(), "round " + i);
			assertTrue(probe.events.get(i).totalProgress() > probe.events.get(i - 1).totalProgress(), "round " + i);
		}
		assertEquals(NativeCensusProgress.CONTROLS, probe.last().stageProgress());
	}

	@Test
	void packingDoesNotSpendTheBudgetForJoinsAndPublication() {
		var work = new FullModePreparationEstimate.Workload(new PreparationLattice(-10176, -18624, 16, 2785, 2857, true),
			OptionalLong.of(12_323), 256, OptionalLong.empty());
		var plan = FullModePreparationEstimate.schedule(work, 30, RunoffProfile.CLIMATE_REDISTRIBUTED_V1, 16, FluvialQuality.BALANCED);
		var probe = new Probe(16);
		probe.plan(work.lattice());
		probe.tracker.fullMode(List.of(plan), 0);
		probe.step(Stage.LATTICE, 1, 11_917);
		assertTrue(probe.last().estimatedRemainingMillis() >= 0.60 * (4_306_982 - 11_917));
		probe.step(Stage.NETWORK, 0, 2_603_958 - 11_917);
		probe.step(Stage.STORED_FORM, 0.5, 2_606_127 - 2_603_958);
		probe.step(Stage.STORED_FORM, 0.5, 2_807_307 - 2_606_127);
		assertTrue(probe.last().estimatedRemainingMillis() >= 0.60 * (4_306_982 - 2_807_307));
		assertTrue(probe.last().stageProgress() < 0.01);
		probe.step(Stage.STORED_FORM, 0.75, 631);
		assertEquals(0.12, probe.last().stageProgress(), 1e-9);
		probe.step(Stage.STORED_FORM, 1, 1_456_333);
		assertEquals(1, probe.last().stageProgress(), 1e-9);
	}

	@Test
	void liveCheckpointsRefreshElapsedWithoutInventingProgress() throws Exception {
		var probe = new Probe(16);
		probe.plan(new PreparationLattice(0, 0, 8, 100, 100, true));
		var adapter = new SolveControlAdapter(() -> false, probe.tracker::update, probe.tracker.erosionFraction(), probe.tracker::checkpoint);
		var control = adapter.controlled(PreparationWork.fixed(16, Thread.NORM_PRIORITY, () -> false));

		for (Stage stage : List.of(Stage.SAMPLING, Stage.CONDITIONING, Stage.EVOLUTION)) {
			probe.step(stage, 0.25, 1);
			var before = probe.last();
			int events = probe.events.size();
			probe.clock.addAndGet(999_000_000L);
			assertEquals(16, control.checkpoint(false));
			assertEquals(events, probe.events.size());

			probe.clock.addAndGet(1_000_000L);
			var worker = new FutureTask<>(() -> control.checkpoint(false));
			Thread.ofPlatform().start(worker);
			assertEquals(16, worker.get().intValue());
			assertEquals(events, probe.events.size());
			assertEquals(16, control.checkpoint(false));
			assertEquals(events + 1, probe.events.size(), "elapsed snapshot stayed stale during " + stage);
			assertEquals(new FluvialPreparationProgress(before.islandIndex(), before.islandCount(), stage, before.stageProgress(),
				before.totalProgress(), before.elapsedMillis() + 1_000L, ETA_ESTIMATING), probe.last());

			probe.clock.addAndGet(1_000_000_000L);
			control.check();
			assertEquals(events + 2, probe.events.size());
			assertEquals(before.elapsedMillis() + 2_000L, probe.last().elapsedMillis());
		}
	}

	@Test
	void relayedElapsedUpdatesDoNotRecalculateSamplingCost() {
		var probe = new Probe(16);
		probe.plan(new PreparationLattice(0, 0, 8, 100, 100, true));
		probe.step(Stage.SAMPLING, 0.0, 0);
		probe.step(Stage.SAMPLING, 0.25, 3);
		var before = probe.last();
		// The canonical service receives the same stage fraction as it relays its worker's elapsed refresh.
		probe.step(Stage.SAMPLING, before.stageProgress(), 1_000);
		assertEquals(before.totalProgress(), probe.last().totalProgress());
		assertEquals(ETA_ESTIMATING, probe.last().estimatedRemainingMillis());
		assertEquals(before.elapsedMillis() + 1_000L, probe.last().elapsedMillis());
	}

	@Test
	void countdownAgesThroughPlateausAndOnlyRecoversWithinThePreviousDeadline() {
		var probe = new Probe(16);
		probe.plan(new PreparationLattice(0, 0, 8, 2000, 2000, true));
		probe.step(Stage.SAMPLING, 0.0, 0);
		probe.step(Stage.SAMPLING, 1.0, 1_000);
		var sampled = probe.last();
		assertTrue(sampled.estimatedRemainingMillis() > 2_000L);
		long deadline = sampled.elapsedMillis() + sampled.estimatedRemainingMillis();

		probe.clock.addAndGet(1_000_000_000L);
		assertTrue(probe.tracker.checkpoint());
		assertEquals(new FluvialPreparationProgress(1, 1, Stage.SAMPLING, 1.0, sampled.totalProgress(), 2_000L,
			sampled.estimatedRemainingMillis() - 1_000L), probe.last());
		probe.step(Stage.SAMPLING, 1.0, 1_000); // Relayed checkpoint from the island tracker.
		assertEquals(new FluvialPreparationProgress(1, 1, Stage.SAMPLING, 1.0, sampled.totalProgress(), 3_000L,
			sampled.estimatedRemainingMillis() - 2_000L), probe.last());

		probe.step(Stage.CONDITIONING, 0.25, 0);
		var slowed = probe.last();
		assertEquals(ETA_ESTIMATING, slowed.estimatedRemainingMillis());
		probe.clock.addAndGet(1_000_000_000L);
		assertTrue(probe.tracker.checkpoint());
		assertEquals(new FluvialPreparationProgress(1, 1, Stage.CONDITIONING, 0.25, slowed.totalProgress(), 4_000L,
			ETA_ESTIMATING), probe.last());
		probe.step(Stage.EVOLUTION, 0.50, 0);
		assertEquals(ETA_ESTIMATING, probe.last().estimatedRemainingMillis());
		probe.step(Stage.EVOLUTION, 1.0, 0);
		var recovered = probe.last();
		assertTrue(recovered.estimatedRemainingMillis() >= 1_000L);
		long recoveredDeadline = recovered.elapsedMillis() + recovered.estimatedRemainingMillis();
		assertTrue(recoveredDeadline <= deadline);

		probe.clock.addAndGet(recovered.estimatedRemainingMillis() * 1_000_000L);
		assertTrue(probe.tracker.checkpoint());
		assertEquals(new FluvialPreparationProgress(1, 1, Stage.EVOLUTION, 1.0, recovered.totalProgress(), recoveredDeadline,
			ETA_ESTIMATING), probe.last());
		probe.clock.addAndGet(1_000_000_000L);
		assertTrue(probe.tracker.checkpoint());
		assertEquals(recoveredDeadline + 1_000L, probe.last().elapsedMillis());
		assertEquals(ETA_ESTIMATING, probe.last().estimatedRemainingMillis());
		probe.step(Stage.READY, 1.0, 1);
		assertEquals(new FluvialPreparationProgress(1, 1, Stage.READY, 1.0, 1.0, recoveredDeadline + 1_001L, 0L), probe.last());
	}

	@Test
	void cancellationFromAnElapsedUpdateStopsAtTheSameCheckpoint() {
		var clock = new AtomicLong();
		var cancelled = new AtomicBoolean();
		var elapsed = new ArrayList<Long>();
		var tracker = new PreparationProgressTracker(event -> {
			elapsed.add(event.elapsedMillis());
			cancelled.set(event.elapsedMillis() > 0L);
		}, 1, clock::get);
		var adapter = new SolveControlAdapter(cancelled::get, tracker::update, tracker.erosionFraction(), tracker::checkpoint);
		var control = adapter.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, cancelled::get));
		tracker.update(Stage.EVOLUTION, 0.0);
		clock.addAndGet(1_000_000_000L);
		assertThrows(CancellationException.class, control::check);
		clock.addAndGet(1_000_000_000L);
		assertThrows(CancellationException.class, control::check);
		assertEquals(List.of(0L, 1_000L), elapsed);
	}

	@Test
	void revisionThreeWeightsReserveFinalRoutingAndSeparateSerializationFromVerification() {
		for (int workers : new int[] {1, 4, 8, 16, 24}) {
			var probe = new Probe(workers);
			probe.plan(new PreparationLattice(0, 0, 8, 100, 100, true));
			probe.step(Stage.SAMPLING, 0.0, 0);
			probe.step(Stage.SAMPLING, 1.0, 9);
			var adapter = new SolveControlAdapter(() -> false, probe.tracker::update, probe.tracker.erosionFraction());
			adapter.progress("exclusion", 0.0);
			double solveStart = probe.last().totalProgress();
			adapter.progress("exclusion", 1.0);
			adapter.progress("conditioning", 1.0);
			double evolutionStart = probe.last().totalProgress();
			adapter.progress("erosion", 1.0);
			var routingPending = probe.last();
			assertEquals(Stage.EVOLUTION, routingPending.stage());
			assertTrue(routingPending.stageProgress() > 0.94 && routingPending.stageProgress() < 0.96);
			adapter.progress("network", 0.0);
			double networkStart = probe.last().totalProgress();
			assertTrue(routingPending.totalProgress() > evolutionStart && routingPending.totalProgress() < networkStart);
			assertEquals(routingPending.stageProgress(), (routingPending.totalProgress() - evolutionStart) / (networkStart - evolutionStart), 1e-12);
			adapter.progress("network", 1.0);
			adapter.progress("stored form", 1.0);
			double solveEnd = probe.last().totalProgress();
			probe.step(Stage.SERIALIZING, 1.0, 1);
			double writeEnd = probe.last().totalProgress();
			probe.step(Stage.VERIFYING, 1.0, 1);
			double verifyEnd = probe.last().totalProgress();
			assertTrue(solveEnd > solveStart && writeEnd > solveEnd && verifyEnd > writeEnd);
			assertEquals(0.04335 / 0.03702, (writeEnd - solveEnd) / (verifyEnd - writeEnd), 1e-10);
			if (workers >= 16) {
				assertEquals(0.494 / (0.494 + 0.028), routingPending.stageProgress(), 1e-12);
				assertEquals(1.2355 / (0.90 + 1.2355 + 0.04335 + 0.03702), (solveEnd - solveStart) / 0.95, 1e-12);
			}
		}
	}

	@Test
	void growthAndRetryKeepSamplingTotalsAndCountdownMonotonicAcrossIslands() {
		var probe = new Probe(16);
		var first = new PreparationLattice(0, 0, 8, 120, 100, true);
		var second = new PreparationLattice(2000, 2000, 8, 180, 110, true);
		probe.plan(first, second);
		probe.step(Stage.SAMPLING, 0.0, 1);
		probe.step(Stage.SAMPLING, 0.09, 2);
		assertEquals(ETA_ESTIMATING, probe.last().estimatedRemainingMillis());
		probe.step(Stage.SAMPLING, 0.10, 1);
		assertTrue(probe.last().estimatedRemainingMillis() > 0, "countdown starts when sampling is measurable");
		probe.step(Stage.SAMPLING, 0.80, 2);
		var beforeGrowth = probe.last();
		probe.tracker.grown(new PreparationLattice(-512, 0, 8, 184, 100, true));
		probe.step(Stage.SAMPLING, 0.30, 20);
		assertEquals(beforeGrowth.stageProgress(), probe.last().stageProgress());
		probe.step(Stage.SAMPLING, 0.0, 20); // Restarted sample pass/replan in the same island.
		assertEquals(beforeGrowth.stageProgress(), probe.last().stageProgress());
		probe.step(Stage.SAMPLING, 1.0, 20);
		probe.step(Stage.VERIFYING, 1.0, 2);
		probe.tracker.finishIsland();
		probe.tracker.island(1, second);
		probe.step(Stage.SAMPLING, 0.0, 1);
		assertEquals(0.0, probe.last().stageProgress(), "a different island starts its own progress");
		assertEquals(2, probe.last().islandIndex());
		probe.step(Stage.SAMPLING, 1.0, 1000);
		probe.step(Stage.VERIFYING, 1.0, 1);
		probe.tracker.finishIsland();
		probe.step(Stage.MANIFEST, 0.0, 1);
		probe.step(Stage.MANIFEST, 1.0, 1);
		assertEquals(0.99, probe.last().totalProgress());
		assertEquals(ETA_ESTIMATING, probe.last().estimatedRemainingMillis(), "the expired deadline stays unknown during publication");
		probe.step(Stage.READY, 1.0, 1);
		assertEquals(1.0, probe.last().totalProgress());
		assertEquals(0, probe.last().estimatedRemainingMillis());
		long earliestDeadline = Long.MAX_VALUE;
		for (int i = 1; i < probe.events.size(); i++) {
			var previous = probe.events.get(i - 1);
			var current = probe.events.get(i);
			assertTrue(current.totalProgress() >= previous.totalProgress());
			assertTrue(current.elapsedMillis() >= previous.elapsedMillis());
			if (current.estimatedRemainingMillis() > 0L) {
				long deadline = current.elapsedMillis() + current.estimatedRemainingMillis();
				assertTrue(deadline <= earliestDeadline);
				earliestDeadline = deadline;
			}
			if (current.stage() != Stage.READY) {
				assertTrue(current.totalProgress() < 1.0);
				assertTrue(current.estimatedRemainingMillis() != 0);
			}
		}
	}

	private static final class Probe {
		private final AtomicLong clock = new AtomicLong();
		private final List<FluvialPreparationProgress> events = new ArrayList<>();
		private final PreparationProgressTracker tracker;

		Probe(int workers) {
			this.tracker = new PreparationProgressTracker(this.events::add, workers, this.clock::get);
		}

		void plan(PreparationLattice... islands) {
			this.tracker.planned(List.of(islands));
			this.tracker.island(0, islands[0]);
		}

		void step(Stage stage, double amount, int elapsedMillis) {
			this.clock.addAndGet(elapsedMillis * 1_000_000L);
			this.tracker.update(stage, amount);
		}

		FluvialPreparationProgress last() {
			return this.events.getLast();
		}
	}
}
