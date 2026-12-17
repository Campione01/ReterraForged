package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.ToIntFunction;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import raccoonman.reterraforged.client.gui.screen.LineBreaking;

/**
 * Wraps an estimate line so that a time value ("1 h 10 min", "45 分钟", "55 min-3 h") is never split: a line breaks only at the
 * spaces around a value or, in Chinese, between characters outside one. The values are found by the style
 * {@link FluvialEstimateText} gives them, so the text keeps its ordinary spaces and draws exactly as any other text does.
 */
public final class FluvialEstimateWrap {
	private static final String DASHES = "-‐‑‒–—";

	private FluvialEstimateWrap() {
	}

	/** The lines of {@code line}, none wider than {@code maxWidth} unless a single time value or character is. */
	public static List<String> wrap(Component line, ToIntFunction<String> width, int maxWidth, Locale locale) {
		return wrapRuns(runs(pieces(line), locale), width, maxWidth, locale);
	}

	// Greedy fill of the runs; a run wider than the row on its own is cut by the shared wrapping, which is its last resort.
	private static List<String> wrapRuns(List<String> runs, ToIntFunction<String> width, int maxWidth, Locale locale) {
		List<String> lines = new ArrayList<>();
		String line = "";
		for (String run : runs) {
			String candidate = line + run;
			if (line.isEmpty() || width.applyAsInt(candidate.stripTrailing()) <= maxWidth) {
				line = candidate;
			} else {
				lines.add(line.stripTrailing());
				line = run.stripLeading();
			}
			if (width.applyAsInt(line.stripTrailing()) > maxWidth) {
				List<String> pieces = LineBreaking.wrap(line.stripTrailing(), width, maxWidth, locale);
				lines.addAll(pieces.subList(0, pieces.size() - 1));
				line = pieces.getLast();
			}
		}
		if (!line.isBlank() || lines.isEmpty()) {
			lines.add(line.stripTrailing());
		}
		return lines;
	}

	// The runs between the break opportunities BreakIterator finds, with a closing mark kept on the run before it.
	private static List<String> segments(String text, Locale locale) {
		BreakIterator breaks = BreakIterator.getLineInstance(locale);
		breaks.setText(text);
		List<String> segments = new ArrayList<>();
		int start = breaks.first();
		for (int end = breaks.next(); end != BreakIterator.DONE; start = end, end = breaks.next()) {
			String segment = text.substring(start, end);
			if (!segments.isEmpty() && LineBreaking.closing(segment.codePointAt(0))) {
				segments.set(segments.size() - 1, segments.getLast() + segment);
			} else {
				segments.add(segment);
			}
		}
		return segments;
	}

	/** The time values of {@code line} in order, as the line spells them. */
	public static List<String> timeValues(Component line) {
		return pieces(line).stream().filter(Piece::time).map(Piece::text).toList();
	}

	/** The text of {@code line} in order, each part flagged when it is (inside) a time value. */
	static List<Piece> pieces(Component line) {
		List<Piece> pieces = new ArrayList<>();
		line.visit((style, text) -> {
			boolean time = FluvialEstimateText.TIME_TAG.equals(style.getInsertion());
			if (!text.isEmpty()) {
				if (!pieces.isEmpty() && pieces.getLast().time() == time) {
					pieces.set(pieces.size() - 1, new Piece(pieces.getLast().text() + text, time));
				} else {
					pieces.add(new Piece(text, time));
				}
			}
			return Optional.empty();
		}, Style.EMPTY);
		return pieces;
	}

	/** The unbreakable runs of the line: a value stays whole together with the punctuation that clings to it. */
	static List<String> runs(List<Piece> pieces, Locale locale) {
		List<String> runs = new ArrayList<>();
		boolean clings = false; // the last run ends in a value (possibly with a closing mark or a dash after it)
		for (Piece piece : pieces) {
			String text = piece.text();
			if (piece.time()) {
				if (!runs.isEmpty() && !endsWithSpace(runs.getLast()) && !endsWithDash(runs.getLast())) {
					runs.set(runs.size() - 1, runs.getLast() + text);
				} else {
					runs.add(text);
				}
				clings = true;
				continue;
			}
			int lead = 0;
			while (lead < text.length() && Character.isWhitespace(text.charAt(lead))) {
				lead++;
			}
			if (lead > 0 && !runs.isEmpty()) {
				runs.set(runs.size() - 1, runs.getLast() + text.substring(0, lead));
			}
			text = lead > 0 && !runs.isEmpty() ? text.substring(lead) : text;
			boolean first = true;
			for (String segment : segments(text, locale)) {
				int head = segment.codePointAt(0);
				if (first && clings && !runs.isEmpty() && !endsWithSpace(runs.getLast()) && (LineBreaking.closing(head) || DASHES.indexOf(head) >= 0)) {
					runs.set(runs.size() - 1, runs.getLast() + segment);
				} else {
					runs.add(segment);
				}
				first = false;
			}
			clings = false;
		}
		return runs;
	}

	// A range such as "55 min-3 h" may break after its dash: that is between two time values.
	private static boolean endsWithDash(String text) {
		return !text.isEmpty() && DASHES.indexOf(text.charAt(text.length() - 1)) >= 0;
	}

	private static boolean endsWithSpace(String text) {
		return !text.isEmpty() && Character.isWhitespace(text.charAt(text.length() - 1));
	}

	record Piece(String text, boolean time) {
	}
}
