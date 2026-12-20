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
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class FullModePreparationEstimateRegularTest {
	private static final String ENGINE = "rtf.fluvial.evolutionEngine";
	private static final RunoffProfile CLIMATE = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
	private static final Workload OWNER = work(3297, 2913, 12, 11_039);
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
		// cfe92120 EstimateBase and Gate25. Times are from first stage reports, not JVM uptime.
		check(work(1537, 1561, 8, 1274), 27.185, 15.826, 21.657, 30.132, 94.800);
		check(OWNER, 85.535, 57.918, 204.025, 180.358, 527.836);
		check(work(2785, 2857, 16, 12_323), 100.012, 43.119, 279.785, 199.855, 622.771);
	}

	private static void check(Workload work, double setup, double commits, double transition, double publication, double wall) {
		var p = plan(work, 30, 16);
		assertEquals(wall, p.total(), 0.25 * wall);
		assertEquals(setup, p.setup(), 0.10 * setup);
		assertEquals(commits, p.regular().committed(30), 0.10 * commits);
		assertEquals(transition, p.regular().transition(), 0.10 * transition);
		assertEquals(publication, p.publication(), 0.10 * publication);
		assertEquals(p.total(), p.setup() + p.evolution() + p.publication(), 1e-9);
		assertTrue(p.estimate().wallSeconds().low() <= wall && wall <= p.estimate().wallSeconds().high());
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
		assertTrue(half.setup() / full.setup() > half.regular().transition() / full.regular().transition());
		var coarser = plan(work(2473, 2185, 16, 11_039), 30, 16);
		assertEquals(full.regular().transition(), coarser.regular().transition());
		assertTrue(coarser.evolution() < full.evolution());
		assertEquals(full.publication(), coarser.publication());
		assertTrue(plan(work(3297, 2913, 12, 5_000), 30, 16).publication() < full.publication());
	}

	@Test void lastCommitStartsItsOwnClockAndOnlyPublicationIsProtected() {
		var p = plan(OWNER, 30, 16);
		var model = new FullModeProgress(List.of(p), 0);
		double end = PreparationProgressTracker.islandErosionFraction();
		model.update(Stage.EVOLUTION, 0, 0);
		model.update(Stage.EVOLUTION, end / 2, 28_000);
		assertEquals(Math.round((p.regular().transition() + p.publication()) * 1000), model.countdown(28_000).suffixMillis());
		model.update(Stage.EVOLUTION, end, 57_918);
		var finalizing = model.countdown(57_918);
		assertEquals(384_383, finalizing.remainingMillis(), 38_440);
		assertEquals(p.regular().transition() * 1000, finalizing.remainingMillis() - finalizing.suffixMillis(), 1);
		model.update(Stage.EVOLUTION, end, 207_918);
		assertEquals(finalizing.remainingMillis() - 150_000, model.remaining(207_918));
		assertEquals(finalizing.suffixMillis(), model.remaining(400_000));
	}

	@Test void regularEvolutionAdvancesThroughRoutingWithoutCountingAnUnconfirmedCommit() {
		var plan = plan(OWNER, 30, 16);
		var clock = new AtomicLong();
		var events = new ArrayList<FluvialPreparationProgress>();
		var tracker = new PreparationProgressTracker(events::add, 16, clock::get);
		tracker.fullMode(List.of(plan), 0);
		tracker.island(0, OWNER.lattice());
		clock.set(120_000_000_000L);
		tracker.update(Stage.EVOLUTION, 0);
		var lastEpoch = new FluvialPreparationProgress(1, 1, Stage.EVOLUTION,
			PreparationProgressTracker.islandErosionFraction(), 0, 0, -1);
		clock.set(178_000_000_000L);
		tracker.relay(lastEpoch);
		var committed = events.getLast();
		assertEquals(plan.regular().committed(30) / plan.evolution(), committed.stageProgress(), 1e-9);
		clock.set(257_000_000_000L);
		tracker.relay(lastEpoch);
		var routing = events.getLast();
		assertTrue(routing.stageProgress() > committed.stageProgress() + 0.20);
		assertEquals(committed.estimatedRemainingMillis() - 79_000, routing.estimatedRemainingMillis());
		clock.set(390_000_000_000L);
		assertTrue(tracker.checkpoint());
		var late = events.getLast();
		assertTrue(late.stageProgress() > routing.stageProgress() && late.stageProgress() < 1);
		assertEquals(committed.totalProgress(), late.totalProgress());
		assertEquals(committed.suffixMillis(), late.estimatedRemainingMillis());
		clock.set(403_000_000_000L);
		tracker.update(Stage.EVOLUTION, 1);
		assertEquals(1, events.getLast().stageProgress());
		assertTrue(events.getLast().totalProgress() > late.totalProgress());
	}

	@Test void theFirstCensusBandAndShoreSetupDoNotSetTheRateOfTheWholeIsland() {
		var small = plan(work(1537, 1561, 8, 1274), 30, 16);
		var progress = new FullModeProgress(List.of(small), 0);
		progress.update(Stage.LATTICE, 1, 2040);
		progress.update(Stage.SAMPLING, 0, 2136);
		double entered = progress.update(Stage.CENSUS, 0, 9945);
		double firstBand = progress.update(Stage.CENSUS, 0.01, 17692);
		assertTrue(firstBand > entered, "the first completed band must advance the sampling clock");
		assertEquals(77_105, progress.remaining(17692), 0.20 * 77_105);
		progress.update(Stage.NETWORK, 0, 64668);
		progress.update(Stage.STORED_FORM, progress.storedFraction(0.751), 76664);
		assertEquals(18_133, progress.remaining(76664), 0.20 * 18_133);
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
		assertEquals(24_761, census.estimatedRemainingMillis(), 5_000);
		assertEquals(21_027, census.suffixMillis(), 4_000);
		assertEquals(editor.update(Stage.CENSUS, 0.37, 24_000), census.totalProgress());
		assertTrue(editor.remaining(24_000) > 120_000);
	}

	@Test void publicationMilestonesChargeResolutionBeforeWritingAndVerification() {
		var plan = plan(OWNER, 30, 16);
		var clock = new AtomicLong();
		var events = new ArrayList<FluvialPreparationProgress>();
		var tracker = new PreparationProgressTracker(events::add, 16, clock::get);
		tracker.planned(List.of(OWNER.lattice()));
		tracker.fullMode(List.of(plan), 0);
		tracker.island(0, OWNER.lattice());
		tracker.update(Stage.NETWORK, 0);
		for (double[] point : new double[][]{{0.75, 0.14, 25.05}, {0.751, 0.267, 46.20}, {0.82, 0.32, 54.29}, {0.91, 0.45, 79.11},
				{0.913, 0.53, 91.68}, {0.96, 0.90, 153.16}, {1, 1, 168.02}}) {
			clock.set(Math.round(point[2] * 1e9));
			tracker.update(Stage.STORED_FORM, point[0]);
			var progress = events.getLast();
			// Compare with Gate25's elapsed share within the packed form.
			assertEquals(point[1], progress.stageProgress(), 0.02);
			double left = 180.358 - point[2];
			assertEquals(left, progress.estimatedRemainingMillis() / 1000.0, 0.25 * left);
		}
		tracker.update(Stage.VERIFYING, 1);
		assertEquals(1000L, events.getLast().estimatedRemainingMillis());
		tracker.update(Stage.READY, 1);
		assertEquals(0, events.getLast().estimatedRemainingMillis());
	}
}
