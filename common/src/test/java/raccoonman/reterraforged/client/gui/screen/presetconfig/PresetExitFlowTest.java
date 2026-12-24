package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Choice;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialEstimateMemoryTest;

/**
 * D284 on the real screen and editor pages: paging keeps edits in memory, leaving asks, each choice of the dialog does what it says,
 * and Done saves without asking. The preset folder is in memory.
 */
class PresetExitFlowTest {
	private static final Path DIRECTORY = Path.of("presets");
	private static final Path FILE = DIRECTORY.resolve("Mine.json");

	private FakePresetStorage storage;
	private TestScreen screen;
	private PresetEntry entry;
	private String onDisk;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@BeforeEach
	void openTheEditor() throws IOException {
		this.storage = new FakePresetStorage();
		this.screen = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage));
		this.entry = new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, (button) -> {});
		this.onDisk = PresetFiles.text(PresetEntry.encode(this.entry.getPreset()));
		this.storage.put(FILE, this.onDisk);
		this.screen.open(new WorldSettingsPage(this.screen, this.entry));
	}

	private void edit() {
		this.entry.getPreset().world().continent.continentScale += 100;
	}

	@Test
	void pagingKeepsEditsInMemoryAndWritesNothing() {
		this.edit();
		Page world = this.screen.page();
		Page surface = ((PresetEditorPage) world).next().orElseThrow();
		this.screen.setPage(surface);
		assertSame(surface, this.screen.page(), ">> turns the page");
		assertNull(this.screen.dialog, "paging asks nothing");
		assertTrue(this.storage.operations.isEmpty(), "paging writes nothing: " + this.storage.operations);
		assertEquals(this.onDisk, this.storage.text(FILE));
		assertTrue(this.entry.isDirty(), "the edit is still held");

		Page back = ((PresetEditorPage) surface).previous().orElseThrow();
		this.screen.setPage(back);
		assertInstanceOf(WorldSettingsPage.class, this.screen.page(), "<< to the world page");
		assertNull(this.screen.dialog);
		assertTrue(this.storage.operations.isEmpty(), "paging back writes nothing either");
		assertSame(this.entry, ((PresetEditorPage) this.screen.page()).preset, "every page edits the same preset");
	}

	@Test
	void escapeWithoutChangesLeavesAtOnce() {
		assertTrue(this.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
		assertNull(this.screen.dialog, "nothing to ask");
		assertEquals(List.of("parent"), this.screen.shown, "back to Create World");
		assertTrue(this.storage.operations.isEmpty());
	}

	@Test
	void escapeWithChangesAsksAndKeepEditingReturnsToTheEditor() {
		this.edit();
		assertTrue(this.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
		PresetExitScreen.Request dialog = this.screen.takeDialog();
		assertNotNull(dialog, "Escape with changes asks");
		assertTrue(dialog.canSave());
		assertEquals("Mine", dialog.presetName().getString());
		assertTrue(this.screen.shown.isEmpty(), "the editor is not left before the choice");
		assertTrue(this.storage.operations.isEmpty(), "asking writes nothing");

		dialog.choose().accept(Choice.KEEP_EDITING);
		assertEquals(List.of("editor"), this.screen.shown, "keep editing shows the editor again");
		assertTrue(this.screen.reshownAsResize, "the editor comes back with its previews, as after a resize");
		assertInstanceOf(WorldSettingsPage.class, this.screen.page());
		assertTrue(this.entry.isDirty(), "the edits are still there");
		assertTrue(this.storage.operations.isEmpty(), "keep editing writes nothing");
		assertEquals(this.onDisk, this.storage.text(FILE));
	}

	@Test
	void discardLeavesAndKeepsTheFile() {
		this.edit();
		this.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
		this.screen.takeDialog().choose().accept(Choice.DISCARD);
		assertEquals(List.of("parent"), this.screen.shown, "discard leaves the editor");
		assertTrue(this.storage.operations.isEmpty(), "discard writes nothing");
		assertEquals(this.onDisk, this.storage.text(FILE), "the file keeps the saved preset");
	}

	@Test
	void cancelWithChangesAsksAndSaveWritesTheEditsThenLeaves() throws IOException {
		this.edit();
		// The Cancel button calls onClose.
		this.screen.onClose();
		PresetExitScreen.Request dialog = this.screen.takeDialog();
		assertNotNull(dialog, "Cancel with changes asks");
		dialog.choose().accept(Choice.SAVE);
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE), "save writes the edited preset");
		assertFalse(this.entry.isDirty(), "save resets the unsaved state");
		assertEquals(List.of("parent"), this.screen.shown, "and leaves");
		assertEquals(List.of(FILE), List.copyOf(this.storage.files.keySet()), "no temporary file is left");
	}

	@Test
	void aFailedSaveStaysInTheEditorAndTellsThePlayer() {
		this.edit();
		this.storage.failReplace = true;
		this.screen.onClose();
		this.screen.takeDialog().choose().accept(Choice.SAVE);
		assertEquals(List.of("The process cannot access the file because it is being used by another process"), this.screen.failures,
			"the player is told why");
		assertEquals(List.of("editor"), this.screen.shown, "a failed save stays in the editor");
		assertEquals(this.onDisk, this.storage.text(FILE), "the old file is kept");
		assertTrue(this.entry.isDirty(), "the edits are still unsaved");
	}

	@Test
	void backToThePresetListAsksAndDiscardShowsTheList() {
		this.edit();
		Page list = new ListPage();
		this.screen.setPage(list);
		assertInstanceOf(WorldSettingsPage.class, this.screen.page(), "<< from the world page waits for the answer");
		PresetExitScreen.Request dialog = this.screen.takeDialog();
		assertNotNull(dialog, "back to the list with changes asks");
		dialog.choose().accept(Choice.DISCARD);
		assertSame(list, this.screen.page(), "the list page opens");
		assertEquals(List.of("editor"), this.screen.shown, "the screen replaces the dialog, now on the list");
		assertTrue(this.storage.operations.isEmpty(), "discard writes nothing");
	}

	@Test
	void backToThePresetListWithoutChangesGoesStraightThere() {
		Page list = new ListPage();
		this.screen.setPage(list);
		assertSame(list, this.screen.page());
		assertNull(this.screen.dialog);
		assertTrue(this.screen.shown.isEmpty());
	}

	// A refusal toast waits in the game's own queue; it must not outlive the editor visit that queued it, whatever the coordinator still holds.
	private Toast queuedNotice(IOException failure) {
		return new PresetEditorPage.RefusalToast(this.screen.fluvialCoordinator(), failure, new Toast() {
			@Override public Visibility render(GuiGraphics graphics, ToastComponent toasts, long time) { return Visibility.SHOW; }
		}, this.screen.notices());
	}

	private IOException refuse() {
		return this.refuse(new IOException("wrapped forecast", FluvialEstimateMemoryTest.forecastRefusal()));
	}

	private IOException refuse(IOException failure) {
		var coordinator = this.screen.fluvialCoordinator();
		coordinator.updateDraft(true, new FluvialDraft(42L, "input", "settings", 0, 0));
		assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
			@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.failedFuture(failure); }
			@Override public void cancel() {}
		}));
		assertTrue(coordinator.display().draftBound());
		return failure;
	}

	@Test
	void aNoticeQueuedInTheEditorNeverReachesTheListOrALaterEditor() {
		var failure = this.refuse();
		var queued = this.queuedNotice(failure);
		assertEquals(Toast.Visibility.SHOW, queued.render(null, null, 0));

		Page surface = ((PresetEditorPage) this.screen.page()).next().orElseThrow();
		this.screen.setPage(surface);
		assertEquals(Toast.Visibility.SHOW, queued.render(null, null, 1), "paging inside the editor leaves the draft it describes on screen");

		this.screen.setPage(new ListPage());
		assertSame(failure, this.screen.fluvialCoordinator().display().failure(), "the coordinator still holds the refusal for the same draft");
		assertEquals(Toast.Visibility.HIDE, queued.render(null, null, 2), "but the editor it was queued in is gone");

		this.screen.setPage(new WorldSettingsPage(this.screen, this.entry));
		assertEquals(Toast.Visibility.HIDE, queued.render(null, null, 3), "and a later editor never takes it over");
		assertEquals(Toast.Visibility.SHOW, this.queuedNotice(failure).render(null, null, 4), "a notice queued in that editor is its own");
	}

	// A run that was admitted on demand can still run out of memory later: that refusal has no forecast, but it is a memory notice too.
	@Test
	void aPlainMemoryRefusalNoticeFollowsTheDraftAndTheEditorLikeAForecast() {
		var failure = this.refuse(new IOException("admission", FluvialEstimateMemoryTest.admissionRefusal()));
		var coordinator = this.screen.fluvialCoordinator();
		var original = new FluvialDraft(42L, "input", "settings", 0, 0);
		var queued = this.queuedNotice(failure);
		assertEquals(Toast.Visibility.SHOW, queued.render(null, null, 0));

		coordinator.updateDraft(true, new FluvialDraft(42L, "input", "changed settings", 0, 0));
		assertNull(coordinator.display().failure(), "another draft is not explained by it");
		assertEquals(Toast.Visibility.HIDE, queued.render(null, null, 1));
		coordinator.updateDraft(true, new FluvialDraft(42L, "input", "settings", 0, 0, false, 1, FluvialWorldPolicy.FOLLOWS_EXPLORATION, true, false, 0));
		assertEquals("", coordinator.display().error(), "nor is the Quick Hydrology draft");
		assertEquals(Toast.Visibility.HIDE, queued.render(null, null, 2));

		coordinator.updateDraft(true, original);
		assertSame(failure, coordinator.display().failure(), "the same draft is explained again");
		assertEquals(Toast.Visibility.SHOW, queued.render(null, null, 3));
		this.screen.setPage(new ListPage());
		assertSame(failure, coordinator.display().failure());
		assertEquals(Toast.Visibility.HIDE, queued.render(null, null, 4), "and leaving the editor ends it");
	}

	// The session keeps the coordinator and its refusal for every editor screen of one Create World, so it also keeps what was announced.
	@Test
	void aRefusalIsAnnouncedOnceAcrossReopenedEditors() {
		try (var session = new PresetEditorSession(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), () -> null)) {
			this.screen = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), session);
			this.screen.open(new WorldSettingsPage(this.screen, this.entry));
			var failure = this.refuse();
			assertTrue(this.screen.announce(failure), "the first editor announces the refusal");
			assertFalse(this.screen.announce(failure), "and does not repeat it while it is open");
			this.screen.onClose();

			var reopened = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), session);
			reopened.open(new WorldSettingsPage(reopened, this.entry));
			assertSame(failure, session.coordinator().display().failure(), "the same settings, the same refusal");
			assertFalse(reopened.announce(failure), "the reopened editor has already had it announced");
			assertTrue(reopened.announce(new IOException("another start failed")), "a different failure is announced");
		}
	}

	@Test
	void aNoticeQueuedInTheEditorIsGoneOnceTheEditorClosesAndTheSessionKeepsItsResult() {
		try (var session = new PresetEditorSession(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), () -> null)) {
			this.screen = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), session);
			this.screen.open(new WorldSettingsPage(this.screen, this.entry));
			var failure = this.refuse();
			var queued = this.queuedNotice(failure);
			assertEquals(Toast.Visibility.SHOW, queued.render(null, null, 0));
			this.screen.onClose();
			assertEquals(List.of("parent"), this.screen.shown);
			assertSame(failure, session.coordinator().display().failure(), "Create World still holds the refusal for its next editor");
			assertEquals(Toast.Visibility.HIDE, queued.render(null, null, 1));
		}
	}

	@Test
	void doneSavesWithoutAsking() throws IOException {
		this.edit();
		assertTrue(this.screen.onDone(), "the legacy Done closes the editor");
		this.screen.closeAfterDone();
		assertNull(this.screen.dialog, "Done does not ask");
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE), "Done saves the edits");
		assertFalse(this.entry.isDirty());
		assertEquals(List.of("parent"), this.screen.shown);
	}

	// E8: a read-only preset file made Done close the editor anyway. Now the editor stays with the reason under it; Done saves once
	// the file can be written, and Cancel still offers to leave without saving.
	@Test
	void doneWhoseSaveFailsStaysInTheEditorSaysWhyAndCanRetryOrLeave() throws IOException {
		this.edit();
		this.storage.readOnly = true;
		assertTrue(this.screen.onDone());
		this.screen.closeAfterDone();
		assertFalse(this.screen.shown.contains("parent"), "the editor stays open: " + this.screen.shown);
		assertEquals(1, this.screen.failures.size(), "the player is told");
		Component status = this.screen.publicationStatus();
		assertNotNull(status, "the reason stays under the editor");
		var line = assertInstanceOf(TranslatableContents.class, status.getContents());
		assertEquals(RTFTranslationKeys.GUI_PRESET_SAVE_FAILED_STAY, line.getKey());
		assertEquals("Mine", line.getArgs()[0]);
		var reason = assertInstanceOf(TranslatableContents.class, ((Component) line.getArgs()[1]).getContents());
		assertEquals(RTFTranslationKeys.GUI_PRESET_SAVE_READ_ONLY, reason.getKey(), "a read-only file is named as such, not by its path");
		assertEquals(this.onDisk, this.storage.text(FILE), "the old file is kept");
		assertTrue(this.entry.isDirty(), "the edits are still unsaved");
		assertInstanceOf(WorldSettingsPage.class, this.screen.page());
		// Create World shows itself once the reload that Done started is over; the editor comes back over it.
		this.screen.shown.clear();
		this.screen.legacyApplied(null);
		assertEquals(List.of("editor"), this.screen.shown, "the editor comes back after the packs are applied");
		this.screen.shown.clear();
		this.screen.legacyApplied(new IllegalStateException("reload refused"));
		assertTrue(this.screen.shown.isEmpty(), "a failed reload keeps the game's own answer");

		this.storage.readOnly = false;
		assertTrue(this.screen.onDone());
		this.screen.closeAfterDone();
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE), "Done again saves");
		assertNull(this.screen.publicationStatus(), "and the reason goes");
		assertEquals(List.of("parent"), this.screen.shown);
		this.screen.legacyApplied(null);
		assertEquals(List.of("parent"), this.screen.shown, "a saved Done leaves the editor closed after the reload");
	}

	@Test
	void cancelAfterAFailedDoneSaveAsksAndCanLeaveWithoutSaving() {
		this.edit();
		this.storage.readOnly = true;
		this.screen.closeAfterDone();
		assertFalse(this.screen.shown.contains("parent"));
		this.screen.onClose();
		this.screen.takeDialog().choose().accept(Choice.DISCARD);
		assertEquals("parent", this.screen.shown.getLast(), "Cancel leaves once the player says so");
		assertNull(this.screen.publicationStatus());
		assertEquals(this.onDisk, this.storage.text(FILE));
	}

	@Test
	void aFailedLegacyDoneStaysInTheEditorAndSavesNothing() throws IOException {
		this.edit();
		this.screen.applyFailure = new IOException("There is not enough space on the disk");
		assertFalse(this.screen.onDone(), "the editor stays open, so Done does not go on to save");
		assertEquals(List.of("apply: There is not enough space on the disk"), this.screen.failures, "the player is told why");
		assertTrue(this.storage.operations.isEmpty(), "nothing is written: " + this.storage.operations);
		assertEquals(this.onDisk, this.storage.text(FILE), "the old file is kept");
		assertTrue(this.entry.isDirty(), "the edits are still unsaved");
		assertTrue(this.screen.shown.isEmpty(), "the editor stays");

		this.screen.applyFailure = null;
		assertTrue(this.screen.onDone(), "Done again, once the datapack is written");
		this.screen.closeAfterDone();
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE), "now the edits are saved");
	}

	@Test
	void doneWithoutChangesWritesNothing() {
		this.screen.closeAfterDone();
		assertTrue(this.storage.operations.isEmpty(), "nothing to save");
		assertEquals(List.of("parent"), this.screen.shown);
	}

	@Test
	void aFinishedPublicationSavesThePresetItFroze() throws IOException {
		this.edit();
		Preset frozen = this.entry.getPreset().copy();
		// An edit after Done froze the preset is not what was published.
		this.entry.getPreset().world().continent.continentScale += 1;
		this.screen.commitAndClose(this.entry, frozen);
		assertNull(this.screen.dialog);
		assertEquals(PresetFiles.text(PresetEntry.encode(frozen)), this.storage.text(FILE), "the published preset is saved");
		assertEquals(List.of("parent"), this.screen.shown);
	}

	@Test
	void aBuiltInPresetAsksWithoutSaveAndDoneWritesNothing() {
		PresetEntry builtin = new PresetEntry(Component.literal("Default"), TestContexts.preset(), true, (button) -> {});
		this.screen.open(new WorldSettingsPage(this.screen, builtin));
		builtin.getPreset().world().continent.continentScale += 100;
		this.screen.onClose();
		PresetExitScreen.Request dialog = this.screen.takeDialog();
		assertNotNull(dialog, "changes to a built-in preset would be lost, so leaving asks");
		assertFalse(dialog.canSave(), "a built-in preset has no file to save to");
		dialog.choose().accept(Choice.KEEP_EDITING);
		this.screen.shown.clear();

		this.screen.closeAfterDone();
		assertTrue(this.storage.operations.isEmpty(), "Done uses the edits without writing a file");
		assertEquals(List.of("parent"), this.screen.shown);
	}

	@Test
	void theDirtyStateFollowsTheCodecFormNotTheWidgets() {
		assertFalse(this.entry.isDirty(), "a preset just read is clean");
		this.edit();
		assertTrue(this.entry.isDirty(), "an edit makes the preset differ from its saved copy");
		this.entry.getPreset().world().continent.continentScale -= 100;
		assertFalse(this.entry.isDirty(), "an edit undone by hand is clean again");
		assertFalse(this.entry.differsFromSaved(this.entry.getPreset().copy()), "a copy has the same codec form");
	}

	private static final class TestScreen extends PresetConfigScreen {
		final List<Object> shown = new ArrayList<>();
		final List<String> failures = new ArrayList<>();
		IOException applyFailure;
		PresetExitScreen.Request dialog;
		boolean reshownAsResize;

		TestScreen(PresetFiles files) {
			super(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), Runnable::run, Runnable::run, null, files);
			this.width = 400;
			this.height = 300;
		}

		// The game's editor: the result stays with Create World's session when the screen closes.
		TestScreen(PresetFiles files, PresetEditorSession session) {
			super(session.coordinator(), Runnable::run, Runnable::run, null, files, session);
			this.width = 400;
			this.height = 300;
		}

		void open(Page page) {
			this.currentPage = page;
		}

		Page page() {
			return this.currentPage;
		}

		PresetExitScreen.Request takeDialog() {
			PresetExitScreen.Request request = this.dialog;
			this.dialog = null;
			return request;
		}

		@Override
		public void rebuildWidgets() {
			// Widget rebuilding needs the Minecraft singleton; the exit flow does not.
		}

		@Override
		void show(Screen screen) {
			if (screen == this) {
				this.reshownAsResize = this.resizing();
			}
			this.shown.add(screen == null ? "parent" : screen == this ? "editor" : screen);
		}

		@Override
		void openExitDialog(PresetExitScreen.Request request) {
			this.dialog = request;
		}

		@Override
		void reportSaveFailure(PresetEntry entry, Exception failure) {
			this.failures.add(failure.getMessage());
		}

		@Override
		void reportApplyFailure(PresetEntry entry, Exception failure) {
			this.failures.add("apply: " + failure.getMessage());
		}

		@Override
		public void applyPreset(PresetEntry preset) throws IOException {
			// The legacy Done applies its datapack and closes; the datapack itself is not part of this test.
			if (this.applyFailure != null) {
				throw this.applyFailure;
			}
		}
	}

	private static final class ListPage implements Page {
		@Override
		public Component title() {
			return Component.literal("list");
		}

		@Override
		public void init() {
		}

		@Override
		public Optional<Page> previous() {
			return Optional.empty();
		}

		@Override
		public Optional<Page> next() {
			return Optional.empty();
		}
	}
}
