package raccoonman.reterraforged.client.gui.screen;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

/**
 * Wraps a paragraph at the line breaks java.text.BreakIterator finds for the game's language: between Chinese characters and
 * between Latin words, which stay whole. Vanilla's splitter breaks only at spaces, so Chinese with an embedded Latin word breaks
 * at that word. Closing punctuation never starts a line.
 */
public final class LineBreaking {
	private static final String CLOSING = "。，、；：！？）」』》〉】〕”’….,;:!?)]}%";

	private LineBreaking() {
	}

	/** The lines of {@code text}, none wider than {@code maxWidth} unless a single character is. */
	public static List<String> wrap(String text, ToIntFunction<String> width, int maxWidth, Locale locale) {
		return wrap(segments(text, locale), width, maxWidth);
	}

	/**
	 * {@link #wrap}, except that a number never ends a line when more follows: it stays with its unit, as in "9 个陆块" or
	 * "12 ready", where BreakIterator allows a break after the space.
	 */
	public static List<String> wrapKeepingNumbers(String text, ToIntFunction<String> width, int maxWidth, Locale locale) {
		List<String> segments = new ArrayList<>();
		for (String segment : segments(text, locale)) {
			if (!segments.isEmpty() && endsWithNumber(segments.getLast())) {
				segments.set(segments.size() - 1, segments.getLast() + segment);
			} else {
				segments.add(segment);
			}
		}
		return wrap(segments, width, maxWidth);
	}

	private static boolean endsWithNumber(String segment) {
		String stripped = segment.stripTrailing();
		return !stripped.isEmpty() && Character.isDigit(stripped.codePointBefore(stripped.length()));
	}

	private static List<String> wrap(List<String> segments, ToIntFunction<String> width, int maxWidth) {
		List<String> lines = new ArrayList<>();
		String line = "";
		for (String segment : segments) {
			String candidate = line + segment;
			if (line.isEmpty() || width.applyAsInt(candidate.stripTrailing()) <= maxWidth) {
				line = candidate;
			} else {
				lines.add(line.stripTrailing());
				line = segment.stripLeading();
			}
			if (width.applyAsInt(line.stripTrailing()) > maxWidth) {
				// A single unbreakable run, such as a long word, is cut where it no longer fits.
				List<String> pieces = cut(line, width, maxWidth);
				for (String piece : pieces.subList(0, pieces.size() - 1)) {
					lines.add(piece.stripTrailing());
				}
				line = pieces.getLast();
			}
		}
		if (!line.isBlank() || lines.isEmpty()) {
			lines.add(line.stripTrailing());
		}
		return lines;
	}

	public static boolean closing(int codePoint) {
		return CLOSING.indexOf(codePoint) >= 0;
	}

	// The runs between break opportunities, with any break before closing punctuation removed: BreakIterator allows one after a space.
	static List<String> segments(String text, Locale locale) {
		BreakIterator breaks = BreakIterator.getLineInstance(locale);
		breaks.setText(text);
		List<String> segments = new ArrayList<>();
		int start = breaks.first();
		for (int end = breaks.next(); end != BreakIterator.DONE; start = end, end = breaks.next()) {
			String segment = text.substring(start, end);
			if (!segments.isEmpty() && closing(segment.codePointAt(0))) {
				segments.set(segments.size() - 1, segments.getLast() + segment);
			} else {
				segments.add(segment);
			}
		}
		return segments;
	}

	private static List<String> cut(String run, ToIntFunction<String> width, int maxWidth) {
		List<String> pieces = new ArrayList<>();
		int start = 0;
		while (start < run.length()) {
			int end = start + Character.charCount(run.codePointAt(start));
			while (end < run.length()) {
				int next = end + Character.charCount(run.codePointAt(end));
				if (width.applyAsInt(run.substring(start, next).stripTrailing()) > maxWidth) {
					break;
				}
				end = next;
			}
			// Leave the character before a closing mark on the next piece rather than start it with the mark.
			if (end < run.length() && closing(run.codePointAt(end)) && end - start > 1) {
				end = run.offsetByCodePoints(end, -1);
			}
			pieces.add(run.substring(start, end));
			start = end;
		}
		return pieces;
	}
}
