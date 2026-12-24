package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateText;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateWrap;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;

// A time value is never split by a line break, at any width, in either language file.
class FluvialEstimateWrapTest {
	// Latin letters 6 px, Chinese characters 12 px: the proportions of the game font.
	private static final ToIntFunction<String> WIDTH = (text) -> text.codePoints().map((c) -> c >= 0x2E80 ? 12 : 6).sum();
	private static final Language ORIGINAL = Language.getInstance();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@AfterEach
	void restore() {
		Language.inject(ORIGINAL);
	}

	private static void speak(String lang) throws Exception {
		JsonObject json = TranslationCoverageTest.lang(lang);
		Map<String, String> strings = new HashMap<>();
		json.entrySet().forEach((entry) -> strings.put(entry.getKey(), entry.getValue().getAsString()));
		Language.inject(new Language() {
			@Override
			public String getOrDefault(String key, String fallback) {
				return strings.getOrDefault(key, fallback);
			}

			@Override
			public boolean has(String key) {
				return strings.containsKey(key);
			}

			@Override
			public boolean isDefaultRightToLeft() {
				return false;
			}

			@Override
			public FormattedCharSequence getVisualOrder(FormattedText text) {
				return (sink) -> true;
			}
		});
	}

	private static List<Component> forecasts() {
		List<Component> lines = new ArrayList<>();
		for (double[] minutes : new double[][] {{59.54, 82.07, 170.94}, {55, 70, 170}, {35, 50, 200}, {10, 22, 40}, {60, 130, 360}, {120, 600, 1500}}) {
			lines.add(FluvialEstimateText.line(new WallSeconds(minutes[0] * 60, minutes[1] * 60, minutes[2] * 60)));
		}
		return lines;
	}

	private static void assertNeverSplits(String lang, Locale locale) throws Exception {
		speak(lang);
		int wrapped = 0;
		for (Component line : forecasts()) {
			List<String> values = FluvialEstimateWrap.timeValues(line);
			assertFalse(values.isEmpty(), "the line tags its time values: " + line.getString());
			int widest = values.stream().mapToInt(WIDTH::applyAsInt).max().orElseThrow();
			// Below this a value plus its bracket no longer fits any line, and only then may the value be cut.
			for (int width = Math.max(widest + 24, 40); width <= 420; width++) {
				List<String> lines = FluvialEstimateWrap.wrap(line, WIDTH, width, locale);
				if (lines.size() > 1) wrapped++;
				for (String value : values) {
					assertTrue(lines.stream().anyMatch((text) -> text.contains(value)), lang + " split '" + value + "' at width " + width + ": " + lines);
				}
				assertEquals(line.getString().replace(" ", ""), String.join("", lines).replace(" ", ""), lang + " lost text at width " + width);
			}
		}
		assertTrue(wrapped > 100, lang + " wrapped often enough to prove the sweep: " + wrapped);
	}

	@Test
	void englishNeverBreaksInsideATimeValue() throws Exception {
		assertNeverSplits("en_us", Locale.ENGLISH);
	}

	@Test
	void chineseNeverBreaksInsideATimeValue() throws Exception {
		assertNeverSplits("zh_cn", Locale.SIMPLIFIED_CHINESE);
	}

	// The control: the plain wrapping of the same text does split a value, so the sweep above would notice.
	@Test
	void theWholeLineWrappingWithoutTheValuesWouldSplitOne() throws Exception {
		for (String lang : List.of("en_us", "zh_cn")) {
			speak(lang);
			Locale locale = lang.equals("en_us") ? Locale.ENGLISH : Locale.SIMPLIFIED_CHINESE;
			boolean split = false;
			for (Component line : forecasts()) {
				List<String> values = FluvialEstimateWrap.timeValues(line);
				for (int width = 40; width <= 420; width++) {
					List<String> lines = LineBreaking.wrap(line.getString(), WIDTH, width, locale);
					split |= values.stream().anyMatch((value) -> lines.stream().noneMatch((text) -> text.contains(value)));
				}
			}
			assertTrue(split, lang + " is split by the plain wrapping somewhere");
		}
	}

	@Test
	void theTextAroundTheValuesStillBreaksAtItsSpaces() throws Exception {
		speak("en_us");
		Component line = FluvialEstimateText.line(new WallSeconds(55 * 60, 70 * 60, 170 * 60));
		assertEquals(List.of("Full mode estimate: about", "1 h 10 min (55 min–3 h)"), FluvialEstimateWrap.wrap(line, WIDTH, 160, Locale.ENGLISH));
	}
}
