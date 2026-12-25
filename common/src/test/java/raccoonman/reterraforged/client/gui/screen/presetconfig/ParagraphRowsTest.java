package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;
import raccoonman.reterraforged.client.gui.widget.ParagraphLabel;
import raccoonman.reterraforged.world.worldgen.TestContexts;

// The Clear line and the REALISTIC-off text are paragraphs: wrapped at the language's breaks, two lines to a 25 high row.
class ParagraphRowsTest {
	private static final ToIntFunction<String> WIDTH = (text) -> text.codePointCount(0, text.length()) * 6;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aParagraphSitsTwoLinesToARow() {
		String text = "one two three four five six seven eight nine ten eleven twelve";
		var rows = RealisticHydrologySettingsPage.paragraphRows(text, WIDTH, 60, Locale.ENGLISH);
		List<String> lines = LineBreaking.wrap(text, WIDTH, 60, Locale.ENGLISH);
		assertEquals(7, lines.size());
		assertEquals(List.of(2, 2, 2, 1), rows.stream().map(List::size).toList(), "rows of two lines, the last one may hold one");
		assertEquals(lines, flatten(rows), "every wrapped line, in order");
		assertTrue(ParagraphLabel.lineTop(0, ParagraphLabel.LINES_PER_ROW - 1) + 9 <= ParagraphLabel.ROW_PITCH,
			"the last line of a row ends inside the row");
	}

	// The REALISTIC-off text showed a line's height of empty space in the middle of a sentence: the short last row was centred in
	// its widget. Every line now sits on one lattice from the top of its row, so the gap between rows is the gap within a row.
	@Test
	void theLinesOfAParagraphAreEvenlySpacedAcrossItsRows() {
		String text = "one two three four five six seven eight nine ten eleven twelve";
		var rows = RealisticHydrologySettingsPage.paragraphRows(text, WIDTH, 60, Locale.ENGLISH);
		List<Integer> tops = new ArrayList<>();
		for (int row = 0; row < rows.size(); row++) {
			for (int line = 0; line < rows.get(row).size(); line++) {
				tops.add(ParagraphLabel.lineTop(row * ParagraphLabel.ROW_PITCH, line));
			}
		}
		assertEquals(7, tops.size());
		for (int i = 1; i < tops.size(); i++) {
			int gap = tops.get(i) - tops.get(i - 1);
			assertTrue(gap == 12 || gap == 13, "line " + i + " follows the previous one by half a row, not " + gap);
		}
		assertEquals(3 * ParagraphLabel.ROW_PITCH, tops.getLast(), "the lone last line starts at the top of its row");
	}

	@Test
	void theClearLineWrapsWithinTheRowInBothLanguages() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		String en = english.get(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEARED).getAsString().formatted("4", "9.7 MB")
			+ english.get(RTFTranslationKeys.GUI_FLUVIAL_CACHE_KEPT).getAsString().formatted("6.4 MB");
		String zh = chinese.get(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEARED).getAsString().formatted("4", "9.7 MB")
			+ chinese.get(RTFTranslationKeys.GUI_FLUVIAL_CACHE_KEPT).getAsString().formatted("6.4 MB");
		for (int width = 100; width <= 400; width += 7) {
			assertRows(en, width, Locale.ENGLISH);
			assertRows(zh, width, Locale.SIMPLIFIED_CHINESE);
		}
		for (String line : flatten(RealisticHydrologySettingsPage.paragraphRows(zh, WIDTH, 100, Locale.SIMPLIFIED_CHINESE))) {
			assertTrue(!line.contains("9") || line.contains("9.7"), "'" + line + "': a number stays whole in Chinese text");
		}
		assertEquals(3, RealisticHydrologySettingsPage.paragraphRows(zh, WIDTH, 100, Locale.SIMPLIFIED_CHINESE).stream().mapToInt(List::size).sum(),
			"Chinese breaks between characters, so three 16 character lines hold the 39 character line");
	}

	private static void assertRows(String text, int width, Locale locale) {
		var rows = RealisticHydrologySettingsPage.paragraphRows(text, WIDTH, width, locale);
		String context = locale + " at " + width;
		assertFalse(rows.isEmpty(), context);
		for (var row : rows) {
			assertTrue(row.size() >= 1 && row.size() <= ParagraphLabel.LINES_PER_ROW, context + ": a row holds one or two lines");
		}
		for (String line : flatten(rows)) {
			assertTrue(WIDTH.applyAsInt(line) <= width, context + ": '" + line + "' is wider than the row");
			assertFalse(!line.isEmpty() && LineBreaking.closing(line.codePointAt(0)), context + ": '" + line + "' starts with closing punctuation");
		}
		assertEquals(text.replace(" ", ""), String.join("", flatten(rows)).replace(" ", ""), context + ": no text is lost");
	}

	private static List<String> flatten(List<List<Component>> rows) {
		List<String> lines = new ArrayList<>();
		for (List<Component> row : rows) {
			for (Component line : row) {
				lines.add(line.getString());
			}
		}
		return lines;
	}
}
