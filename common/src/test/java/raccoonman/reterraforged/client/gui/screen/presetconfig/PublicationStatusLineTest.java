package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.RecordingCanvas;

class PublicationStatusLineTest {
	// BisectedPage's settings lists start 30 px down and are height - 65 tall, so their bottom edge is 35 px above the screen's bottom.
	private static final int LIST_BOTTOM_FROM_SCREEN_BOTTOM = 35;
	private static final int HEIGHT = 400;
	private static final String EXPORTING = "Exporting the data pack\u2026";

	@Test
	void theStripCoversTheListEdgeThatRunsThroughTheText() {
		int textTop = HEIGHT - PublicationStatusLine.FROM_BOTTOM;
		int edge = HEIGHT - LIST_BOTTOM_FROM_SCREEN_BOTTOM;
		assertTrue(edge > textTop && edge < textTop + 9, "the edge crosses the glyphs, which is why the strip is there");
		for (int screenWidth : new int[] { 404, 640, 768 }) {
			var line = PublicationStatusLine.fit(screenWidth, HEIGHT, EXPORTING, RecordingCanvas.GAME_WIDTH, Locale.US);
			assertEquals(java.util.List.of(EXPORTING), line.lines(), "a short status is one full-size line");
			assertTrue(line.top() < textTop && line.top() + line.height() > textTop + 9, "the strip is taller than the text");
			assertTrue(line.top() <= edge && edge < line.top() + line.height(), "the edge falls inside the strip");
			assertTrue(line.width() >= RecordingCanvas.GAME_WIDTH.applyAsInt(EXPORTING) + PreviewStrip.TEXT_LEFT, "and wider, with its icon");
			assertEquals(screenWidth / 2.0, line.left() + line.width() / 2.0, 1.0, "centred");
		}
	}

	@Test
	void aLongFailureTakesASecondFullSizeLineAboveAndStaysOnTheScreen() {
		String failure = "Could not publish the data pack: the world folder could not be written. Check that the disk has room and is "
			+ "not read-only, then press Start again.";
		var line = PublicationStatusLine.fit(640, HEIGHT, failure, RecordingCanvas.GAME_WIDTH, Locale.US);
		assertEquals(2, line.lines().size(), line.lines()::toString);
		assertEquals(HEIGHT - PublicationStatusLine.FROM_BOTTOM - PreviewStrip.TEXT_TOP - PreviewStrip.LINE_HEIGHT, line.top(), "the first line goes above");
		assertTrue(line.left() >= 8 && line.left() + line.width() <= 640 - 8, "the strip stays on the screen");
		int edge = HEIGHT - LIST_BOTTOM_FROM_SCREEN_BOTTOM;
		assertTrue(line.top() <= edge && edge < line.top() + line.height(), "the strip still covers the edge");
		var huge = PublicationStatusLine.fit(404, HEIGHT, failure.repeat(4) + " E:\\" + "a".repeat(300), RecordingCanvas.GAME_WIDTH, Locale.US);
		assertEquals(PublicationStatusLine.MAX_LINES, huge.lines().size());
		assertTrue(huge.lines().getLast().endsWith(FluvialText.ELLIPSIS), "what does not fit ends in an ellipsis");
		assertTrue(huge.left() >= 8 && huge.left() + huge.width() <= 404 - 8, "the strip stays on a small screen");
		var path = PublicationStatusLine.fit(404, HEIGHT, "E:\\" + "a".repeat(300), RecordingCanvas.GAME_WIDTH, Locale.US);
		assertTrue(path.left() >= 8 && path.left() + path.width() <= 404 - 8, "a path with nowhere to break is cut, not run off the screen");
	}
}
