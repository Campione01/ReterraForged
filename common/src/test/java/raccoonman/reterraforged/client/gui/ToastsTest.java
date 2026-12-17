package raccoonman.reterraforged.client.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.stream.Collectors;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
import raccoonman.reterraforged.client.gui.fluvialui.RecordingCanvas;

class ToastsTest {
	// A notice of the hydrology line: the slate panel and brass frame, the bar and icon in the state's colour, the title in it, the
	// message lines in the panel's text colour, all at full size without shadows and inside the toast; the same toast without a
	// state keeps the system toast's look for RTF's own messages.
	@Test
	void aNoticeIsTheSlatePanelWithTheStatesBarIconAndTitle() {
		Font font = TestFonts.fixedWidth();
		WrappedToast system = WrappedToast.of(font, new SystemToastId(), Component.literal("Could not apply"), Component.literal("x"), 640);
		assertEquals(null, system.tone(), "RTF's own messages keep the system toast");
		WrappedToast toast = WrappedToast.of(font, new SystemToastId(), Component.literal("Could not publish the result"),
			Component.literal(LONG_PATH), 640, StatusTone.FAILED);
		RecordingCanvas canvas = new RecordingCanvas();
		toast.drawNotice(canvas, StatusTone.FAILED, 0L);
		assertEquals(FluvialUiSprites.PANEL_FRAME, canvas.of("sprite").getFirst().sprite(), "the brass frame");
		assertEquals(FluvialUiPalette.PANEL_SOLID, canvas.of("fill").getFirst().color(), "on the solid slate panel: nothing under it shows through");
		assertTrue(canvas.of("fill").stream().anyMatch(op -> op.color() == StatusTone.FAILED.accent && op.x() == WrappedToast.ACCENT_X
			&& op.width() == 2), "a 2 px bar in the state's colour");
		var icon = canvas.of("region").getFirst();
		assertEquals(StatusTone.FAILED.iconSlot * FluvialUiSprites.ICON, icon.u(), "the state's icon");
		var texts = canvas.of("text");
		assertEquals("Could not publish the result", texts.getFirst().text());
		assertEquals(StatusTone.FAILED.badgeText, texts.getFirst().color(), "the title in the state's colour");
		assertEquals(LONG_PATH, texts.stream().skip(1).map(RecordingCanvas.Op::text).collect(Collectors.joining()), "the whole message");
		assertTrue(texts.stream().skip(1).allMatch(op -> op.color() == FluvialUiPalette.TEXT_PRIMARY), "in the panel's text colour");
		assertTrue(canvas.of("scaled").isEmpty(), "no text is scaled");
		assertTrue(texts.stream().allMatch(op -> op.x() >= WrappedToast.TEXT_X && op.right() <= toast.width() - 4 && op.bottom() <= toast.height() - 2),
			"every line inside the toast");
		toast.tone(StatusTone.READY);
		assertEquals(StatusTone.READY, toast.tone(), "a notice up can change its state");
	}

	static final String LONG_PATH = "C:/Users/Player/AppData/Roaming/.minecraft/versions/1.21.1-NeoForge/config/reterraforged/exports/"
		+ "A preset whose name runs well past the screen.zip";

	// The owner's 4K screen at GUI scale 6 and a 1080p one at scale 3 are both 640 wide. A path too wide for one line there wraps
	// whole inside the toast, and new text on the same path keeps its lines, so the toast keeps the height (the toast slots) it
	// was shown in.
	@Test
	void aLongPathWrapsWholeInsideTheToastAndKeepsItsLinesWhenTheTitleChanges() {
		Font font = TestFonts.fixedWidth();
		Component path = Component.literal(LONG_PATH);
		assertTrue(WrappedToast.INSETS + font.width(path) > 640, "the path is too wide for one line at 640");
		WrappedToast toast = WrappedToast.of(font, new SystemToastId(), Component.literal("Exporting Preset..."), path, 640);
		assertEquals(LONG_PATH, joined(toast), "every character of the path is on the toast");
		int widest = toast.lines().stream().mapToInt(font::width).max().orElse(0);
		assertTrue(WrappedToast.TEXT_X + widest <= toast.width() - (WrappedToast.INSETS - WrappedToast.TEXT_X), "every line ends inside the toast");
		assertTrue(toast.width() <= 640, "the toast is inside the screen: " + toast.width());
		// Vanilla's toasts have five 32-pixel slots, and a toast taller than all five never shows.
		assertTrue(toast.height() <= 5 * 32, "the toast fits the toast slots: " + toast.height());
		int height = toast.height();
		toast.reset(Component.literal("Exported Preset"), path);
		assertEquals(LONG_PATH, joined(toast), "the outcome keeps the whole path");
		assertEquals(height, toast.height(), "and the height of the toast that is up");
		assertTrue(toast.width() <= 640, "the outcome is inside the screen: " + toast.width());
	}

	private static String joined(WrappedToast toast) {
		return toast.lines().stream().map(TestFonts::text).collect(Collectors.joining());
	}

	@Test
	void usesVanillaSingleLineBoundsAndWrapsOnlyBeyondTheViewport() {
		var title = Component.literal("refusal");
		var shortDescription = Component.literal("short");
		var exactDescription = Component.literal("borderline");
		var longDescription = Component.literal("long");
		var widths = Map.of(title, 80, shortDescription, 100, exactDescription, 290, longDescription, 291);

		assertFalse(Toasts.exceedsSingleLineWidth(title, shortDescription, 320, widths::get));
		assertFalse(Toasts.exceedsSingleLineWidth(title, exactDescription, 320, widths::get));
		assertTrue(Toasts.exceedsSingleLineWidth(title, longDescription, 320, widths::get));
		assertTrue(Toasts.exceedsSingleLineWidth(longDescription, shortDescription, 320, widths::get), "title counts too");
		assertFalse(Toasts.exceedsSingleLineWidth(title, null, 160, widths::get));
		assertTrue(Toasts.exceedsSingleLineWidth(title, null, 159, widths::get), "vanilla has a 160 px minimum");
	}

	@Test
	void everyMessageTooWideForTheScreenWraps() {
		var title = Component.literal("title");
		var description = Component.literal("detail");
		var widths = Map.of(title, 80, description, 291);
		assertTrue(Toasts.shouldWrap(title, description, 320, widths::get), "a failure with a long path wraps whatever its title");
		assertFalse(Toasts.shouldWrap(title, description, 321, widths::get), "one line while it fits");
		assertFalse(Toasts.shouldWrap(title, null, 100, widths::get), "nothing to wrap without a message");
	}

	@Test
	void theWrappedToastIsWideEnoughForItsTitleAndNeverWiderThanTheScreenAllows() {
		assertEquals(WrappedToast.WRAP, WrappedToast.wrapWidth(80, 640), "a short title wraps at vanilla's width");
		assertEquals(230, WrappedToast.toastWidth(80, 196), "and keeps vanilla's 230 px multi-line toast");
		assertEquals(250, WrappedToast.wrapWidth(250, 640), "a longer title widens the lines to its width");
		int wide = WrappedToast.toastWidth(250, 248);
		assertTrue(WrappedToast.TEXT_X + 250 <= wide - (WrappedToast.INSETS - WrappedToast.TEXT_X), "the title ends inside the toast");
		assertEquals(170, WrappedToast.wrapWidth(250, 200), "the lines never run past a narrow screen");
		assertEquals(1, WrappedToast.wrapWidth(80, 10));
		assertEquals(32, WrappedToast.toastHeight(1), "one line: vanilla's 32 px");
		assertEquals(92, WrappedToast.toastHeight(6), "12 px a line under the title");
	}
}
