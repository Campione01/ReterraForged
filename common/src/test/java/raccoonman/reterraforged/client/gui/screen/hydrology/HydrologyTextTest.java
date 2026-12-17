package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
			} else if (en.equals(zh) && !en.matches("[%s, XZ]*")) {
				problems.add("zh_cn " + key + " is still English");
			}
		}
		assertEquals(List.of(), problems);
	}
}
