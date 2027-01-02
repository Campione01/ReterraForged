package raccoonman.reterraforged.client.gui.screen.presetconfig;

import org.jetbrains.annotations.Nullable;

/**
 * Where the parts of the editor stand, in GUI pixels: the tabs on top, the settings on the left, on the right one square map between two
 * rows of controls with a line or two of text below, or two such maps beside each other, and the buttons at the bottom.
 *
 * @param settingsRowWidth how wide a row of the settings is, and {@code settingsBarX} where their scrollbar stands
 * @param sideX the left edge of the controls of the map, which are {@code sideWidth} wide; the map is in the middle of them
 * @param mapX the left edge of the flat map of a pair
 * @param footerY the line above the buttons
 * @param pair the other places of two maps; null for one
 */
record EditorLayout(int screenWidth, int tabX, int tabWidth, int settingsX, int settingsY, int settingsWidth, int settingsHeight, int settingsRowWidth,
	int settingsBarX, int rowPitch, int sideX, int sideWidth, int viewY, int mapX, int mapY, int mapSize, int seedY, int infoY, int infoLines, int footerY,
	int buttonY, boolean compact, @Nullable Pair pair) {
	static final int HEADER_HEIGHT = 24;
	static final int CONTROL_HEIGHT = 20;
	static final int CONTROL_GAP = 4;
	/** From one line of text below the map to the next, for the font of every language. */
	static final int INFO_STEP = 12;
	static final int HEADING_HEIGHT = 14;
	/** Above a heading, besides what is between any two rows. */
	static final int HEADING_GAP = 3;
	private static final int SEED_GAP = 2;
	/** Of a field that shows the sign and all nineteen digits of a seed. */
	private static final int WHOLE_SEED_WIDTH = 128;
	private static final int LEAST_ZOOM_WIDTH = 60;
	private static final int SMALL_BUTTON = 32;
	/** Of the button for flat and 3D, whose labels are 18 wide at most. */
	private static final int LEAST_KIND_WIDTH = 22;
	private static final int MAX_TAB_WIDTH = 84;
	private static final int LEAST_SIDE_WIDTH = 180;
	private static final double MOST_OF_THE_SCREEN = 0.48D;
	/** Of the button that turns the 3D map, less on a small screen and beside Fit Island. */
	private static final int TURN_WIDTH = 28;

	// Two maps. On a smaller screen each would be smaller than the single one, with less room for the settings.
	private static final int LEAST_PAIR_WIDTH = 560;
	private static final int LEAST_PAIR_HEIGHT = 330;
	private static final int PAIR_MARGIN = 8;
	private static final int PAIR_GAP = 6;
	private static final double PAIR_SETTINGS = 0.332D;
	private static final int PAIR_KIND_WIDTH = 44;
	private static final int PAIR_FIT_WIDTH = 66;
	private static final int PAIR_INFO_STEP = 13;

	/**
	 * What two maps beside each other have and one has not. Either has a column of controls of its own, with its map in the middle.
	 *
	 * @param solidX the left edge of the column of the 3D map; that of the flat one begins at {@link EditorLayout#sideX}
	 * @param columnWidth how wide either column is
	 * @param solidMapX the left edge of the 3D map
	 * @param zoomY the row with the two zooms, between the maps and the seed
	 */
	record Pair(int solidX, int columnWidth, int solidMapX, int zoomY) {
	}

	/** Whether a screen of this size has room for two maps. */
	static boolean splits(int width, int height) {
		return width >= LEAST_PAIR_WIDTH && height >= LEAST_PAIR_HEIGHT;
	}

	/** The flat and the 3D map beside each other, on a screen that {@link #splits}. */
	static EditorLayout split(int width, int height) {
		var one = of(width, height);
		int room = width - 3 * PAIR_MARGIN;
		int settings = Math.clamp((int) (room * PAIR_SETTINGS), 196, 260);
		int side = room - settings;
		int column = (side - PAIR_GAP) / 2;
		// Below the maps: the zooms, the seed and two lines of text.
		int mapSize = Math.min(column, one.settingsHeight() - 100);
		int sideX = 2 * PAIR_MARGIN + settings;
		int solidX = width - PAIR_MARGIN - column;
		int inset = (column - mapSize) / 2;
		int zoomY = one.mapY() + mapSize + 4;
		int seedY = zoomY + CONTROL_HEIGHT + 4;
		return new EditorLayout(width, one.tabX(), one.tabWidth(), PAIR_MARGIN, one.settingsY(), settings, one.settingsHeight(), settings - 18, PAIR_MARGIN + settings - 6,
			one.rowPitch(), sideX, side, one.viewY(), sideX + inset, one.mapY(), mapSize, seedY, seedY + CONTROL_HEIGHT + 6, 2, one.footerY(), one.buttonY(), false,
			new Pair(solidX, column, solidX + inset, zoomY));
	}

	static EditorLayout of(int width, int height) {
		int tabs = EditorTab.values().length;
		int tabWidth = Math.min(MAX_TAB_WIDTH, (width - 16) / tabs);
		boolean compact = height < 320 || width < 540;
		int margin = compact ? 8 : 12;
		int footerY = height - (compact ? 26 : 28);
		int top = HEADER_HEIGHT + 3;
		int infoLines = height < 340 ? 1 : 2;
		int infoHeight = infoLines == 1 ? 10 : 22;
		int mapY = top + CONTROL_HEIGHT + 3;
		int belowMap = compact ? 3 : 4;
		int belowSeed = compact ? 2 : 3;
		int room = footerY - (compact ? 1 : 3) - infoHeight - belowSeed - CONTROL_HEIGHT - belowMap - mapY;
		int widest = (int) ((width - 3 * margin) * MOST_OF_THE_SCREEN);
		int sideWidth = Math.max(1, Math.min(Math.max(room, LEAST_SIDE_WIDTH), widest));
		int mapSize = Math.max(1, Math.min(room, sideWidth));
		int settingsWidth = width - 3 * margin - sideWidth;
		int sideX = margin + settingsWidth + margin;
		int seedY = mapY + mapSize + belowMap;
		return new EditorLayout(width, (width - tabWidth * tabs) / 2, tabWidth, margin, top, settingsWidth, footerY - (compact ? 3 : 4) - top,
			settingsWidth - (compact ? 20 : 26), margin + settingsWidth - (compact ? 6 : 10), compact ? 22 : 23, sideX, sideWidth, top,
			sideX + (sideWidth - mapSize) / 2, mapY, mapSize, seedY, seedY + CONTROL_HEIGHT + belowSeed, infoLines, footerY, footerY + (compact ? 3 : 4), compact, null);
	}

	/** From the first line of text below the map to the second. */
	int infoStep() {
		return this.pair == null ? INFO_STEP : PAIR_INFO_STEP;
	}

	/** The height of a landform whose settings are folded. */
	int foldedRowHeight() {
		return this.compact ? 16 : 19;
	}

	/** How far the settings of a landform are set in. */
	int landformIndent() {
		return this.compact ? 10 : 12;
	}

	/** How far the settings are set in below the button that unfolds them and the switch they depend on. */
	int foldIndent() {
		return this.compact ? 8 : 10;
	}

	/** From one of these rows to the next. */
	int foldRowPitch() {
		return this.rowPitch - 1;
	}

	/** A control in a row. */
	record Span(int x, int width) {
		int right() {
			return this.x + this.width;
		}
	}

	/**
	 * The row above the single map: the view, the button that turns a 3D map, the one for flat and 3D, and Fit Island where there is a computed
	 * one.
	 *
	 * @param fitLabel how wide the label of Fit Island is, or 0 where the button is not shown
	 * @param turns whether the map is the 3D one
	 */
	Span[] viewRow(int fitLabel, boolean turns) {
		int fit = fitLabel == 0 ? 0 : Math.max(this.compact ? SMALL_BUTTON : 60, fitLabel + 8);
		int turn = !turns ? 0 : TURN_WIDTH - (this.compact ? 4 : 0) - (fit == 0 ? 0 : 4);
		// What the label takes more on a small screen comes from the button beside it before it comes from the name of the view.
		int solid = !this.compact ? 48 : fitLabel == 0 ? 38 : Math.max(LEAST_KIND_WIDTH, SMALL_BUTTON - (fit - SMALL_BUTTON));
		return fill(this.sideX, this.sideWidth, turn, solid, fit);
	}

	/** Above the flat map of a pair: its view alone. */
	Span flatView() {
		return new Span(this.sideX, this.pair.columnWidth());
	}

	/** Above the 3D map of a pair: its view, the button that turns it, and the one that leads back to one map. */
	Span[] solidRow() {
		return fill(this.pair.solidX(), this.pair.columnWidth(), TURN_WIDTH, PAIR_KIND_WIDTH);
	}

	/** Below the 3D map of a pair, beside the seed, where the spawn is told too. */
	Span pairFit(int fitLabel) {
		return new Span(this.pair.solidX(), Math.max(PAIR_FIT_WIDTH, fitLabel + 8));
	}

	/** The zooms of a pair, that of the flat map first. */
	Span[] zoomRow() {
		return new Span[] { this.flatView(), new Span(this.pair.solidX(), this.pair.columnWidth()) };
	}

	/** A row whose first control takes what the others leave; those of the width 0 are not there. */
	private static Span[] fill(int x, int width, int... others) {
		int taken = 0, count = 1;
		for (int other : others) {
			if (other == 0) continue;
			taken += CONTROL_GAP + other;
			count++;
		}
		var row = new Span[count];
		row[0] = new Span(x, width - taken);
		int next = 1;
		for (int other : others) {
			if (other != 0) row[next] = new Span(row[next++ - 1].right() + CONTROL_GAP, other);
		}
		return row;
	}

	/** The row below the map: the seed, the button that rolls another one, and the zoom, which a pair has in a row of its own. */
	Span[] seedRow() {
		if (this.pair != null) {
			var field = new Span(this.sideX, this.pair.columnWidth() - CONTROL_GAP - CONTROL_HEIGHT);
			return new Span[] { field, new Span(field.right() + CONTROL_GAP, CONTROL_HEIGHT) };
		}
		int both = this.sideWidth - SEED_GAP - CONTROL_HEIGHT - CONTROL_GAP;
		int half = both / 2 + (this.compact ? 1 : -2);
		var seed = new Span(this.sideX, this.compact ? half : Math.max(half, Math.min(WHOLE_SEED_WIDTH, both - LEAST_ZOOM_WIDTH)));
		var roll = new Span(seed.right() + SEED_GAP, CONTROL_HEIGHT);
		var zoom = new Span(roll.right() + CONTROL_GAP, both - seed.width());
		return new Span[] { seed, roll, zoom };
	}

	/**
	 * The buttons at the bottom, in the middle of the screen: Cancel and Done, with that of the computation before them where there is one.
	 *
	 * @param computeLabel how wide the widest label of the computation's button is, or 0 without it
	 */
	Span[] buttonRow(int computeLabel) {
		if (computeLabel == 0) return row(this.compact ? 92 : 110, 8, 2, 0);
		return row(this.compact ? 84 : 96, 6, 2, Math.max(this.compact ? 112 : 100, computeLabel + 8));
	}

	private Span[] row(int width, int gap, int count, int first) {
		int total = count * width + (count - 1) * gap + (first == 0 ? 0 : first + gap);
		int x = Math.max(0, (this.screenWidth - total) / 2);
		var spans = new Span[first == 0 ? count : count + 1];
		int next = 0;
		if (first != 0) {
			spans[next++] = new Span(x, first);
			x += first + gap;
		}
		for (int i = 0; i < count; i++) {
			spans[next++] = new Span(x, width);
			x += width + gap;
		}
		return spans;
	}
}
