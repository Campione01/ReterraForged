package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Choice;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/**
 * Love's item 11: the preset list's Export writes the REALISTIC result the editor computed, however the editor was left. Before,
 * only "<<" back to the list kept it; Escape, Cancel and Done closed the editor screen and its result with it. Every way out now
 * saves or asks as the exit protection does, and the result stays with Create World until Create World itself goes away.
 */
class ExportAfterLeavingTest {
	private static final Path DIRECTORY = Path.of("presets");
	private static final Path FILE = DIRECTORY.resolve("Mine.json");
	private static final long SEED = 42L;

	private FakePresetStorage storage;
	private PresetEditorSession session;
	private FluvialPreviewCoordinator coordinator;
	private final List<Job> jobs = new ArrayList<>();
	private PresetEntry entry;
	private TestScreen editor;
	private Result result;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	// A user preset saved with RTF's rivers; the player turns REALISTIC on in the editor and computes it.
	@BeforeEach
	void computeInTheEditor() throws Exception {
		this.storage = new FakePresetStorage();
		this.coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);
		this.session = new PresetEditorSession(this.coordinator, () -> {
			throw new AssertionError("this test starts no preparation service");
		});
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		this.entry = new PresetEntry(Component.literal("Mine"), preset, false, (button) -> {});
		this.storage.put(FILE, PresetFiles.text(PresetEntry.encode(preset)));
		this.editor = this.screen();
		this.editor.open(new WorldSettingsPage(this.editor, this.entry));
		this.entry.getPreset().rivers().hydrologyMode = HydrologyMode.REALISTIC;
		this.result = this.compute(this.entry.getPreset(), "hash-1");
	}

	private Result compute(Preset preset, String hash) {
		FluvialDraft draft = RealisticPreparation.draft(preset, SEED);
		assertNotNull(draft);
		this.coordinator.updateDraft(true, draft);
		assertTrue(this.coordinator.start(this::job));
		Result computed = new Result(hash, draft);
		this.jobs.getLast().completion.complete(computed);
		this.coordinator.frameShown(false, hash);
		this.coordinator.frameShown(true, hash);
		assertEquals(FluvialPreviewState.READY, this.coordinator.state());
		return computed;
	}

	private FluvialComputation.Job job(FluvialDraft draft, Consumer<FluvialProgressSnapshot> progress) {
		Job job = new Job();
		this.jobs.add(job);
		return job;
	}

	private TestScreen screen() {
		return new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), this.session);
	}

	// The preset as the reopened preset list reads it from its file.
	private Preset saved() {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(this.storage.text(FILE))).result().orElseThrow();
	}

	// Customize opened again on the same Create World: a new editor screen on the preset list.
	private FluvialResult exportAfterReopening() {
		TestScreen reopened = this.screen();
		reopened.open(new ListPage());
		return reopened.exportableResult(this.saved(), SEED);
	}

	@Test
	void escapeThenSaveKeepsTheResultForExport() {
		assertTrue(this.editor.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
		this.editor.takeDialog().choose().accept(Choice.SAVE);
		assertEquals(List.of("parent"), this.editor.shown, "Escape left the editor after saving");
		assertEquals(0, this.result.released.get(), "leaving the editor keeps the result");
		assertSame(this.result, this.exportAfterReopening(), "Export finds the result computed for the saved preset");
	}

	@Test
	void cancelThenSaveKeepsTheResultForExport() {
		this.editor.onClose();
		this.editor.takeDialog().choose().accept(Choice.SAVE);
		assertEquals(List.of("parent"), this.editor.shown);
		assertSame(this.result, this.exportAfterReopening());
	}

	@Test
	void doneSavesAndKeepsTheResultForExport() {
		assertTrue(this.editor.onDone());
		this.editor.closeAfterDone();
		assertNull(this.editor.dialog, "Done saves without asking");
		assertEquals(List.of("parent"), this.editor.shown);
		assertEquals(0, this.result.released.get());
		assertSame(this.result, this.exportAfterReopening(), "after Done, Export on the list still has the result");
	}

	@Test
	void backToTheListThenSaveKeepsTheResultOnTheSameScreen() {
		ListPage list = new ListPage();
		this.editor.setPage(list);
		this.editor.takeDialog().choose().accept(Choice.SAVE);
		assertSame(list, this.editor.page(), "<< reaches the preset list");
		assertSame(this.result, this.editor.exportableResult(this.saved(), SEED), "<< kept the result, as before");
	}

	@Test
	void escapeWithoutChangesKeepsTheResult() throws Exception {
		new PresetFiles(() -> DIRECTORY, this.storage).save(this.entry, this.entry.getPreset());
		assertTrue(this.editor.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
		assertNull(this.editor.dialog, "nothing to ask");
		assertEquals(List.of("parent"), this.editor.shown);
		assertSame(this.result, this.exportAfterReopening());
	}

	@Test
	void discardKeepsTheResultButExportFollowsTheSavedPreset() {
		this.editor.onClose();
		this.editor.takeDialog().choose().accept(Choice.DISCARD);
		assertEquals(0, this.result.released.get(), "the result stays for the session");
		assertEquals(HydrologyMode.FLAT, this.saved().rivers().hydrologyMode, "discard kept the file");
		assertNull(this.exportAfterReopening(), "the saved preset uses RTF's rivers, so Export writes no REALISTIC result");
	}

	@Test
	void aResultForOtherSettingsIsNotExported() {
		this.editor.onClose();
		this.editor.takeDialog().choose().accept(Choice.SAVE);
		Preset other = this.saved();
		other.fluvialErosion().valleyWidth += 0.5F;
		assertNull(this.screen().exportableResult(other, SEED), "settings never computed have no result");
		assertNull(this.screen().exportableResult(this.saved(), SEED + 1), "nor has another seed");
	}

	@Test
	void anEditorThatLeftAStaleViewStillExportsTheSavedResult() {
		// The player computed, saved, then changed a setting and left without saving: the editor's view went STALE.
		this.editor.onClose();
		this.editor.takeDialog().choose().accept(Choice.SAVE);
		TestScreen second = this.screen();
		PresetEntry reopened = new PresetEntry(Component.literal("Mine"), this.saved(), false, (button) -> {});
		second.open(new WorldSettingsPage(second, reopened));
		reopened.getPreset().fluvialErosion().valleyWidth += 0.5F;
		this.coordinator.updateDraft(true, RealisticPreparation.draft(reopened.getPreset(), SEED));
		assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
		second.onClose();
		second.takeDialog().choose().accept(Choice.DISCARD);
		assertSame(this.result, this.exportAfterReopening(), "the saved preset's result is exported whatever the editor showed last");
	}

	@Test
	void leavingCreateWorldReleasesTheResult() {
		this.editor.onClose();
		this.editor.takeDialog().choose().accept(Choice.SAVE);
		this.session.close();
		assertEquals(1, this.result.released.get(), "Create World gone: the result and its pins are released");
		assertNull(this.exportAfterReopening(), "a closed session exports nothing");
		assertTrue(this.session.closed());
		assertThrows(IllegalStateException.class, this.session::preparation, "a closed session makes no preparation");
	}

	@Test
	void anEditorClosedWhileComputingCancelsTheRunAndKeepsThePreviousResult() {
		this.entry.getPreset().fluvialErosion().valleyWidth += 0.5F;
		this.coordinator.updateDraft(true, RealisticPreparation.draft(this.entry.getPreset(), SEED));
		assertTrue(this.coordinator.start(this::job));
		this.session.editorClosed();
		assertTrue(this.jobs.getLast().cancelled, "no one follows the run any more");
		assertEquals(0, this.result.released.get(), "the previous result stays");
	}

	@Test
	void everyEditorOfOneCreateWorldSharesOnePreparation() {
		List<RealisticPreparation> made = new ArrayList<>();
		var shared = new PresetEditorSession(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), () -> {
			RealisticPreparation preparation = new RealisticPreparation(Path.of("session-preparation"));
			made.add(preparation);
			return preparation;
		});
		TestScreen first = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), shared);
		TestScreen second = new TestScreen(new PresetFiles(() -> DIRECTORY, this.storage), shared);
		assertSame(first.realisticPreparation(), second.realisticPreparation());
		assertEquals(1, made.size(), "made once, when REALISTIC first starts");
		shared.close();
		assertFalse(made.isEmpty());
	}

	private static final class TestScreen extends PresetConfigScreen {
		final List<Object> shown = new ArrayList<>();
		PresetExitScreen.Request dialog;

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
			assertNotNull(request, "leaving with unsaved changes asks");
			return request;
		}

		@Override
		long seed() {
			return SEED;
		}

		@Override
		public void rebuildWidgets() {
			// Widget rebuilding needs the Minecraft singleton; leaving does not.
		}

		@Override
		void show(Screen screen) {
			this.shown.add(screen == null ? "parent" : screen == this ? "editor" : screen);
		}

		@Override
		void openExitDialog(PresetExitScreen.Request request) {
			this.dialog = request;
		}

		@Override
		void reportSaveFailure(PresetEntry entry, Exception failure) {
			throw new AssertionError("the in-memory save failed", failure);
		}

		@Override
		public boolean done(PresetEntry preset) {
			// The datapack Done writes is not part of this test; Done closes as the legacy Done does.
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

	private static final class Job implements FluvialComputation.Job {
		final CompletableFuture<FluvialResult> completion = new CompletableFuture<>();
		boolean cancelled;

		@Override
		public CompletableFuture<FluvialResult> completion() {
			return this.completion;
		}

		@Override
		public void cancel() {
			this.cancelled = true;
		}
	}

	private static final class Result implements FluvialResult {
		final FluvialResultIdentity identity;
		final AtomicInteger released = new AtomicInteger();

		Result(String hash, FluvialDraft draft) {
			this.identity = new FluvialResultIdentity("manifest-" + hash, hash, draft.seed(), draft.inputFingerprint(), draft.settingsFingerprint(),
				draft.islands(), draft.policy(), draft.fastMode(), draft.rillsEnabled(), draft.timeBudgetSeconds());
		}

		@Override
		public FluvialResultIdentity identity() {
			return this.identity;
		}

		@Override
		public boolean ownsAnchor(int x, int z) {
			return true;
		}

		@Override
		public FluvialOverlay overlay() {
			return null;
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
}
