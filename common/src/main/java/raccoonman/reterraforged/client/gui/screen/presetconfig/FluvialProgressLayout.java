package raccoonman.reterraforged.client.gui.screen.presetconfig;

/** Vertical layout of the progress mask after the font has wrapped its text. */
record FluvialProgressLayout(float titleY, float barY, float detailsY, float textScale,
	boolean showIsland, boolean showTime) {
	static final int LINE = 10;
	static final int BAR = 6;
	private static final int GAP = 4;
	private static final int INSET = 4;

	static FluvialProgressLayout fit(int height, int title, int stage, int island, int time) {
		int space = Math.max(1, height - 2 * INSET - BAR - 2 * GAP);
		int required = title + stage;
		boolean showIsland = (required + island) * LINE <= space;
		boolean showTime = showIsland && (required + island + time) * LINE <= space;
		int lines = required + (showIsland ? island : 0) + (showTime ? time : 0);
		float scale = lines == 0 ? 1.0F : Math.min(1.0F, (float) space / (lines * LINE));
		float total = lines * LINE * scale + BAR + 2 * GAP;
		float top = (height - total) / 2.0F;
		float bar = top + title * LINE * scale + GAP;
		return new FluvialProgressLayout(top, bar, bar + BAR + GAP, scale, showIsland, showTime);
	}
}
