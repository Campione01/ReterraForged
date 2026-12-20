package raccoonman.reterraforged.client.gui.screen.hydrology;

/**
 * Where everything on the hydrology screen goes, from the screen's size alone: nothing moves when data arrives. A wide screen puts
 * the square map with its legend on the left and the status, the tab row and the tab panel on the right; a narrower one keeps both
 * columns with tighter margins and a one-row legend; the narrowest stacks everything in one column and gives the map a tab of its own.
 * The reference screen is 3840 x 2400 at GUI scale 5: 768 x 480, or 640 x 400 with the Unicode font, which Minecraft rounds up to
 * scale 6.
 */
record HydrologyLayout(Mode mode, int width, int height, Rect content, Rect map, Rect legend, Rect aside, Rect status, Rect pause, Rect tabs,
	Rect panel, Rect body, Footer footer) {
	static final int ROW = 20;
	/** Text lines in the narrow modes; a wide screen spaces them a pixel more. */
	static final int LINE = 11;
	static final int WIDE_LINE = 12;
	/** The narrow modes' map never gets smaller than this beside the column; below it the screen stacks. */
	static final int MIN_COMPACT_MAP = 140;
	/** The stacked map tab keeps this much beside the map for its legend, the landmass and two buttons. */
	static final int MIN_ASIDE = 150;
	/** The stacked map grows with the screen up to this side. */
	static final int MAX_STACKED_MAP = 200;

	enum Mode {
		/** Two columns with roomy margins: 600 wide and 260 tall or more. */
		WIDE,
		/** Two columns with tight margins and a one-row legend. */
		COMPACT,
		/** One column of four tabs, the map the first of them. */
		STACKED
	}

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

	/**
	 * The footer's buttons: Done alone in the middle, or Export and Done centred together. Both places are known from the size, so the
	 * screen picks one from the player's permission and nothing moves when the first page arrives.
	 */
	record Footer(Rect export, Rect donePaired, Rect doneAlone) {
		Rect done(boolean paired) {
			return paired ? this.donePaired : this.doneAlone;
		}
	}

	/** The map shares the screen with the column; when stacked it has a tab of its own and shows only there. */
	boolean mapBesideColumn() {
		return this.mode != Mode.STACKED;
	}

	boolean stacked() {
		return this.mode == Mode.STACKED;
	}

	/** The spacing of text lines in this mode. */
	int line() {
		return this.mode == Mode.WIDE ? WIDE_LINE : LINE;
	}

	int titleX() {
		return this.content.x();
	}

	int titleY() {
		return this.mode == Mode.WIDE ? 10 : 7;
	}

	/** The outcome strip sits in the header, right-aligned to the content. */
	int feedbackY() {
		return this.mode == Mode.WIDE ? 6 : 3;
	}

	int feedbackHeight() {
		return this.mode == Mode.WIDE ? 17 : 16;
	}

	/** How far the tab panel's content sits in from its edge, sideways. */
	int panelPadding() {
		return this.mode == Mode.WIDE ? 8 : 4;
	}

	static Mode mode(int width, int height) {
		if (width >= 600 && height >= 260) {
			return Mode.WIDE;
		}
		if (width >= 400 && height >= 210 && compactMapSide(narrowContent(width, height)) >= MIN_COMPACT_MAP) {
			return Mode.COMPACT;
		}
		return Mode.STACKED;
	}

	static HydrologyLayout of(int width, int height) {
		return switch (mode(width, height)) {
			case WIDE -> wide(width, height);
			case COMPACT -> compact(width, height);
			case STACKED -> stacked(width, height);
		};
	}

	private static Rect narrowContent(int width, int height) {
		return new Rect(6, 22, width - 12, height - 52);
	}

	private static int compactMapSide(Rect content) {
		return Math.min(content.height() - 20, content.width() - 6 - 236);
	}

	// 768 x 480: the map 380 square at (14, 28) with the legend under it, the column at x 406, Done at y 453.
	private static HydrologyLayout wide(int width, int height) {
		Rect content = new Rect(14, 28, width - 28, height - 64);
		int side = Math.min(content.height() - 6 - 30, Math.min(content.width() - 12 - 320, (content.width() - 12) * 21 / 40));
		Rect map = new Rect(content.x(), content.y(), side, side);
		// The legend closes the column at the panel's bottom edge when the width, not the height, sets the map.
		Rect legend = new Rect(content.x(), map.bottom() + 6, side, Math.max(30, content.bottom() - map.bottom() - 6));
		int columnX = map.right() + 12;
		int columnWidth = content.right() - columnX;
		Rect pause = new Rect(content.right() - 72, content.y(), 72, ROW);
		Rect status = new Rect(columnX, content.y(), pause.x() - 6 - columnX, ROW);
		Rect tabs = new Rect(columnX, status.bottom() + 6, columnWidth, 22);
		Rect panel = new Rect(columnX, tabs.bottom(), columnWidth, content.bottom() - tabs.bottom());
		Rect body = new Rect(panel.x() + 8, panel.y() + 6, panel.width() - 16, panel.height() - 12);
		return new HydrologyLayout(Mode.WIDE, width, height, content, map, legend, Rect.EMPTY, status, pause, tabs, panel, body,
			footer(width, height - 27, 88, 120, 6));
	}

	// 427 x 240: the map 168 square with a one-row legend, the column at x 180, Done at y 216.
	private static HydrologyLayout compact(int width, int height) {
		Rect content = narrowContent(width, height);
		int side = compactMapSide(content);
		Rect map = new Rect(content.x(), content.y(), side, side);
		Rect legend = new Rect(content.x(), map.bottom() + 4, side, content.bottom() - map.bottom() - 4);
		int columnX = map.right() + 6;
		Rect pause = new Rect(content.right() - 58, content.y(), 58, ROW);
		Rect status = new Rect(columnX, content.y(), pause.x() - 4 - columnX, ROW);
		Rect tabs = new Rect(columnX, status.bottom() + 4, content.right() - columnX, ROW);
		Rect panel = new Rect(columnX, tabs.bottom(), tabs.width(), content.bottom() - tabs.bottom());
		Rect body = inset(panel, 4);
		return new HydrologyLayout(Mode.COMPACT, width, height, content, map, legend, Rect.EMPTY, status, pause, tabs, panel, body,
			footer(width, height - 24, 76, 100, 4));
	}

	// 360 x 240: one column; the map tab holds a 134 square map with the legend, the landmass and its buttons beside it.
	private static HydrologyLayout stacked(int width, int height) {
		Rect content = narrowContent(width, height);
		Rect pause = new Rect(content.right() - 60, content.y(), 60, ROW);
		Rect status = new Rect(content.x(), content.y(), pause.x() - 4 - content.x(), ROW);
		Rect tabs = new Rect(content.x(), status.bottom() + 4, content.width(), ROW);
		Rect panel = new Rect(content.x(), tabs.bottom(), content.width(), content.bottom() - tabs.bottom());
		Rect body = inset(panel, 4);
		int side = Math.max(0, Math.min(MAX_STACKED_MAP, Math.min(body.height() - 2, body.width() - 10 - MIN_ASIDE)));
		// The map's frame takes the pixel around it, so the map sits a pixel inside the body.
		Rect map = new Rect(body.x() + 1, body.y() + 1, side, side);
		int asideX = map.right() + 1 + 8;
		Rect aside = new Rect(asideX, body.y(), body.right() - asideX, body.height());
		Rect legend = new Rect(aside.x(), aside.y(), aside.width(), Math.max(0, aside.height() - 70));
		return new HydrologyLayout(Mode.STACKED, width, height, content, map, legend, aside, status, pause, tabs, panel, body,
			footer(width, height - 24, 80, 100, 6));
	}

	private static Rect inset(Rect panel, int padding) {
		return new Rect(panel.x() + padding, panel.y() + padding, panel.width() - 2 * padding, panel.height() - 2 * padding);
	}

	private static Footer footer(int width, int y, int exportWidth, int doneWidth, int gap) {
		int left = (width - exportWidth - gap - doneWidth) / 2;
		return new Footer(new Rect(left, y, exportWidth, ROW), new Rect(left + exportWidth + gap, y, doneWidth, ROW),
			new Rect((width - doneWidth) / 2, y, doneWidth, ROW));
	}
}
