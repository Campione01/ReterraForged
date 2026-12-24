package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;

// Seconds from the forecast become one short line: no false precision, the range only widens, units follow the size.
class FluvialEstimateTextTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static WallSeconds minutes(double low, double central, double high) {
		return new WallSeconds(low * 60, central * 60, high * 60);
	}

	private static FluvialEstimateText.Rounded round(double low, double central, double high) {
		return FluvialEstimateText.round(minutes(low, central, high));
	}

	private static String key(Component component) {
		return ((TranslatableContents) component.getContents()).getKey();
	}

	private static List<Object> args(Component component) {
		return List.of(((TranslatableContents) component.getContents()).getArgs());
	}

	@Test
	void aShortForecastReadsAboutTwoMinutesWithItsRangeInWholeMinutes() {
		// Seed 42's calibrated island at 16 workers: quiet run 105 s, a busy one 149 s.
		var seconds = new WallSeconds(94.9, 105.4, 163.4);
		assertEquals(new FluvialEstimateText.Rounded(2, 2, 3), FluvialEstimateText.round(seconds));
		var ready = FluvialEstimateText.candidates(FluvialEstimateSession.State.READY, new FluvialEstimateSession.Forecast(seconds, 1));
		assertEquals(2, ready.size());
		Component line = ready.getFirst();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE, key(line));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_MINUTES, key((Component) args(line).get(0)));
		assertEquals(List.of(2), args((Component) args(line).get(0)));
		Component range = (Component) args(line).get(1);
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_MINUTES, key(range));
		assertEquals(List.of(2, 3), args(range));
		Component single = ready.get(1);
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE, key(single));
		assertEquals(List.of(2), args((Component) args(single).getFirst()));
		var small = FluvialEstimateText.candidates(FluvialEstimateSession.State.READY,
			new FluvialEstimateSession.Forecast(new WallSeconds(31, 34, 52), 1));
		assertEquals(1, small.size(), "an interval inside one minute needs no range");
		assertEquals(List.of(1), args((Component) args(small.getFirst()).getFirst()));
	}

	@Test
	void aLongForecastReadsAboutOneHourTwentyToThreeHours() {
		var rounded = FluvialEstimateText.round(new WallSeconds(59.54 * 60, 82.07 * 60, 170.94 * 60));
		assertEquals(new FluvialEstimateText.Rounded(80, 60, 180), rounded);
		Component line = FluvialEstimateText.line(new WallSeconds(59.54 * 60, 82.07 * 60, 170.94 * 60));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE, key(line));
		Component central = (Component) args(line).get(0);
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS_MINUTES, key(central));
		assertEquals(List.of(1, 20), args(central));
		Component range = (Component) args(line).get(1);
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_HOURS, key(range));
		assertEquals(List.of(1, 3), args(range));
	}

	@Test
	void theMiddleValueCountsWholeMinutesBelowTenThenFiveBelowAnHourAndTenAbove() {
		assertEquals(55, round(40, 57.4, 70).central());
		assertEquals(60, round(40, 57.5, 70).central());
		assertEquals(60, round(40, 64.9, 70).central());
		assertEquals(70, round(40, 65.0, 80).central());
		assertEquals(3, round(0, 2.5, 10).central());
		assertEquals(2, round(0, 2.4, 10).central());
		assertEquals(9, round(5, 9.4, 12).central());
		assertEquals(10, round(5, 10.2, 15).central());
		assertEquals(15, round(5, 12.5, 20).central());
		assertEquals(120, round(100, 124.9, 150).central());
		assertEquals(130, round(100, 125.0, 150).central());
	}

	@Test
	void aForecastUnderHalfAMinuteStillReadsAboutOneMinute() {
		assertEquals(new FluvialEstimateText.Rounded(1, 1, 1), round(0, 0.2, 0.4));
		Component line = FluvialEstimateText.line(minutes(0, 0.2, 0.4));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE, key(line));
		assertEquals(List.of(1), args((Component) args(line).getFirst()));
	}

	@Test
	void theRangeEndsRoundOutwardsAndKeepTheMiddleInside() {
		assertEquals(60, round(61, 90, 100).low(), "above an hour the low end drops to a whole hour");
		assertEquals(60, round(119.9, 130, 150).low());
		assertEquals(180, round(119.9, 130, 150).high());
		assertEquals(180, round(60, 90, 120.1).high(), "above an hour the high end rises to a whole hour");
		assertEquals(50, round(47.6, 52, 56).low());
		assertEquals(60, round(47.6, 52, 56).high(), "below an hour the high end rises to 5 minutes");
		assertEquals(2, round(1.58, 1.76, 2.72).low(), "below ten minutes the low end rounds to a whole minute");
		assertEquals(3, round(1.58, 1.76, 2.72).high(), "and the high end rises to one");
		var tight = round(80, 80, 80);
		assertEquals(80, tight.central());
		assertTrue(tight.low() <= tight.central() && tight.high() >= tight.central());
		var near = round(56.9, 57.4, 57.6);
		assertTrue(near.low() <= near.central() && near.central() <= near.high(), "the middle value never leaves its range: " + near);
	}

	@Test
	void aRangeThatShowsTheSameAsTheMiddleValueIsLeftOut() {
		assertFalse(round(120, 120, 120).range());
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE, key(FluvialEstimateText.line(minutes(120, 120, 120))));
		assertTrue(round(60, 120, 180).range());
	}

	@Test
	void unitsFollowTheSizeOfTheRange() {
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_HOURS, key(FluvialEstimateText.range(60, 180)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_MINUTES, key(FluvialEstimateText.range(20, 45)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_MIXED, key(FluvialEstimateText.range(45, 180)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_MIXED, key(FluvialEstimateText.range(55, 60)));
		Component mixed = FluvialEstimateText.range(45, 180);
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_MINUTES, key((Component) args(mixed).get(0)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS, key((Component) args(mixed).get(1)));
	}

	@Test
	void durationsNameHoursAndMinutesOnlyWhenNonZero() {
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_MINUTES, key(FluvialEstimateText.duration(5)));
		assertEquals(List.of(55), args(FluvialEstimateText.duration(55)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS, key(FluvialEstimateText.duration(60)));
		assertEquals(List.of(1), args(FluvialEstimateText.duration(60)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS_MINUTES, key(FluvialEstimateText.duration(65)));
		assertEquals(List.of(1, 5), args(FluvialEstimateText.duration(65)));
		assertEquals(List.of(2), args(FluvialEstimateText.duration(120)));
	}

	@Test
	void aRunawayForecastCannotOverflow() {
		var rounded = FluvialEstimateText.round(new WallSeconds(1e15, 1e16, 1e17));
		assertEquals(FluvialEstimateText.MAX_MINUTES, rounded.central());
		assertTrue(rounded.high() >= rounded.central());
	}

	@Test
	void everyStateHasItsOwnLine() {
		var forecast = new FluvialEstimateSession.Forecast(new WallSeconds(3600, 4800, 10800), 1);
		assertEquals(List.of(), FluvialEstimateText.candidates(FluvialEstimateSession.State.HIDDEN, forecast));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_PENDING, key(FluvialEstimateText.candidates(FluvialEstimateSession.State.ESTIMATING, null).get(0)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_FAILED, key(FluvialEstimateText.candidates(FluvialEstimateSession.State.UNAVAILABLE, null).get(0)));
		var ready = FluvialEstimateText.candidates(FluvialEstimateSession.State.READY, forecast);
		assertEquals(List.of(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE, RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE), ready.stream().map(FluvialEstimateTextTest::key).toList(),
			"the long line first, the one without its range after it");
		assertEquals(List.of(), FluvialEstimateText.candidates(FluvialEstimateSession.State.READY, null));
	}

	@Test
	void aForecastForSeveralIslandsSaysHowManyEveryLineCovers() {
		var seconds = new WallSeconds(3600, 4800, 10800);
		var ready = FluvialEstimateText.candidates(FluvialEstimateSession.State.READY, new FluvialEstimateSession.Forecast(seconds, 3));
		assertEquals(2, ready.size());
		for (Component line : ready) {
			assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_ISLANDS, key(line));
			assertEquals(3, args(line).get(1), "the count of islands the time covers");
		}
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE, key((Component) args(ready.get(0)).get(0)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE, key((Component) args(ready.get(1)).get(0)));
		var quick = FluvialEstimateText.candidates(FluvialEstimateSession.State.READY,
			new FluvialEstimateSession.Forecast(new WallSeconds(0, 60, 120), 2));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_ISLANDS, key(quick.get(0)));
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE, key((Component) args(quick.get(0)).get(0)), "about 1 min (1-2 min), for two islands");
	}
}
