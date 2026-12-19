package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;

/**
 * The full-mode estimate as the editor words it: the middle value to 5 minutes below an hour and to 10 minutes above it, the range
 * in whole hours (5 minutes below an hour), the high end always rounded up. A shorter forecast can name a single half-minute mark.
 */
public final class FluvialEstimateText {
	/** Longest time shown, so a runaway forecast cannot overflow the integer arithmetic. */
	static final int MAX_MINUTES = 100_000;

	/** Tags a time value ("1 h 10 min", "1-3 h") so that the row never breaks a line inside it; see FluvialEstimateWrap. */
	static final String TIME_TAG = "reterraforged:estimate_time";
	private static final Style TIME = Style.EMPTY.withInsertion(TIME_TAG);

	private FluvialEstimateText() {
	}

	/** Rounded minutes of a forecast; {@code range} is false when low and high show the same as the middle value. */
	public record Rounded(int central, int low, int high) {
		public Rounded {
			if (central < 0 || low < 0 || low > central || high < central) {
				throw new IllegalArgumentException("Invalid rounded estimate");
			}
		}

		public boolean range() {
			return this.low != this.central || this.high != this.central;
		}

		/** True when the five-minute scale cannot show the middle value. */
		public boolean negligible() {
			return this.central == 0;
		}
	}

	public static Rounded round(WallSeconds seconds) {
		double central = minutes(seconds.central());
		int middle = central < 60.0D ? nearest(central, 5) : nearest(central, 10);
		int low = middle == 0 ? 0 : Math.max(5, lowEnd(minutes(seconds.low())));
		int high = highEnd(minutes(seconds.high()));
		return new Rounded(middle, Math.min(low, middle), Math.max(high, middle));
	}

	private static double minutes(double seconds) {
		return Math.min(seconds / 60.0D, MAX_MINUTES);
	}

	private static int nearest(double value, int step) {
		return (int) Math.round(value / step) * step;
	}

	private static int lowEnd(double minutes) {
		if (minutes < 60.0D) {
			return nearest(minutes, 5);
		}
		return (int) Math.floor(minutes / 60.0D) * 60;
	}

	private static int highEnd(double minutes) {
		if (minutes < 60.0D) {
			return (int) Math.ceil(minutes / 5.0D) * 5;
		}
		return (int) Math.ceil(minutes / 60.0D) * 60;
	}

	/** Give a short estimate a number only if its entire interval rounds to the same half minute. */
	private static Component shortLine(WallSeconds seconds) {
		long halves = Math.round(seconds.low() / 30.0);
		if (halves == 0 || halves != Math.round(seconds.high() / 30.0)) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SHORT);
		}
		Component value = halves % 2 == 0 ? duration((int) (halves / 2))
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_MINUTES, halves / 2.0).withStyle(TIME);
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE, value);
	}

	/** The line shown above the previews for a forecast; empty text arguments never appear. */
	public static Component line(WallSeconds seconds) {
		Rounded rounded = round(seconds);
		if (rounded.negligible()) return shortLine(seconds);
		if (!rounded.range()) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE, duration(rounded.central()));
		}
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE, duration(rounded.central()), range(rounded.low(), rounded.high()));
	}

	/** The same forecast without its range, for a column too narrow to hold the whole line in two rows. */
	public static Component single(WallSeconds seconds) {
		Rounded rounded = round(seconds);
		return rounded.negligible() ? shortLine(seconds)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_SINGLE, duration(rounded.central()));
	}

	/** What the estimate row can say in a state, longest first; empty when it says nothing. */
	public static List<Component> candidates(FluvialEstimateSession.State state, @Nullable FluvialEstimateSession.Forecast forecast) {
		return switch (state) {
			case ESTIMATING -> List.of(pending());
			case TOO_LARGE -> List.of(FluvialMessages.fullModeTooLarge());
			case UNAVAILABLE -> List.of(failed());
			case READY -> forecast == null ? List.of() : ready(forecast.seconds(), forecast.islands());
			case HIDDEN -> List.of();
		};
	}

	private static List<Component> ready(WallSeconds seconds, int islands) {
		Component line = islands(line(seconds), islands);
		var rounded = round(seconds);
		return !rounded.negligible() && rounded.range() ? List.of(line, islands(single(seconds), islands)) : List.of(line);
	}

	/** A forecast for several islands says how many its time covers; one island needs no count. */
	public static Component islands(Component line, int islands) {
		return islands > 1 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_ISLANDS, line, islands) : line;
	}

	public static Component pending() {
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_PENDING);
	}

	public static Component failed() {
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_FAILED);
	}

	/** A duration as whole hours, hours and minutes, or minutes. */
	public static Component duration(int minutes) {
		int hours = minutes / 60;
		int rest = minutes % 60;
		if (hours > 0 && rest > 0) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS_MINUTES, hours, rest).withStyle(TIME);
		}
		if (hours > 0) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS, hours).withStyle(TIME);
		}
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_MINUTES, rest).withStyle(TIME);
	}

	/** The range's own text: one shared unit when both ends are whole hours or both under an hour. */
	public static Component range(int low, int high) {
		if (low >= 60 && low % 60 == 0 && high % 60 == 0) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_HOURS, low / 60, high / 60).withStyle(TIME);
		}
		if (high < 60) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_MINUTES, low, high).withStyle(TIME);
		}
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_RANGE_MIXED, duration(low), duration(high));
	}
}
