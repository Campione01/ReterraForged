package raccoonman.reterraforged.client.gui.fluvialui;

import java.util.function.ToIntFunction;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

/** A state chip: ink edge, the state's dark ground, its accent bar, its 8x8 icon and a short label. */
public final class FluvialStatusBadge {
	public static final int HEIGHT = 16;
	private static final int TEXT_X = 17;
	private static final int RIGHT_PAD = 5;

	private FluvialStatusBadge() {
	}

	/** The chip's width for this label, no wider than maxWidth. */
	public static int width(ToIntFunction<String> width, String label, int maxWidth) {
		return Math.min(maxWidth, TEXT_X + width.applyAsInt(FluvialText.fit(width, label, Math.max(0, maxWidth - TEXT_X - RIGHT_PAD))) + RIGHT_PAD);
	}

	/** Draws the chip at (x, y), no wider than maxWidth, the label cut to fit; returns whether the label was cut. */
	public static boolean draw(FluvialCanvas canvas, int x, int y, int maxWidth, StatusTone tone, String label, long nowMillis) {
		String text = FluvialText.fit(canvas::width, label, Math.max(0, maxWidth - TEXT_X - RIGHT_PAD));
		int width = Math.min(maxWidth, TEXT_X + canvas.width(text) + RIGHT_PAD);
		canvas.fill(x, y, x + width, y + HEIGHT, FluvialUiPalette.EDGE_OUTER);
		canvas.fill(x + 1, y + 1, x + width - 1, y + HEIGHT - 1, tone.badgeBackground);
		canvas.fill(x + 1, y + 1, x + 3, y + HEIGHT - 1, tone.accent);
		FluvialUiSprites.drawIcon(canvas, tone, x + 6, y + (HEIGHT - FluvialUiSprites.ICON) / 2, nowMillis);
		if (!text.isEmpty()) canvas.text(text, x + TEXT_X, y + (HEIGHT - 8) / 2, tone.badgeText);
		return !text.equals(label);
	}
}
