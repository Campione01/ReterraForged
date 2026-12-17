package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.TestFonts;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * Step 14, the export toast: Export as Datapack wrote the zip on the client thread, so the screen stood still with nothing on it
 * for the seconds a REALISTIC bundle takes, and its toast was added only then and still had to slide in. The zip is written off
 * the client thread now, under one toast that is up from the start and changes its text in the client task that ends the export.
 */
class DatapackExportTest {
	private static final Path OUTPUT = Path.of("exports", "Mine.zip");
	private static final Path LONG_OUTPUT = Path.of("C:/Users/Player/AppData/Roaming/.minecraft/versions/1.21.1-NeoForge/config/reterraforged",
		"exports", "A preset whose name runs well past the screen.zip");

	private final Deque<Runnable> background = new ArrayDeque<>();
	private final Deque<Runnable> client = new ArrayDeque<>();
	private final List<String> events = new ArrayList<>();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theToastIsUpBeforeTheZipIsWrittenAndShowsTheOutcomeInTheTaskThatEndsTheExport() {
		var export = new DatapackExport(this.background::add, this.client::add);
		assertTrue(export.start(OUTPUT, () -> this.events.add("write"), new Events(), () -> this.events.add("list read again")));
		assertEquals(List.of("exporting " + OUTPUT), this.events, "the toast comes up as the export starts, before anything is written");
		assertTrue(export.busy());
		this.background.removeFirst().run();
		assertEquals(List.of("exporting " + OUTPUT, "write"), this.events, "the zip is written off the client thread under the same toast");
		assertTrue(export.busy(), "until the client thread hears of it");
		assertEquals(1, this.client.size());
		this.client.removeFirst().run();
		assertEquals(List.of("exporting " + OUTPUT, "write", "exported " + OUTPUT, "list read again"), this.events,
			"the outcome is shown in the client task that ends the export");
		assertFalse(export.busy());
	}

	@Test
	void aFailedExportReportsItsReasonAndLeavesTheListAsItWas() {
		var export = new DatapackExport(this.background::add, this.client::add);
		export.start(OUTPUT, () -> {
			throw new IOException("disk full");
		}, new Events(), () -> this.events.add("list read again"));
		this.background.removeFirst().run();
		this.client.removeFirst().run();
		assertEquals(List.of("exporting " + OUTPUT, "failed " + OUTPUT + ": disk full"), this.events, "the selection stays for another try");
		assertFalse(export.busy());
	}

	@Test
	void aSecondExportWhileOneIsWrittenIsIgnored() {
		var export = new DatapackExport(this.background::add, this.client::add);
		assertTrue(export.start(OUTPUT, () -> {}, new Events(), () -> {}));
		assertFalse(export.start(Path.of("exports", "Other.zip"), () -> this.events.add("second write"), new Events(), () -> {}));
		assertEquals(List.of("exporting " + OUTPUT), this.events);
		assertEquals(1, this.background.size());
	}

	@Test
	void aRefusedBackgroundTaskEndsTheExportAsAFailure() {
		var export = new DatapackExport(task -> {
			throw new RejectedExecutionException("pool closed");
		}, this.client::add);
		export.start(OUTPUT, () -> this.events.add("write"), new Events(), () -> this.events.add("list read again"));
		assertEquals(List.of("exporting " + OUTPUT, "failed " + OUTPUT + ": pool closed"), this.events);
		assertFalse(export.busy(), "the screen can be left again");
	}

	@Test
	void theToastStaysWhileTheZipIsWrittenAndItsTextBecomesTheOutcome() {
		List<Toast> added = new ArrayList<>();
		List<Face> faces = new ArrayList<>();
		var notice = new ExportToast.Notice(added::add, (title, message) -> {
			Face face = new Face(title, message);
			faces.add(face);
			return face;
		}, (key, reason) -> this.events.add(key + ": " + reason.getString()));
		notice.exporting(OUTPUT);
		assertEquals(1, added.size());
		ExportToast toast = (ExportToast) added.getFirst();
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_BUTTON_EXPORT_PROGRESS), faces.getFirst().title);
		assertEquals(OUTPUT.toString(), faces.getFirst().message.getString());
		assertEquals(Toast.Visibility.SHOW, toast.visibility(0L, 1.0));
		assertEquals(Toast.Visibility.SHOW, toast.visibility(60_000L, 1.0), "a system toast would have gone after five seconds");
		notice.exported(OUTPUT);
		assertEquals(1, added.size(), "the outcome is shown on the toast already up, with no new one to slide in");
		assertEquals(1, faces.size());
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_BUTTON_EXPORT_SUCCESS), faces.getFirst().title);
		assertEquals(OUTPUT.toString(), faces.getFirst().message.getString());
		assertEquals(Toast.Visibility.SHOW, toast.visibility(61_000L, 1.0), "the first frame of the outcome");
		assertEquals(Toast.Visibility.SHOW, toast.visibility(61_000L + ExportToast.DISPLAY_MILLIS - 1, 1.0));
		assertEquals(Toast.Visibility.HIDE, toast.visibility(61_000L + ExportToast.DISPLAY_MILLIS, 1.0));
		assertTrue(this.events.isEmpty());
	}

	@Test
	void theOutcomeStaysAsLongAsThePlayersNotificationTimeSays() {
		List<Toast> added = new ArrayList<>();
		var notice = new ExportToast.Notice(added::add, Face::new, (key, reason) -> {});
		notice.exporting(OUTPUT);
		notice.exported(OUTPUT);
		ExportToast toast = (ExportToast) added.getFirst();
		assertEquals(Toast.Visibility.SHOW, toast.visibility(100L, 2.0));
		assertEquals(Toast.Visibility.SHOW, toast.visibility(100L + 2 * ExportToast.DISPLAY_MILLIS - 1, 2.0));
		assertEquals(Toast.Visibility.HIDE, toast.visibility(100L + 2 * ExportToast.DISPLAY_MILLIS, 2.0));
	}

	// The owner's 4K screen at GUI scale 6 and a 1080p one at scale 3 are both 640 wide. An export's path too wide for one line
	// there wraps under the title as a failure's message does, from the first frame to the outcome; a path that fits stays on one
	// line. Either way it is the hydrology line's notice, running while the export is written and ready once it is.
	@Test
	void aPathTooWideForTheScreenWrapsInsideItAndOneThatFitsStaysOnOneLine() {
		Font font = TestFonts.fixedWidth();
		List<Toast> added = new ArrayList<>();
		List<ExportToast.Face> faces = new ArrayList<>();
		var notice = new ExportToast.Notice(added::add, (title, message) -> {
			ExportToast.Face face = ExportToast.face(font, 640, title, message);
			faces.add(face);
			return face;
		}, (key, reason) -> this.events.add(key + ": " + reason.getString()));
		int pathWidth = font.width(LONG_OUTPUT.toString());
		assertTrue(30 + pathWidth > 640, "the path is too wide for one line at 640: " + pathWidth);
		notice.exporting(LONG_OUTPUT);
		ExportToast toast = (ExportToast) added.getFirst();
		assertTrue(toast.width() <= 640, "the toast is inside the screen: " + toast.width());
		int height = toast.height();
		assertTrue(height > 32 && height <= 5 * 32, "the path takes several lines, inside vanilla's five toast slots: " + height);
		notice.exported(LONG_OUTPUT);
		assertEquals(1, faces.size(), "the outcome is written on the toast already up");
		assertTrue(toast.width() <= 640, "the outcome is inside the screen: " + toast.width());
		assertEquals(height, toast.height(), "in the slots the toast was shown in");
		ExportToast.Face fits = ExportToast.face(font, 640, Component.literal("Exported Preset"), Component.literal(OUTPUT.toString()));
		assertEquals(32, fits.height(), "a path that fits takes one line under the title");
		assertTrue(this.events.isEmpty());
	}

	@Test
	void theNoticeRunsWhileTheExportIsWrittenAndIsReadyOnceItIs() {
		List<Toast> added = new ArrayList<>();
		List<Face> faces = new ArrayList<>();
		var notice = new ExportToast.Notice(added::add, (title, message) -> {
			Face face = new Face(title, message);
			faces.add(face);
			return face;
		}, (key, reason) -> {});
		notice.exporting(OUTPUT);
		assertEquals(null, faces.getFirst().tone, "running: the notice starts in its computing look");
		notice.exported(OUTPUT);
		assertEquals(StatusTone.READY, faces.getFirst().tone, "the finished export turns the notice ready");
	}

	@Test
	void aFailureTakesTheToastDownAndShowsTheReasonOnTheFailureToast() {
		List<Toast> added = new ArrayList<>();
		var notice = new ExportToast.Notice(added::add, Face::new, (key, reason) -> this.events.add(key + ": " + reason.getString()));
		notice.exporting(OUTPUT);
		notice.failed(OUTPUT, "disk full");
		assertEquals(Toast.Visibility.HIDE, ((ExportToast) added.getFirst()).visibility(10L, 1.0));
		assertEquals(List.of(Tooltips.failTranslationKey(RTFTranslationKeys.GUI_BUTTON_EXPORT_AS_DATAPACK) + ": disk full"), this.events);
	}

	@Test
	void theEditorCannotBeLeftWhileItsExportIsWritten() throws IOException {
		var screen = new TestScreen(this.background::add, this.client::add);
		var entry = new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, (button) -> {});
		screen.exportInBackground(OUTPUT, entry, () -> this.events.add("list read again"));
		assertEquals(List.of("exporting " + OUTPUT), this.events);
		assertFalse(screen.shouldCloseOnEsc(), "Escape waits for the zip");
		screen.onClose();
		assertTrue(screen.shown.isEmpty(), "Cancel too");
		this.background.removeFirst().run();
		this.client.removeFirst().run();
		assertEquals(List.of("exporting " + OUTPUT, "write Mine", "exported " + OUTPUT, "list read again"), this.events);
		assertTrue(screen.shouldCloseOnEsc());
		screen.onClose();
		assertEquals(List.of("parent"), screen.shown);
	}

	@Test
	void theExportButtonIsGreyedOutWhileTheZipIsWrittenAndTheListDecidesItAfterwards() throws IOException {
		var page = new ExportListPage();
		var screen = new TestScreen(this.background::add, this.client::add, page);
		page.select(screen);
		screen.exportInBackground(OUTPUT, entry(), () -> page.readAgain(screen));
		screen.frame();
		assertFalse(page.export.active, "Export is greyed out while the zip is written");
		assertFalse(screen.nextButton.active || screen.doneButton.active || screen.cancelButton.active, "with the footer");
		this.background.removeFirst().run();
		screen.frame();
		assertFalse(page.export.active, "until the client thread hears the export ended");
		this.client.removeFirst().run();
		screen.frame();
		assertFalse(page.export.active, "the list read again has no selection, so Export stays grey");
		assertFalse(screen.nextButton.active || screen.doneButton.active, "and so do >> and Done");
		assertTrue(screen.cancelButton.active, "the screen can be left again");
	}

	@Test
	void afterAFailedExportTheExportButtonComesBackForTheSelectedPreset() throws IOException {
		var page = new ExportListPage();
		var screen = new TestScreen(this.background::add, this.client::add, page);
		screen.writer = () -> {
			throw new IOException("disk full");
		};
		page.select(screen);
		screen.exportInBackground(OUTPUT, entry(), () -> page.readAgain(screen));
		screen.frame();
		assertFalse(page.export.active);
		this.background.removeFirst().run();
		this.client.removeFirst().run();
		screen.frame();
		assertTrue(page.export.active, "the preset is still selected and can be exported again");
		assertTrue(screen.nextButton.active && screen.doneButton.active && screen.cancelButton.active);
		assertEquals(List.of("exporting " + OUTPUT, "failed " + OUTPUT + ": disk full"), this.events);
	}

	private static PresetEntry entry() {
		return new PresetEntry(Component.literal("Mine"), TestContexts.preset(), false, (button) -> {});
	}

	private final class Events implements DatapackExport.Notice {
		@Override
		public void exporting(Path output) {
			DatapackExportTest.this.events.add("exporting " + output);
		}

		@Override
		public void exported(Path output) {
			DatapackExportTest.this.events.add("exported " + output);
		}

		@Override
		public void failed(Path output, String reason) {
			DatapackExportTest.this.events.add("failed " + output + ": " + reason);
		}
	}

	private static final class Face implements ExportToast.Face {
		Component title;
		@Nullable
		Component message;
		@Nullable
		StatusTone tone;

		Face(Component title, @Nullable Component message) {
			this.title = title;
			this.message = message;
		}

		@Override
		public int width() {
			return 160;
		}

		@Override
		public int height() {
			return 32;
		}

		@Override
		public void draw(GuiGraphics guiGraphics, ToastComponent toasts, long time) {
		}

		@Override
		public void tone(StatusTone tone) {
			this.tone = tone;
		}

		@Override
		public void retitle(Component title, @Nullable Component message) {
			this.title = title;
			this.message = message;
		}
	}

	private final class TestScreen extends PresetConfigScreen {
		final List<Object> shown = new ArrayList<>();

		@Nullable
		DatapackExport.Writer writer;

		TestScreen(java.util.concurrent.Executor background, java.util.concurrent.Executor client) {
			this(background, client, new ListPage());
		}

		TestScreen(java.util.concurrent.Executor background, java.util.concurrent.Executor client, Page page) {
			super(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), background, client, page);
			this.width = 400;
			this.height = 300;
			this.init();
		}

		// What render does first in every frame.
		void frame() {
			this.updateFooter();
		}

		@Override
		DatapackExport.Writer datapackWriter(Path outputPath, PresetEntry presetEntry) {
			if (this.writer != null) {
				return this.writer;
			}
			return () -> DatapackExportTest.this.events.add("write " + presetEntry.getName().getString());
		}

		@Override
		DatapackExport.Notice exportNotice() {
			return new Events();
		}

		@Override
		public void rebuildWidgets() {
			// Widget rebuilding needs the Minecraft singleton; leaving does not.
		}

		@Override
		void show(Screen screen) {
			this.shown.add(screen == null ? "parent" : screen);
		}
	}

	// The preset list as far as Export goes: its button, and the selection it clears when it reads the list again.
	private static final class ExportListPage extends ListPage {
		Button export;

		@Override
		public void init() {
			this.export = Button.builder(Component.literal("Export"), (button) -> {}).build();
		}

		@Override
		public List<? extends AbstractWidget> lockedControls() {
			return List.of(this.export);
		}

		void select(PresetConfigScreen screen) {
			this.export.active = true;
			screen.nextButton.active = true;
			screen.doneButton.active = true;
		}

		void readAgain(PresetConfigScreen screen) {
			this.export.active = false;
			screen.nextButton.active = false;
			screen.doneButton.active = false;
		}
	}

	private static class ListPage implements Page {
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
