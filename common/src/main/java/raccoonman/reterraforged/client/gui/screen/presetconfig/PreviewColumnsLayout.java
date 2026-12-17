package raccoonman.reterraforged.client.gui.screen.presetconfig;

record PreviewColumnsLayout(Column left, Column right, int size, int settingsX, int settingsWidth) {
	static final int CONTROL_HEIGHT = 20;
	static final int CONTROL_STEP = 24;
	static final int LEGEND_HEIGHT = 40;
	/** The narrowest preview whose column still has room for the 3D zoom and Fit island side by side. */
	static final int PAIRED_MIN_SIZE = 160;
	static final int PAIR_GAP = 4;
	private static final int EDGE_MARGIN = 4;
	private static final int FOOTER_HEIGHT = 25;

	/**
	 * REALISTIC adds Fit island to the 3D column. Beside the 3D zoom, where the column is wide enough for both, it keeps the two
	 * previews level; on a smaller screen it takes a row of its own and the 3D preview sits one row lower.
	 */
	static PreviewColumnsLayout fit(int screenWidth, int screenHeight, int startX, int totalWidth, int settingsTop, boolean realistic) {
		if (realistic) {
			PreviewColumnsLayout paired = fit(screenWidth, screenHeight, startX, totalWidth, settingsTop, 3, true);
			if (paired.size >= PAIRED_MIN_SIZE) return paired;
		}
		return fit(screenWidth, screenHeight, startX, totalWidth, settingsTop, realistic ? 4 : 3, false);
	}

	private static PreviewColumnsLayout fit(int screenWidth, int screenHeight, int startX, int totalWidth, int settingsTop, int rightControls,
		boolean paired) {
		int columnWidth = totalWidth / 3;
		var left = new Column(6, Math.max(EDGE_MARGIN, settingsTop + 5), 2, false);
		var right = new Column(startX + 2 * columnWidth + 30, Math.max(EDGE_MARGIN, settingsTop - 19), rightControls, paired);
		int horizontalLimit = screenWidth - EDGE_MARGIN - Math.max(left.x(), right.x());
		int verticalLimit = screenHeight - FOOTER_HEIGHT - EDGE_MARGIN - LEGEND_HEIGHT - Math.max(left.previewY(), right.previewY());
		// The existing list row has 20 px of total inset in its column.
		int size = Math.max(1, Math.min(columnWidth - 20, Math.min(horizontalLimit, verticalLimit)));
		return new PreviewColumnsLayout(left, right, size, startX + columnWidth - 20, columnWidth + 44);
	}

	/** The width of the second control on a shared row; the first takes the rest less the gap. */
	static int pairedWidth(int size) {
		return (size - PAIR_GAP) / 2;
	}

	/** {@code paired}: the 3D zoom and Fit island share the second row. */
	record Column(int x, int controlsY, int controlCount, boolean paired) {
		int controlY(int index) {
			return this.controlsY + index * CONTROL_STEP;
		}

		int previewY() {
			return this.controlY(this.controlCount);
		}
	}
}
