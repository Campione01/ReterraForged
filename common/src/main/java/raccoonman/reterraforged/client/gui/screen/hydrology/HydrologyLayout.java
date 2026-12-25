package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.function.IntUnaryOperator;

/**
 * Where everything on the hydrology screen goes, from the screen's size alone: nothing moves when data arrives. The map is a square on
 * the left with its legend beneath; the right column holds the status, the tab row and the current tab's body. The reference
 * screen is 3840 x 2400 with GUI scale 5 and the Unicode font, which Minecraft rounds up to scale 6: a 640 x 400 screen.
 */
record HydrologyLayout(int width, int height, Rect content, Rect map, Rect legend, Rect status, boolean counters, Rect tabs, Rect body, Rect done) {
	static final int HEADER = 33;
	static final int FOOTER = 33;
	static final int ROW = 20;
	static final int LINE = 11;
	// The status word with the pause button, two rows of counters and the line for the last answer.
	static final int STATUS_HEIGHT = ROW + 3 * LINE + 4;
	// On a short screen the counters give way to the tabs' bodies; the tab titles still count landmasses and requests.
	static final int COMPACT_STATUS_HEIGHT = ROW + LINE + 4;
	static final int COMPACT_BELOW = 260;
	/** The right column never gets narrower than this; the map gives way first. */
	static final int MIN_COLUMN = 200;
	/** Below this side the map is left out and the right column takes the whole width. */
	static final int MIN_MAP = 96;
	static final int GAP_BELOW_MAP = 4;

	record Rect(int x, int y, int width, int height) {
		static final Rect EMPTY = new Rect(0, 0, 0, 0);

		int right() {
			return this.x + this.width;
		}

		int bottom() {
			return this.y + this.height;
		}

		boolean contains(double px, double py) {
			return px >= this.x && py >= this.y && px < this.right() && py < this.bottom();
		}
	}

	boolean mapShown() {
		return this.map.width() > 0;
	}

	/**
	 * @param legendRows how many rows the legend needs at a width
	 */
	static HydrologyLayout of(int width, int height, IntUnaryOperator legendRows) {
		int margin = width >= 600 ? 10 : 6;
		int gap = width >= 600 ? 8 : 5;
		Rect content = new Rect(margin, HEADER + 4, width - 2 * margin, height - HEADER - FOOTER - 8);
		int byWidth = Math.min(content.width() - gap - MIN_COLUMN, (content.width() - gap) * 11 / 20);
		int mapSide = 0;
		int legendHeight = 0;
		// A narrower map wraps the legend onto more rows, which narrows the map again; a few passes settle it.
		for (int rows = 1; rows <= 8; rows++) {
			legendHeight = rows * LINE;
			mapSide = Math.max(0, Math.min(content.height() - legendHeight - GAP_BELOW_MAP, byWidth));
			if (legendRows.applyAsInt(mapSide) <= rows) {
				break;
			}
		}
		if (mapSide < MIN_MAP) {
			mapSide = 0;
		}
		Rect map = mapSide > 0 ? new Rect(content.x(), content.y(), mapSide, mapSide) : Rect.EMPTY;
		Rect legend = mapSide > 0 ? new Rect(content.x(), map.bottom() + GAP_BELOW_MAP, mapSide, legendHeight) : Rect.EMPTY;
		int columnX = mapSide > 0 ? map.right() + gap : content.x();
		int columnWidth = content.right() - columnX;
		boolean counters = content.height() >= COMPACT_BELOW;
		Rect status = new Rect(columnX, content.y(), columnWidth, counters ? STATUS_HEIGHT : COMPACT_STATUS_HEIGHT);
		Rect tabs = new Rect(columnX, status.bottom() + 2, columnWidth, ROW + 4);
		Rect body = new Rect(columnX, tabs.bottom() + 4, columnWidth, content.bottom() - tabs.bottom() - 4);
		Rect done = new Rect(width / 2 - 100, height - FOOTER + (FOOTER - ROW) / 2, 200, ROW);
		return new HydrologyLayout(width, height, content, map, legend, status, counters, tabs, body, done);
	}
}
