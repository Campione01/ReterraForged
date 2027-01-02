package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Schedule;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Workload;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress.Step;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class FullModePreparationEstimateRegularTest {
	private static final String ENGINE = "rtf.fluvial.evolutionEngine";
	private static final RunoffProfile CLIMATE = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
	// Seed 42 with the preset of the wide lattices and with the standard preset, there the land at the origin.
	private static final Workload OWNER = work(3505, 3281, 12, 15_374), STANDARD = work(1609, 1537, 8, 1_468);
	private String previous;

	@BeforeEach void selectDefault() { this.previous = System.clearProperty(ENGINE); }

	@AfterEach void restore() {
		if (this.previous == null) System.clearProperty(ENGINE);
		else System.setProperty(ENGINE, this.previous);
	}

	private static Workload work(int width, int height, int spacing, int land) {
		return new Workload(new PreparationLattice(0, 0, spacing, width, height, true),
			OptionalLong.of(land), 256, OptionalLong.empty());
	}

	private static Schedule plan(Workload work, int age, int workers) {
		return FullModePreparationEstimate.schedule(work, age, CLIMATE, workers, FluvialQuality.BALANCED);
	}

	@Test void defaultAndExplicitEngineMatchTheSolverIndependentlyOfRunoff() {
		assertTrue(EvolutionEngine.regularSelected());
		var regular = plan(OWNER, 30, 16);
		assertNotNull(regular.regular());
		assertEquals(regular.estimate(), FullModePreparationEstimate.estimate(OWNER, 30, CLIMATE));
		System.setProperty(ENGINE, "native");
		assertFalse(EvolutionEngine.regularSelected());
		var nativePlan = plan(OWNER, 30, 16);
		assertNull(nativePlan.regular());
		assertTrue(nativePlan.total() > 2_000);
		assertTrue(nativePlan.estimate().modeledEvaluationsPerEpoch() > 0);
		System.setProperty(ENGINE, "regular");
		assertEquals(regular, plan(OWNER, 30, 16));
		assertNotNull(FullModePreparationEstimate.schedule(OWNER, 20, RunoffProfile.LEGACY, 16, FluvialQuality.BALANCED).regular());
		System.setProperty(ENGINE, "unknown");
		assertThrows(IllegalArgumentException.class, () -> plan(OWNER, 30, 16));
	}

	@Test void coldSchedulesCoverTheObservedRegularIntervals() {
		// Seed 42, 16 workers on CPUs 0-15. D216AX ran without company; its time is less the lake shore search that it still had, 21.05 s.
		// The standard preset ran on 81c7dc74. Times are from first stage reports, not JVM uptime.
		check(OWNER, 28.30, 70.03, 8.75, 58.62, 165.70);
		check(STANDARD, 11.90, 11.28, 2.40, 15.36, 40.94);
		// Seeds 42, 14 and 29 on 5dc0db9b and 29 on 81c7dc74, beside other programs, and FullConeStandard, another land of the standard
		// preset, less 2.32 s of the shore search. That one had 7 of the 16 CPUs, the land at the origin 9.
		for (double[] run : new double[][]{{3505, 3281, 12, 15_374, 243.2}, {3697, 3345, 12, 13_193, 295.0}, {2869, 2893, 16, 17_878, 266.1},
				{2869, 2893, 16, 17_878, 260.3}, {1705, 2641, 8, 1_900, 67.56}}) {
			var range = plan(work((int) run[0], (int) run[1], (int) run[2], (int) run[3]), 30, 16).estimate().wallSeconds();
			assertTrue(range.low() <= run[4] && run[4] <= range.high(), run[4] + " outside " + range);
		}
	}

	private static void check(Workload work, double setup, double commits, double transition, double publication, double wall) {
		var p = plan(work, 30, 16);
		assertEquals(wall, p.total(), 0.10 * wall);
		// A line through lands as unlike as these misses a single interval by more than the whole.
		assertEquals(setup, p.setup(), 0.25 * setup);
		assertEquals(commits, p.regular().committed(30), 0.15 * commits);
		assertEquals(transition, p.regular().transition(), 0.20 * transition);
		assertEquals(publication, p.publication(), 0.28 * publication);
		assertEquals(p.total(), p.setup() + p.evolution() + p.publication(), 1e-9);
		assertTrue(p.estimate().wallSeconds().low() <= wall && wall <= p.estimate().wallSeconds().high());
	}

	@Test void cappedWorkersAlsoSetTheCostOfOtherPrograms() {
		// A request for 14 on 16 processors leaves 12 scheduled. The forecast takes its count from that schedule.
		var first = plan(STANDARD, 30, 12);
		var second = plan(OWNER, 30, 12);
		int budget = 60;
		var forecast = FullModePreparationEstimate.forecast(List.of(first, second), FluvialQuality.BALANCED, budget, .375, 16);
		assertEquals(2, forecast.time().islands().size());
		assertEquals(12, forecast.time().workers());
		// Reaching the second start bounds the first island's upper margin by the budget.
		var loaded = first.estimate().wallSeconds().beside(.375, 16, 12);
		var expected = new FullModePreparationEstimate.WallSeconds(loaded.low(), loaded.central(), budget);
		assertEquals(expected, forecast.time().islands().getFirst().wallSeconds());
	}

	@Test void aBusyMachineChangesWhichIslandCanStartBeforeTheDeadline() {
		var first = plan(STANDARD, 30, 16);
		var second = plan(OWNER, 30, 16);
		var schedules = List.of(first, second);
		int budget = 60;
		double others = .75;
		var loaded = first.estimate().wallSeconds().beside(others, 32, 16);
		assertTrue(first.total() < budget && loaded.central() > budget);

		var editor = FullModePreparationEstimate.forecast(schedules, FluvialQuality.BALANCED, budget, others, 32);
		var forecast = editor.time();
		var shown = forecast.totalWallSeconds();
		var running = new FullModeProgress(editor.schedules(), budget);
		running.update(Stage.LATTICE, 1, 0);
		var bar = running.countdown(0);
		assertEquals(1, forecast.islands().size(), "first island takes " + loaded.central()
			+ " s, displayed " + shown.central() + " s, running count " + bar.islands());
		assertEquals(loaded, shown);
		assertEquals(forecast.islands().size(), bar.islands());
		assertEquals(Math.round(shown.central() * 1000), bar.remainingMillis());

		// A verified first member finishes without solver callbacks and leaves time for the second.
		var events = new ArrayList<FluvialPreparationProgress>();
		var tracker = new PreparationProgressTracker(events::add, 16, () -> 0);
		tracker.planned(List.of(STANDARD.lattice(), OWNER.lattice()));
		tracker.fullMode(editor.schedules(), budget);
		tracker.island(0, STANDARD.lattice());
		tracker.grown(STANDARD.lattice());
		tracker.finishIsland();
		tracker.island(1, OWNER.lattice());
		tracker.update(Stage.SAMPLING, 0);
		var next = events.getLast();
		assertEquals(2, next.islandCount());
		assertTrue(next.estimatedRemainingMillis() > second.total() * 1000);
		assertTrue(next.estimatedRemainingMillis() < second.estimate().wallSeconds().beside(others, 32, 16).central() * 1000);
	}

	@Test void idleAndSaturatedForecastsRespectTheBudgetAndSingleIslandCases() {
		var first = plan(STANDARD, 30, 16);
		var second = plan(OWNER, 30, 16);
		var plans = List.of(first, second);
		var quality = FluvialQuality.BALANCED;
		var idle = FullModePreparationEstimate.forecast(plans, quality, 60, 0, 32);
		assertEquals(FullModePreparationEstimate.dispatch(List.of(first.estimate(), second.estimate()), 16, quality, 60), idle.time());
		assertEquals(plans, idle.schedules());

		var one = FullModePreparationEstimate.forecast(List.of(first), quality, 60, 1, 32);
		assertEquals(1, one.time().islands().size());
		assertEquals(first.estimate().wallSeconds().beside(1, 32, 16), one.time().totalWallSeconds());

		var unlimited = FullModePreparationEstimate.forecast(plans, quality, 0, 1, 32);
		assertEquals(2, unlimited.time().islands().size());
		double seconds = one.time().totalWallSeconds().central() + second.estimate().wallSeconds().beside(1, 32, 16).central();
		assertEquals(seconds, unlimited.time().totalWallSeconds().central());
		var running = new FullModeProgress(unlimited.schedules(), 0);
		running.update(Stage.LATTICE, 1, 0);
		assertEquals(2, running.countdown(0).islands());
		assertEquals(Math.round(seconds * 1000), running.remaining(0));
	}

	@Test void fewerWorkersFollowTheMeasuredSlowdown() {
		// 8abbc2e4, seed 42: 98.99 s with 16 workers, 115.57 with 8 on 11 CPUs, 185.32 with 4 on 6 CPUs, each without its shore search.
		// No solve with fewer workers has been measured since, so only the ratio is asked. The packing of today divides better than that form.
		double sixteen = plan(OWNER, 30, 16).total();
		for (double[] run : new double[][]{{8, 115.57 / 98.99}, {4, 185.32 / 98.99}}) {
			assertEquals(run[1], plan(OWNER, 30, (int) run[0]).total() / sixteen, 0.15 * run[1], "workers " + run[0]);
		}
	}

	@Test void noIslandIsForecastBelowItsColdStart() {
		var tiny = plan(work(40, 40, 8, 1), 30, 16);
		double cold = 7.0 + 2.16 + 1.58 + 1.9 + 5.9 + 2.6 + 0.9;
		assertTrue(tiny.estimate().wallSeconds().low() >= cold - 1e-9, "low " + tiny.estimate().wallSeconds());
		assertTrue(tiny.total() >= cold);
	}

	@Test void onlyCommittedRoundsRepeatAndNativeProofsAreNotRegularWork() {
		var full = plan(OWNER, 30, 16);
		var shortRun = plan(OWNER, 15, 16);
		assertEquals(full.regular().subsequent() * 15, full.total() - shortRun.total(), 1e-9);
		var proof = new Workload(OWNER.lattice(), OWNER.coarseLandPoints(), 256, OptionalLong.of(700_000_000));
		assertEquals(full.total(), plan(proof, 30, 16).total());
		assertEquals(0, full.estimate().modeledEvaluationsPerEpoch());
		var half = plan(OWNER, 30, 8);
		assertTrue(half.total() > full.total());
		assertTrue(half.sampling() / full.sampling() > (half.setup() - half.sampling()) / (full.setup() - full.sampling()),
			"conditioning gains least from more workers");
		var coarser = plan(work(2629, 2461, 16, 15_374), 30, 16);
		assertEquals(full.regular().transition(), coarser.regular().transition());
		assertTrue(coarser.evolution() < full.evolution());
		assertEquals(full.publication(), coarser.publication());
		assertTrue(plan(work(3505, 3281, 12, 7_000), 30, 16).publication() < full.publication());
	}

	@Test void lastCommitStartsItsOwnClockAndOnlyPublicationIsProtected() {
		var p = plan(OWNER, 30, 16);
		var model = new FullModeProgress(List.of(p), 0);
		double end = PreparationProgressTracker.islandErosionFraction();
		// D216AX: the epochs began at 28.30 s, the 30th commit came at 98.33, with 67.37 left without the shore search.
		model.update(Stage.EVOLUTION, 0, 28_300);
		model.update(Stage.EVOLUTION, end, 98_330);
		var finalizing = model.countdown(98_330);
		assertEquals(67_370, finalizing.remainingMillis(), 67_370 / 3.0);
		double routing = finalizing.remainingMillis() - finalizing.suffixMillis();
		assertEquals(p.regular().transition() / p.publication(), routing / finalizing.suffixMillis(), 1e-4, "one rate for both");
		model.update(Stage.EVOLUTION, end, 103_330);
		assertEquals(finalizing.remainingMillis() - 5_000, model.remaining(103_330));
		assertTrue(model.remaining(300_000) > finalizing.suffixMillis(), "a late routing never spends the time of the publication");
		// Half of the routing in eight seconds: its own pace counts, not the one of the epochs.
		model.update(Stage.EVOLUTION, (1 + end) / 2, 106_330);
		var halfway = model.countdown(106_330);
		assertEquals(finalizing.suffixMillis(), halfway.suffixMillis(), 0.02 * finalizing.suffixMillis());
		double left = halfway.remainingMillis() - halfway.suffixMillis();
		assertTrue(left > routing / 2 && left < 8_000, left + " of " + routing);
	}

	@Test void regularEvolutionAdvancesThroughRoutingByCompletedStepsOnly() {
		var plan = plan(OWNER, 30, 16);
		var clock = new AtomicLong();
		var events = new ArrayList<FluvialPreparationProgress>();
		var tracker = new PreparationProgressTracker(events::add, 16, clock::get);
		tracker.fullMode(List.of(plan), 0);
		tracker.island(0, OWNER.lattice());
		clock.set(28_541_000_000L);
		tracker.update(Stage.EVOLUTION, 0);
		var lastEpoch = new FluvialPreparationProgress(1, 1, Stage.EVOLUTION,
			PreparationProgressTracker.islandErosionFraction(), 0, 0, -1);
		clock.set(57_335_000_000L);
		tracker.relay(lastEpoch);
		var committed = events.getLast();
		assertEquals(plan.regular().committed(30) / plan.evolution(), committed.stageProgress(), 1e-9);
		clock.set(61_335_000_000L);
		assertTrue(tracker.checkpoint());
		var waiting = events.getLast();
		assertEquals(committed.stageProgress(), waiting.stageProgress(), "no step, no progress");
		assertEquals(committed.totalProgress(), waiting.totalProgress());
		assertEquals(committed.estimatedRemainingMillis() - 4_000, waiting.estimatedRemainingMillis());
		var before = waiting;
		for (var step : List.of(Step.PITS, Step.RETREAT, Step.FANS, Step.CHANNELS, Step.COURSES, Step.GORGES, Step.LEVEES)) {
			double part = SolveSteps.of(step).at(1, 1) / 1000.0, end = PreparationProgressTracker.islandErosionFraction();
			clock.addAndGet(2_000_000_000L);
			tracker.update(Stage.EVOLUTION, end + (1 - end) * part);
			var after = events.getLast();
			// The label leaves the last percent to the solver's own end of the stage. The bar does not wait for it.
			assertEquals(Math.min(0.99, (plan.regular().committed(30) + part * plan.regular().transition()) / plan.evolution()),
				after.stageProgress(), 1e-9, step.name());
			assertTrue(after.totalProgress() > before.totalProgress(), step.name());
			before = after;
		}
		tracker.update(Stage.EVOLUTION, 1);
		assertEquals(1, events.getLast().stageProgress());
		assertTrue(events.getLast().totalProgress() > before.totalProgress());
	}

	@Test void theFirstCensusBandAndTheJoinsDoNotSetTheRateOfTheWholeIsland() {
		// The standard preset on 81c7dc74: READY at 40,941 ms.
		var progress = new FullModeProgress(List.of(plan(STANDARD, 30, 16)), 0);
		progress.update(Stage.LATTICE, 1, 1_181);
		progress.update(Stage.SAMPLING, 0, 1_218);
		double entered = progress.update(Stage.CENSUS, 0, 3_592);
		double firstBand = progress.update(Stage.CENSUS, 0.01, 4_112);
		assertTrue(firstBand > entered, "the first completed band must advance the sampling clock");
		assertEquals(36_829, progress.remaining(4_112), 0.15 * 36_829);
		progress.update(Stage.NETWORK, 0, 25_578);
		progress.update(Stage.STORED_FORM, progress.storedFraction(SolveSteps.JOINED), 34_887);
		assertEquals(6_054, progress.remaining(34_887), 0.20 * 6_054);
	}

	@Test void oneWorkerRuntimeCensusUsesActiveTimeAndKeepsTheEditorForecast() {
		// 7,297 x 7,105 columns, with coarse land approximated from 17.2M raw land columns.
		var island = work(913, 889, 8, 262);
		var cold = FullModePreparationEstimate.schedule(island, 30, CLIMATE, 1, FluvialQuality.DETAILED);
		var editor = new FullModeProgress(List.of(cold), 0);
		var clock = new AtomicLong();
		var events = new ArrayList<FluvialPreparationProgress>();
		var runtime = FullModeProgress.forLandmass(cold, 1, clock::get, events::add);
		runtime.accept(new FluvialPreparationProgress(1, 1, Stage.LATTICE, 1, 0, 0, -1));
		assertEquals(48_761, events.getLast().estimatedRemainingMillis(), 5_000);
		editor.update(Stage.LATTICE, 1, 0);
		assertEquals(Math.round(cold.total() * 1_000), editor.remaining(0));
		clock.set(24_000_000_000L);
		runtime.accept(new FluvialPreparationProgress(1, 1, Stage.CENSUS, 0.37, 0, 24_000, -1));
		var census = events.getLast();
		// The sample is older than the packing of today, which adds work only behind the census: more may be left now, not less.
		assertTrue(census.estimatedRemainingMillis() >= 24_761 && census.estimatedRemainingMillis() <= 24_761 * 1.4,
			"left " + census.estimatedRemainingMillis());
		// The one-worker sample predates 0.0.9 and records no split after the census: check the
		// measured time left above, and that the later work is never more than all of it.
		assertTrue(census.suffixMillis() > 0 && census.suffixMillis() <= census.estimatedRemainingMillis());
		assertEquals(editor.update(Stage.CENSUS, 0.37, 24_000), census.totalProgress());
		// The editor keeps its cold one-worker forecast instead of the runtime's measured pace.
		assertTrue(editor.remaining(24_000) > 2 * census.estimatedRemainingMillis(), "editor " + editor.remaining(24_000));
	}

	@Test void publicationMilestonesChargeResolutionBeforeWritingAndVerification() {
		var plan = plan(OWNER, 30, 16);
		var clock = new AtomicLong();
		var events = new ArrayList<FluvialPreparationProgress>();
		var tracker = new PreparationProgressTracker(events::add, 16, clock::get);
		tracker.planned(List.of(OWNER.lattice()));
		tracker.fullMode(List.of(plan), 0);
		tracker.island(0, OWNER.lattice());
		clock.set(161_400_000_000L);
		tracker.update(Stage.NETWORK, 0);
		// Seed 42 on 5dc0db9b, READY at 243.2 s.
		for (double[] point : new double[][]{{SolveSteps.JOINED, 204.5}, {SolveSteps.begins(Step.MEASURE), 210.4},
				{SolveSteps.begins(Step.RESOLVE), 214.9}, {SolveSteps.begins(Step.COMPOSE), 217.3}, {1, 238.4}}) {
			clock.set(Math.round(point[1] * 1e9));
			tracker.update(Stage.STORED_FORM, point[0]);
			var progress = events.getLast();
			// The elapsed share within the stored form. This land spends more of it on the packing than the mean.
			assertEquals((point[1] - 161.4) / (238.4 - 161.4), progress.stageProgress(), 0.06);
			double left = 243.2 - point[1];
			assertEquals(left, progress.estimatedRemainingMillis() / 1000.0, left / 3);
		}
		tracker.update(Stage.VERIFYING, 1);
		assertEquals(1000L, events.getLast().estimatedRemainingMillis());
		tracker.update(Stage.READY, 1);
		assertEquals(0, events.getLast().estimatedRemainingMillis());
	}
}
