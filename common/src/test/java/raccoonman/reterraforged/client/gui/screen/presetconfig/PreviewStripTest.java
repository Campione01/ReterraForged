package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

// Frame 1123: the deferred-neighbour notice ran past both ends of the one-line strip over the previews. The strip now wraps.
class PreviewStripTest {
	// About the game font: a Chinese character and full-width punctuation nine pixels, anything else six.
	private static final ToIntFunction<String> WIDTH = text -> text.codePoints().map(c -> c >= 0x2E80 ? 9 : 6).sum();
	private static final int SMALL = EditorLayout.of(480, 270).mapSize();
	private static final int LARGE = EditorLayout.of(640, 400).mapSize();
	private static final int TEXT_WIDTH = PreviewStrip.textWidth(SMALL);

	@Test
	void theChineseNoticeFitsOnWholeLines() throws IOException {
		String text = lang("zh_cn").get("reterraforged.gui.fluvial.deferred.spawnFirst").getAsString().replace("%s", "2");
		List<String> lines = PreviewStrip.lines(text, WIDTH, TEXT_WIDTH, Locale.SIMPLIFIED_CHINESE);
		assertTrue(lines.size() <= PreviewStrip.MAX_LINES, lines::toString);
		assertTrue(lines.getFirst().startsWith("出生岛"), "the start is not cut off");
		assertEquals(text, String.join("", lines), "nor the end");
		for (String line : lines) assertTrue(WIDTH.applyAsInt(line) <= TEXT_WIDTH, line);
	}

	// Frame 1141: the English notice ran past its lines, so its end scrolled. Six pixels is no narrower than any glyph of this text in the
	// default or the Unicode font, so a fit here is a fit on screen.
	@Test
	void theEnglishNoticeFitsOnWholeLinesAtBothSizes() throws IOException {
		String text = lang("en_us").get("reterraforged.gui.fluvial.deferred.spawnFirst").getAsString().replace("%s", "2");
		for (int textWidth : new int[] {TEXT_WIDTH, PreviewStrip.textWidth(LARGE)}) {
			List<String> lines = PreviewStrip.lines(text, WIDTH, textWidth, Locale.US);
			assertTrue(lines.size() <= PreviewStrip.MAX_LINES, lines::toString);
			assertEquals(text, String.join(" ", lines), "nothing is cut off");
			for (String line : lines) assertTrue(WIDTH.applyAsInt(line) <= textWidth, line + " scrolls at " + textWidth);
		}
	}

	@Test
	void aLongerTextKeepsItsRestOnTheSecondLine() throws IOException {
		String text = lang("en_us").get("reterraforged.gui.fluvial.deferred.timeBudget").getAsString().replaceFirst("%s", "12").replace("%s", "21")
			+ " " + lang("en_us").get("reterraforged.gui.fluvial.deferred.spawnFirst").getAsString().replace("%s", "2");
		List<String> lines = PreviewStrip.lines(text, WIDTH, TEXT_WIDTH, Locale.US);
		assertEquals(PreviewStrip.MAX_LINES, lines.size(), "at most three lines");
		assertTrue(WIDTH.applyAsInt(lines.get(0)) <= TEXT_WIDTH && WIDTH.applyAsInt(lines.get(1)) <= TEXT_WIDTH);
		assertEquals(text, String.join(" ", lines), "the last line scrolls the rest, so nothing is lost");
	}

	@Test
	void aShortNoticeIsOneLine() {
		assertEquals(List.of("1 island was too large."), PreviewStrip.lines("1 island was too large.", WIDTH, TEXT_WIDTH, Locale.US));
		assertEquals(16, PreviewStrip.height(1), "the glyphs and 4 px above and below them");
		assertEquals(27, PreviewStrip.height(2));
		assertEquals(38, PreviewStrip.height(3));
		assertEquals(TEXT_WIDTH + 8, SMALL, "4 px on either side");
	}

	private static JsonObject lang(String code) throws IOException {
		try (var in = PreviewStripTest.class.getResourceAsStream("/assets/reterraforged/lang/" + code + ".json")) {
			assertNotNull(in, code);
			return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}
}
