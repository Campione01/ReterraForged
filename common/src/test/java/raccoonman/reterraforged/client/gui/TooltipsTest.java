package raccoonman.reterraforged.client.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.client.gui.screen.LineBreaking;
import raccoonman.reterraforged.client.gui.screen.presetconfig.TranslationCoverageTest;

// The Cancel calculation help showed a line starting with 「。」: vanilla cuts a Chinese tooltip at 170 wide wherever the width
// ends. Our tooltips are cut at the language's line breaks instead.
class TooltipsTest {
	// About the Unicode font at GUI scale: a Chinese character is nine wide, a Latin letter or digit six.
	private static final ToIntFunction<String> WIDTH = text -> text.codePoints().map(c -> c < 0x2E80 ? 6 : 9).sum();

	// The Cancel help as it read when vanilla's cut put 「。」 first on a line. The help is shorter now, so the case stays here.
	private static final String CUT_ON_PUNCTUATION = "停止计算；如有之前的结果，会保留下来。结果进入发布阶段后便无法取消。";

	@Test
	void aChineseHelpNeverStartsALineWithClosingPunctuation() throws Exception {
		assertTrue(naive(CUT_ON_PUNCTUATION, Tooltips.WIDTH).stream().anyMatch(line -> LineBreaking.closing(line.codePointAt(0))),
			"cut where the width ends, this help starts a line with closing punctuation");
		assertTrue(Tooltips.lines(CUT_ON_PUNCTUATION, WIDTH, Tooltips.WIDTH, Locale.SIMPLIFIED_CHINESE).size() >= 2, "the help wraps");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		for (String help : List.of(CUT_ON_PUNCTUATION, chinese.get("reterraforged.gui.button.cancelFluvial.tooltip").getAsString())) {
			List<String> lines = Tooltips.lines(help, WIDTH, Tooltips.WIDTH, Locale.SIMPLIFIED_CHINESE);
			for (String line : lines) {
				assertTrue(WIDTH.applyAsInt(line) <= Tooltips.WIDTH, "'" + line + "' fits vanilla's tooltip width");
				assertFalse(LineBreaking.closing(line.codePointAt(0)), "'" + line + "' starts with closing punctuation");
			}
			assertEquals(help, String.join("", lines), "no text is lost or added");
		}
	}

	// A help made of the attribution line and a note keeps the note on a line of its own, as vanilla's newline does.
	@Test
	void eachParagraphWrapsOnItsOwn() {
		String text = "one two three four five six seven eight nine ten eleven twelve thirteen fourteen\nshort note";
		List<String> lines = Tooltips.lines(text, WIDTH, 100, Locale.ENGLISH);
		assertEquals("short note", lines.getLast(), "the second paragraph starts a new line");
		assertEquals(LineBreaking.wrap(text.substring(0, text.indexOf('\n')), WIDTH, 100, Locale.ENGLISH), lines.subList(0, lines.size() - 1));
		assertEquals(List.of("a", "", "b"), Tooltips.lines("a\n\nb", WIDTH, 100, Locale.ENGLISH), "an empty line stays");
	}

	private static List<String> naive(String text, int maxWidth) {
		List<String> lines = new ArrayList<>();
		StringBuilder line = new StringBuilder();
		for (int i = 0; i < text.length(); i++) {
			String next = line.toString() + text.charAt(i);
			if (WIDTH.applyAsInt(next) > maxWidth) {
				lines.add(line.toString());
				line.setLength(0);
			}
			line.append(text.charAt(i));
		}
		lines.add(line.toString());
		return lines;
	}
}
