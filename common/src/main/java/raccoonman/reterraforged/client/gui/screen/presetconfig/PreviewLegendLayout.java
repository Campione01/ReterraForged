package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;

/** How the small texts over a preview are sized, wrapped and cut. */
final class PreviewLegendLayout {
	static final int LINE_HEIGHT = 10;
	// How tall a line's glyphs are in GUI pixels, in either font.
	static final int GLYPH_HEIGHT = 8;
	private static final String ELLIPSIS = "\u2026";

	private PreviewLegendLayout() {
	}

	/** The scale of the legend text under a preview: Latin labels at a size on whole screen pixels, any other script at full size. */
	static float scale(List<String> labels, double guiScale) {
		return FluvialText.integerSafeScale(FluvialText.ascii(labels), guiScale);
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

	/** The text, or as much of its beginning as fits with an ellipsis. */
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
}
