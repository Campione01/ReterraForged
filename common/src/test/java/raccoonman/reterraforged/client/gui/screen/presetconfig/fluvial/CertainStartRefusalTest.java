package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.EditorAdmissionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.EditorMemory;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;

// A Start the row's own admission proves the heap can never hold is refused at once: nothing is submitted, and the panel, the row
// and the log say what a refused run says. A Start that might still fit runs as before.
class CertainStartRefusalTest {
	private static final long GIB = 1L << 30;
	private static final long MAX = 4 * GIB;
	private static final long USED = 371_925_832L;
	private static final long OWNER_PEAK = 5_115_114_023L;

	private final List<String> lines = new ArrayList<>();
	private final FluvialPreviewCoordinator coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L, this.lines::add);
	private final Balanced computation = new Balanced();
	private final FluvialEstimateSession session = new FluvialEstimateSession(() -> 0L, 0L, failure -> { throw new AssertionError(failure); });

	private static FluvialDraft draft(boolean quick, int islands, FluvialWorldPolicy policy) {
		return new FluvialDraft(42L, "input-a", "settings-a", 0, 0, true, islands, policy, quick, true, 0);
	}

	private static FluvialPreparationRefusedException refusal(boolean quick, long required) {
		var heap = new EditorMemory.Heap(MAX, USED, 0L, Long.MAX_VALUE, true, true);
		var selected = new EditorMemory.Option(FluvialQuality.BALANCED, quick, required, heap.availableBytes(quick), 6_124_270_035L);
		return EditorAdmissionFixture.refusal(new EditorMemory(heap, selected, List.of()));
	}

	// The row shows the advice of a finished estimate: with a time in full mode, alone in Quick Hydrology.
	private FluvialPreparationRefusedException shown(FluvialDraft draft, long required) {
		var advice = refusal(draft.fastMode(), required);
		this.session.update(draft, cancelled -> draft.fastMode() ? CompletableFuture.failedFuture(advice)
			: CompletableFuture.completedFuture(Optional.of(new FluvialEstimateSession.Forecast(new WallSeconds(600, 700, 900), 1, advice))));
		this.session.tick(false);
		assertSame(advice, this.session.memoryAdvice());
		this.coordinator.updateDraft(true, draft);
		return advice;
	}

	@Test
	void aStartTheHeapCanNeverHoldSubmitsNothingAndShowsTheRefusal() {
		var advice = this.shown(draft(false, 1, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY), OWNER_PEAK);
		assertTrue(this.session.allowsStart());
		for (int press = 1; press <= 2; press++) {
			assertTrue(this.session.start(this.coordinator, this.computation));
			assertEquals(List.of(), this.computation.started, "nothing is submitted");
			assertEquals(FluvialPreviewState.FAILED, this.coordinator.state());
			assertSame(advice, this.coordinator.display().failure(), "the panel shows the row's refusal");
			assertTrue(this.coordinator.display().draftBound());
			assertSame(advice, this.session.memoryAdvice(), "the row keeps the same explanation");
			assertEquals(FluvialEstimateSession.State.UNAVAILABLE, this.session.state());
			assertEquals(press, this.lines.size());
			String line = this.lines.getLast();
			assertTrue(line.startsWith("REALISTIC editor failure: stage=START mode=FULL quality=BALANCED cause="), line);
			assertTrue(line.contains("Full hydrology needs at least 6144 MiB of heap, configured 4096 MiB"), line);
		}
	}

	@Test
	void aStartThatMightStillFitRunsAsBefore() {
		// Short of the free heap now, but within the heap less its reserve: a later measurement could admit it.
		this.shown(draft(false, 1, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY), MAX - MAX / 10 - (64L << 20));
		assertTrue(this.session.start(this.coordinator, this.computation));
		assertEquals(1, this.computation.started.size());
		assertEquals(FluvialPreviewState.COMPUTING, this.coordinator.state());
		assertNull(this.session.memoryAdvice(), "the run's own check replaces the advice");
		assertEquals(List.of(), this.lines);
	}

	@Test
	void quickHydrologyKeepsItsLargerReserve() {
		long required = MAX - MAX / 10 - (64L << 20);
		var full = draft(false, 1, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY);
		assertFalse(refusal(false, required).editorMemory().selectedNeverFits(), "full mode keeps a tenth free");
		var advice = this.shown(draft(true, 1, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY), required);
		assertSame(advice, this.session.certainRefusal(this.coordinator.draft()), "Quick Hydrology keeps a fifth of the heap free");
		assertNull(this.session.certainRefusal(full), "a full-mode draft is not judged by Quick Hydrology's admission");
		assertTrue(this.session.start(this.coordinator, this.computation));
		assertEquals(List.of(), this.computation.started);
		assertTrue(this.lines.getLast().contains("stage=START mode=QUICK"), this.lines.getLast());
	}

	@Test
	void severalIslandsAreRefusedAtOnceOnlyWhenTheStartComputesTheSpawnIslandAlone() {
		this.shown(draft(false, 3, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY), OWNER_PEAK);
		assertNull(this.session.certainRefusal(this.coordinator.draft()), "a budgeted Start may admit just the spawn island");
		assertTrue(this.session.start(this.coordinator, this.computation));
		assertEquals(1, this.computation.started.size());
		assertNull(this.coordinator.display().failure());

		var session = new FluvialEstimateSession(() -> 0L, 0L, failure -> { throw new AssertionError(failure); });
		var spawnFirst = draft(false, 3, FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		var advice = refusal(false, OWNER_PEAK);
		session.update(spawnFirst, cancelled -> CompletableFuture.completedFuture(
			Optional.of(new FluvialEstimateSession.Forecast(new WallSeconds(600, 700, 900), 1, advice))));
		session.tick(false);
		assertSame(advice, session.certainRefusal(spawnFirst), "a spawn-first Start computes one island, as its estimate did");
	}

	private static final class Balanced implements FluvialComputation {
		final List<FluvialDraft> started = new ArrayList<>();

		@Override
		public String quality() {
			return "BALANCED";
		}

		@Override
		public Job start(FluvialDraft request, java.util.function.Consumer<FluvialProgressSnapshot> progress) {
			this.started.add(request);
			return new FluvialPreviewCoordinatorTest.FakeJob(progress);
		}
	}
}
