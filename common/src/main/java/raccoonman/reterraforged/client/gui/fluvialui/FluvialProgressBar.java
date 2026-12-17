package raccoonman.reterraforged.client.gui.fluvialui;

import net.minecraft.util.Mth;

/**
 * The water gauge: a recessed channel that fills with banded water up to a 2 px meniscus, brass marks on its lower lip for the
 * stages. The water drifts one pixel every {@link #FLOW_MILLIS} by the wall clock, whatever the frame rate; cancelling stands still.
 */
public final class FluvialProgressBar {
	public static final long FLOW_MILLIS = 140L;
	public static final long EASE_MILLIS = 160L;
	public static final int MIN_WIDTH = 56;
	public static final int MAX_WIDTH = 280;
	private static final int PATTERN = 8;

	private FluvialProgressBar() {
	}

	public enum Size {
		STANDARD(12, 8, 3, 2),
		COMPACT(10, 6, 2, 2),
		/** A row's inline gauge: an outer edge round three rows of water, no bevel and no marks. */
		MINI(5, 3, 0, 1);

		public final int height;
		public final int water;
		final int tick;
		/** The frame on each side of the channel. */
		public final int inset;

		Size(int height, int water, int tick, int inset) {
			this.height = height;
			this.water = water;
			this.tick = tick;
			this.inset = inset;
		}

		/** The channel's width inside a gauge this wide. */
		public int inner(int width) {
			return Math.max(0, width - 2 * this.inset);
		}
	}

	/** The water's colours: foam, surface, upper, main and deep. */
	public enum Mode {
		WATER(0xFFC4F3FF, 0xFF7DD8F0, 0xFF42B4D6, 0xFF247D9E, 0xFF16536E),
		PUBLISHING(0xFFDDFBF0, 0xFFA8F5DC, 0xFF52CCA8, 0xFF2A8C72, 0xFF1B5E4D),
		CANCELLING(0xFFE9CF8E, 0xFFD4AE60, 0xFF9A743B, 0xFF6E5025, 0xFF4D3719);

		public final int foam;
		public final int surface;
		final int upper;
		final int main;
		final int deep;

		Mode(int foam, int surface, int upper, int main, int deep) {
			this.foam = foam;
			this.surface = surface;
			this.upper = upper;
			this.main = main;
			this.deep = deep;
		}

		// The colour of the texture's row: 0 surface, 1-2 upper, 3-5 main, 6-7 deep.
		int row(int row) {
			return row == 0 ? this.surface : row <= 2 ? this.upper : row <= 5 ? this.main : this.deep;
		}
	}

	/** The margin on each side of the gauge in a panel this wide. */
	public static int pad(int panelWidth) {
		return panelWidth >= 220 ? 12 : panelWidth >= 116 ? 10 : 6;
	}

	/** The gauge's width in a panel this wide: the panel less its margins, kept between 56 and 280. */
	public static int width(int panelWidth) {
		return Mth.clamp(panelWidth - pad(panelWidth) * 2, MIN_WIDTH, MAX_WIDTH);
	}

	/** Pixels of water in the channel inside a gauge this wide: any progress shows at least the meniscus. */
	public static int filled(int width, double progress) {
		return filled(width, Size.STANDARD, progress);
	}

	/** {@link #filled(int, double)} for a gauge of this size, whose frame may be thinner. */
	public static int filled(int width, Size size, double progress) {
		int inner = size.inner(width);
		if (!(progress > 0.0D)) return 0;
		return Mth.clamp((int) Math.floor(inner * Math.min(1.0D, progress)), Math.min(2, inner), inner);
	}

	/** Whether the water moves: not while cancelling, nor once the channel is full. */
	public static boolean flows(Mode mode, int filled, int width) {
		return flowsIn(mode, filled, Size.STANDARD.inner(width));
	}

	/** How far the water has drifted at this time, 0 to 7 px. */
	public static int drift(Mode mode, int filled, int width, long nowMillis) {
		return driftIn(mode, filled, Size.STANDARD.inner(width), nowMillis);
	}

	private static boolean flowsIn(Mode mode, int filled, int inner) {
		return mode != Mode.CANCELLING && filled < inner;
	}

	private static int driftIn(Mode mode, int filled, int inner, long nowMillis) {
		return flowsIn(mode, filled, inner) ? (int) Math.floorMod(nowMillis / FLOW_MILLIS, (long) PATTERN) : 0;
	}

	/**
	 * Draws the gauge at (x, y), {@code width} wide, with {@code filled} pixels of water and a mark at each fraction of
	 * {@code marks}; the first {@code passed} marks are bright.
	 */
	public static void draw(FluvialCanvas canvas, int x, int y, int width, Size size, Mode mode, int filled, double[] marks, int passed, long nowMillis) {
		int height = size.height;
		canvas.fill(x, y, x + width, y + height, FluvialUiPalette.EDGE_OUTER);
		if (size.inset > 1) {
			canvas.fill(x + 1, y + 1, x + width - 1, y + 2, FluvialUiPalette.BEVEL_SHADOW);
			canvas.fill(x + 1, y + 1, x + 2, y + height - 1, FluvialUiPalette.BEVEL_SHADOW);
			canvas.fill(x + 1, y + height - 2, x + width - 1, y + height - 1, FluvialUiPalette.WELL_LIP);
			canvas.fill(x + width - 2, y + 2, x + width - 1, y + height - 1, FluvialUiPalette.WELL_LIP);
		}
		int left = x + size.inset;
		int top = y + size.inset;
		int inner = size.inner(width);
		canvas.fill(left, top, left + inner, top + size.water, FluvialUiPalette.WELL_BG);
		int water = Math.min(filled, inner);
		if (water > 0) {
			int drift = driftIn(mode, water, inner, nowMillis);
			if (mode == Mode.WATER) {
				drawTexture(canvas, left, top, water, size, drift);
			} else {
				drawBands(canvas, left, top, water, size, mode, drift);
			}
			if (water >= 2) {
				canvas.fill(left + water - 2, top, left + water - 1, top + size.water, mode.surface);
			}
			canvas.fill(left + water - 1, top, left + water, top + size.water, mode.foam);
		}
		for (int i = 0; i < marks.length; i++) {
			int mx = left + (int) Math.round(inner * marks[i]);
			canvas.fill(mx, y + height - 1 - size.tick, mx + 1, y + height - 1, i < passed ? FluvialUiPalette.BRASS_PASSED : FluvialUiPalette.BRASS_DIM);
		}
	}

	// The compact gauge keeps the texture's rows 0-4 and 6, the mini gauge its surface, main and deep rows.
	private static int[][] rows(Size size) {
		return switch (size) {
			case STANDARD -> new int[][] {{0, 8}};
			case COMPACT -> new int[][] {{0, 5}, {6, 1}};
			case MINI -> new int[][] {{0, 1}, {3, 1}, {6, 1}};
		};
	}

	private static void drawTexture(FluvialCanvas canvas, int left, int top, int water, Size size, int drift) {
		int rowY = top;
		for (int[] rows : rows(size)) {
			for (int i = 0; i < water;) {
				int u = Math.floorMod(i - drift, FluvialUiSprites.WATER_WIDTH);
				int run = Math.min(FluvialUiSprites.WATER_WIDTH - u, water - i);
				canvas.spriteRegion(FluvialUiSprites.WATER_FILL, FluvialUiSprites.WATER_WIDTH, FluvialUiSprites.WATER_HEIGHT, u, rows[0], left + i, rowY, run, rows[1]);
				i += run;
			}
			rowY += rows[1];
		}
	}

	// The same bands in the mode's colours: foam on the surface at 1, 2 and 5 of every 8 px, a glint in the upper water at 3.
	private static void drawBands(FluvialCanvas canvas, int left, int top, int water, Size size, Mode mode, int drift) {
		int rowY = top;
		for (int[] rows : rows(size)) {
			for (int row = rows[0]; row < rows[0] + rows[1]; row++, rowY++) {
				canvas.fill(left, rowY, left + water, rowY + 1, mode.row(row));
				if (row != 0 && row != 2) continue;
				for (int i = 0; i < water; i++) {
					int phase = Math.floorMod(i - drift, PATTERN);
					if (row == 0 && (phase == 1 || phase == 2 || phase == 5)) canvas.fill(left + i, rowY, left + i + 1, rowY + 1, mode.foam);
					if (row == 2 && phase == 3) canvas.fill(left + i, rowY, left + i + 1, rowY + 1, mode.surface);
				}
			}
		}
	}

	/** Eases the water up to a new level over {@link #EASE_MILLIS}, in whole pixels; a lower level (a new run) shows at once. */
	public static final class Smooth {
		private int from;
		private int to;
		private long since = Long.MIN_VALUE;

		public int at(int target, long nowMillis) {
			if (this.since == Long.MIN_VALUE || target < this.to) {
				this.from = target;
				this.to = target;
				this.since = nowMillis;
				return target;
			}
			if (target != this.to) {
				this.from = this.current(nowMillis);
				this.to = target;
				this.since = nowMillis;
			}
			return this.current(nowMillis);
		}

		private int current(long nowMillis) {
			long elapsed = nowMillis - this.since;
			if (elapsed >= EASE_MILLIS) return this.to;
			return this.from + (int) ((this.to - this.from) * Math.max(0L, elapsed) / EASE_MILLIS);
		}
	}
}
