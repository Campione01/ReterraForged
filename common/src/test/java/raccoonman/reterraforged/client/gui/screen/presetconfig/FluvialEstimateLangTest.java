package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.data.PackOutput;
import raccoonman.reterraforged.client.data.RTFLanguageProvider;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

// Every line of the full-mode estimate is in both language files, with the same placeholders and no internal terms.
class FluvialEstimateLangTest {
	private static final String NETWORK_REASON = RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX
		+ HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED.name();

	private static List<String> keys() throws Exception {
		List<String> keys = new ArrayList<>();
		for (var field : RTFTranslationKeys.class.getDeclaredFields()) {
			if (Modifier.isStatic(field.getModifiers()) && field.getName().startsWith("GUI_FLUVIAL_ESTIMATE")) {
				field.setAccessible(true);
				keys.add((String) field.get(null));
			}
		}
		return keys;
	}

	@Test
	void bothLanguagesCarryEveryEstimateKey() throws Exception {
		List<String> keys = keys();
		assertEquals(13, keys.size(), "the keys were found: " + keys);
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		List<String> missing = new ArrayList<>();
		for (String key : keys) {
			if (!english.has(key)) missing.add("en_us " + key);
			if (!chinese.has(key)) missing.add("zh_cn " + key);
		}
		assertTrue(missing.isEmpty(), "untranslated: " + missing);
		for (String key : keys) {
			assertEquals(TranslationCoverageTest.placeholders(english.get(key).getAsString()), TranslationCoverageTest.placeholders(chinese.get(key).getAsString()), "placeholders of " + key);
		}
	}

	@Test
	void theLineKeysTakeTheArgumentsTheFormatterGives() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		var expected = java.util.Map.ofEntries(java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE, 2), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE, 1), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS, 1), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS_MINUTES, 2), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_MINUTES, 1), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_HOURS, 2), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_MINUTES, 2), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_MIXED, 2), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_PENDING, 0), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_FAILED, 0), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SHORT, 0), java.util.Map.entry(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_ISLANDS, 2));
		for (var entry : expected.entrySet()) {
			assertEquals(entry.getValue(), TranslationCoverageTest.placeholders(english.get(entry.getKey()).getAsString()), "en_us " + entry.getKey());
			assertEquals(entry.getValue(), TranslationCoverageTest.placeholders(chinese.get(entry.getKey()).getAsString()), "zh_cn " + entry.getKey());
		}
	}

	@Test
	void theTextStaysPlainAndNamesNoInternals() throws Exception {
		for (String lang : List.of("en_us", "zh_cn")) {
			JsonObject json = TranslationCoverageTest.lang(lang);
			for (String key : keys()) {
				if (!json.has(key)) continue;
				String text = json.get(key).getAsString().toLowerCase();
				for (String internal : List.of("epoch", "ready", "worker", "lattice", "thread", "seed", "solver")) {
					assertFalse(text.contains(internal), lang + " " + key + " names '" + internal + "': " + text);
				}
				assertFalse(text.matches(".*\\d.*"), lang + " " + key + " carries a fixed number: " + text);
			}
		}
		assertTrue(TranslationCoverageTest.lang("zh_cn").get(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_PENDING).getAsString().contains("正在估算"));
		assertTrue(TranslationCoverageTest.lang("zh_cn").get(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_FAILED).getAsString().contains("暂时无法估算"));
	}

	// A full-mode run takes minutes to an hour and more, so the quality help promises no time or memory and points to the editor's estimate.
	@Test
	void theQualityHelpPromisesNoFixedTimeOrMemoryAndPointsToTheEstimate(@org.junit.jupiter.api.io.TempDir Path output) throws Exception {
		String key = "reterraforged.gui.slider.fluvial.quality.tooltip";
		JsonObject english = TranslationCoverageTest.lang("en_us");
		for (String lang : List.of("en_us", "zh_cn")) {
			String text = TranslationCoverageTest.lang(lang).get(key).getAsString().toLowerCase();
			for (String promise : List.of("gb", "second", "minute", "million", "万", "秒", "分钟", "线程", "thread")) {
				assertFalse(text.contains(promise), lang + " still promises '" + promise + "': " + text);
			}
			// Quick mode has no estimate row, a refusal does not always name a quality, and each quality tries several spacings.
			assertFalse(text.matches("(?s).*\\d.*"), lang + " carries a fixed number: " + text);
			for (String promise : List.of("block", "apart", "recommend", "fits", "named", "格", "间距", "推荐", "可用的质量", "node", "节点", "worker", "lattice", "epoch", "solver")) {
				assertFalse(text.contains(promise), lang + " promises or names '" + promise + "': " + text);
			}
		}
		assertTrue(english.get(key).getAsString().contains("estimate"));
		assertTrue(TranslationCoverageTest.lang("zh_cn").get(key).getAsString().contains("预估"));
		assertTrue(english.get(key).getAsString().contains("Full mode shows an estimated time"), "the estimate belongs to full mode only");
		assertTrue(TranslationCoverageTest.lang("zh_cn").get(key).getAsString().contains("完整模式在开始前会显示预估"), "the estimate belongs to full mode only");
		AtomicReference<JsonObject> generated = new AtomicReference<>();
		new RTFLanguageProvider.EnglishUS(new PackOutput(output)).run((file, bytes, hash) ->
			generated.set(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject())).join();
		assertEquals(english.get(key), generated.get().get(key), "English datagen must preserve " + key);
	}

	@Test
	void memoryForecastShowsBothAllocationsAndOffersQuickHydrologyOrLowerQuality() throws Exception {
		for (String lang : List.of("en_us", "zh_cn")) {
			var file = TranslationCoverageTest.lang(lang);
			String forecast = file.get("reterraforged.gui.fluvial.refusal.memoryForecast").getAsString();
			String lowerBound = file.get("reterraforged.gui.fluvial.refusal.memoryForecastLowerBound").getAsString();
			assertTrue(forecast.contains(lang.equals("en_us") ? "total, including headroom" : "含预留空间"));
			for (String words : List.of(forecast, lowerBound)) {
				assertEquals(2, TranslationCoverageTest.placeholders(words));
				assertEquals(2, words.split("%s GB", -1).length - 1);
				assertTrue(words.contains(file.get(RTFTranslationKeys.GUI_BUTTON_FAST_HYDROLOGY).getAsString()));
				assertTrue(words.contains(lang.equals("en_us") ? "lower the quality" : "调低质量"));
			}
			assertTrue(lowerBound.contains(lang.equals("en_us") ? "at least" : "至少"));
			assertTrue(lowerBound.contains(lang.equals("en_us") ? "may need more" : "可能需要更多"));
		}
	}

	@Test
	void oversizedContinentNamesTheActualQuickModeAndScaleControls() throws Exception {
		for (var lang : List.of("en_us", "zh_cn")) {
			var file = TranslationCoverageTest.lang(lang);
			var message = file.get(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_FULL_MODE_TOO_LARGE).getAsString();
			assertTrue(message.contains(file.get(RTFTranslationKeys.GUI_BUTTON_FAST_HYDROLOGY).getAsString()));
			assertTrue(message.contains(file.get(RTFTranslationKeys.GUI_SLIDER_CONTINENT_SCALE).getAsString()));
		}
	}

	@Test
	void oversizedContinentHasItsOwnSnapshotReason() throws Exception {
		String key = RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + HydrologySnapshot.Reason.FULL_MODE_TOO_LARGE.name();
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_REASON_FULL_MODE_TOO_LARGE, key);
		assertEquals("This landmass is too large for full mode", TranslationCoverageTest.lang("en_us").get(key).getAsString());
		assertEquals("这个陆块过大，无法使用完整模式", TranslationCoverageTest.lang("zh_cn").get(key).getAsString());
	}

	@Test
	void quickHydrologyAndFullModeMemoryHaveDistinctSnapshotMessages() throws Exception {
		var english = TranslationCoverageTest.lang("en_us");
		var chinese = TranslationCoverageTest.lang("zh_cn");
		String quick = RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + HydrologySnapshot.Reason.QUICK_HYDROLOGY.name();
		String memory = RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + HydrologySnapshot.Reason.FULL_MODE_MEMORY.name();
		assertEquals("Quick Hydrology is used here", english.get(quick).getAsString());
		assertEquals("此处使用简化水文", chinese.get(quick).getAsString());
		assertEquals("Not enough memory for full mode here", english.get(memory).getAsString());
		assertEquals("内存不足，无法在此使用完整模式", chinese.get(memory).getAsString());
	}

	@Test
	void temporaryFileFailureSuggestsCheckingDiskSpaceAndRetrying() throws Exception {
		String key = RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_TEMPORARY_FILE_IO;
		assertEquals("Full mode couldn't read or write its temporary files. Check the free disk space and try again.",
			TranslationCoverageTest.lang("en_us").get(key).getAsString());
		assertEquals("完整模式读写临时文件失败。请检查磁盘剩余空间后重试。", TranslationCoverageTest.lang("zh_cn").get(key).getAsString());
	}

	@Test
	void uncertifiedNetworkNamesTheProblemAndOffersAnEditorAction() throws Exception {
		for (var lang : List.of("en_us", "zh_cn")) {
			var file = TranslationCoverageTest.lang(lang);
			String editor = file.get(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ADAPTIVE_SUPPORT_UNCERTIFIED).getAsString();
			String reason = file.get(NETWORK_REASON).getAsString();
			String network = lang.equals("en_us") ? "consistent river network" : "连贯的河网";
			assertTrue(editor.contains(network), editor);
			assertTrue(reason.contains(network), reason);
			assertTrue(editor.contains(file.get(RTFTranslationKeys.GUI_BUTTON_FAST_HYDROLOGY).getAsString()), editor);
			assertTrue(editor.contains(lang.equals("en_us") ? "change the hydrology settings" : "调整水文设置"), editor);
			assertEquals(0, TranslationCoverageTest.placeholders(editor));
			assertEquals(0, TranslationCoverageTest.placeholders(reason));
		}
	}

	@Test
	void theEnglishFileMatchesWhatTheProviderGenerates(@org.junit.jupiter.api.io.TempDir Path output) throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		AtomicReference<JsonObject> generated = new AtomicReference<>();
		new RTFLanguageProvider.EnglishUS(new PackOutput(output)).run((file, bytes, hash) ->
			generated.set(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject())).join();
		for (String key : keys()) {
			assertEquals(english.get(key), generated.get().get(key), "English datagen must preserve " + key);
		}
		for (String key : List.of(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_FULL_MODE_TOO_LARGE,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_TEMPORARY_FILE_IO,
			RTFTranslationKeys.GUI_HYDROLOGY_REASON_FULL_MODE_TOO_LARGE,
			RTFTranslationKeys.GUI_HYDROLOGY_REASON_QUICK_HYDROLOGY, RTFTranslationKeys.GUI_HYDROLOGY_REASON_FULL_MODE_MEMORY,
			RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ADAPTIVE_SUPPORT_UNCERTIFIED, NETWORK_REASON)) {
			assertEquals(english.get(key), generated.get().get(key), "English datagen must preserve " + key);
		}
	}
}
