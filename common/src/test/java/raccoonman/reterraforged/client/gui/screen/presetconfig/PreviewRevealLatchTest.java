package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.PreviewRevealLatch.Cover;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.TestContexts;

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
