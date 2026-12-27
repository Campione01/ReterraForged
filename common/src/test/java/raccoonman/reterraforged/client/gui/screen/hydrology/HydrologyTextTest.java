package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.TranslationCoverageTestAccess;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Landmass;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleReason;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/** The screen's numbers and words, and both languages for every value the backend can send. */
class HydrologyTextTest {
	// The design's words for the screen: short labels, the limits in the hover hints. Key, Chinese, English.
	private static final String[][] DESIGN_TEXT = {
		{ "tab.landmasses", "\u9646\u5757 (%s)", "Landmasses (%s)" },
		{ "tab.queue", "\u8bf7\u6c42 (%s)", "Requests (%s)" },
		{ "count.unavailable", "\u6682\u4e0d\u53ef\u7528", "Unavailable" },
		{ "compute.full", "完整计算", "Compute Full" },
		{ "compute.quick", "简化计算", "Compute Quick" },
		{ "fastMode", "新陆块：%s", "New Landmasses: %s" },
		{ "queue.pointMode", "位置 %s, %s · %s", "At %s, %s · %s" },
		{ "queue.circleMode", "位置 %s, %s · 半径 %s · %s", "At %s, %s · R %s · %s" },
		{ "pregenerate.disabled", "\u4ec5\u672a\u8ba1\u7b97\u7684\u9646\u5757\u53ef\u6392\u961f\u8ba1\u7b97\u3002", "Only uncomputed landmasses can be queued." },
		{ "result.QUEUED", "\u5df2\u6dfb\u52a0\u8bf7\u6c42", "Request added" },
		{ "result.ALREADY_QUEUED", "\u5df2\u6709\u76f8\u540c\u8bf7\u6c42", "Already requested" },
		{ "result.queuedCount", "\u5df2\u6dfb\u52a0\u8bf7\u6c42\uff1a%s", "Requests added: %s" },
		{ "result.CAPACITY", "\u8bf7\u6c42\u5df2\u8fbe\u4e0a\u9650\uff1a\u6700\u591a 32 \u4e2a\u65b0\u8bf7\u6c42", "Request limit reached: at most 32 new requests" },
		{ "tab.map", "\u5730\u56fe", "Map" },
		{ "detail.none", "\u672a\u9009\u4e2d\u9646\u5757", "No landmass selected" },
		{ "detail.otherPage", "\u5728\u5217\u8868\u5176\u4ed6\u9875", "On another page" },
		{ "detail.budget", "%s \u00b7 \u6700\u591a %s \u767e\u4e07\u91c7\u6837\u70b9", "%s \u00b7 up to %sM sample points" },
		{ "detail.saved", "\u5df2\u4ece\u5b58\u6863\u52a0\u8f7d", "Loaded from save" },
		{ "state.REFUSED", "\u5df2\u62d2\u7edd", "Refused" },
		{ "legend.land", "\u672a\u8bc6\u522b\u9646\u5730", "Unidentified land" },
		{ "queue.form", "\u65b0\u5efa\u8bf7\u6c42", "New request" },
		{ "settings.saved", "\u66f4\u6539\u968f\u4e16\u754c\u81ea\u52a8\u4fdd\u5b58", "Changes save with the world" },
		{ "section.compute", "\u8ba1\u7b97", "Computation" },
		{ "section.runtime", "\u8fd0\u884c\u72b6\u6001", "Activity" },
		{ "section.totals", "\u9646\u5757\u7edf\u8ba1", "Landmasses" },
		{ "summary.compact", "%s/%s", "%s/%s" },
		{ "map.viewDetail", "\u67e5\u770b\u8be6\u60c5", "Details" },
		{ "map.confirmPoint", "\u786e\u8ba4\u4f4d\u7f6e", "Use point" },
		{ "legend.title", "\u56fe\u4f8b", "Legend" },
		{ "queue.mapHint", "\u70b9\u51fb\u5730\u56fe\u9009\u70b9", "Click map to pick" },
		{ "queue.pickOnMap", "\u5728\u5730\u56fe\u9009\u70b9", "Pick on map" },
	};

	@Test
	void theScreensLabelsReadAsTheDesignWordsThem() throws Exception {
		JsonObject english = TranslationCoverageTestAccess.lang("en_us");
		JsonObject chinese = TranslationCoverageTestAccess.lang("zh_cn");
		for (String[] row : DESIGN_TEXT) {
			String key = "reterraforged.gui.hydrology." + row[0];
			assertEquals(row[1], chinese.get(key).getAsString(), "zh_cn " + key);
			assertEquals(row[2], english.get(key).getAsString(), "en_us " + key);
		}
		// The summaries and the hints carry their numbers and say a limit only on hover.
		for (String key : new String[] { RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_IDLE, RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_ACTIVE,
			RTFTranslationKeys.GUI_HYDROLOGY_EFFECTIVE }) {
			assertEquals(TranslationCoverageTestAccess.placeholders(english.get(key).getAsString()), TranslationCoverageTestAccess.placeholders(chinese.get(key).getAsString()), key);
			assertTrue(chinese.get(key).getAsString().length() <= 40 && english.get(key).getAsString().length() <= 64, key + " stays a short line");
		}
		for (String key : new String[] { RTFTranslationKeys.GUI_HYDROLOGY_SHOW_ON_MAP_DISABLED, RTFTranslationKeys.GUI_HYDROLOGY_PREGENERATE_DISABLED,
			RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_REFUSED, RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_QUICK, RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_UNCOMPUTED,
			RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_UNKNOWN }) {
			assertTrue(english.has(key) && chinese.has(key), key);
			assertNotEquals(english.get(key), chinese.get(key), key);
		}
		assertEquals(4, TranslationCoverageTestAccess.placeholders(chinese.get(RTFTranslationKeys.GUI_HYDROLOGY_EFFECTIVE).getAsString()));
	}

	private static String key(Component component) {
		return ((TranslatableContents) component.getContents()).getKey();
	}

	@Test
	void durationsClocksPercentsAndBudgetsReadAsWords() {
		assertEquals("0:09", HydrologyText.duration(9_999));
		assertEquals("2:05", HydrologyText.duration(125_000));
		assertEquals("1:00:01", HydrologyText.duration(3_601_000));
		assertEquals("–", HydrologyText.duration(-1));
		assertEquals("00:00", HydrologyText.clock(0, ZoneOffset.UTC));
		assertEquals("–", HydrologyText.clock(-1, ZoneOffset.UTC));
		assertEquals("42%", HydrologyText.percent(420));
		assertEquals("100%", HydrologyText.percent(1000));
		assertNull(HydrologyText.percent(-1), "unknown progress shows no number");
		assertEquals("12", HydrologyText.millions(12 << 20));
		assertEquals("1.5", HydrologyText.millions(3 << 19));
		assertEquals("01000000", HydrologyText.shortId("01" + "0".repeat(29) + "1"));
	}

	@Test
	void drainageStageAdvancesEvenWhenTheOverallPercentageStaysAtNinetyFive() {
		Component drainage = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_STAGE_PREFIX + "CONDITIONING");
		Component overall = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_OVERALL, 95);
		assertEquals(HydrologyRows.join(List.of(
			Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_STAGE_PROGRESS, "5%"),
			Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT, "2:05"), drainage, overall)),
			HydrologyRows.landmassLine(draining(954, 50, 125_000), ZoneOffset.UTC));
		assertEquals(HydrologyRows.join(List.of(
			Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_STAGE_PROGRESS, "100%"),
			Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT, "0:01"), drainage, overall)),
			HydrologyRows.landmassLine(draining(956, 1000, 1), ZoneOffset.UTC));
	}

	@Test
	void narrowEtaKeepsHoursAndMinutesWhileTheHoverKeepsSeconds() {
		var longRun = draining(954, 1000, 4_354_000);
		var full = HydrologyRows.landmassLine(longRun, ZoneOffset.UTC);
		var compact = HydrologyRows.landmassLine(longRun, ZoneOffset.UTC, true);
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT, "1:12:34"),
			full.getSiblings().get(2));
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT,
			Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS_MINUTES, 1L, 12L)), compact.getSiblings().get(2));
		assertEquals(Component.literal("100%"), compact.getSiblings().getFirst());
		assertEquals(HydrologyText.compactRemaining(3_600_000),
			HydrologyRows.landmassLine(draining(954, 50, 3_600_000), ZoneOffset.UTC, true).getSiblings().get(2));
		var shortRun = draining(954, 50, 3_599_999);
		assertEquals(HydrologyRows.landmassLine(shortRun, ZoneOffset.UTC),
			HydrologyRows.landmassLine(shortRun, ZoneOffset.UTC, true));
	}

	@Test
	void runningRowsOmitUnknownMeasurementsAndKeepTheFinalSecond() {
		assertEquals(HydrologyRows.join(List.of(HydrologyText.stage(HydrologySnapshot.Stage.CONDITIONING))),
			HydrologyRows.landmassLine(draining(954, -1, -1), ZoneOffset.UTC));
		assertNull(HydrologyText.remaining(-1));
		for (long millis : new long[] {0, 1, 999, 1000}) {
			assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT, "0:01"), HydrologyText.remaining(millis));
		}
	}

	private static Landmass draining(int overall, int stage, long remaining) {
		return new Landmass("0".repeat(32), null, null, HydrologySnapshot.State.COMPUTING, HydrologySnapshot.QueueState.NONE,
			null, HydrologySnapshot.Stage.CONDITIONING, overall, 0, null, 0, -1, -1, -1, HydrologySnapshot.Reason.NONE,
			HydrologySnapshot.Origin.LIVE, stage, remaining);
	}

	@Test
	void autoWorkersAndPresetQualityAreNamed() {
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_WORKERS_AUTO, key(HydrologyText.workers(0)));
		assertEquals("6", HydrologyText.workers(6).getString());
		Component preset = HydrologyText.qualityMode(HydrologySnapshot.Quality.PRESET, HydrologySnapshot.Quality.BALANCED);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PRESET_OF, key(preset));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PREFIX + "BALANCED",
			key((Component) ((TranslatableContents) preset.getContents()).getArgs()[0]));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PREFIX + "FAST",
			key(HydrologyText.qualityMode(HydrologySnapshot.Quality.FAST, HydrologySnapshot.Quality.FAST)));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_POINT, key(HydrologyText.request(new HydrologyControlRequest.RequestKey(1, 2, 0))));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CIRCLE, key(HydrologyText.request(new HydrologyControlRequest.RequestKey(1, 2, 3))));
	}

	@Test
	void aWaitingRequestNamesTheModeItWasAskedForWith() {
		Component quick = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_MODE_QUICK), full = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_MODE_FULL);
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_POINT_MODE, 1, 2, quick), request(0, HydrologySnapshot.FastMode.FAST));
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CIRCLE_MODE, 1, 2, 3, full), request(3, HydrologySnapshot.FastMode.STANDARD));
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_POINT, 1, 2), request(0, HydrologySnapshot.FastMode.PRESET));
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CIRCLE, 1, 2, 3), request(3, HydrologySnapshot.FastMode.PRESET));
	}

	private static Component request(int radius, HydrologySnapshot.FastMode mode) {
		return HydrologyText.request(new HydrologySnapshot.Pending(new HydrologyControlRequest.RequestKey(1, 2, radius), HydrologySnapshot.RequestState.QUEUED,
			HydrologySnapshot.Reason.NONE, 0, 0, mode));
	}

	@Test
	void everyValueTheBackendSendsIsWordedInBothLanguages() throws Exception {
		JsonObject english = TranslationCoverageTestAccess.lang("en_us");
		JsonObject chinese = TranslationCoverageTestAccess.lang("zh_cn");
		Map<String, Enum<?>[]> values = Map.of(
			RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX, HydrologySnapshot.State.values(),
			RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_STATE_PREFIX, HydrologySnapshot.QueueState.values(),
			RTFTranslationKeys.GUI_HYDROLOGY_PRIORITY_PREFIX, HydrologySnapshot.Priority.values(),
			RTFTranslationKeys.GUI_HYDROLOGY_STAGE_PREFIX, HydrologySnapshot.Stage.values(),
			RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX, HydrologySnapshot.Reason.values(),
			RTFTranslationKeys.GUI_HYDROLOGY_REQUEST_STATE_PREFIX, HydrologySnapshot.RequestState.values(),
			RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PREFIX, HydrologySnapshot.Quality.values(),
			RTFTranslationKeys.GUI_HYDROLOGY_RESULT_PREFIX, HydrologyUpdate.Result.values(),
			RTFTranslationKeys.GUI_HYDROLOGY_IDLE_REASON_PREFIX, IdleReason.values());
		List<String> missing = new ArrayList<>();
		values.forEach((prefix, constants) -> {
			for (Enum<?> constant : constants) {
				// NONE is never shown: the screen leaves an empty queue state or reason out of its lines.
				if (constant.name().equals("NONE")) continue;
				String key = prefix + constant.name();
				if (!english.has(key)) missing.add("en_us " + key);
				if (!chinese.has(key)) missing.add("zh_cn " + key);
				if (english.has(key) && chinese.has(key) && english.get(key).equals(chinese.get(key))) missing.add("zh_cn " + key + " (still English)");
			}
		});
		assertEquals(List.of(), missing);
	}

	@Test
	void everyScreenTextIsTranslatedWithItsPlaceholders() throws Exception {
		JsonObject english = TranslationCoverageTestAccess.lang("en_us");
		JsonObject chinese = TranslationCoverageTestAccess.lang("zh_cn");
		List<String> problems = new ArrayList<>();
		for (String key : english.keySet()) {
			if (!key.startsWith("reterraforged.gui.hydrology.")) continue;
			String en = english.get(key).getAsString(), zh = chinese.has(key) ? chinese.get(key).getAsString() : null;
			if (zh == null) {
				problems.add("zh_cn lacks " + key);
			} else if (TranslationCoverageTestAccess.placeholders(en) != TranslationCoverageTestAccess.placeholders(zh)) {
				problems.add("placeholders of " + key);
			} else if (en.equals(zh) && !en.matches("[%s, XZ/]*")) {
				problems.add("zh_cn " + key + " is still English");
			}
		}
		assertEquals(List.of(), problems);
	}
}
