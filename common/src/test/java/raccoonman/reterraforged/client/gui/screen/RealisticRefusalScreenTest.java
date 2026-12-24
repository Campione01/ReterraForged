package raccoonman.reterraforged.client.gui.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.TranslationCoverageTest;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class RealisticRefusalScreenTest {
	private static final Locale CHINESE = RealisticRefusalScreen.locale("zh_cn");
	private static final Locale ENGLISH = RealisticRefusalScreen.locale("en_us");
	// Advances of Minecraft's default font for the characters the messages use; CJK glyphs are 9 wide.
	private static final ToIntFunction<String> WIDTH = (text) -> text.codePoints().map(RealisticRefusalScreenTest::advance).sum();
	private static final String NO_LINE_START = "。，、；：！？）」";

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	// GUI scale 5 with forceUnicodeFont becomes 6, since a Unicode font forces an even scale: a 3840x2400 screen is
	// 640 scaled wide and a 2424 wide window 404. 768 and 484 are the same windows at an odd scale of 5.
	@Test
	void theColumnIsAtMostSixtyPercentAndKeepsItsMargins() {
		assertEquals(384, RealisticRefusalScreen.columnCap(640));
		assertEquals(242, RealisticRefusalScreen.columnCap(404));
		assertEquals(460, RealisticRefusalScreen.columnCap(768));
		assertEquals(290, RealisticRefusalScreen.columnCap(484));
		assertEquals(50, RealisticRefusalScreen.columnCap(100), "a narrow screen keeps 25 on each side");
		assertEquals(1, RealisticRefusalScreen.columnCap(40));
	}

	@Test
	void everyRefusalWrapsWithinTheColumnAtTheLanguagesBreaks() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		List<String> keys = new ArrayList<>(TranslationCoverageTest.SAVED_REFUSALS);
		keys.addAll(TranslationCoverageTest.CREATE_REFUSALS);
		for (String key : keys) {
			for (int screenWidth = 200; screenWidth <= 800; screenWidth += 4) {
				int cap = RealisticRefusalScreen.columnCap(screenWidth);
				assertWraps(english.get(key).getAsString().replace("%s", "20261126"), cap, ENGLISH, "en " + key + " at " + screenWidth);
				assertWraps(chinese.get(key).getAsString().replace("%s", "20261126"), cap, CHINESE, "zh " + key + " at " + screenWidth);
			}
		}
	}

	// The cases the old dialog got wrong: a Latin word inside Chinese and a short last line.
	@Test
	void chineseBreaksBetweenCharactersAndNeverInsideALatinWord() {
		String datapack = "这个世界使用 REALISTIC 地貌，但它的 ReTerraForged 数据包缺失或已被关闭。";
		List<String> lines = RealisticRefusalScreen.paragraph(datapack, WIDTH, 120, CHINESE);
		assertTrue(lines.size() > 1, lines::toString);
		assertWraps(datapack, 120, CHINESE, "zh datapack");
		assertTrue(lines.stream().anyMatch(line -> line.contains("ReTerraForged")), "the name stays whole: " + lines);
		String english = "Put the datapack back into the world's datapacks folder, or restore the world from a backup.";
		for (int cap = 120; cap <= 480; cap++) {
			List<String> wrapped = RealisticRefusalScreen.paragraph(english, WIDTH, cap, ENGLISH);
			if (wrapped.size() > 1) {
				assertTrue(wrapped.getLast().split(" ").length >= 2, "at " + cap + " a word is left alone: " + wrapped);
			}
		}
	}

	@Test
	void closingPunctuationStaysWithTheTextBeforeIt() {
		// java.text.BreakIterator allows a break before a closing mark that follows a space; the wrapper does not.
		String text = "请改用种子 ReTerraForged ，或在“自定义”中重新计算地貌。";
		// From the width of the Latin word with its mark up: a narrower column has to cut the word.
		for (int cap = 91; cap <= 200; cap++) {
			assertWraps(text, cap, CHINESE, "cap " + cap);
			for (String line : LineBreaking.wrap(text, WIDTH, cap, CHINESE)) {
				assertFalse(line.endsWith("“"), "an opening mark ends a line at " + cap + ": " + line);
			}
		}
	}

	@Test
	void aRunLongerThanTheColumnIsCutWhereItNoLongerFits() {
		List<String> lines = LineBreaking.wrap("x".repeat(30) + " end", WIDTH, 60, ENGLISH);
		assertEquals(List.of("xxxxxxxxxx", "xxxxxxxxxx", "xxxxxxxxxx", "end"), lines);
		List<String> cut = LineBreaking.wrap("地".repeat(7) + "。", WIDTH, 27, CHINESE);
		assertWraps("地".repeat(7) + "。", 27, CHINESE, "cut");
		assertEquals(List.of("地地地", "地地地", "地。"), cut, "the mark takes a character with it");
	}

	@Test
	void aSavedWorldGoesBackToTheWorldListWithOneButton() {
		var refusal = FluvialWorldPreflight.Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE);
		List<String> calls = new ArrayList<>();
		var choices = RealisticRefusalScreen.choices(refusal, () -> calls.add("world list"), null);
		assertEquals(List.of(CommonComponents.GUI_BACK), choices.stream().map(RealisticRefusalScreen.Choice::label).toList());
		choices.getFirst().action().run();
		assertEquals(List.of("world list"), calls);
		new RealisticRefusalScreen(refusal, choices).onClose();
		assertEquals(List.of("world list", "world list"), calls, "Escape goes back");
	}

	@Test
	void aSeedMismatchAtCreateOffersTheDatapacksSeedThenBack() {
		var refusal = new FluvialWorldPreflight.Refusal(true, Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED, "20261126", "12345"),
			Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED_REMEDY, "20261126", "12345"), false, OptionalLong.of(20261126L));
		List<String> calls = new ArrayList<>();
		var choices = RealisticRefusalScreen.choices(refusal, () -> calls.add("create world"), (seed) -> calls.add("seed " + seed));
		assertEquals(List.of(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_USE_SEED, "20261126"), CommonComponents.GUI_BACK),
			choices.stream().map(RealisticRefusalScreen.Choice::label).toList());
		choices.get(0).action().run();
		choices.get(1).action().run();
		assertEquals(List.of("seed 20261126", "create world"), calls);
		assertEquals(1, RealisticRefusalScreen.choices(refusal, () -> {}, null).size(), "without a seed field only Back remains");
		var preset = new FluvialWorldPreflight.Refusal(true, Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_PRESET),
			Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISMATCH_REMEDY), false, OptionalLong.empty());
		assertEquals(1, RealisticRefusalScreen.choices(preset, () -> {}, (seed) -> {}).size(), "only a seed mismatch offers a seed");
	}

	// No line wider than the column or starting with closing punctuation, nothing lost, and no word cut where the text has no space.
	private static void assertWraps(String text, int cap, Locale locale, String what) {
		List<String> lines = RealisticRefusalScreen.paragraph(text, WIDTH, cap, locale);
		int index = 0;
		for (String line : lines) {
			assertTrue(WIDTH.applyAsInt(line) <= cap || line.codePointCount(0, line.length()) == 1, what + ": '" + line + "' is wider than " + cap);
			assertFalse(line.isEmpty(), what + ": empty line in " + lines);
			assertTrue(NO_LINE_START.indexOf(line.codePointAt(0)) < 0, what + ": '" + line + "' starts with closing punctuation");
			while (index < text.length() && text.charAt(index) == ' ') {
				index++;
			}
			assertTrue(text.startsWith(line, index), what + ": '" + line + "' is not the text at " + index + " of " + lines);
			index += line.length();
			if (index < text.length()) {
				assertFalse(latin(text.charAt(index - 1)) && latin(text.charAt(index)), what + ": a word is cut after '" + line + "'");
			}
		}
		assertTrue(text.substring(index).isBlank(), what + ": text lost after " + lines);
	}

	private static boolean latin(char character) {
		return character < 0x2E80 && Character.isLetterOrDigit(character);
	}

	private static int advance(int codePoint) {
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
