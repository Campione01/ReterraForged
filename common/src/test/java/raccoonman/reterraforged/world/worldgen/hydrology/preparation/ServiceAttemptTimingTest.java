package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Estimate;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.RegularTiming;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Schedule;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.SurfaceBasis;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Workload;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

class ServiceAttemptTimingTest {
	private static final PreparationLattice GRID = new PreparationLattice(0, 0, 8, 33, 33, true);

	// A deterministic clock and schedule, independent of the selected engine and CPU.
	private static Schedule plan() {
		var work = new Workload(GRID, OptionalLong.of(1), 256, OptionalLong.empty());
		var estimate = new Estimate(work, 2, RunoffProfile.CLIMATE_REDISTRIBUTED_V1,
			SurfaceBasis.COARSE_LAND_AREA, 0, new WallSeconds(100, 100, 100));
		return new Schedule(estimate, 20, 30, 50, 20, new RegularTiming(8, 12, 30, 0.55, 0.05, 0.93, 0), 100);
	}

	@Test
	void theActualRetryCallbackSplitsTheSolveAfterCleanupAndBeforeReentry() {
		var clock = new AtomicLong(-10_000_000_000L);
		var events = new ArrayList<FluvialPreparationProgress>();
		var editor = new PreparationProgressTracker(events::add, 16, clock::get);
		editor.fullMode(List.of(plan()), 0);
		editor.island(0, GRID);
		var island = new PreparationProgressTracker(editor::relay, 1, clock::get);
		island.planned(List.of(GRID));
		island.island(0, GRID);
		var control = new SolveControlAdapter(() -> false, island::update, island.erosionFraction())
			.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
		island.update(Stage.SAMPLING, 1);
		clock.addAndGet(2_000_000_000L);
		control.progress("native census", 1);
		control.progress("exclusion", 0);
		clock.addAndGet(5_000_000_013L);
		control.progress("stored form", 1); // Packing alone cannot close an attempt.
		assertTrue(island.attemptNanos().isEmpty());
		double rejectedProgress = events.getLast().totalProgress();
		clock.addAndGet(400_000_000L);
		control.recalculating();
		assertEquals(List.of(5_400_000_013L), island.attemptNanos());
		assertEquals(rejectedProgress, events.getLast().totalProgress(), 1e-12);
		assertEquals(80_200L, events.getLast().estimatedRemainingMillis());
		clock.addAndGet(50_000_000L);
		island.memoryDecision(FluvialPreparationProgress.MemoryDecision.ON_DEMAND);
		assertEquals(80_150L, events.getLast().estimatedRemainingMillis(), "a replay cannot restart the clock");
		control.progress("exclusion", 0);
		clock.addAndGet(3_000_000_007L);
		control.progress("stored form", 1);
		clock.addAndGet(90_000_000L);
		control.finishSolve();
		assertEquals(List.of(5_400_000_013L, 3_140_000_007L), island.attemptNanos());
		assertEquals(island.attemptNanos(), editor.attemptNanos());
		assertEquals(Stage.RECALCULATING, events.getLast().stage());
		assertEquals(1, events.getLast().stageProgress(), 1e-12);
		clock.addAndGet(12_000_000_000L);
		editor.update(Stage.SERIALIZING, 1);
		assertEquals(island.attemptNanos(), editor.attemptNanos());
	}

	@Test
	void unobservedOrUnfinishedIntervalsStayAbsentAndAnIslandOwnsItsClock() {
		var clock = new AtomicLong();
		var tracker = new PreparationProgressTracker(ignored -> {}, 1, clock::get);
		tracker.planned(List.of(GRID, GRID));
		tracker.island(0, GRID);
		tracker.update(Stage.EXCLUSION, 0);
		clock.addAndGet(17);
		tracker.update(Stage.EXCLUSION, 0);
		assertTrue(tracker.attemptNanos().isEmpty());
		clock.addAndGet(19);
		tracker.update(Stage.STORED_FORM, 1);
		assertEquals(List.of(36L), tracker.attemptNanos());
		tracker.finishIsland();
		tracker.island(1, GRID);
		tracker.update(Stage.VERIFYING, 1);
		tracker.update(Stage.READY, 1);
		assertTrue(tracker.attemptNanos().isEmpty());
	}

	@Test
	void aSlowStageCannotRepriceFutureWorkOrClaimAnUnconfirmedCompletion() {
		var schedule = plan();
		var run = new FullModeProgress(List.of(schedule), 0);
		run.update(Stage.LATTICE, 1, 2_000);
		assertEquals(98_000, run.remaining(2_000));
		run.update(Stage.SAMPLING, 0, 2_000);
		run.update(Stage.SAMPLING, 0.5, 22_000);
		assertTrue(run.remaining(22_000) > 95_000);
		assertEquals(92_978, run.countdown(22_000).suffixMillis());
		run.update(Stage.CENSUS, 0, 30_000);
		assertEquals(92_978, run.remaining(30_000));
		run.update(Stage.CENSUS, 1, 150_000);
		run.update(Stage.EXCLUSION, 0, 150_000);
		assertEquals(80_200, run.remaining(150_000));
		run.update(Stage.CONDITIONING, 0, 160_000);
		assertEquals(80_000, run.remaining(160_000));
		run.update(Stage.EVOLUTION, 0, 180_000);
		assertEquals(50_000, run.countdown(180_000).suffixMillis());
		run.update(Stage.EVOLUTION, PreparationProgressTracker.islandErosionFraction(), 240_000);
		assertEquals(50_000, run.remaining(240_000));
		assertEquals(20_000, run.remaining(300_000));
		run.update(Stage.NETWORK, 0, 300_000);
		run.update(Stage.STORED_FORM, 0, 310_000);
		assertEquals(19_800, run.remaining(310_000));
		run.update(Stage.STORED_FORM, 0.8, 500_000);
		assertEquals(1_400, run.countdown(500_000).suffixMillis());
		run.update(Stage.SERIALIZING, 0, 540_000);
		assertEquals(1_400, run.remaining(540_000));
		assertEquals(392, run.countdown(540_000).suffixMillis());
		run.update(Stage.VERIFYING, 0, 560_000);
		assertEquals(Math.round(schedule.manifest() * 1000), run.countdown(560_000).suffixMillis());
		assertTrue(run.update(Stage.MANIFEST, 1, 565_000) < 1);
		assertTrue(run.remaining(565_000) > 0);
		assertEquals(1.0, run.update(Stage.READY, 1, 565_020));
		assertEquals(0, run.remaining(565_020));
	}
}
