package raccoonman.reterraforged.client.gui.screen.presetconfig;

/**
 * Where the parts of the editor stand, in GUI pixels: the tabs on top, the settings on the left, on the right one square map between two
 * rows of controls with a line or two of text below, and the buttons at the bottom.
 *
 * @param settingsRowWidth how wide a row of the settings is, and {@code settingsBarX} where their scrollbar stands
 * @param sideX the left edge of the controls of the map, which are {@code sideWidth} wide; the map is in the middle of them
 * @param footerY the line above the buttons
 */
record EditorLayout(int screenWidth, int tabX, int tabWidth, int settingsX, int settingsY, int settingsWidth, int settingsHeight, int settingsRowWidth,
	int settingsBarX, int rowPitch, int sideX, int sideWidth, int viewY, int mapX, int mapY, int mapSize, int seedY, int infoY, int infoLines, int footerY,
	int buttonY, boolean compact) {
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
			sideX + (sideWidth - mapSize) / 2, mapY, mapSize, seedY, seedY + CONTROL_HEIGHT + belowSeed, infoLines, footerY, footerY + (compact ? 3 : 4), compact);
	}

	/** The height of a landform whose settings are folded. */
	int foldedRowHeight() {
		return this.compact ? 16 : 19;
	}

	/** How far the settings of a landform are set in. */
	int landformIndent() {
		return this.compact ? 10 : 12;
	}

	/** A control in a row. */
	record Span(int x, int width) {
		int right() {
			return this.x + this.width;
		}
	}

	/**
	 * The row above the map: the view, the button for flat and 3D, and Fit Island where there is a computed one.
	 *
	 * @param fitLabel how wide the label of Fit Island is, or 0 where the button is not shown
	 */
	Span[] viewRow(int fitLabel) {
		int fit = fitLabel == 0 ? 0 : Math.max(this.compact ? SMALL_BUTTON : 60, fitLabel + 8);
		// What the label takes more on a small screen comes from the button beside it before it comes from the name of the view.
		int solid = !this.compact ? 48 : fitLabel == 0 ? 38 : Math.max(LEAST_KIND_WIDTH, SMALL_BUTTON - (fit - SMALL_BUTTON));
		int view = this.sideWidth - CONTROL_GAP - solid - (fit == 0 ? 0 : CONTROL_GAP + fit);
		var first = new Span(this.sideX, view);
		var second = new Span(first.right() + CONTROL_GAP, solid);
		return fit == 0 ? new Span[] { first, second } : new Span[] { first, second, new Span(second.right() + CONTROL_GAP, fit) };
	}

	/** The row below the map: the seed, the button that rolls another one, and the zoom. */
	Span[] seedRow() {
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
