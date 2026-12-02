package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

class PreparationProgressTrackerTest {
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
		assertEquals(FluvialPreparationProgress.ETA_ESTIMATING, probe.last().estimatedRemainingMillis());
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
		assertTrue(probe.last().estimatedRemainingMillis() > 0, "manifest write does not finish publication");
		probe.step(Stage.READY, 1.0, 1);
		assertEquals(1.0, probe.last().totalProgress());
		assertEquals(0, probe.last().estimatedRemainingMillis());
		for (int i = 1; i < probe.events.size(); i++) {
			var previous = probe.events.get(i - 1);
			var current = probe.events.get(i);
			assertTrue(current.totalProgress() >= previous.totalProgress());
			assertTrue(current.elapsedMillis() >= previous.elapsedMillis());
			if (previous.estimatedRemainingMillis() > 0) {
				assertTrue(current.estimatedRemainingMillis() <= previous.estimatedRemainingMillis());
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
