package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.DatapackPublicationTransaction.State;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class PublicationFailureLifecycleTest {
	private static final FluvialDraft DRAFT = new FluvialDraft(RealisticPublicationTest.SEED, "input", "settings", 0, 0);

	@TempDir
	Path directory;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aPublicationRefusalStaysThroughAnUnchangedFrameButClearsOnTheNextActualTransition() {
		var screen = new TestScreen();
		var coordinator = screen.fluvialCoordinator();
		var transaction = screen.publication().transaction();
		var result = new CompletableFuture<FluvialResult>();
		coordinator.updateDraft(true, DRAFT);
		var host = new RealisticPublicationTest.FakeHost(this.directory);
		screen.done = () -> screen.publication().publish(host, coordinator.readyResult(DRAFT), DRAFT.seed());
		screen.donePressed();
		assertTrue(host.notReady);
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, FluvialStartLabel.START), screen.publicationStatus());
		coordinator.updateDraft(true, DRAFT);
		screen.refresh();
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, FluvialStartLabel.START), screen.publicationStatus());
		assertEquals(State.FAILED, transaction.state());

		assertTrue(coordinator.start((draft, progress) -> job(result)));
		assertEquals(FluvialPreviewState.COMPUTING, coordinator.state());
		assertNull(screen.publicationStatus());
		assertEquals(State.IDLE, transaction.state());
		assertEquals("", transaction.error());
		assertFalse(screen.left);
	}

	@Test
	void aFailedApplyClearsEvenWhenTheCoordinatorReturnsToReadyBetweenFrames() {
		var screen = new TestScreen();
		var coordinator = screen.fluvialCoordinator();
		var result = RealisticPublicationTest.result(FluvialBundle.File.ofBytes("binding.bin", new byte[] {1}));
		coordinator.updateDraft(true, DRAFT);
		coordinator.start((draft, progress) -> job(CompletableFuture.completedFuture(result)));
		coordinator.frameShown(false, result.identity().contentHash());
		coordinator.frameShown(true, result.identity().contentHash());
		assertEquals(FluvialPreviewState.READY, coordinator.state());
		var host = new RealisticPublicationTest.FakeHost(this.directory);
		screen.publication().publish(host, coordinator.readyResult(DRAFT), DRAFT.seed());
		assertEquals(State.APPLYING, screen.publication().transaction().state());
		host.completion.accept(new IOException("reload failed"));
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_APPLICATION_FAILED), screen.publicationStatus());

		assertFalse(coordinator.start((draft, progress) -> { throw new IllegalStateException("start refused"); }));
		assertEquals(FluvialPreviewState.READY, coordinator.state());
		assertNull(screen.publicationStatus(), "the round trip invalidated the old message even though the enum value is equal again");
		assertFalse(host.closed);
	}

	@Test
	void becomingReadyInTheFrameClearsARefusalBeforeTheFooterIsDrawn() {
		var screen = new TestScreen();
		var coordinator = screen.fluvialCoordinator();
		var result = RealisticPublicationTest.result();
		coordinator.updateDraft(true, DRAFT);
		coordinator.start((draft, progress) -> job(CompletableFuture.completedFuture(result)));
		coordinator.frameShown(false, result.identity().contentHash());
		assertEquals(FluvialPreviewState.PUBLISHING, coordinator.state());

		var host = new RealisticPublicationTest.FakeHost(this.directory);
		screen.publication().publish(host, coordinator.readyResult(DRAFT), DRAFT.seed());
		assertTrue(host.notReady);
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, FluvialStartLabel.RECALCULATE), screen.publicationStatus(),
			"earlier transitions must not clear a newer failure");
		coordinator.frameShown(true, result.identity().contentHash());
		assertEquals(FluvialPreviewState.READY, coordinator.state());
		assertNull(screen.publicationStatus());
	}

	@Test
	void anotherPresetAndTheNextDoneClearOnlyTheOldFailureBeforeRouting() {
		var screen = new TestScreen();
		var transaction = screen.publication().transaction();
		transaction.begin(false);
		var second = entry("Second");
		screen.choose(second);
		assertSame(second, screen.editedEntry());
		assertNull(screen.publicationStatus());

		transaction.fail("old failure");
		screen.done = () -> {
			assertEquals(State.IDLE, transaction.state(), "Done cleared the old failure before it was routed");
			assertNull(screen.publicationStatus());
			transaction.begin(false);
		};
		screen.donePressed();
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, FluvialStartLabel.START), screen.publicationStatus(), "a new refusal still shows");
		assertSame(second, screen.editedEntry());
	}

	@Test
	void previewTransitionsAndEditorActionsNeverResetAPublicationInFlight() {
		var screen = new TestScreen();
		var transaction = screen.publication().transaction();
		transaction.begin(true);
		var coordinator = screen.fluvialCoordinator();
		coordinator.updateDraft(true, DRAFT);
		coordinator.start((draft, progress) -> job(new CompletableFuture<>()));
		screen.refresh();
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_EXPORTING), screen.publicationStatus());
		assertFalse(transaction.begin(false));
		transaction.applying();
		coordinator.cancel();
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_APPLYING), screen.publicationStatus());
		screen.donePressed();
		assertEquals(State.APPLYING, transaction.state());
		transaction.completeApplication(null);
		transaction.clearFailure();
		assertTrue(transaction.canClose());
	}

	private static PresetEntry entry(String name) {
		return new PresetEntry(Component.literal(name), TestContexts.preset(), false, button -> { });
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

	/** Its Done does what the test says and keeps the editor open. */
	private static final class TestScreen extends PresetConfigScreen {
		Runnable done = () -> { };
		boolean left;

		TestScreen() {
			super(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), Runnable::run, Runnable::run, entry("Mine"));
		}

		@Override
		public boolean done(PresetEntry preset) {
			this.done.run();
			return false;
		}

		@Override
		void show(net.minecraft.client.gui.screens.Screen screen) {
			this.left = true;
		}

		@Override
		public void rebuildWidgets() {
			// Widget rebuilding needs the Minecraft singleton; what is tested here does not.
		}
	}
}
