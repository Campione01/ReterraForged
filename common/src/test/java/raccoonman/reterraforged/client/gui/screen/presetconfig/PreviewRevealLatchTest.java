package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PreviewRevealLatch.Cover;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession.Placement;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialEstimateMemoryTest;

/**
 * F3: a publication ends when both panes have shown the new result, and the 3D pane reports its frame while it paints. Both panes
 * must reveal in the same render pass however the last frame arrives.
 */
class PreviewRevealLatchTest {
	private static final FluvialDraft DRAFT = new FluvialDraft(RealisticPublicationTest.SEED, "input", "settings", 0, 0);
	// The REALISTIC page masks its previews; the other pages only show the state's name.
	private static final boolean REALISTIC_PAGE = true;

	private FluvialPreviewCoordinator coordinator;
	private FluvialResult result;
	private final PreviewRevealLatch latch = new PreviewRevealLatch();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@BeforeEach
	void publish() {
		this.coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		this.result = RealisticPublicationTest.result();
		this.coordinator.updateDraft(true, DRAFT);
		assertTrue(this.coordinator.start((draft, progress) -> job(CompletableFuture.completedFuture(this.result))));
		assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state());
	}

	@Test
	void quickModeHidesTheOldForecastFromTheMaskAndToast() {
		var failure = new IOException("wrapped forecast", FluvialEstimateMemoryTest.forecastRefusal());
		var quick = new FluvialDraft(DRAFT.seed(), DRAFT.inputFingerprint(), DRAFT.settingsFingerprint(), 0, 0, false,
			1, DRAFT.policy(), true, false, 0);
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			editor.updateDraft(true, DRAFT);
			assertTrue(editor.start((draft, progress) -> job(CompletableFuture.failedFuture(failure))));
			this.latch.latch(editor);
			assertEquals(FluvialPreviewState.FAILED, this.latch.state());
			assertSame(failure, this.latch.display().failure());
			assertTrue(this.latch.display().draftBound(), "The matching refusal selects the draft-bound toast");
			var toast = new PresetEditorPage.RefusalToast(editor, failure, new Toast() {
				@Override public Visibility render(GuiGraphics graphics, ToastComponent toasts, long time) { return Visibility.SHOW; }
			}, new EditorNoticeScope());
			assertEquals(Toast.Visibility.SHOW, toast.render(null, null, 0));

			editor.updateDraft(true, quick);
			this.latch.latch(editor);
			assertEquals(Cover.MASK, this.latch.cover(REALISTIC_PAGE));
			assertEquals(FluvialPreviewState.NO_RESULT, this.latch.state(), "Quick mode has not failed");
			assertNull(this.latch.display().failure());
			assertFalse(this.latch.display().draftBound());
			assertEquals("", this.latch.display().error());
			assertEquals(Toast.Visibility.HIDE, toast.render(null, null, 1));
			assertTrue(editor.canStart());
			assertSame(failure, editor.failure(), "Changing drafts preserves diagnostic history");
			assertEquals("wrapped forecast", editor.error());
		}
	}

	@Test
	void anAdmissionRefusalStopsExplainingTheMaskOnceTheDraftChanges() {
		var failure = new IOException("admission", FluvialEstimateMemoryTest.admissionRefusal());
		var quick = new FluvialDraft(DRAFT.seed(), DRAFT.inputFingerprint(), DRAFT.settingsFingerprint(), 0, 0, false,
			1, DRAFT.policy(), true, false, 0);
		try (var editor = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			editor.updateDraft(true, DRAFT);
			assertTrue(editor.start((draft, progress) -> job(CompletableFuture.failedFuture(failure))));
			this.latch.latch(editor);
			assertEquals(FluvialPreviewState.FAILED, this.latch.state());
			assertSame(failure, this.latch.display().failure());
			assertTrue(this.latch.display().draftBound(), "a refusal with no forecast is still a memory refusal of this draft");

			editor.updateDraft(true, quick);
			this.latch.latch(editor);
			assertEquals(FluvialPreviewState.NO_RESULT, this.latch.state(), "Quick mode has not failed");
			assertNull(this.latch.display().failure());
			assertEquals("", this.latch.display().error());
			assertSame(failure, editor.failure(), "the diagnostic history stays");
		}
	}

	@Test
	void heldResultStripAndStaleMaskOnlyExplainTheirOwnStart() {
		this.coordinator.frameShown(false, this.identity());
		this.coordinator.frameShown(true, this.identity());
		var failedDraft = new FluvialDraft(DRAFT.seed(), "input", "different settings", 0, 0);
		var placement = new Placement(1, true);
		this.coordinator.updateDraft(true, failedDraft, placement);
		var completion = new CompletableFuture<FluvialResult>();
		assertTrue(this.coordinator.start((draft, progress) -> job(completion)));
		this.coordinator.updateDraft(true, DRAFT, placement);
		var refusal = FluvialEstimateMemoryTest.forecastRefusal();
		completion.completeExceptionally(refusal);
		this.latch.latch(this.coordinator);
		assertEquals(FluvialPreviewState.READY, this.latch.state());
		assertNull(this.latch.display().failure(), "The restored result's top strip must not inherit the other draft's refusal");
		assertEquals("", this.latch.display().error());
		assertSame(refusal, this.coordinator.failure());

		this.coordinator.updateDraft(true, failedDraft, placement);
		this.latch.latch(this.coordinator);
		assertEquals(FluvialPreviewState.STALE, this.latch.state());
		assertSame(refusal, this.latch.display().failure());
		assertTrue(this.latch.display().draftBound());
		this.coordinator.updateDraft(true, failedDraft, new Placement(2, true));
		this.latch.latch(this.coordinator);
		assertEquals(FluvialPreviewState.STALE, this.latch.state());
		assertNull(this.latch.display().failure(), "A different workspace invalidates the stale mask's forecast");
		assertFalse(this.latch.display().draftBound());
		assertEquals("", this.latch.display().error());
	}

	@Test
	void theLast3DUploadRevealsBothPanesInThePassThatUploadsIt() {
		// The 2D frame arrives between passes, through the client executor.
		this.coordinator.frameShown(false, this.identity());
		this.latch.beginPass(() -> this.coordinator.frameShown(true, this.identity()), this.coordinator);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "the 3D upload completed the publication");
		assertEquals(Cover.NONE, this.latch.cover(REALISTIC_PAGE), "2D, drawn first, is revealed in this pass");
		assertEquals(Cover.NONE, this.latch.cover(REALISTIC_PAGE), "3D is revealed in the same pass");
	}

	@Test
	void aStateChangeDuringAPassReachesNeitherPaneUntilTheNextPass() {
		this.coordinator.frameShown(false, this.identity());
		this.latch.beginPass(() -> {}, this.coordinator);
		Cover twoDimensional = this.latch.cover(REALISTIC_PAGE);
		// A paint inside the 3D pane's own draw call reports the last frame half way through the pass.
		this.coordinator.frameShown(true, this.identity());
		Cover threeDimensional = this.latch.cover(REALISTIC_PAGE);
		assertEquals(Cover.MASK, twoDimensional, "2D drew its mask");
		assertEquals(twoDimensional, threeDimensional, "3D keeps the reading 2D drew with");

		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(Cover.NONE, this.latch.cover(REALISTIC_PAGE), "both panes reveal together in the next pass");
		assertEquals(Cover.NONE, this.latch.cover(REALISTIC_PAGE));
	}

	@Test
	void theCoverMatchesTheEarlierRulesForEachState() {
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(Cover.MASK, this.latch.cover(REALISTIC_PAGE), "publishing masks the REALISTIC page");
		assertEquals(Cover.STATUS_LINE, this.latch.cover(!REALISTIC_PAGE), "other pages name the state");

		this.coordinator.frameShown(false, this.identity());
		this.coordinator.frameShown(true, this.identity());
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(Cover.NONE, this.latch.cover(REALISTIC_PAGE));
		assertEquals(Cover.NONE, this.latch.cover(!REALISTIC_PAGE));

		this.coordinator.updateDraft(false, DRAFT);
		this.latch.beginPass(() -> {}, this.coordinator);
		assertEquals(Cover.NONE, this.latch.cover(REALISTIC_PAGE), "REALISTIC off covers nothing");
	}

	private String identity() {
		return this.result.identity().contentHash();
	}

	private static FluvialComputation.Job job(CompletableFuture<FluvialResult> result) {
		return new FluvialComputation.Job() {
			@Override
			public CompletableFuture<FluvialResult> completion() {
				return result;
			}

			@Override
			public void cancel() {
				result.cancel(false);
			}
		};
	}
}
