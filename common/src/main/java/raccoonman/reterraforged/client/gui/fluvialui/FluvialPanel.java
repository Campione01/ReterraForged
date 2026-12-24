package raccoonman.reterraforged.client.gui.fluvialui;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

/** The panel over a preview, the recessed wells inside it, and the one- or two-line strips of notices. */
public final class FluvialPanel {
	/** Where a strip's text starts, after its accent bar and icon, and how far its first line is below the strip's top. */
	public static final int STRIP_TEXT_X = 16;
	public static final int STRIP_TEXT_TOP = 4;
	/** A strip is 15 px for one line and 11 more for each further line. */
	public static final int STRIP_LINE = 11;

	private FluvialPanel() {
	}

	/**
	 * The panel: the water-slate scrim over a picture, or the solid base with its survey grid where there is none, then the framed
	 * edge; a state that needs attention ({@link StatusTone#frameTint}) colours the frame's inner edge.
	 */
	public static void drawOverlay(FluvialCanvas canvas, int x, int y, int width, int height, boolean hasUnderlay, @Nullable StatusTone tone) {
		if (hasUnderlay) {
			canvas.fill(x, y, x + width, y + height, FluvialUiPalette.PANEL_SCRIM);
		} else {
			drawEmpty(canvas, x, y, width, height);
		}
		canvas.sprite(FluvialUiSprites.PANEL_FRAME, x, y, width, height);
		if (tone != null && tone.frameTint != 0) {
			outline(canvas, x + 1, y + 1, width - 2, height - 2, tone.frameTint);
		}
	}

	/** Ground no picture covers yet: the solid base and a grid line every 16 px. */
	public static void drawEmpty(FluvialCanvas canvas, int x, int y, int width, int height) {
		canvas.fill(x, y, x + width, y + height, FluvialUiPalette.PANEL_SOLID);
		for (int gx = FluvialUiPalette.GRID_STEP; gx < width; gx += FluvialUiPalette.GRID_STEP) {
			canvas.fill(x + gx, y, x + gx + 1, y + height, FluvialUiPalette.PANEL_GRID);
		}
		for (int gy = FluvialUiPalette.GRID_STEP; gy < height; gy += FluvialUiPalette.GRID_STEP) {
			canvas.fill(x, y + gy, x + width, y + gy + 1, FluvialUiPalette.PANEL_GRID);
		}
	}

	/** A recessed box: ink edge, shaded top and left, lit bottom and right lip, dark floor. */
	public static void drawWell(FluvialCanvas canvas, int x, int y, int width, int height) {
		canvas.fill(x, y, x + width, y + height, FluvialUiPalette.EDGE_OUTER);
		canvas.fill(x + 1, y + 1, x + width - 1, y + height - 1, FluvialUiPalette.WELL_BG);
		canvas.fill(x + 1, y + 1, x + width - 1, y + 2, FluvialUiPalette.BEVEL_SHADOW);
		canvas.fill(x + 1, y + 1, x + 2, y + height - 1, FluvialUiPalette.BEVEL_SHADOW);
		canvas.fill(x + 1, y + height - 2, x + width - 1, y + height - 1, FluvialUiPalette.WELL_LIP);
		canvas.fill(x + width - 2, y + 2, x + width - 1, y + height - 1, FluvialUiPalette.WELL_LIP);
	}

	/**
	 * A raised deep-slate chassis: an ink edge with clipped corners, a lit top and left, a shaded bottom and right, and a solid
	 * floor, so nothing behind it shows through what is written on it. Its edge takes two pixels on each side.
	 */
	public static void drawChassis(FluvialCanvas canvas, int x, int y, int width, int height) {
		canvas.fill(x + 1, y, x + width - 1, y + height, FluvialUiPalette.EDGE_OUTER);
		canvas.fill(x, y + 1, x + 1, y + height - 1, FluvialUiPalette.EDGE_OUTER);
		canvas.fill(x + width - 1, y + 1, x + width, y + height - 1, FluvialUiPalette.EDGE_OUTER);
		canvas.fill(x + 1, y + 1, x + width - 1, y + height - 1, FluvialUiPalette.PANEL_SOLID);
		canvas.fill(x + 1, y + 1, x + width - 1, y + 2, FluvialUiPalette.BEVEL_LIGHT);
		canvas.fill(x + 1, y + 2, x + 2, y + height - 1, FluvialUiPalette.BEVEL_LIGHT);
		canvas.fill(x + 2, y + height - 2, x + width - 1, y + height - 1, FluvialUiPalette.BEVEL_SHADOW);
		canvas.fill(x + width - 2, y + 2, x + width - 1, y + height - 2, FluvialUiPalette.BEVEL_SHADOW);
	}

	/** A strip's height for this many lines of text. */
	public static int stripHeight(int lines) {
		return 2 * STRIP_TEXT_TOP + Math.max(1, lines) * STRIP_LINE - 4;
	}

	/**
	 * A strip's box: ink edge, the state's dark ground, its 2 px accent bar and its icon beside the first line. The caller writes the
	 * text from {@link #STRIP_TEXT_X} and {@link #STRIP_TEXT_TOP} in {@link StatusTone#badgeText}.
	 */
	public static void drawStrip(FluvialCanvas canvas, int x, int y, int width, int height, StatusTone tone, long nowMillis) {
		canvas.fill(x, y, x + width, y + height, FluvialUiPalette.EDGE_OUTER);
		canvas.fill(x + 1, y + 1, x + width - 1, y + height - 1, tone.badgeBackground);
		canvas.fill(x + 1, y + 1, x + 3, y + height - 1, tone.accent);
		FluvialUiSprites.drawIcon(canvas, tone, x + 5, y + (stripHeight(1) - FluvialUiSprites.ICON) / 2, nowMillis);
	}

	public static void outline(FluvialCanvas canvas, int x, int y, int width, int height, int color) {
		canvas.fill(x, y, x + width, y + 1, color);
		canvas.fill(x, y + height - 1, x + width, y + height, color);
		canvas.fill(x, y + 1, x + 1, y + height - 1, color);
		canvas.fill(x + width - 1, y + 1, x + width, y + height - 1, color);
	}
}
