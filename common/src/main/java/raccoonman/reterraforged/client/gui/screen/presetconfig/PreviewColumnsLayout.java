package raccoonman.reterraforged.client.gui.screen.presetconfig;

record PreviewColumnsLayout(Column left, Column right, int size, int settingsX, int settingsWidth) {
	static final int CONTROL_HEIGHT = 20;
	static final int CONTROL_STEP = 24;
	static final int LEGEND_HEIGHT = 40;
	private static final int EDGE_MARGIN = 4;
	private static final int FOOTER_HEIGHT = 25;

	static PreviewColumnsLayout fit(int screenWidth, int screenHeight, int startX, int totalWidth, int settingsTop, boolean realistic) {
		int columnWidth = totalWidth / 3;
		var left = new Column(6, Math.max(EDGE_MARGIN, settingsTop + 5), 2);
		var right = new Column(startX + 2 * columnWidth + 30, Math.max(EDGE_MARGIN, settingsTop - 19), realistic ? 4 : 3);
		int horizontalLimit = screenWidth - EDGE_MARGIN - Math.max(left.x(), right.x());
		int verticalLimit = screenHeight - FOOTER_HEIGHT - EDGE_MARGIN - LEGEND_HEIGHT - Math.max(left.previewY(), right.previewY());
		// The existing list row has 20 px of total inset in its column.
		int size = Math.max(1, Math.min(columnWidth - 20, Math.min(horizontalLimit, verticalLimit)));
		return new PreviewColumnsLayout(left, right, size, startX + columnWidth - 20, columnWidth + 44);
	}

	record Column(int x, int controlsY, int controlCount) {
		int controlY(int index) {
			return this.controlsY + index * CONTROL_STEP;
		}

		int previewY() {
			return this.controlY(this.controlCount);
		}
	}
}
