package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.IntUnaryOperator;

/**
 * The narrowest wrap width that keeps a message on as few lines as the widest allowed width, so its lines come out about equally
 * long and the last one never holds a single word.
 */
public final class BalancedWrap {
	private BalancedWrap() {
	}

	/** {@code lineCount}: the number of lines the message wraps into at a given width; it never grows with the width. */
	public static int width(int maxWidth, IntUnaryOperator lineCount) {
		int lines = lineCount.applyAsInt(maxWidth);
		if (lines <= 1) {
			return maxWidth;
		}
		int narrow = 1;
		int wide = maxWidth;
		while (narrow < wide) {
			int middle = (narrow + wide) >>> 1;
			if (lineCount.applyAsInt(middle) <= lines) {
				wide = middle;
			} else {
				narrow = middle + 1;
			}
		}
		return wide;
	}
}
