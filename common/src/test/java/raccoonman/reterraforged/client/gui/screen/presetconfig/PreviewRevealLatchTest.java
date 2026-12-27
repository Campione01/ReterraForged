package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.PreviewRevealLatch.Cover;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession.Placement;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialEstimateMemoryTest;

/**
 * When something lies over the preview, and what. The 3D preview reports its frame while it paints, which can end a publication in the middle
 * of a render pass; everything drawn in that pass goes by one reading.
 */
class PreviewRevealLatchTest {
	private static final FluvialDraft DRAFT = new FluvialDraft(RealisticPublicationTest.SEED, "input", "settings", 0, 0);
	private static final FluvialDraft OTHER = new FluvialDraft(DRAFT.seed(), "input", "different settings", 0, 0);

	private final AtomicLong clock = new AtomicLong();
	private FluvialPreviewCoordinator coordinator;
	private FluvialResult result;
	private final PreviewRevealLatch latch = new PreviewRevealLatch();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@BeforeEach
	void publish() {
		this.coordinator = new FluvialPreviewCoordinator(Runnable::run, this.clock::get);
		this.result = RealisticPublicationTest.result();
		this.coordinator.updateDraft(true, DRAFT);
		assertTrue(this.coordinator.start((draft, progress) -> job(CompletableFuture.completedFuture(this.result))));
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state());
	}

	private Cover cover(FluvialPreviewCoordinator editor) {
		this.latch.latch(editor);
		return this.latch.cover();
	}

	private void frames() {
		this.coordinator.frameShown(false, this.identity());
		this.coordinator.frameShown(true, this.identity());
	}

	@Test
	void theLandIsSeenWithoutAResultWithOneAndWithAnOldOne() {
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			editor.updateDraft(true, DRAFT);
			assertEquals(Cover.NONE, this.cover(editor), "before the first computation");
			assertFalse(this.latch.outdated());
			var running = new CompletableFuture<FluvialResult>();
			assertTrue(editor.start((draft, progress) -> job(running)));
			assertEquals(Cover.PROGRESS, this.cover(editor));
			editor.cancel();
			assertEquals(Cover.PROGRESS, this.cover(editor), "until the run has stopped");
			running.cancel(false);
			assertEquals(FluvialPreviewState.CANCELLED, editor.state());
			assertEquals(Cover.NONE, this.cover(editor));
		}
		assertEquals(Cover.PROGRESS, this.cover(this.coordinator), "a result that waits for its picture");
		this.frames();
		assertEquals(Cover.NONE, this.cover(this.coordinator));
		assertFalse(this.latch.outdated());
		this.coordinator.updateDraft(true, OTHER);
		assertEquals(Cover.NONE, this.cover(this.coordinator));
		assertTrue(this.latch.outdated(), "the line below the preview says so");
		this.coordinator.updateDraft(false, OTHER);
		assertEquals(Cover.NONE, this.cover(this.coordinator), "RTF's own rivers have nothing to compute");
		assertFalse(this.latch.outdated());
	}

	@Test
	void aFailureCoversTheLandUntilTheSettingsChange() {
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			editor.updateDraft(true, DRAFT);
			assertTrue(editor.start((draft, progress) -> job(CompletableFuture.failedFuture(new IOException("no space")))));
			assertEquals(Cover.FAILURE, this.cover(editor));
			assertEquals("no space", this.latch.display().error());
			editor.updateDraft(true, OTHER);
			assertEquals(Cover.NONE, this.cover(editor));
			editor.updateDraft(true, DRAFT);
			assertEquals(Cover.FAILURE, this.cover(editor), "the same settings fail again");
		}
	}

	@Test
	void backAtTheResultTheRefusalOfTheOtherSettingsIsGone() {
		this.frames();
		this.coordinator.updateDraft(true, OTHER);
		assertTrue(this.coordinator.start((draft, progress) -> job(CompletableFuture.failedFuture(new IOException("in the water")))));
		assertEquals(Cover.FAILURE, this.cover(this.coordinator));
		assertTrue(this.latch.failed());

		this.coordinator.updateDraft(true, DRAFT);
		this.latch.latch(this.coordinator);
		assertEquals(FluvialPreviewState.READY, this.latch.state());
		assertFalse(this.latch.failed(), "nothing is said about it over the result either");

		assertTrue(this.coordinator.start((draft, progress) -> job(CompletableFuture.failedFuture(new IOException("no space")))));
		this.latch.latch(this.coordinator);
		assertEquals(FluvialPreviewState.READY, this.latch.state(), "the result before is there again");
		assertTrue(this.latch.failed(), "why the newer computation has failed is told beside it");
	}

	@Test
	void aVerifiedResultWithoutAPictureSaysSoAndCanBeUsed() {
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, this.clock::get)) {
			editor.updateDraft(true, DRAFT);
			assertTrue(editor.start((draft, progress) -> job(CompletableFuture.completedFuture(verified(this.result)))));
			this.clock.addAndGet(FluvialPreviewCoordinator.PUBLICATION_TIMEOUT_MILLIS + 1);
			editor.tick();
			assertEquals(FluvialPreviewState.READY, editor.state());
			assertEquals(Cover.NONE, this.cover(editor), "a slow picture is a notice at the top");
			assertTrue(this.latch.display().previewNotice() != null);

			editor.frameFailed(new OutOfMemoryError("Java heap space"));
			assertEquals(Cover.FAILURE, this.cover(editor));
			assertTrue(editor.readyFor(DRAFT), "Done can be used");
			editor.frameShown(false, this.identity());
			editor.frameShown(true, this.identity());
			assertEquals(Cover.NONE, this.cover(editor), "a later picture lifts it");
		}
	}

	@Test
	void quickModeDoesNotGetTheForecastOfTheFullMode() {
		var failure = new IOException("wrapped forecast", FluvialEstimateMemoryTest.forecastRefusal());
		var quick = new FluvialDraft(DRAFT.seed(), DRAFT.inputFingerprint(), DRAFT.settingsFingerprint(), 0, 0, false,
			1, DRAFT.policy(), true, false, 0);
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			editor.updateDraft(true, DRAFT);
			assertTrue(editor.start((draft, progress) -> job(CompletableFuture.failedFuture(failure))));
			assertEquals(Cover.FAILURE, this.cover(editor));
			assertEquals(FluvialPreviewState.FAILED, this.latch.state());
			assertSame(failure, this.latch.display().failure());

			editor.updateDraft(true, quick);
			assertEquals(Cover.NONE, this.cover(editor));
			assertEquals(FluvialPreviewState.NO_RESULT, this.latch.state(), "Quick mode has not failed");
			assertNull(this.latch.display().failure());
			assertEquals("", this.latch.display().error());
			assertTrue(editor.canStart());
			assertSame(failure, editor.failure(), "Changing drafts preserves diagnostic history");
			assertEquals("wrapped forecast", editor.error());
		}
	}

	@Test
	void anAdmissionRefusalStopsExplainingOnceTheDraftChanges() {
		var failure = new IOException("admission", FluvialEstimateMemoryTest.admissionRefusal());
		var quick = new FluvialDraft(DRAFT.seed(), DRAFT.inputFingerprint(), DRAFT.settingsFingerprint(), 0, 0, false,
			1, DRAFT.policy(), true, false, 0);
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			editor.updateDraft(true, DRAFT);
			assertTrue(editor.start((draft, progress) -> job(CompletableFuture.failedFuture(failure))));
			assertEquals(Cover.FAILURE, this.cover(editor));
			assertSame(failure, this.latch.display().failure());
			assertTrue(this.latch.display().draftBound(), "a refusal with no forecast is still a memory refusal of this draft");

			editor.updateDraft(true, quick);
			assertEquals(Cover.NONE, this.cover(editor));
			assertEquals(FluvialPreviewState.NO_RESULT, this.latch.state(), "Quick mode has not failed");
			assertNull(this.latch.display().failure());
			assertEquals("", this.latch.display().error());
			assertSame(failure, editor.failure(), "the diagnostic history stays");
		}
	}

	@Test
	void aRefusalOnlyExplainsItsOwnStart() {
		this.frames();
		var placement = new Placement(1, true);
		this.coordinator.updateDraft(true, OTHER, placement);
		var completion = new CompletableFuture<FluvialResult>();
		assertTrue(this.coordinator.start((draft, progress) -> job(completion)));
		this.coordinator.updateDraft(true, DRAFT, placement);
		var refusal = FluvialEstimateMemoryTest.forecastRefusal();
		completion.completeExceptionally(refusal);
		assertEquals(Cover.NONE, this.cover(this.coordinator));
		assertEquals(FluvialPreviewState.READY, this.latch.state());
		assertNull(this.latch.display().failure(), "The strip of the restored result must not inherit the other draft's refusal");
		assertEquals("", this.latch.display().error());
		assertSame(refusal, this.coordinator.failure());

		this.coordinator.updateDraft(true, OTHER, placement);
		assertEquals(Cover.FAILURE, this.cover(this.coordinator));
		assertEquals(FluvialPreviewState.STALE, this.latch.state());
		assertSame(refusal, this.latch.display().failure());
		assertFalse(this.latch.outdated(), "the refusal says more");
		this.coordinator.updateDraft(true, OTHER, new Placement(2, true));
		assertEquals(Cover.NONE, this.cover(this.coordinator), "A different workspace invalidates the forecast");
		assertEquals(FluvialPreviewState.STALE, this.latch.state());
		assertNull(this.latch.display().failure());
		assertTrue(this.latch.outdated());
	}

	@Test
	void theLastUploadRevealsTheLandInThePassThatUploadsIt() {
		// The 2D frame arrives between passes, through the client executor.
		this.coordinator.frameShown(false, this.identity());
		this.latch.beginPass(() -> this.coordinator.frameShown(true, this.identity()), this.coordinator);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "the 3D upload completed the publication");
		assertEquals(Cover.NONE, this.latch.cover());
	}

	@Test
	void aStateChangeDuringAPassIsSeenInTheNextOne() {
		this.coordinator.frameShown(false, this.identity());
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(Cover.PROGRESS, this.latch.cover());
		this.coordinator.frameShown(true, this.identity());
		assertEquals(Cover.PROGRESS, this.latch.cover(), "the reading this pass began with");

		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(Cover.NONE, this.latch.cover());
	}

	private String identity() {
		return this.result.identity().contentHash();
	}

	private static FluvialResult verified(FluvialResult result) {
		return new FluvialResult() {
			@Override public FluvialResultIdentity identity() { return result.identity(); }
			@Override public boolean verifiedForPublication() { return true; }
			@Override public boolean ownsAnchor(int x, int z) { return result.ownsAnchor(x, z); }
			@Override public FluvialOverlay overlay() { return result.overlay(); }
			@Override public FluvialBundle bundle() { return result.bundle(); }
			@Override public void release() { result.release(); }
		};
	}

	private static FluvialComputation.Job job(CompletableFuture<FluvialResult> result) {
		return new FluvialComputation.Job() {
			@Override
			public CompletableFuture<FluvialResult> completion() {
				return result;
			}

			@Override
			public void cancel() {
			}
		};
	}
}
