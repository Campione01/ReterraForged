package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Choice;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialEstimateMemoryTest;

/**
 * D284 on the real screen: leaving a preset with changes asks, each choice of the dialog does what it says, and Done saves without asking.
 * A shipped preset is changed in a copy that is written only when it is saved. The preset folder is in memory.
 */
class PresetExitFlowTest {
	private static final Path DIRECTORY = Path.of("presets");
	private static final Path FILE = DIRECTORY.resolve("Mine.json");
	private static final Path COPY = DIRECTORY.resolve("Default (1).json");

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
		this.entry.setFile(FILE, FileTime.fromMillis(0L));
		this.screen.edit(this.entry);
	}

	// The settings write to the preset the screen gives them.
	private void edit() {
		this.screen.editedPreset().world().continent.continentScale += 100;
		this.screen.presetEdited();
	}

	private static PresetEntry other() {
		return new PresetEntry(Component.literal("Other"), TestContexts.preset(), false, (button) -> {});
	}

	private static PresetEntry shipped() {
		return new PresetEntry(Component.literal("Default"), TestContexts.preset(), true, (button) -> {});
	}

	@Test
	void theSettingsChangeThePresetOfTheListItself() {
		assertSame(this.entry.getPreset(), this.screen.editedPreset());
		assertSame(this.entry, this.screen.editedEntry());
		this.edit();
		assertSame(this.entry, this.screen.editedEntry());
		assertTrue(this.entry.isDirty(), "the edit is held");
		assertTrue(this.storage.operations.isEmpty(), "and nothing is written: " + this.storage.operations);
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
		assertEquals("Mine", dialog.presetName().getString());
		assertTrue(this.screen.shown.isEmpty(), "the editor is not left before the choice");
		assertTrue(this.storage.operations.isEmpty(), "asking writes nothing");

		dialog.choose().accept(Choice.KEEP_EDITING);
		assertEquals(List.of("editor"), this.screen.shown, "keep editing shows the editor again");
		assertTrue(this.screen.reshownAsResize, "the editor comes back with its preview, as after a resize");
		assertSame(this.entry, this.screen.editedEntry());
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
	void anotherPresetAsksAndDiscardOpensIt() {
		this.edit();
		PresetEntry other = other();
		this.screen.choose(other);
		assertSame(this.entry, this.screen.editedEntry(), "the choice waits for the answer");
		PresetExitScreen.Request dialog = this.screen.takeDialog();
		assertNotNull(dialog, "another preset with changes asks");
		dialog.choose().accept(Choice.DISCARD);
		assertSame(other, this.screen.editedEntry());
		assertSame(other.getPreset(), this.screen.editedPreset());
		assertEquals(List.of("editor"), this.screen.shown, "the screen replaces the dialog, now with the other preset");
		assertFalse(this.screen.reshownAsResize, "whose land is made anew");
		assertTrue(this.storage.operations.isEmpty(), "discard writes nothing");
	}

	@Test
	void anotherPresetWithoutChangesOpensAtOnceAndTheSameOneDoesNothing() {
		this.screen.choose(this.entry);
		assertSame(this.entry, this.screen.editedEntry());
		PresetEntry other = other();
		this.screen.choose(other);
		assertSame(other, this.screen.editedEntry());
		assertNull(this.screen.dialog);
		assertTrue(this.screen.shown.isEmpty());
	}

	private IOException refuse() {
		var failure = new IOException("wrapped forecast", FluvialEstimateMemoryTest.forecastRefusal());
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
	void theSessionKeepsWhatWasComputedAndThePreset() {
		try (var session = new PresetEditorSession(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), () -> null)) {
			this.screen = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), session);
			this.screen.edit(this.entry);
			var failure = this.refuse();
			this.screen.onClose();
			assertEquals(List.of("parent"), this.screen.shown);
			assertSame(failure, session.coordinator().display().failure(), "Create World still holds the refusal for its next editor");
			assertEquals(FILE.toString(), session.openPreset, "with which preset the next editor opens");
		}
	}

	@Test
	void theNextEditorOpensWithThePresetThatIsStillThere() {
		try (var session = new PresetEditorSession(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), () -> null)) {
			for (Choice choice : List.of(Choice.DISCARD, Choice.SAVE)) {
				this.screen = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), session);
				this.screen.edit(shipped());
				this.edit();
				this.screen.onClose();
				this.screen.takeDialog().choose().accept(choice);
				assertEquals(choice == Choice.SAVE ? COPY.toString() : "Default", session.openPreset, choice.name());
			}
		}
	}

	@Test
	void doneSavesWithoutAsking() throws IOException {
		this.edit();
		this.screen.donePressed();
		assertNull(this.screen.dialog, "Done does not ask");
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE), "Done saves the edits");
		assertFalse(this.entry.isDirty());
		assertEquals(List.of("parent"), this.screen.shown);
	}

	// E8: a read-only preset file made Done close the editor anyway. The editor stays with the reason under it; Done saves once the file can
	// be written, and Cancel still offers to leave without saving.
	@Test
	void doneWhoseSaveFailsStaysInTheEditorSaysWhyAndCanRetryOrLeave() throws IOException {
		this.edit();
		this.storage.readOnly = true;
		this.screen.donePressed();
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
		assertSame(this.entry, this.screen.editedEntry());
		// Create World shows itself once the reload that Done started is over; the editor comes back over it.
		this.screen.shown.clear();
		this.screen.legacyApplied(null);
		assertEquals(List.of("editor"), this.screen.shown, "the editor comes back after the packs are applied");
		this.screen.shown.clear();
		this.screen.legacyApplied(new IllegalStateException("reload refused"));
		assertTrue(this.screen.shown.isEmpty(), "a failed reload keeps the game's own answer");

		this.storage.readOnly = false;
		this.screen.donePressed();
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
		this.screen.donePressed();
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
		this.screen.donePressed();
		assertEquals(List.of("apply: There is not enough space on the disk"), this.screen.failures, "the player is told why");
		assertTrue(this.storage.operations.isEmpty(), "nothing is written: " + this.storage.operations);
		assertEquals(this.onDisk, this.storage.text(FILE), "the old file is kept");
		assertTrue(this.entry.isDirty(), "the edits are still unsaved");
		assertTrue(this.screen.shown.isEmpty(), "the editor stays");

		this.screen.applyFailure = null;
		this.screen.donePressed();
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE), "Done again, once the datapack is written");
		assertEquals(List.of("parent"), this.screen.shown);
	}

	@Test
	void doneWithoutChangesWritesNothing() {
		this.screen.donePressed();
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
	void aShippedPresetIsLookedAtAndUsedWithoutAFile() {
		PresetEntry shipped = shipped();
		this.screen.choose(shipped);
		assertSame(shipped, this.screen.editedEntry());
		assertNotSame(shipped.getPreset(), this.screen.editedPreset(), "the settings never get the shipped one");
		this.screen.donePressed();
		assertSame(shipped, this.screen.applied, "Done uses it as it is");
		assertNull(this.screen.dialog);
		assertTrue(this.storage.operations.isEmpty(), this.storage.operations::toString);
		assertEquals(List.of("parent"), this.screen.shown);
	}

	@Test
	void theFirstChangeOfAShippedPresetMakesACopyThatIsWrittenWhenItIsSaved() throws IOException {
		PresetEntry shipped = shipped();
		this.screen.choose(shipped);
		this.edit();
		PresetEntry copy = this.screen.editedEntry();
		assertEquals("Default (1)", copy.getName().getString());
		assertFalse(copy.isBuiltin());
		assertFalse(shipped.isDirty(), "the shipped one stays as it is");
		assertTrue(this.storage.operations.isEmpty(), "a change writes nothing");

		this.screen.onClose();
		PresetExitScreen.Request dialog = this.screen.takeDialog();
		assertEquals("Default (1)", dialog.presetName().getString());
		dialog.choose().accept(Choice.SAVE);
		assertEquals(PresetFiles.text(PresetEntry.encode(this.screen.editedPreset())), this.storage.text(COPY));
		assertEquals(COPY, copy.file());
		assertEquals(List.of("parent"), this.screen.shown);
	}

	@Test
	void theResultOfASavedCopyIsNoneOfTheShippedPresetOpenedAnew() {
		var coordinator = this.screen.fluvialCoordinator();
		var computed = new FluvialDraft(RealisticPublicationTest.SEED, "input", "settings", 0, 0);
		var changed = new FluvialDraft(RealisticPublicationTest.SEED, "input", "other settings", 0, 0);
		this.screen.choose(shipped());
		this.edit();
		coordinator.editing(this.screen.presetKey());
		coordinator.updateDraft(true, computed);
		var result = RealisticPublicationTest.result();
		assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
			@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(result); }
			@Override public void cancel() {}
		}));
		coordinator.frameShown(false, result.identity().contentHash());
		coordinator.frameShown(true, result.identity().contentHash());
		assertEquals(FluvialPreviewState.READY, coordinator.state());

		PresetEntry copy = this.screen.editedEntry();
		this.screen.choose(shipped());
		this.screen.takeDialog().choose().accept(Choice.SAVE);
		assertEquals(COPY, copy.file());
		coordinator.editing(this.screen.presetKey());
		coordinator.updateDraft(true, changed);
		assertEquals(FluvialPreviewState.NO_RESULT, coordinator.state(), "never computed");
		this.screen.edit(copy);
		coordinator.editing(this.screen.presetKey());
		coordinator.updateDraft(true, changed);
		assertEquals(FluvialPreviewState.STALE, coordinator.state(), "the copy has been, with other settings");
	}

	@Test
	void doneSavesTheCopyAndDiscardForgetsIt() throws IOException {
		this.screen.choose(shipped());
		this.edit();
		this.screen.onClose();
		this.screen.takeDialog().choose().accept(Choice.DISCARD);
		assertTrue(this.storage.operations.isEmpty(), "discard writes nothing");

		this.screen.edit(shipped());
		this.edit();
		PresetEntry copy = this.screen.editedEntry();
		this.screen.donePressed();
		assertSame(copy, this.screen.applied, "the changed one is applied");
		assertEquals(PresetFiles.text(PresetEntry.encode(copy.getPreset())), this.storage.text(COPY));
	}

	@Test
	void aChangeThatIsTakenBackLeavesTheShippedPreset() {
		PresetEntry shipped = shipped();
		this.screen.choose(shipped);
		this.edit();
		this.screen.editedPreset().world().continent.continentScale -= 100;
		assertSame(shipped, this.screen.editedEntry());
		this.screen.onClose();
		assertNull(this.screen.dialog, "nothing to ask");
	}

	@Test
	void aCopyThatCannotBeSavedSaysSoAndStays() {
		this.screen.choose(shipped());
		this.edit();
		this.storage.failReplace = true;
		this.screen.donePressed();
		assertEquals(1, this.screen.failures.size());
		assertNotNull(this.screen.publicationStatus(), "the reason stays under the editor");
		assertFalse(this.screen.shown.contains("parent"));
		this.screen.onClose();
		assertNotNull(this.screen.takeDialog(), "leaving with changes asks");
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
		PresetEntry applied;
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
			this.applied = preset;
		}
	}
}
