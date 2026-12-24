package raccoonman.reterraforged.client.gui.fluvialui;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;
import java.util.regex.Pattern;

import raccoonman.reterraforged.client.gui.screen.LineBreaking;

/**
 * Text on the hydrology panels: always at full size and without a shadow, so every stroke covers whole screen pixels at any GUI
 * scale. What does not fit is cut with an ellipsis or wrapped at the language's line breaks, never shrunk.
 */
public final class FluvialText {
	public static final String ELLIPSIS = "…";
	/** The distance between lines of wrapped text. */
	public static final int LINE = 11;
	private static final Pattern NUMBER_UNIT = Pattern.compile("(\\d) (MiB|GiB|MB|GB|KB|%)");

	private FluvialText() {
	}

	/** A number and its unit kept on one line: the space between them becomes a no-break space. */
	public static String keepUnits(String text) {
		return NUMBER_UNIT.matcher(text).replaceAll("$1 $2");
	}

	/** The text cut with an ellipsis to fit, or whole when it fits. */
	public static String fit(ToIntFunction<String> width, String text, int maxWidth) {
		if (width.applyAsInt(text) <= maxWidth) {
			return text;
		}
		if (width.applyAsInt(ELLIPSIS) > maxWidth) {
			return "";
		}
		for (int end = text.length(); end > 0;) {
			end = text.offsetByCodePoints(end, -1);
			String shortened = text.substring(0, end).stripTrailing() + ELLIPSIS;
			if (width.applyAsInt(shortened) <= maxWidth) {
				return shortened;
			}
		}
		return ELLIPSIS;
	}

	/** One line from x, cut to fit; returns whether it was cut. */
	public static boolean drawLine(FluvialCanvas canvas, String text, int x, int y, int maxWidth, int color) {
		String line = fit(canvas::width, text, maxWidth);
		if (!line.isEmpty()) canvas.text(line, x, y, color);
		return !line.equals(text);
	}

	/** One line ending at {@code right}, cut to fit; returns its left edge. */
	public static int drawRight(FluvialCanvas canvas, String text, int right, int y, int maxWidth, int color) {
		String line = fit(canvas::width, text, maxWidth);
		int left = right - canvas.width(line);
		if (!line.isEmpty()) canvas.text(line, left, y, color);
		return left;
	}

	/** One line centred on {@code center}, cut to fit; returns whether it was cut. */
	public static boolean drawCentered(FluvialCanvas canvas, String text, int center, int y, int maxWidth, int color) {
		String line = fit(canvas::width, text, maxWidth);
		if (!line.isEmpty()) canvas.text(line, center - canvas.width(line) / 2, y, color);
		return !line.equals(text);
	}

	/** Lines that wrap at the language's breaks and keep numbers with their units; the last is cut when there are more. */
	public static Wrapped wrap(ToIntFunction<String> width, String text, int maxWidth, int maxLines, Locale locale) {
		List<String> all = LineBreaking.wrapKeepingNumbers(keepUnits(text), width, Math.max(1, maxWidth), locale);
		if (all.size() <= maxLines) {
			return new Wrapped(all, false);
		}
		List<String> lines = new ArrayList<>(all.subList(0, Math.max(0, maxLines - 1)));
		if (maxLines > 0) {
			lines.add(fit(width, all.get(maxLines - 1) + ELLIPSIS, maxWidth));
		}
		return new Wrapped(lines, true);
	}

	public static boolean ascii(Collection<String> texts) {
		return texts.stream().allMatch(text -> text.chars().allMatch(c -> c >= 0x20 && c <= 0x7E));
	}

	/**
	 * The one scale below full size: the preview legend's Latin labels, at two thirds where that keeps every font pixel on whole
	 * screen pixels (4/6 at GUI scale 6, 3/5 at 5, 3/4 at 4, 2/3 at 3) and never under two screen pixels a font pixel. Text with any
	 * other script stays at full size.
	 */
	public static float integerSafeScale(boolean allAscii, double guiScale) {
		if (!allAscii) {
			return 1.0F;
		}
		int scale = Math.max(1, (int) Math.round(guiScale));
		int pixels = Math.max(2, Math.round(scale * 2 / 3.0F));
		return Math.min(1.0F, pixels / (float) scale);
	}

	public record Wrapped(List<String> lines, boolean truncated) {
	}
}
