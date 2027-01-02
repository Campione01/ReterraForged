package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.MemoryDecision;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;

/** The transition table of PIPELINE-SPEC 4.2, row by row, and the rule that a result that is not current is never drawn. */
class FluvialPreviewCoordinatorTest {
	static final FluvialDraft DRAFT = new FluvialDraft(42L, "input-a", "settings-a", 100, 200);
	static final FluvialDraft OTHER_SETTINGS = new FluvialDraft(42L, "input-a", "settings-b", 100, 200);
	static final FluvialDraft OTHER_SEED = new FluvialDraft(43L, "input-a", "settings-a", 100, 200);
	static final FluvialDraft MOVED_ON_ISLAND = new FluvialDraft(42L, "input-a", "settings-a", 150, 250);
	static final FluvialDraft MOVED_OFF_ISLAND = new FluvialDraft(42L, "input-a", "settings-a", 5000, 5000);
	static final FluvialDraft OTHER_ISLANDS = new FluvialDraft(42L, "input-a", "settings-a", 100, 200, false, 3);

	final AtomicLong now = new AtomicLong();
	final FluvialPreviewCoordinator coordinator = new FluvialPreviewCoordinator(Runnable::run, this.now::get);
	final FakeComputation computation = new FakeComputation();

	@Test
	void switchingRealisticOnPicksTheStateFromTheHeldResult() {
		this.coordinator.updateDraft(true, DRAFT);
		assertEquals(FluvialPreviewState.NO_RESULT, this.coordinator.state(), "no result: NO_RESULT");
		FakeResult result = this.readyWith("hash-1");
		this.coordinator.updateDraft(false, DRAFT);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "off keeps the state");
		assertNull(this.coordinator.drawnOverlay(), "off draws no overlay");
		assertEquals(FluvialPreviewCoordinator.NO_OVERLAY, this.coordinator.drawnIdentity());
		assertFalse(this.coordinator.readyFor(DRAFT), "off cannot publish a REALISTIC result");
		assertEquals(0, result.released.get(), "off keeps the result");

		this.coordinator.updateDraft(true, DRAFT);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "on again with a matching result: READY");
		this.coordinator.updateDraft(false, OTHER_SETTINGS);
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state(), "on again with another draft: STALE");
	}

	@Test
	void aResultIsOnlyOldForThePresetItWasComputedFor() {
		this.coordinator.editing("first");
		FakeResult result = this.readyWith("hash-1");
		assertTrue(this.coordinator.hasResult());
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state());

		this.coordinator.editing("second");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.NO_RESULT, this.coordinator.state(), "nothing has been computed for it yet");
		assertFalse(this.coordinator.hasResult());
		this.coordinator.updateDraft(true, DRAFT);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "the very same land needs no second computation");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.NO_RESULT, this.coordinator.state());

		assertTrue(this.coordinator.start(this.computation));
		this.computation.last().completion.completeExceptionally(new IllegalStateException("broken"));
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state(), "its own failure is shown, not the result of the other one");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state(), "and stays");

		this.coordinator.editing("first");
		this.coordinator.updateDraft(true, DRAFT);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "the first preset has its result back");
		assertEquals(0, result.released.get());
	}

	@Test
	void aResultGoesWithItsPresetToAnotherName() {
		this.coordinator.editing("shipped");
		this.readyWith("hash-1");
		this.coordinator.renamed("shipped", "copy");
		this.coordinator.editing("copy");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state(), "still its own, only old");

		this.coordinator.editing("shipped");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.NO_RESULT, this.coordinator.state(), "nothing has been computed for whichever has the old name now");
		assertFalse(this.coordinator.hasResult());
	}

	@Test
	void aChangedIdentityMarksStaleAndStopsDrawingAndRevertingRestoresReady() {
		FakeResult result = this.readyWith("hash-1");
		assertNotNull(this.coordinator.drawnOverlay());
		assertEquals("hash-1", this.coordinator.drawnIdentity());

		for (FluvialDraft changed : List.of(OTHER_SETTINGS, OTHER_SEED, MOVED_OFF_ISLAND, OTHER_ISLANDS)) {
			this.coordinator.updateDraft(true, changed);
			assertEquals(FluvialPreviewState.STALE, this.coordinator.state(), "changed: " + changed);
			assertNull(this.coordinator.drawnOverlay(), "a stale result is not drawn");
			assertEquals(FluvialPreviewCoordinator.NO_OVERLAY, this.coordinator.drawnIdentity());
			assertFalse(this.coordinator.readyFor(changed));
			this.coordinator.updateDraft(true, DRAFT);
			assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "reverted: READY without a new run");
			assertNotNull(this.coordinator.drawnOverlay());
		}
		this.coordinator.updateDraft(true, MOVED_ON_ISLAND);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "a spawn moved on island 0 keeps the result current");
		assertTrue(this.coordinator.readyFor(MOVED_ON_ISLAND));
		assertEquals(1, this.computation.started.size(), "no change ever starts work");
		assertEquals(0, result.released.get());
	}

	@Test
	void startIsAllowedFromEveryRestingStateAndHidesThePreviousResult() {
		// NO_RESULT
		this.coordinator.updateDraft(true, DRAFT);
		assertTrue(this.coordinator.start(this.computation));
		assertEquals(FluvialPreviewState.COMPUTING, this.coordinator.state());
		// FAILED
		this.computation.last().completion.completeExceptionally(new IllegalStateException("boom"));
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state());
		assertEquals("boom", this.coordinator.error());
		assertTrue(this.coordinator.start(this.computation));
		// CANCELLED
		this.coordinator.cancel();
		this.computation.last().completion.completeExceptionally(new CancellationException());
		assertEquals(FluvialPreviewState.CANCELLED, this.coordinator.state());
		assertTrue(this.coordinator.start(this.computation));
		this.publish(this.computation.last(), "hash-1");
		// READY
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		assertTrue(this.coordinator.start(this.computation), "Recompute");
		assertEquals(FluvialPreviewState.COMPUTING, this.coordinator.state());
		assertNull(this.coordinator.drawnOverlay(), "the previous result is held but not drawn while computing");
		this.computation.last().completion.completeExceptionally(new IllegalStateException("second"));
		// STALE
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
		assertTrue(this.coordinator.start(this.computation));
		assertEquals(FluvialPreviewState.COMPUTING, this.coordinator.state());
	}

	@Test
	void startNeedsRealisticADraftAndAnIdleCoordinator() {
		assertFalse(this.coordinator.start(this.computation), "REALISTIC off");
		this.coordinator.updateDraft(true, null);
		assertFalse(this.coordinator.start(this.computation), "no draft");
		this.coordinator.updateDraft(true, DRAFT);
		assertTrue(this.coordinator.start(this.computation));
		assertFalse(this.coordinator.start(this.computation), "COMPUTING is busy");
		this.coordinator.cancel();
		assertEquals(FluvialPreviewState.CANCELLING, this.coordinator.state());
		assertTrue(this.coordinator.state().busy());
		assertFalse(this.coordinator.start(this.computation), "CANCELLING is busy until the run has stopped");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.CANCELLING, this.coordinator.state(), "a draft change while busy changes nothing");
		assertEquals(1, this.computation.started.size(), "one run at a time");
	}

	@Test
	void cancellingWaitsForTheRunAndFallsBackToThePreviousResult() {
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start(this.computation);
		FakeJob first = this.computation.last();
		first.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.DOMAIN, 0.5D, 0.4D, 10L, 100L));
		this.coordinator.cancel();
		assertTrue(first.cancelled, "the run is asked to stop");
		assertEquals(FluvialPreviewState.CANCELLING, this.coordinator.state());
		first.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.SAMPLING, 0.5D, 0.6D, 20L, 100L));
		assertEquals(0.4D, this.coordinator.progress().totalProgress(), "progress is frozen while cancelling");
		FakeResult late = new FakeResult("late", DRAFT);
		first.completion.complete(late);
		assertEquals(FluvialPreviewState.CANCELLED, this.coordinator.state(), "no previous result: CANCELLED");
		assertEquals(1, late.released.get(), "a result that arrives after Cancel is released, not published");

		this.coordinator.start(this.computation);
		this.publish(this.computation.last(), "hash-1");
		this.coordinator.start(this.computation);
		this.coordinator.cancel();
		this.computation.last().completion.completeExceptionally(new CancellationException());
		assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "with a previous current result: READY");
		this.coordinator.start(this.computation);
		this.coordinator.cancel();
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		this.computation.last().completion.completeExceptionally(new IllegalStateException("stopped"));
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state(), "re-evaluated against the draft of now");
	}

	@Test
	void aFailedRunWithCurrentResultReportsItsReasonUntilNextStart() {
		FakeResult previous = this.readyWith("hash-1");
		assertTrue(this.coordinator.start(this.computation));
		var failure = new IOException("solver failed");
		assertTrue(this.computation.last().completion.completeExceptionally(new CompletionException(failure)));
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		assertEquals("solver failed", this.coordinator.error());
		assertSame(failure, this.coordinator.failure());
		assertEquals("hash-1", this.coordinator.drawnIdentity());
		assertSame(previous, this.coordinator.readyResult(DRAFT));
		assertEquals(0, previous.released.get());
		this.assertNextStartClearsFailure();
	}

	@Test
	void aFailedRunWithStaleResultReportsItsReasonUntilNextStart() {
		FakeResult previous = this.readyWith("hash-1");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertTrue(this.coordinator.start(this.computation));
		var failure = new IOException("changed settings failed");
		assertTrue(this.computation.last().completion.completeExceptionally(new CompletionException(failure)));
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
		assertTrue(this.coordinator.hasResult());
		assertTrue(this.coordinator.failedWithThisDraft());
		assertNull(this.coordinator.drawnResult());
		assertEquals("changed settings failed", this.coordinator.error());
		assertSame(failure, this.coordinator.failure());
		assertFalse(this.coordinator.display().draftBound(), "An ordinary failure is kept for every draft");
		assertEquals(0, previous.released.get());

		this.coordinator.updateDraft(true, DRAFT);
		assertFalse(this.coordinator.failedWithThisDraft(), "other settings have failed");
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		assertEquals("changed settings failed", this.coordinator.error());
		assertSame(failure, this.coordinator.failure());
		assertSame(failure, this.coordinator.display().failure(), "Only a forecast is specific to a draft");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
		this.assertNextStartClearsFailure();
	}

	private void assertNextStartClearsFailure() {
		assertTrue(this.coordinator.start((draft, progress) -> {
			assertEquals(FluvialPreviewState.COMPUTING, this.coordinator.state());
			assertEquals("", this.coordinator.error());
			assertNull(this.coordinator.failure());
			return this.computation.start(draft, progress);
		}));
	}

	@Test
	void onlyThePreviewOnDisplayIsWaitedFor() {
		for (boolean threeDimensional : new boolean[] { false, true }) {
			this.coordinator.setPreviewsOnDisplay(!threeDimensional, threeDimensional);
			this.coordinator.updateDraft(true, DRAFT);
			this.coordinator.start(this.computation);
			String hash = "3D " + threeDimensional;
			this.computation.last().completion.complete(new FakeResult(hash, DRAFT));
			this.coordinator.frameShown(!threeDimensional, hash);
			assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state(), "a last frame of the one that has gone does not count");
			this.coordinator.frameShown(threeDimensional, hash);
			assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		}
	}

	@Test
	void aSwitchToAPreviewThatHasShownTheResultPublishesIt() {
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start(this.computation);
		this.computation.last().completion.complete(new FakeResult("hash-1", DRAFT));
		this.coordinator.setPreviewsOnDisplay(true, false);
		this.coordinator.frameShown(true, "hash-1");
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state());
		this.coordinator.setPreviewsOnDisplay(false, true);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
	}

	@Test
	void publishingNeedsBothFramesWithTheNewIdentity() {
		FakeResult previous = this.readyWith("hash-1");
		this.coordinator.start(this.computation);
		FakeResult fresh = new FakeResult("hash-2", DRAFT);
		this.computation.last().completion.complete(fresh);
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state());
		assertEquals("hash-2", this.coordinator.drawnIdentity(), "the previews regenerate with the new overlay");
		this.coordinator.frameShown(false, "hash-1");
		this.coordinator.frameShown(true, FluvialPreviewCoordinator.NO_OVERLAY);
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state(), "frames of older contexts do not count");
		this.coordinator.frameShown(false, "hash-2");
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state(), "one frame is not enough");
		this.coordinator.frameShown(true, "hash-2");
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		assertEquals(1, previous.released.get(), "the replaced result is released");
		assertSame(fresh, this.coordinator.readyResult(DRAFT));
	}

	@Test
	void aFailedFrameOrATimeoutFailsThePublication() {
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start(this.computation);
		FakeResult fresh = new FakeResult("hash-2", DRAFT);
		this.computation.last().completion.complete(fresh);
		this.coordinator.frameFailed(new IOException("overlay could not be opened"));
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state());
		assertEquals(1, fresh.released.get());
		assertNull(this.coordinator.drawnOverlay());

		this.coordinator.start(this.computation);
		FakeResult slow = new FakeResult("hash-3", DRAFT);
		this.computation.last().completion.complete(slow);
		this.coordinator.frameShown(false, "hash-3");
		this.now.addAndGet(FluvialPreviewCoordinator.PUBLICATION_TIMEOUT_MILLIS);
		this.coordinator.tick();
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state(), "not yet");
		this.now.incrementAndGet();
		this.coordinator.tick();
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state(), "30 s without both frames");
		assertEquals(1, slow.released.get());
	}

	@Test
	void afterAFailedPictureTheOlderResultFitsAgainOnceItsSettingsAreBack() {
		FakeResult older = this.readyWith("hash-1");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertTrue(this.coordinator.start(this.computation));
		this.computation.last().completion.complete(new FakeResult("hash-2", OTHER_SETTINGS, true));
		this.coordinator.frameFailed(new IOException("overlay could not be opened"));
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state());
		assertTrue(this.coordinator.display().previewFailed(), "the picture has failed, not the computation");
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state(), "the reason stays while nothing is changed");

		this.coordinator.updateDraft(true, DRAFT);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		assertSame(older, this.coordinator.readyResult(DRAFT));
		assertEquals("hash-1", this.coordinator.drawnIdentity());
		assertEquals(0, older.released.get());

		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
		assertTrue(this.coordinator.failedWithThisDraft(), "and is there again for the settings that failed");
		assertTrue(this.coordinator.display().previewFailed(), "with the same title");
	}

	@Test
	void verifiedTimeoutPromotesOnlyTheMatchingDraftAndClearsAfterBothFrames() {
		var previous = this.readyWith("old");
		var current = publishUntilTimeout(true);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		assertSame(current, this.coordinator.readyResult(DRAFT));
		assertTrue(this.coordinator.readyFor(DRAFT));
		assertEquals(1, previous.released.get());
		assertEquals(0, current.released.get());
		assertNull(this.coordinator.failure());
		assertEquals("", this.coordinator.error());
		assertTrue(this.coordinator.display().previewNotice() instanceof FluvialPreviewCoordinator.PreviewTimeout);
		this.coordinator.frameShown(true, "old");
		this.coordinator.frameShown(false, "new");
		assertNotNull(this.coordinator.display().previewNotice());
		this.coordinator.frameShown(true, "new");
		assertNull(this.coordinator.display().previewNotice());
		assertSame(current, this.coordinator.readyResult(DRAFT));

		// Removing verification sends the identical timeout through the old failPublication path.
		var discarded = publishUntilTimeout(false);
		assertThrows(AssertionError.class, () -> assertSame(discarded, this.coordinator.readyResult(DRAFT)));
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state());
		assertEquals(1, discarded.released.get());
		assertNull(this.coordinator.display().previewNotice());
	}

	private FakeResult publishUntilTimeout(boolean verified) {
		this.coordinator.start(this.computation);
		var result = new FakeResult("new", DRAFT, verified);
		this.computation.last().completion.complete(result);
		this.now.addAndGet(FluvialPreviewCoordinator.PUBLICATION_TIMEOUT_MILLIS + 1);
		this.coordinator.tick();
		return result;
	}

	@Test
	void verifiedFrameMemoryFailureKeepsTheResultButAnUnverifiedOneIsReleased() {
		var memory = new IOException("frame", new OutOfMemoryError("Direct buffer memory"));
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start(this.computation);
		var result = new FakeResult("verified", DRAFT, true);
		this.computation.last().completion.complete(result);
		this.coordinator.frameFailed(memory);
		assertSame(result, this.coordinator.readyResult(DRAFT));
		assertTrue(FluvialMessages.memoryFailure(this.coordinator.display().previewNotice()));
		assertFalse(this.coordinator.display().previewFailed());
		assertEquals(0, result.released.get());
		this.coordinator.frameShown(true, "verified");
		this.coordinator.frameShown(false, "verified");
		assertNull(this.coordinator.display().previewNotice());

		this.coordinator.start(this.computation);
		var unverified = new FakeResult("unverified", DRAFT);
		this.computation.last().completion.complete(unverified);
		this.coordinator.frameFailed(memory);
		assertEquals(FluvialPreviewState.FAILED, this.coordinator.state());
		assertFalse(this.coordinator.display().previewFailed());
		assertEquals(1, unverified.released.get());
		assertThrows(AssertionError.class, () -> assertSame(unverified, this.coordinator.readyResult(DRAFT)));
	}

	@Test
	void changedDraftStaysStaleAndALateTypedMemoryFailureReplacesTheLoadingNotice() {
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start(this.computation);
		this.computation.last().completion.complete(new FakeResult("verified", DRAFT, true));
		this.coordinator.updateDraft(true, OTHER_SETTINGS);
		this.now.addAndGet(FluvialPreviewCoordinator.PUBLICATION_TIMEOUT_MILLIS + 1);
		this.coordinator.tick();
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
		assertThrows(AssertionError.class, () -> assertTrue(this.coordinator.readyFor(OTHER_SETTINGS)));
		assertNull(this.coordinator.display().previewNotice());
		this.coordinator.updateDraft(true, DRAFT);
		var failure = FluvialPreparationRefusedException.previewMemory(new OutOfMemoryError("Java heap space"));
		this.coordinator.frameFailed(failure);
		assertSame(failure, this.coordinator.display().previewNotice().getCause());
		assertTrue(this.coordinator.readyFor(DRAFT));
	}

	@Test
	void timeoutListsOnlyMissingCurrentFramesAndReportsOnce() {
		for (String missing : List.of("2D", "3D", "2D,3D")) {
			List<String> lines = new ArrayList<>();
			try (var editor = new FluvialPreviewCoordinator(Runnable::run, this.now::get, lines::add)) {
				editor.updateDraft(true, DRAFT);
				editor.start(this.computation);
				this.computation.last().completion.complete(new FakeResult("fresh", DRAFT));
				editor.frameShown(false, missing.contains("2D") ? "stale" : "fresh");
				editor.frameShown(true, missing.contains("3D") ? "stale" : "fresh");
				this.now.addAndGet(FluvialPreviewCoordinator.PUBLICATION_TIMEOUT_MILLIS + 1);
				editor.tick();
				editor.tick();
				assertTrue(editor.failure() instanceof FluvialPreviewCoordinator.PreviewTimeout);
				assertEquals(1, lines.size());
				String suffix = "missingFrames=" + missing;
				String line = lines.getFirst();
				assertTrue(line.endsWith(suffix));
				assertThrows(AssertionError.class, () -> assertTrue(line.substring(0, line.indexOf("missingFrames=")).endsWith(suffix)));
			}
		}
	}

	@Test
	void frameFailureKeepsItsCauseAndReportsOnlyTheFirstFrame() {
		List<String> lines = new ArrayList<>();
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, this.now::get, lines::add)) {
			editor.updateDraft(true, DRAFT);
			editor.start(this.computation);
			this.computation.last().completion.complete(new FakeResult("fresh", DRAFT));
			var error = new CompletionException(new IOException("frame\nfailed", new OutOfMemoryError("Direct buffer memory")));
			editor.frameFailed(error);
			editor.frameFailed(new IOException("other pane"));
			assertSame(error, editor.failure().getCause());
			assertTrue(FluvialMessages.refused(editor.display().failure()));
			assertEquals(1, lines.size());
			String line = lines.getFirst();
			assertTrue(line.contains("stage=PUBLISHING mode=FULL"));
			assertTrue(line.contains("CompletionException") && line.contains("IOException") && line.contains("OutOfMemoryError"));
			assertEquals(1, line.lines().count());
			var textOnly = new FluvialPreviewCoordinator.PreviewFailure(new IOException(error.getMessage()));
			assertThrows(AssertionError.class, () -> assertTrue(FluvialMessages.refused(textOnly)));
		}
	}

	@Test
	void computationReportsTheFrozenQualityAndLastStage() {
		List<String> lines = new ArrayList<>();
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, this.now::get, lines::add)) {
			editor.updateDraft(true, DRAFT);
			var job = new FakeJob(ignored -> {});
			editor.start(new FluvialComputation() {
				@Override public String quality() { return "BALANCED"; }
				@Override public Job start(FluvialDraft request, Consumer<FluvialProgressSnapshot> progress) {
					progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.CENSUS, 0, 0, 0, -1));
					return job;
				}
			});
			editor.updateDraft(true, OTHER_SETTINGS);
			var error = new OutOfMemoryError("Java heap space");
			job.completion.completeExceptionally(error);
			assertSame(error, editor.failure());
			assertEquals(1, lines.size());
			String context = "stage=CENSUS mode=FULL quality=BALANCED";
			String line = lines.getFirst();
			assertTrue(line.contains(context));
			assertThrows(AssertionError.class, () -> assertTrue(line.replace("BALANCED", "UNKNOWN").contains(context)));
		}
	}

	@Test
	void fullModeKeepsTheForecastDuringDiscoveryAndAcceptsSlowerMeasurements() {
		this.coordinator.updateDraft(true, DRAFT);
		var forecast = new FluvialEstimateSession.Forecast(new WallSeconds(1800, 2100, 3000), 1);
		this.now.set(0);
		this.coordinator.start(this.computation, forecast);
		assertEquals(forecast.islands(), this.coordinator.liveProgress().islandCount());
		assertEquals(2_100_000, this.coordinator.liveProgress().estimatedRemainingMillis());
		FakeJob run = this.computation.last();
		this.now.set(29_000);
		run.progress.accept(new FluvialProgressSnapshot(0, 1, FluvialPreparationStage.DOMAIN, 0, 0.01, 29_000, -1));
		// The default regular engine starts the countdown at the central forecast, as its schedule does.
		assertEquals(2_071_000, this.coordinator.liveProgress().estimatedRemainingMillis());
		run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.SAMPLING, 1, 0.35, 29_000, 2_050_000));
		this.now.set(330_000);
		run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.CONDITIONING, 0.45, 0.4, 330_000, 2_300_000));
		assertEquals(2_300_000, this.coordinator.liveProgress().estimatedRemainingMillis());
		this.now.addAndGet(2_300_000);
		assertTrue(this.coordinator.liveProgress().estimatedRemainingMillis() > 0);
	}

	@Test
	void theMemoryDecisionOfTheLatestReportIsInTheLiveProgress() {
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start(this.computation);
		FakeJob run = this.computation.last();
		run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.SAMPLING, 0.5, 0.3, 10, 100));
		assertEquals(MemoryDecision.UNKNOWN, this.coordinator.liveProgress().memoryDecision());
		run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.CONDITIONING, 0.1, 0.35, 20, 90, 0L, MemoryDecision.ON_DEMAND));
		this.now.addAndGet(500);
		assertEquals(MemoryDecision.ON_DEMAND, this.coordinator.liveProgress().memoryDecision());
		assertEquals(MemoryDecision.ON_DEMAND, this.coordinator.progress().memoryDecision());
		run.progress.accept(new FluvialProgressSnapshot(2, 2, FluvialPreparationStage.ANCHOR, 0.0, 0.36, 30, 80, 0L, MemoryDecision.UNKNOWN));
		assertEquals(MemoryDecision.UNKNOWN, this.coordinator.liveProgress().memoryDecision(), "a new island starts without a decision");
	}

	@Test
	void silenceSpendsOnlyTheActivePhaseAndKeepsTheSuffixWhenProgressIsClamped() {
		this.coordinator.updateDraft(true, DRAFT);
		var forecast = new FluvialEstimateSession.Forecast(new WallSeconds(500, 600, 800), 2);
		this.coordinator.start(this.computation, forecast);
		FakeJob run = this.computation.last();
		run.progress.accept(new FluvialProgressSnapshot(1, 2, FluvialPreparationStage.NETWORK, 0.1, 0.5, 0, 610_000));
		run.progress.accept(new FluvialProgressSnapshot(1, 2, FluvialPreparationStage.NETWORK, 0.2, 0.4, 0, 605_000, 600_000));
		assertEquals(600_000, this.coordinator.progress().suffixMillis());
		this.now.set(2_000);
		assertEquals(603_000, this.coordinator.liveProgress().estimatedRemainingMillis());
		assertEquals(600_000, this.coordinator.liveProgress().suffixMillis());
		this.now.set(30_000);
		assertEquals(600_208, this.coordinator.liveProgress().estimatedRemainingMillis());
		this.now.set(3_600_000);
		assertEquals(600_002, this.coordinator.liveProgress().estimatedRemainingMillis());
	}

	@Test
	void theFinalSecondNeverReachesZeroBeforeEditorReady() {
		this.coordinator.updateDraft(true, DRAFT);
		for (boolean preflight : new boolean[] {true, false}) {
			var forecast = preflight ? new FluvialEstimateSession.Forecast(new WallSeconds(10, 20, 30), 1) : null;
			this.now.set(0L);
			assertTrue(this.coordinator.start(this.computation, forecast));
			FakeJob run = this.computation.last();
			run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.MANIFEST, 0.5, 0.98, 0, 1_000));
			for (long age : new long[] {0, 100, 500, 501, 1_000, 60_000}) {
				this.now.set(age);
				assertEquals(1_000, this.coordinator.liveProgress().estimatedRemainingMillis(), "preflight " + preflight + ", ms " + age);
			}
			run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.READY, 1, 1, 60_000, 0));
			assertEquals(1_000, this.coordinator.liveProgress().estimatedRemainingMillis());
			this.publish(run, "hash");
			assertEquals(0, this.coordinator.liveProgress().estimatedRemainingMillis());
		}
	}

	@Test
	void theLiveClockAcceptsFreshReportsAfterAnUncalibratedEstimateRunsOut() {
		this.now.set(1_000L);
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start(this.computation);
		FakeJob run = this.computation.last();
		this.now.set(4_000L);
		FluvialProgressSnapshot before = this.coordinator.liveProgress();
		assertEquals(3_000L, before.elapsedMillis(), "the clock runs from Start before the first report");
		assertEquals(FluvialProgressSnapshot.ETA_ESTIMATING, before.estimatedRemainingMillis());

		run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.SAMPLING, 1.0D, 0.84D, 2_500L, 15_000L));
		FluvialProgressSnapshot reported = this.coordinator.liveProgress();
		assertEquals(3_000L, reported.elapsedMillis(), "a report that lags the clock does not set it back");
		assertEquals(15_000L, reported.estimatedRemainingMillis());
		this.now.set(14_000L);
		FluvialProgressSnapshot silent = this.coordinator.liveProgress();
		assertEquals(13_000L, silent.elapsedMillis(), "a stage that reports nothing does not stop the elapsed time");
		assertEquals(5_000L, silent.estimatedRemainingMillis(), "the estimate counts down between reports");
		assertEquals(0.84D, silent.totalProgress(), "the bar keeps the reported progress");
		assertEquals(FluvialPreparationStage.SAMPLING, silent.stage());

		this.now.set(19_000L);
		assertEquals(1_000L, this.coordinator.liveProgress().estimatedRemainingMillis(), "the last second holds without a forecast");
		run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.EVOLUTION, 0.4D, 0.89D, 17_000L, FluvialProgressSnapshot.ETA_ESTIMATING));
		assertEquals(1_000L, this.coordinator.liveProgress().estimatedRemainingMillis(), "an untimed event cannot restart the estimate");
		run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.EVOLUTION, 0.5D, 0.9D, 18_000L, 15_000L));
		assertEquals(15_000L, this.coordinator.liveProgress().estimatedRemainingMillis(),
			"new observations can move the expected finish later");
		assertEquals(18_000L, this.coordinator.liveProgress().elapsedMillis());
		run.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.READY, 1.0D, 1.0D, 18_500L, 0L));
		assertEquals(1_000L, this.coordinator.liveProgress().estimatedRemainingMillis(), "the repository is still opening");

		this.coordinator.cancel();
		run.completion.completeExceptionally(new CancellationException());
		assertTrue(this.coordinator.start(this.computation));
		FakeJob next = this.computation.last();
		this.now.set(20_000L);
		next.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.SAMPLING, 0.5D, 0.3D, 1_000L, 9_000L));
		assertEquals(9_000L, this.coordinator.liveProgress().estimatedRemainingMillis(), "each run starts its own countdown");
		assertEquals(1_000L, this.coordinator.liveProgress().elapsedMillis(), "and its own clock");
	}

	@Test
	void callbacksOfAnOlderRunAreDropped() {
		this.coordinator.updateDraft(true, DRAFT);
		this.coordinator.start(this.computation);
		FakeJob first = this.computation.last();
		this.coordinator.cancel();
		first.completion.completeExceptionally(new CancellationException());
		this.coordinator.start(this.computation);
		first.progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.DOMAIN, 1.0D, 0.9D, 1L, 1L));
		assertEquals(0.0D, this.coordinator.progress().totalProgress(), "progress of the old run is ignored");
		this.computation.last().progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.DOMAIN, 0.5D, 0.5D, 1L, 1L));
		this.computation.last().progress.accept(new FluvialProgressSnapshot(1, 1, FluvialPreparationStage.DOMAIN, 0.5D, 0.3D, 1L, 1L));
		assertEquals(0.5D, this.coordinator.progress().totalProgress(), "progress is monotonic");
	}

	@Test
	void closingCancelsTheRunAndReleasesEveryResult() {
		FakeResult previous = this.readyWith("hash-1");
		this.coordinator.start(this.computation);
		FakeJob running = this.computation.last();
		this.coordinator.close();
		assertTrue(running.cancelled);
		assertEquals(1, previous.released.get());
		FakeResult late = new FakeResult("hash-2", DRAFT);
		running.completion.complete(late);
		assertEquals(1, late.released.get(), "a result arriving after close is released");
		assertNull(this.coordinator.drawnOverlay());
		assertFalse(this.coordinator.start(this.computation));
	}

	@Test
	void anAuditFinishesItsTileBeforeTheClosedEditorDropsTheResult() {
		FakeResult result = this.readyWith("hash-1");
		var facts = this.coordinator.readyFacts();
		this.coordinator.readForAudit(facts, () -> null, overlay -> {
			this.coordinator.close();
			assertEquals(0, result.released.get());
			assertTrue(overlay.owns(1, 1));
		});
		assertEquals(1, result.released.get());
		assertThrows(CancellationException.class, () -> this.coordinator.readForAudit(facts, () -> null, overlay -> {}));
	}

	@Test
	void previewContextsGetAnOverlayThatIgnoresRelease() {
		FakeResult result = this.readyWith("hash-1");
		FluvialOverlay drawn = this.coordinator.drawnOverlay();
		drawn.release();
		drawn.release();
		assertEquals(0, result.overlay.releases.get(), "closing preview contexts leaves the result's caches alone");
		assertTrue(drawn.owns(1, 1));
		this.coordinator.close();
		assertEquals(1, result.released.get());
	}

	FakeResult readyWith(String hash) {
		this.coordinator.updateDraft(true, DRAFT);
		assertTrue(this.coordinator.start(this.computation));
		FakeResult result = this.publish(this.computation.last(), hash);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		return result;
	}

	FakeResult publish(FakeJob job, String hash) {
		FakeResult result = new FakeResult(hash, DRAFT);
		job.completion.complete(result);
		this.coordinator.frameShown(false, hash);
		this.coordinator.frameShown(true, hash);
		return result;
	}

	static final class FakeComputation implements FluvialComputation {
		final List<FakeJob> started = new ArrayList<>();

		@Override
		public Job start(FluvialDraft request, Consumer<FluvialProgressSnapshot> progress) {
			FakeJob job = new FakeJob(progress);
			this.started.add(job);
			return job;
		}

		FakeJob last() {
			return this.started.get(this.started.size() - 1);
		}
	}

	static final class FakeJob implements FluvialComputation.Job {
		final CompletableFuture<FluvialResult> completion = new CompletableFuture<>();
		final Consumer<FluvialProgressSnapshot> progress;
		boolean cancelled;

		FakeJob(Consumer<FluvialProgressSnapshot> progress) {
			this.progress = progress;
		}

		@Override
		public CompletableFuture<FluvialResult> completion() {
			return this.completion;
		}

		@Override
		public void cancel() {
			this.cancelled = true;
		}
	}

	static final class FakeResult implements FluvialResult {
		final FluvialResultIdentity identity;
		final FakeOverlay overlay = new FakeOverlay();
		final AtomicInteger released = new AtomicInteger();
		final boolean verified;

		FakeResult(String hash, FluvialDraft draft) {
			this(hash, draft, false);
		}

		FakeResult(String hash, FluvialDraft draft, boolean verified) {
			this.verified = verified;
			this.identity = new FluvialResultIdentity("manifest-" + hash, hash, draft.seed(), draft.inputFingerprint(), draft.settingsFingerprint(), draft.islands());
		}

		@Override
		public boolean verifiedForPublication() { return this.verified; }

		@Override
		public FluvialResultIdentity identity() {
			return this.identity;
		}

		@Override
		public boolean ownsAnchor(int x, int z) {
			return x >= 0 && x < 1000 && z >= 0 && z < 1000;
		}

		@Override
		public FluvialOverlay overlay() {
			return this.overlay;
		}

		@Override
		public FluvialBundle bundle() {
			return List::of;
		}

		@Override
		public void release() {
			this.released.incrementAndGet();
		}
	}

	static final class FakeOverlay implements FluvialOverlay {
		final AtomicInteger releases = new AtomicInteger();

		@Override
		public boolean owns(float x, float z) {
			return true;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			return false;
		}

		@Override
		public void release() {
			this.releases.incrementAndGet();
		}
	}
}
