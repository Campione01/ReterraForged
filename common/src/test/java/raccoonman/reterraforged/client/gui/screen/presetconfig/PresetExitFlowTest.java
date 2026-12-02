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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Choice;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;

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
		PresetExitScreen.Request dialog;
		boolean reshownAsResize;

		TestScreen(PresetFiles files) {
			super(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), Runnable::run, Runnable::run, null, files);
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
		public boolean done(PresetEntry preset) {
			// The legacy Done applies its datapack and closes; the datapack itself is not part of this test.
			return true;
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
