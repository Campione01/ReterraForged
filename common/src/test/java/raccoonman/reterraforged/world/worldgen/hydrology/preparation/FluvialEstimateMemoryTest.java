package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;

/** Editor behavior with the same typed refusals returned by the preparation service. */
public class FluvialEstimateMemoryTest {
	private static final FluvialEstimateSession.Forecast TIME = new FluvialEstimateSession.Forecast(
		new FullModePreparationEstimate.WallSeconds(1, 2, 3), 1);

	private static FluvialEstimateSession.Inputs inputs(String settings, boolean rills) {
		var draft = new FluvialDraft(42, "terrain", settings, 0, 0, false, 1, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, rills, 0);
		return FluvialEstimateSession.Inputs.of(draft, FluvialErosionSettings.makeDefault(), draft.spawnType(),
			new FluvialEstimateSession.Placement(1, true), null,
			(seed, input, fromX, fromZ, toX, toZ) -> false);
	}

	/** Supply the editor tests with a genuine forecast from the package-private service factory. */
	public static FluvialPreparationRefusedException forecastRefusal() {
		return FluvialPreparationRefusedException.memoryForecast(7L << 30, 6L << 30, false);
	}

	/** The refusal a Start gets from live admission: ordinary memory advice, with no forecast behind it. */
	public static FluvialPreparationRefusedException admissionRefusal() {
		return FluvialPreparationRefusedException.notEnoughMemory(FluvialQuality.DETAILED, 1250, 600, null);
	}

	private static TranslatableContents description(Throwable failure) {
		return assertInstanceOf(TranslatableContents.class, FluvialMessages.describe(new IOException("wrapped", failure), "").getContents());
	}

	@Test
	void sameDraftCanStartWhenPressureClearsWithoutRepeatingTheEstimate() {
		var refusal = FluvialPreparationRefusedException.memoryForecast((6L << 30) + 1, 6L << 30, false);
		var key = inputs("settings", true);
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail("Unexpected estimate error", failure))) {
			var advice = new FluvialEstimateSession.Forecast(TIME.seconds(), TIME.islands(), refusal);
			session.update(key, cancel -> CompletableFuture.completedFuture(Optional.of(advice)));
			session.tick(false);
			assertEquals(FluvialEstimateSession.State.READY, session.state());
			assertEquals(TIME.seconds(), session.forecast().seconds());
			assertTrue(session.allowsStart(), "Start checks live pressure and may reuse a cached result");
			assertSame(refusal, session.memoryAdvice());
			session.update(key, cancel -> fail("No automatic retry every frame"));
			session.tick(false);
			assertSame(refusal, session.memoryAdvice(), "The estimate row keeps its full explanation for hover");
			var words = description(session.memoryAdvice());
			assertEquals("reterraforged.gui.fluvial.refusal.memoryForecast", words.getKey());
			assertArrayEquals(new Object[] { "6.5", "6" }, words.getArgs());
			session.startAccepted();
			session.startFinished(null);
			assertNull(session.memoryAdvice(), "A successful Start clears the old advice");
			assertTrue(session.allowsStart());
			assertEquals(1, session.starts());
		}
	}

	@Test
	void rillsRefreshMemoryEvenWhenTheTimeKeyIsUnchanged() {
		var on = inputs("settings", true);
		var off = inputs("settings", false);
		assertEquals(on.timing(), off.timing());
		var refusal = forecastRefusal();
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure))) {
			session.update(on, cancel -> CompletableFuture.failedFuture(refusal));
			session.tick(false);
			assertSame(refusal, session.memoryAdvice());
			session.update(off, cancel -> CompletableFuture.completedFuture(Optional.of(TIME)));
			assertNull(session.memoryAdvice(), "Turning off rills invalidates the old peak");
			assertFalse(session.allowsStart(), "Wait for the changed draft's estimate");
			session.tick(false);
			assertSame(TIME, session.forecast());
			session.update(on, cancel -> CompletableFuture.failedFuture(refusal));
			session.tick(false);
			assertSame(refusal, session.memoryAdvice(), "Turning rills back on must check the larger working set");
			session.update(inputs("changed sediment settings", true), cancel -> CompletableFuture.completedFuture(Optional.of(TIME)));
			session.tick(false);
			assertNull(session.memoryAdvice());
			assertEquals(4, session.starts());
		}
	}

	@Test
	void startRefusalReplacesTheTimeEstimateAndStaysDistinctFromFreeMemory() {
		var refusal = FluvialPreparationRefusedException.memoryForecast(6L << 30, 6143L << 20, true);
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure))) {
			session.update(inputs("settings", false), cancel -> CompletableFuture.completedFuture(Optional.of(TIME)));
			session.tick(false);
			assertSame(TIME, session.forecast());
			session.startAccepted();
			session.startFinished(new IOException("Start", refusal));
			assertSame(refusal, session.memoryAdvice());
			assertNull(session.forecast());
			assertTrue(session.allowsStart());
			var words = description(session.memoryAdvice());
			assertEquals("reterraforged.gui.fluvial.refusal.memoryForecastLowerBound", words.getKey());
			assertArrayEquals(new Object[] { "6", "5.99" }, words.getArgs());

			var admission = FluvialPreparationRefusedException.notEnoughMemory(FluvialQuality.DETAILED, 1250, 600, null);
			session.startAccepted();
			session.startFinished(admission);
			var ordinary = description(session.memoryAdvice());
			assertEquals(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_MEMORY, ordinary.getKey());
			assertEquals(1250L, ordinary.getArgs()[1]);
			assertEquals(600L, ordinary.getArgs()[2]);
		}
	}

	@Test
	void theEstimateComesBackWhenTheSameDraftStartsAgainAfterARefusal() {
		var refusal = forecastRefusal();
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure))) {
			session.update(inputs("settings", false), cancel -> CompletableFuture.completedFuture(Optional.of(TIME)));
			session.tick(false);
			session.startAccepted();
			session.startFinished(new IOException("Start", refusal));
			assertSame(refusal, session.memoryAdvice());
			assertNull(session.forecast());
			assertEquals(FluvialEstimateSession.State.UNAVAILABLE, session.state());

			session.startAccepted();
			assertNull(session.memoryAdvice(), "The refusal text goes with the new Start");
			assertEquals(FluvialEstimateSession.State.READY, session.state(), "and the row never shows the failed estimate in between");
			assertSame(TIME, session.forecast());
			session.startFinished(null);
			assertEquals(FluvialEstimateSession.State.READY, session.state());
			assertSame(TIME, session.forecast());
			assertNull(session.memoryAdvice());
			assertEquals(1, session.starts(), "the estimate is restored, not run again");

			session.startAccepted();
			session.startFinished(new IOException("Start", refusal));
			assertSame(refusal, session.memoryAdvice(), "a later refusal replaces it again");
			session.startAccepted();
			session.startFinished(new IOException("Start", refusal));
			session.startAccepted();
			assertSame(TIME, session.forecast(), "even after a second refusal in a row");
		}
	}

	private static FluvialComputation idle() {
		return (draft, progress) -> new FluvialComputation.Job() {
			@Override public CompletableFuture<FluvialResult> completion() { return new CompletableFuture<>(); }
			@Override public void cancel() {}
		};
	}

	private static long initialRemaining(FluvialPreviewCoordinator coordinator) {
		return coordinator.liveProgress().estimatedRemainingMillis();
	}

	@Test
	void aRetriedStartCountsDownFromTheRestoredEstimateLikeTheFirstOne() {
		var refusal = forecastRefusal();
		var key = inputs("settings", false);
		var draft = new FluvialDraft(42, "terrain", "settings", 0, 0, false, 1, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, false, 0);
		var timed = new FluvialEstimateSession.Forecast(new FullModePreparationEstimate.WallSeconds(600, 700, 800), 1);
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure));
			 var first = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
			 var retried = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			session.update(key, cancel -> CompletableFuture.completedFuture(Optional.of(timed)));
			session.tick(false);
			first.updateDraft(true, draft);
			assertTrue(session.start(first, idle()));
			long expected = initialRemaining(first);
			assertTrue(expected > 0L, "a first Start counts down from the estimate");

			session.startFinished(new IOException("Start", refusal));
			assertNull(session.forecast());
			retried.updateDraft(true, draft);
			assertTrue(session.start(retried, idle()));
			assertEquals(expected, initialRemaining(retried), "the retried run shows the same time as a first Start of this draft");
			assertSame(timed, session.forecast());
		}
	}

	@Test
	void aStartWithoutAnEstimateOrForAnotherDraftCountsDownFromNothing() {
		var refusal = forecastRefusal();
		var draft = new FluvialDraft(42, "terrain", "settings", 0, 0, false, 1, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, false, 0);
		var timed = new FluvialEstimateSession.Forecast(new FullModePreparationEstimate.WallSeconds(600, 700, 800), 1);
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure));
			 var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			session.update(inputs("settings", false), cancel -> CompletableFuture.failedFuture(refusal));
			session.tick(false);
			coordinator.updateDraft(true, draft);
			assertTrue(session.start(coordinator, idle()));
			assertEquals(FluvialProgressSnapshot.ETA_ESTIMATING, initialRemaining(coordinator), "a draft that never had an estimate");
		}
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure));
			 var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			session.update(inputs("draft A", false), cancel -> CompletableFuture.completedFuture(Optional.of(timed)));
			session.tick(false);
			session.startAccepted();
			session.startFinished(new IOException("Start", refusal));
			session.update(inputs("draft B", false), cancel -> CompletableFuture.failedFuture(refusal));
			session.tick(false);
			coordinator.updateDraft(true, draft);
			assertTrue(session.start(coordinator, idle()));
			assertEquals(FluvialProgressSnapshot.ETA_ESTIMATING, initialRemaining(coordinator), "another draft never takes the old estimate");
		}
	}

	@Test
	void anEstimateThatNeverExistedIsNotInventedByAStart() {
		var refusal = forecastRefusal();
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure))) {
			session.update(inputs("settings", false), cancel -> CompletableFuture.failedFuture(refusal));
			session.tick(false);
			assertSame(refusal, session.memoryAdvice());
			session.startAccepted();
			assertNull(session.forecast());
			assertEquals(FluvialEstimateSession.State.UNAVAILABLE, session.state());
		}
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> {})) {
			session.update(inputs("settings", false), cancel -> CompletableFuture.failedFuture(new IOException("model failed")));
			session.tick(false);
			session.startAccepted();
			assertEquals(FluvialEstimateSession.State.UNAVAILABLE, session.state(), "a failed estimate stays failed");
			assertNull(session.forecast());
		}
	}

	@Test
	void aRestoredEstimateBelongsToTheDraftThatWasRefused() {
		var refusal = forecastRefusal();
		var other = new FluvialEstimateSession.Forecast(new FullModePreparationEstimate.WallSeconds(4, 5, 6), 2);
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure))) {
			session.update(inputs("draft A", false), cancel -> CompletableFuture.completedFuture(Optional.of(TIME)));
			session.tick(false);
			session.startAccepted();
			session.startFinished(new IOException("Start", refusal));
			session.update(inputs("draft B", false), cancel -> CompletableFuture.completedFuture(Optional.of(other)));
			assertEquals(FluvialEstimateSession.State.ESTIMATING, session.state());
			session.tick(false);
			session.startAccepted();
			assertSame(other, session.forecast(), "draft B never takes draft A's time");
			session.update(inputs("draft A", false), cancel -> CompletableFuture.completedFuture(Optional.empty()));
			session.startAccepted();
			assertNull(session.forecast());
			assertEquals(FluvialEstimateSession.State.ESTIMATING, session.state());

			session.update(inputs("draft C", false), cancel -> CompletableFuture.failedFuture(refusal));
			session.tick(false);
			assertSame(refusal, session.memoryAdvice());
			session.startAccepted();
			assertNull(session.forecast(), "draft C was refused by its own estimate, and has no time to restore");
			assertEquals(FluvialEstimateSession.State.UNAVAILABLE, session.state());
		}
	}

	@Test
	void firstStartResultArrivingAfterADraftChangeCannotReplaceTheNewEstimate() {
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail(failure))) {
			session.update(inputs("draft A", false), cancel -> CompletableFuture.completedFuture(Optional.of(TIME)));
			session.tick(false);
			session.startAccepted();
			session.update(inputs("draft B", false), cancel -> CompletableFuture.completedFuture(Optional.of(TIME)));
			session.tick(false);
			session.startFinished(forecastRefusal());
			assertNull(session.memoryAdvice(), "The first completion for A arrived after switching to B");
			assertSame(TIME, session.forecast());
			assertTrue(session.allowsStart());
		}
	}

	@Test
	void switchingToQuickHydrologyDropsTheFullAdviceShowsItsOwnAndNeverBlocksStart() {
		var refusal = forecastRefusal();
		var quickRefusal = forecastRefusal();
		var quick = new FluvialDraft(42, "terrain", "settings", 0, 0, false, 1, FluvialWorldPolicy.FOLLOWS_EXPLORATION, true, false, 0);
		try (var session = new FluvialEstimateSession(() -> 0, 0, ignored -> {})) {
			session.update("full", cancel -> CompletableFuture.failedFuture(refusal));
			session.tick(false);
			assertSame(refusal, session.memoryAdvice());
			session.update(quick, cancel -> CompletableFuture.failedFuture(quickRefusal));
			assertNull(session.memoryAdvice(), "the full-mode advice does not describe Quick Hydrology");
			assertTrue(session.allowsStart());
			session.tick(false);
			assertSame(quickRefusal, session.memoryAdvice(), "Quick Hydrology's own memory check reaches the row");
			assertEquals(FluvialEstimateSession.State.HIDDEN, session.state(), "but it has no time line");
			assertTrue(session.allowsStart());
		}
	}
}
