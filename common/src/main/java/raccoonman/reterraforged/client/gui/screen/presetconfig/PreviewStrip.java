package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import raccoonman.reterraforged.client.gui.screen.LineBreaking;

/**
 * The strip over the top of a preview: a held failure or a READY result's notice, wrapped to at most two lines at the language's
 * line breaks. Text that needs more keeps the rest on the second line, which then scrolls, so nothing is cut off.
 */
final class PreviewStrip {
	static final int MAX_LINES = 2;
	static final int LINE_HEIGHT = 10;
	// The strip starts this far below the preview's top and its first line this far below the strip's.
	static final int INSET = 2;
	static final int TEXT_TOP = 3;

	private PreviewStrip() {
	}

	/** The lines to draw; only the last may be wider than {@code maxWidth}. */
	static List<String> lines(String text, ToIntFunction<String> width, int maxWidth, Locale locale) {
		List<String> wrapped = LineBreaking.wrap(text, width, maxWidth, locale);
		if (wrapped.size() <= MAX_LINES) {
			return wrapped;
		}
		String first = wrapped.getFirst();
		return List.of(first, text.substring(first.length()).strip());
	}

	/** The strip's height for this many lines: 14 for one line, as before, and ten more for each further line. */
	static int height(int lines) {
		return 2 * TEXT_TOP + lines * LINE_HEIGHT - 2;
	}
}
