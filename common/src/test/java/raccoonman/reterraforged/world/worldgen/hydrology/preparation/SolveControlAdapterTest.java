package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;

class SolveControlAdapterTest {
	@Test
	void evolutionCompletesOnlyWhenTheNetworkActuallyStarts() {
		var events = new ArrayList<Event>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> events.add(new Event(stage, fraction)), 0.95);
		adapter.progress("erosion", 0.0);
		adapter.progress("erosion", 0.5);
		adapter.progress("erosion", 1.0);
		assertEquals(List.of(new Event(Stage.EVOLUTION, 0.0), new Event(Stage.EVOLUTION, 0.475), new Event(Stage.EVOLUTION, 0.95)), events);
		adapter.progress("network", 0.0);
		adapter.progress("network", 1.0);
		adapter.progress("statistics", 0.0);
		adapter.progress("statistics", 1.0);
		assertEquals(List.of(new Event(Stage.EVOLUTION, 1.0), new Event(Stage.NETWORK, 0.0), new Event(Stage.NETWORK, 1.0)), events.subList(3, events.size()));
	}

	@Test
	void cancellationDuringSettlingCannotAnnounceEvolutionCompletionOrNetwork() {
		var cancelled = new AtomicBoolean();
		var events = new ArrayList<Event>();
		var adapter = new SolveControlAdapter(cancelled::get, (stage, fraction) -> events.add(new Event(stage, fraction)));
		adapter.progress("erosion", 1.0);
		cancelled.set(true);
		assertThrows(CancellationException.class, adapter::check, "the core can stop at a settling checkpoint");
		assertThrows(CancellationException.class, () -> adapter.progress("network", 0.0));
		assertEquals(1, events.size());
		assertEquals(Stage.EVOLUTION, events.getFirst().stage());
		assertTrue(events.getFirst().fraction() < 1.0);
	}

	@Test
	void emptyCoreSolveStopsAtExclusionWithoutInventingLaterProgress() {
		var events = new ArrayList<Event>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> events.add(new Event(stage, fraction)));
		var input = new HydrologyInput(0, 0, 8, 3, 3, 0.0, new float[9], new byte[9], new byte[9], new float[9], new float[9],
			ErosionParameters.builder().set("seaLevel", "0").build(), new ChannelNetwork.Parameters(), new ReadParameters(), adapter);
		assertTrue(HydrologySolver.solve(input).empty);
		assertEquals(List.of(new Event(Stage.EXCLUSION, 0.0), new Event(Stage.EXCLUSION, 1.0)), events);
		assertFalse(events.stream().anyMatch(event -> event.stage() == Stage.READY));
	}

	@Test
	void fiveDProgressCompletesStoredFormOnlyAfterTheSolveFinishes() {
		var events = new ArrayList<Event>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> events.add(new Event(stage, fraction)), 0.95);
		var control = adapter.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
		// The d-11 core's order: HydrologySolver.solveLevel, TerraceDrainage.certify, then DrainageJoins.certify after the solve.
		control.progress("erosion", 1.0);
		control.progress("network", 0.0);
		control.progress("belt planing", 0.0);
		control.progress("belt planing", 1.0);
		control.progress("belt outlets", 0.0);
		control.progress("belt outlets", 0.5);
		control.progress("belt outlets", 1.0);
		control.progress("network", 1.0);
		control.progress("statistics", 0.0);
		control.progress("statistics", 1.0);
		control.progress("stored form", 0.0);
		control.progress("terrace drainage", 0.0);
		control.progress("terrace drainage", 1.0);
		control.progress("stored form", 1.0);
		control.progress("drainage joins", 0.0);
		control.progress("drainage joins", 1.0);
		var beforeFinish = List.of(new Event(Stage.EVOLUTION, 0.95), new Event(Stage.EVOLUTION, 1.0),
			new Event(Stage.NETWORK, 0.0), new Event(Stage.NETWORK, 0.25), new Event(Stage.NETWORK, 0.75),
			new Event(Stage.NETWORK, 0.75), new Event(Stage.NETWORK, 0.8125), new Event(Stage.NETWORK, 0.875), new Event(Stage.NETWORK, 1.0),
			new Event(Stage.STORED_FORM, 0.0), new Event(Stage.STORED_FORM, 0.25), new Event(Stage.STORED_FORM, 0.375),
			new Event(Stage.STORED_FORM, 0.5), new Event(Stage.STORED_FORM, 0.5), new Event(Stage.STORED_FORM, 0.75));
		assertEquals(beforeFinish, events);
		assertMonotone(events);
		control.finishSolve();
		control.finishSolve();
		assertEquals(beforeFinish.size() + 1, events.size());
		assertEquals(new Event(Stage.STORED_FORM, 1.0), events.getLast());
		assertMonotone(events);
		assertEquals(1, events.stream().filter(event -> event.stage() == Stage.NETWORK && event.fraction() == 1.0).count(),
			"only the network's own completion reaches 1.0");
	}

	@Test
	void stagesTheD11CoreNoLongerEmitsAreRefused() {
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> {}, 0.95);
		for (String retired : List.of("terrace seams", "drainage seams")) {
			var refused = assertThrows(IllegalArgumentException.class, () -> adapter.progress(retired, 0.5), retired);
			assertEquals("Unknown core solve stage: " + retired, refused.getMessage());
		}
	}

	@Test
	void aViolationIsReportedOnceAndTheSolveGoesOn() {
		var warnings = new ArrayList<String>();
		var adapter = new SolveControlAdapter(() -> false, (stage, fraction) -> {}, 0.95, warnings::add);
		var control = adapter.controlled(PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
		// At most one call per finishing stage: the belt outlets and the terrace drainage.
		control.violation("Belt outlets: 3 columns stay closed deeper than 4.0 blocks after all restored ground was taken back (65 measures)");
		adapter.violation("Terrace drainage: 2 columns stay closed by treads after all treads were taken back (9 measures)");
		assertEquals(List.of("Belt outlets: 3 columns stay closed deeper than 4.0 blocks after all restored ground was taken back (65 measures)",
			"Terrace drainage: 2 columns stay closed by treads after all treads were taken back (9 measures)"), warnings);
	}

	private static void assertMonotone(List<Event> events) {
		for (int i = 1; i < events.size(); i++) {
			Event before = events.get(i - 1), after = events.get(i);
			int order = Integer.compare(after.stage().ordinal(), before.stage().ordinal());
			assertTrue(order > 0 || order == 0 && after.fraction() >= before.fraction(), "progress went back at " + i + ": " + events);
		}
	}

	private record Event(Stage stage, double fraction) {}
}
