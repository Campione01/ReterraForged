package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.function.ToIntFunction;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;

/** How the small texts over a preview are sized and cut. */
final class PreviewLegendLayout {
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
