package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.client.gui.GuiGraphics;

/**
 * The thin line inside the upper edge of a preview whose next picture is still being made, while the last one stays. Pictures that come at
 * once go without it.
 */
final class PreviewBusyLine {
	private static final long PATIENCE_MILLIS = 250L;
	/** For one pass from left to right. */
	private static final long PASS_MILLIS = 1600L;
	private static final double SHARE = 0.3D;
	private static final int HEIGHT = 2;
	private static final int GROUND = 0x8C000000;
	private static final int UPPER = 0xFF7AC3F5;
	private static final int LOWER = 0xFF4094DC;

	private boolean busy;
	private long since;

	/** What of the line is lit, in pixels from its left end. */
	record Lit(int from, int to) {
	}

	/** @param millis since the line was first shown */
	static Lit lit(long millis, int width) {
		int length = (int) Math.round(width * SHARE);
		int from = (int) Math.round((millis % PASS_MILLIS) / (double) PASS_MILLIS * (width + length)) - length;
		return new Lit(Math.max(0, from), Math.min(width, from + length));
	}

	/** Once a frame, over the picture at this place. */
	void draw(GuiGraphics graphics, boolean busy, int x, int y, int size, long now) {
		if (busy && !this.busy) this.since = now;
		this.busy = busy;
		long shown = now - this.since - PATIENCE_MILLIS;
		if (!busy || shown < 0) return;
		int left = x + 1, top = y + 1, width = size - 2;
		var lit = lit(shown, width);
		graphics.fill(left, top, left + width, top + HEIGHT, GROUND);
		graphics.fill(left + lit.from(), top, left + lit.to(), top + 1, UPPER);
		graphics.fill(left + lit.from(), top + 1, left + lit.to(), top + HEIGHT, LOWER);
	}
}
