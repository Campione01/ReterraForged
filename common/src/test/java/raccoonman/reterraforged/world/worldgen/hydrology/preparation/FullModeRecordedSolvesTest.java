package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Workload;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

/** What the bar of the full mode would have shown a player in solves that really ran: the solver's own reports with their times. */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class FullModeRecordedSolvesTest {
	private static final String ENGINE = "rtf.fluvial.evolutionEngine";
	private static final double LARGEST_JUMP_POINTS = 3;
	private static final double LONGEST_STILL_SECONDS = 5;
	// Seconds beyond a third of the truth that each land needs. One second is the least that the tracker says before the end. Other
	// programs ran beside all of them; seed 29 got through its first third as fast as foretold and took 1.6 times that for its stored form.
	private static final Map<String, Integer> SLACK_SECONDS = Map.of("42 standard", 1, "42", 1, "14", 3, "29", 13);
	private String previous;

	private record Report(Stage stage, double fraction, long millis) {}
	private record Solve(String seed, String commit, Workload work, List<Report> reports) {
		// The solves on 5dc0db9b ran before the last silent stretches got their reports.
		boolean reportsAll() { return !this.commit.equals("5dc0db9b7"); }
	}

	@BeforeEach void selectDefault() { this.previous = System.clearProperty(ENGINE); }

	@AfterEach void restore() {
		if (this.previous != null) System.setProperty(ENGINE, this.previous);
	}

	@TestFactory List<DynamicTest> theBarMovesEvenlyAndTheTimeLeftIsAboutRight() throws IOException {
		var solves = recorded();
		assertEquals(List.of("42 standard", "42", "14", "29"), solves.stream().map(Solve::seed).toList());
		return solves.stream().map(solve -> DynamicTest.dynamicTest("seed " + solve.seed() + " on " + solve.commit(), () -> replay(solve))).toList();
	}

	private static void replay(Solve solve) {
		var clock = new AtomicLong();
		var shown = new ArrayList<FluvialPreparationProgress>();
		var tracker = new PreparationProgressTracker(shown::add, 16, clock::get);
		tracker.fullMode(List.of(FullModePreparationEstimate.schedule(solve.work(), 30, RunoffProfile.CLIMATE_REDISTRIBUTED_V1, 16,
			FluvialQuality.BALANCED)), 0);
		tracker.island(0, solve.work().lattice());
		double end = solve.reports().getLast().millis() / 1000.0, bar = 0, moved = 0;
		for (var report : solve.reports()) {
			clock.set(report.millis() * 1_000_000L);
			tracker.update(report.stage(), report.fraction());
			var now = shown.getLast();
			double at = report.millis() / 1000.0;
			String where = "%s %.3f at %.1f s".formatted(report.stage(), report.fraction(), at);
			double points = 100 * now.totalProgress();
			assertTrue(points >= bar, where + ": back from " + bar + " to " + points);
			assertTrue(points - bar <= LARGEST_JUMP_POINTS, where + ": from " + bar + " to " + points);
			if (points > bar) {
				// The vectors of a form are one stream through its codec: 5.1 s on the land of seed 29.
				boolean vectors = report.stage() == Stage.SERIALIZING && report.fraction() == SolveSteps.FORM_WRITTEN;
				double still = vectors ? LONGEST_STILL_SECONDS + 0.5 : LONGEST_STILL_SECONDS;
				if (solve.reportsAll()) assertTrue(at - moved <= still, where + ": still for " + (at - moved));
				moved = at;
			}
			bar = points;
			double left = end - at;
			if (at < end / 3 || report.stage() == Stage.MANIFEST || report.stage() == Stage.READY) continue;
			assertEquals(left, now.estimatedRemainingMillis() / 1000.0, left / 3 + SLACK_SECONDS.get(solve.seed()), where + ": seconds left");
		}
		assertEquals(Stage.READY, shown.getLast().stage());
		assertEquals(100, bar);
	}

	private static List<Solve> recorded() throws IOException {
		var solves = new ArrayList<Solve>();
		try (var in = FullModeRecordedSolvesTest.class.getResourceAsStream("/hydrology/full-solves.tsv")) {
			for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
				String[] field = line.split("\t");
				if (line.startsWith("#")) continue;
				if (field[0].equals("land")) {
					var lattice = new PreparationLattice(0, 0, Integer.parseInt(field[4]), Integer.parseInt(field[2]), Integer.parseInt(field[3]), true);
					solves.add(new Solve(field[1], field[6], new Workload(lattice, OptionalLong.of(Long.parseLong(field[5])), 256, OptionalLong.empty()),
						new ArrayList<>()));
				} else {
					solves.getLast().reports().add(new Report(Stage.valueOf(field[0]), Double.parseDouble(field[1]), Long.parseLong(field[2])));
				}
			}
		}
		return solves;
	}
}
