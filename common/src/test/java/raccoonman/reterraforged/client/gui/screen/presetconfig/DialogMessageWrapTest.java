package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.client.StringSplitter;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The unsaved-changes message never leaves a single word, or a stub of Chinese text, alone on its last line. */
class DialogMessageWrapTest {
	// Advances of Minecraft's default font for the characters the messages use; CJK glyphs are 9 wide.
	private static final StringSplitter SPLITTER = new StringSplitter((codePoint, style) -> advance(codePoint));
	// The message of the dialog, and one of several lines for the balance itself.
	private static final List<String> MESSAGES = List.of(RTFTranslationKeys.GUI_UNSAVED_CHANGES_MESSAGE, RTFTranslationKeys.GUI_FLUVIAL_PANEL_MEMORY_NOT_RESERVED);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void englishMessagesKeepAtLeastTwoWordsOnTheLastLine() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		for (String key : MESSAGES) {
			String text = english.get(key).getAsString();
			for (int screenWidth = 240; screenWidth <= 1000; screenWidth++) {
				List<String> lines = wrapped(text, screenWidth);
				if (lines.size() < 2) continue;
				String last = lines.getLast().strip();
				assertTrue(last.split("\\s+").length >= 2, "en " + key + " at GUI width " + screenWidth + " leaves '" + last + "' alone: " + lines);
			}
		}
	}

	@Test
	void chineseMessagesKeepABalancedLastLine() throws Exception {
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		for (String key : MESSAGES) {
			String text = chinese.get(key).getAsString();
			for (int screenWidth = 240; screenWidth <= 1000; screenWidth++) {
				List<String> lines = wrapped(text, screenWidth);
				if (lines.size() < 2) continue;
				float widest = lines.stream().map(SPLITTER::stringWidth).max(Float::compare).orElseThrow();
				float last = SPLITTER.stringWidth(lines.getLast());
				assertTrue(last * 3 >= widest, "zh " + key + " at GUI width " + screenWidth + " ends on a stub: " + lines);
			}
		}
	}

	@Test
	void balancingNeverAddsALine() throws Exception {
		String text = TranslationCoverageTest.lang("en_us").get(MESSAGES.getLast()).getAsString();
		for (int screenWidth = 240; screenWidth <= 1000; screenWidth += 7) {
			int widest = Math.max(1, screenWidth - 100);
			assertEquals(lines(text, widest), wrapped(text, screenWidth).size(), "GUI width " + screenWidth);
		}
	}

	private static List<String> wrapped(String text, int screenWidth) {
		int width = PresetExitScreen.messageWidth(screenWidth, (candidate) -> lines(text, candidate));
		return SPLITTER.splitLines(text, width, Style.EMPTY).stream().map(FormattedText::getString).toList();
	}

	private static int lines(String text, int width) {
		return SPLITTER.splitLines(text, width, Style.EMPTY).size();
	}

	private static float advance(int codePoint) {
		if (codePoint >= 0x2E80) return 9;
		return switch (codePoint) {
			case 'i', '!', '.', ',', ':', ';', '\'', '|' -> 2;
			case 'l' -> 3;
			case ' ', 't', 'I', '[', ']' -> 4;
			case 'f', 'k', '<', '>', '(', ')', '{', '}', '*', '"' -> 5;
			case '@', '~' -> 7;
			default -> 6;
		};
	}
}
