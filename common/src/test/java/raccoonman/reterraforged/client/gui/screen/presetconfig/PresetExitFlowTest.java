package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Choice;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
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

	@TempDir
	Path datapacks;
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
		// Create World has shown itself after the reload, before Done saves.
		assertEquals(List.of("editor"), this.screen.shown, "the editor comes back over it");
		this.screen.shown.clear();

		this.storage.readOnly = false;
		this.screen.donePressed();
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE), "Done again saves");
		assertNull(this.screen.publicationStatus(), "and the reason goes");
		assertEquals(List.of("parent"), this.screen.shown);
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
	void aDoneWhoseDatapackCannotBeWrittenStaysInTheEditorAndSavesNothing() throws IOException {
		this.edit();
		this.screen.writeFailure = new IOException("There is not enough space on the disk");
		this.screen.donePressed();
		assertEquals(List.of("apply: Datapack export failed: There is not enough space on the disk"), this.screen.failures, "the player is told why");
		assertTrue(this.storage.operations.isEmpty(), "nothing is written: " + this.storage.operations);
		assertEquals(this.onDisk, this.storage.text(FILE), "the old file is kept");
		assertTrue(this.entry.isDirty(), "the edits are still unsaved");
		assertTrue(this.screen.shown.isEmpty(), "the editor stays");

		this.screen.writeFailure = null;
		this.screen.donePressed();
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE), "Done again, once the datapack is written");
		assertEquals(List.of("parent"), this.screen.shown);
	}

	/** The pack of a computed world lies in the creation folder; now the rivers are off, and Create World refuses the new pack. */
	@Test
	void theOldPackStaysUntilCreateWorldHasLoadedTheNewOne() throws IOException {
		Path pack = this.datapacks.resolve(RealisticPublication.PACK_FILE);
		Files.writeString(pack, "prepared");
		List<String> selection = List.of("vanilla", RealisticPublication.PACK_ID, "file/other.zip");
		this.screen.selection.addAll(selection);
		this.screen.loadsLater = true;
		this.edit();
		this.screen.donePressed();
		var host = this.screen.host;
		assertTrue(host.forced, "a pack that was selected is loaded again");
		assertEquals(2, this.packFiles(), "the old one is kept beside the new one");
		assertTrue(this.screen.shown.isEmpty(), "the editor waits");
		assertTrue(this.storage.operations.isEmpty(), "and saves nothing yet: " + this.storage.operations);

		this.screen.donePressed();
		assertSame(host, this.screen.host, "Done twice publishes once");
		this.screen.onClose();
		assertFalse(this.screen.shouldCloseOnEsc());
		assertNull(this.screen.dialog, "nor can the editor be left now");
		assertTrue(this.screen.shown.isEmpty());

		host.completion.accept(new IllegalStateException("a biome is missing"));
		assertEquals("prepared", Files.readString(pack), "the computed world is back");
		assertEquals(selection, this.screen.selection);
		assertEquals(1, this.packFiles());
		assertEquals(List.of("apply: a biome is missing"), this.screen.failures);
		assertNotNull(this.screen.publicationStatus());
		assertEquals(this.onDisk, this.storage.text(FILE), "the edit is not saved");
		assertTrue(this.entry.isDirty());
		assertTrue(this.screen.shown.isEmpty(), "and the editor stays");

		this.screen.donePressed();
		this.screen.host.completion.accept(null);
		assertEquals(Set.of("pack.mcmeta", "data/reterraforged/presets/preset.json"), RealisticPublicationTest.entries(pack), "the new pack without a computed world");
		assertEquals(1, this.packFiles());
		assertNull(this.screen.host.seed, "the seed box keeps what the player wrote");
		assertEquals(PresetFiles.text(PresetEntry.encode(this.entry.getPreset())), this.storage.text(FILE));
		assertEquals(List.of("parent"), this.screen.shown);
	}

	@Test
	void doneDoesNothingWhileAComputationRuns() {
		var coordinator = this.screen.fluvialCoordinator();
		coordinator.updateDraft(true, new FluvialDraft(42L, "input", "settings", 0, 0));
		assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
			@Override public CompletableFuture<FluvialResult> completion() { return new CompletableFuture<>(); }
			@Override public void cancel() {}
		}));
		this.screen.donePressed();
		assertNull(this.screen.host);
		assertTrue(this.screen.shown.isEmpty());
	}

	@Test
	void nothingNewStartsWhileDoneWritesAndAnOrdinaryRunCanStillBeCancelled() {
		this.compute();
		var coordinator = this.screen.fluvialCoordinator();
		var button = new EditorHydrology(this.screen).action();
		assertTrue(button.active().getAsBoolean(), "Recalculate");

		this.screen.loadsLater = true;
		this.screen.donePressed();
		assertTrue(this.screen.publication().busy());
		assertFalse(button.active().getAsBoolean(), "grey while Done writes");
		button.onPress().onPress(null);
		assertFalse(coordinator.start((draft, progress) -> fail("a run beside Done")));
		assertFalse(coordinator.refuse("BALANCED", FluvialEstimateMemoryTest.forecastRefusal()));
		assertEquals(FluvialPreviewState.READY, coordinator.state());
		this.screen.choose(other());
		assertNull(this.screen.dialog, "nor does another preset open");
		assertSame(this.entry, this.screen.editedEntry());

		this.screen.host.completion.accept(new IllegalStateException("a biome is missing"));
		assertTrue(button.active().getAsBoolean());
		assertTrue(coordinator.start((draft, progress) -> job(new CompletableFuture<>())));
		assertTrue(button.active().getAsBoolean(), "Cancel");
		button.onPress().onPress(null);
		assertEquals(FluvialPreviewState.CANCELLING, coordinator.state());
	}

	/** The rivers of the edited preset, for the one seed that the result of the tests has. */
	private void compute() {
		this.screen.setFluvialDraftSource((preset, seed) -> new FluvialDraft(seed, "input", "settings", 0, 0));
		this.screen.editedPreset().rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var coordinator = this.screen.fluvialCoordinator();
		coordinator.updateDraft(true, this.screen.fluvialDraft(this.screen.editedPreset(), this.screen.seed()));
		var result = RealisticPublicationTest.result(FluvialBundle.File.ofBytes("binding.bin", new byte[] { 1 }));
		assertTrue(coordinator.start((draft, progress) -> job(CompletableFuture.completedFuture(result))));
		coordinator.frameShown(false, result.identity().contentHash());
		coordinator.frameShown(true, result.identity().contentHash());
		assertEquals(FluvialPreviewState.READY, coordinator.state());
	}

	/** Create World has a computed world for its seed; in the editor another one is computed, and its datapack is refused. */
	@Test
	void createWorldKeepsItsSeedUntilTheDatapackOfAnotherOneIsLoaded() throws IOException {
		long before = 42L, computed = RealisticPublicationTest.SEED;
		Path pack = this.datapacks.resolve(RealisticPublication.PACK_FILE);
		Files.writeString(pack, "for 42");
		try (var session = new PresetEditorSession(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), () -> null)) {
			this.open(session, before);
			assertEquals(before, this.screen.seed());
			this.screen.setSeed(computed);
			this.compute();
			assertEquals(List.of(), this.screen.givenSeeds, "typing and computing give Create World nothing");
			this.screen.loadsLater = true;
			this.screen.donePressed();
			assertEquals(List.of(), this.screen.givenSeeds);
			this.screen.host.completion.accept(new IllegalStateException("a biome is missing"));
			assertEquals("for 42", Files.readString(pack));
			assertEquals(computed, this.screen.seed(), "the editor goes on with its own");
			this.screen.onClose();
			this.screen.takeDialog().choose().accept(Choice.DISCARD);
			assertEquals(List.of("parent"), this.screen.shown);
			assertEquals(List.of(), this.screen.givenSeeds, "pack and seed of Create World still belong together");

			this.open(session, before);
			assertEquals(computed, this.screen.seed(), "the result that waits for this seed can be used");
			this.screen.setFluvialDraftSource((preset, seed) -> new FluvialDraft(seed, "input", "settings", 0, 0));
			assertNotNull(this.screen.exportableResult(this.entry.getPreset(), this.screen.seed()));
			this.screen.onClose();
			this.open(session, 7L);
			assertEquals(7L, this.screen.seed(), "a seed typed in Create World afterwards counts");
			this.screen.onClose();
			this.open(session, before);
			assertEquals(before, this.screen.seed(), "and ends what was remembered");

			this.screen.setSeed(computed);
			this.compute();
			this.screen.donePressed();
			assertEquals(List.of(computed), this.screen.givenSeeds, "with the loaded datapack");
			assertEquals(List.of("parent"), this.screen.shown);
			this.open(session, computed);
			assertEquals(computed, this.screen.seed());
			assertNull(session.unappliedSeed);
		}
	}

	private void open(PresetEditorSession session, long createWorldSeed) {
		this.screen = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), session);
		this.screen.takeSeed(createWorldSeed);
		this.entry = new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, (button) -> {});
		this.entry.setFile(FILE, FileTime.fromMillis(0L));
		this.screen.edit(this.entry);
	}

	@Test
	void withoutComputedRiversOnlyASeedThatWasChangedInTheEditorReachesCreateWorld() {
		this.screen.donePressed();
		assertEquals(List.of("parent"), this.screen.shown);
		assertEquals(List.of(), this.screen.givenSeeds, "an empty seed box, or words in it, stay");

		this.screen = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage));
		this.screen.edit(this.entry);
		this.screen.loadsLater = true;
		this.screen.setSeed(5L);
		this.screen.donePressed();
		assertEquals(List.of(), this.screen.givenSeeds);
		this.screen.host.completion.accept(null);
		assertEquals(List.of(5L), this.screen.givenSeeds, "the world is the one the previews showed");
	}

	private static FluvialComputation.Job job(CompletableFuture<FluvialResult> completion) {
		return new FluvialComputation.Job() {
			@Override public CompletableFuture<FluvialResult> completion() { return completion; }
			@Override public void cancel() {}
		};
	}

	private long packFiles() throws IOException {
		try (var files = Files.list(this.datapacks)) {
			return files.count();
		}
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

	private final class TestScreen extends PresetConfigScreen {
		final List<Object> shown = new ArrayList<>();
		final List<String> failures = new ArrayList<>();
		final List<String> selection = new ArrayList<>();
		final List<Long> givenSeeds = new ArrayList<>();
		IOException writeFailure;
		boolean loadsLater;
		PresetEntry applied;
		RealisticPublicationTest.FakeHost host;
		PresetExitScreen.Request dialog;
		boolean reshownAsResize;

		{
			this.takeSeed(RealisticPublicationTest.SEED);
		}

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
		void writeCreateWorldSeed(long seed) {
			this.givenSeeds.add(seed);
		}

		// Create World with a real datapack folder. What stands in the pack is not part of this test.
		@Override
		RealisticPublication.Host publicationHost(PresetEntry entry, Preset frozen) {
			this.applied = entry;
			this.host = new RealisticPublicationTest.FakeHost(PresetExitFlowTest.this.datapacks, this.selection) {
				@Override
				public void writePresetDatapack(Path directory) throws IOException {
					if (TestScreen.this.writeFailure != null) throw TestScreen.this.writeFailure;
					super.writePresetDatapack(directory);
				}

				@Override
				public void apply(boolean forceReload, Consumer<Throwable> completion) {
					super.apply(forceReload, completion);
					if (!TestScreen.this.loadsLater) completion.accept(null);
				}

				@Override
				public void showFailure(String message, boolean notReady) {
					TestScreen.this.failures.add("apply: " + message);
				}

				@Override
				public void writeSeed(long seed) {
					super.writeSeed(seed);
					TestScreen.this.applySeed(seed);
				}

				@Override
				public void close() {
					TestScreen.this.commitAndClose(entry, frozen);
				}
			};
			return this.host;
		}
	}
}
