package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import raccoonman.reterraforged.client.gui.screen.LineBreaking;

final class PreviewLegendLayout {
	static final int LINE_HEIGHT = 10;
	static final int INSET = 2;
	static final float LATIN_SCALE = 0.55F;
	// How tall a line's glyphs are in GUI pixels, in either font.
	static final int GLYPH_HEIGHT = 8;
	private static final String ELLIPSIS = "\u2026";

	private PreviewLegendLayout() {
	}

	/**
	 * The scale of the legend text under a preview. Latin labels are drawn at 0.55 and others at full size, as on a 3840 x 2400 screen,
	 * but never below 2/guiScale, up to full size. There a pixel of the default font covers two whole screen pixels, and one of the
	 * Unicode font, which draws every non-Latin glyph, one, so the glyphs stay sharp and at least 16 screen pixels tall.
	 */
	static float scale(List<String> labels, double guiScale) {
		boolean latin = labels.stream().allMatch(label -> label.chars().allMatch(c -> c >= 0x20 && c <= 0x7E));
		float base = latin ? LATIN_SCALE : 1.0F;
		float floor = (float) Math.min(1.0, 2.0 / Math.max(1.0, guiScale));
		return Math.max(base, floor);
	}

	/** How tall the legend's glyphs are on screen, in screen pixels, at this scale. */
	static double glyphHeight(float scale, double guiScale) {
		return GLYPH_HEIGHT * scale * guiScale;
	}

	/** The lines of the key in a preview's corner: one if it fits, else two at the language's breaks, the second cut short with an ellipsis if need be. */
	static List<String> keyLines(String text, ToIntFunction<String> width, int maxWidth, Locale locale) {
		List<String> wrapped = LineBreaking.wrap(text, width, maxWidth, locale);
		if (wrapped.size() <= 2) {
			return wrapped;
		}
		String first = wrapped.getFirst();
		return List.of(first, shorten(text.substring(first.length()).strip(), maxWidth, width));
	}

	static int textWidth(int columnWidth, float scale) {
		return Math.max(0, (int) ((columnWidth - INSET * 2) / scale));
	}

	static float topOffset(int reservedHeight, int lines, float scale) {
		return (reservedHeight - LINE_HEIGHT * lines * scale) / 2;
	}

	static int labelWidth(List<String> labels, int availableWidth, ToIntFunction<String> width) {
		int widest = labels.stream().mapToInt(width).max().orElse(0);
		int ellipsisWidth = width.applyAsInt(ELLIPSIS);
		return Math.min(widest, availableWidth >= ellipsisWidth ? availableWidth - ellipsisWidth : availableWidth);
	}

	static RightLine fitRight(String label, String value, int availableWidth, ToIntFunction<String> width) {
		String name = label.stripTrailing();
		if (name.endsWith(":") || name.endsWith("\uFF1A")) name = name.substring(0, name.length() - 1);
		String suffix = (value.isEmpty() ? "" : " ") + "(" + name + ")";
		if (width.applyAsInt(value) + width.applyAsInt(suffix) > availableWidth) {
			int suffixLimit = availableWidth - (value.isEmpty() ? 0 : width.applyAsInt(ELLIPSIS));
			suffix = shorten(suffix, suffixLimit, width);
			value = shorten(value, availableWidth - width.applyAsInt(suffix), width);
		}
		int suffixX = availableWidth - width.applyAsInt(suffix);
		return new RightLine(value, suffix, suffixX - width.applyAsInt(value), suffixX);
	}

	static String shorten(String text, int availableWidth, ToIntFunction<String> width) {
		if (text.isEmpty() || width.applyAsInt(text) <= availableWidth) return text;
		if (width.applyAsInt(ELLIPSIS) > availableWidth) return "";
		for (int end = text.length(); end > 0;) {
			end = text.offsetByCodePoints(end, -1);
			String shortened = text.substring(0, end) + ELLIPSIS;
			if (width.applyAsInt(shortened) <= availableWidth) return shortened;
		}
		return ELLIPSIS;
	}

	record RightLine(String value, String suffix, int valueX, int suffixX) {
	}
}
