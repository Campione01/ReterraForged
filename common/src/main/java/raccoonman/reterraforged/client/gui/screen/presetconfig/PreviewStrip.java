package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;

/**
 * The strip across the top of a preview: a held failure or a READY result's notice, in the state's colours with its icon, wrapped to
 * at most three lines at the language's line breaks. Text that needs more keeps the rest on the last line, which then scrolls, so
 * nothing is cut off.
 */
final class PreviewStrip {
	static final int MAX_LINES = 3;
	static final int LINE_HEIGHT = FluvialPanel.STRIP_LINE;
	static final int TEXT_LEFT = FluvialPanel.STRIP_TEXT_X;
	static final int TEXT_RIGHT = 3;
	static final int TEXT_TOP = FluvialPanel.STRIP_TEXT_TOP;

	private PreviewStrip() {
	}

	/** How wide the text may be in a strip this wide. */
	static int textWidth(int width) {
		return Math.max(1, width - TEXT_LEFT - TEXT_RIGHT);
	}

	/** The lines to draw; only the last may be wider than {@code maxWidth}. */
	static List<String> lines(String text, ToIntFunction<String> width, int maxWidth, Locale locale) {
		List<String> wrapped = LineBreaking.wrap(text, width, maxWidth, locale);
		if (wrapped.size() <= MAX_LINES) {
			return wrapped;
		}
		List<String> lines = new ArrayList<>(wrapped.subList(0, MAX_LINES - 1));
		int end = 0;
		for (String line : lines) {
			end = text.indexOf(line, end) + line.length();
		}
		lines.add(text.substring(end).strip());
		return lines;
	}

	/** The strip's height for this many lines: 15 for one line and 11 more for each further line. */
	static int height(int lines) {
		return FluvialPanel.stripHeight(lines);
	}
}
