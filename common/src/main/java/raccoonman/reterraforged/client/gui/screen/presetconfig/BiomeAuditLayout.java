package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.client.gui.screen.presetconfig.EditorLayout.Span;

/**
 * Where the parts of the biome check stand, in GUI pixels: the title, a row of controls, a line that says how far it is with its bar on the
 * right, the list, and the button back.
 *
 * @param toolbar the search, the filter, the button that stops and starts, and the export
 * @param footerY the line above the button back
 */
record BiomeAuditLayout(Span[] toolbar, int toolbarY, int statusX, int statusY, Span bar, int barY, Span list, int listY, int listHeight, int footerY, Span back, int backY,
	boolean compact) {
	static final int HEADER_HEIGHT = EditorLayout.HEADER_HEIGHT;
	private static final int GAP = EditorLayout.CONTROL_GAP;

	static BiomeAuditLayout of(int width, int height) {
		var editor = EditorLayout.of(width, height);
		boolean compact = editor.compact();
		int margin = compact ? 8 : 12, room = width - 2 * margin;
		int filter = compact ? 116 : 144, stop = compact ? 76 : 84, export = compact ? 80 : 84;
		int toolbarY = HEADER_HEIGHT + (compact ? 3 : 5), statusY = compact ? 50 : 54, listY = compact ? 62 : 68;
		int barWidth = compact ? 90 : 140, backWidth = compact ? 110 : 140;
		var search = new Span(margin, Math.max(1, room - filter - stop - export - 3 * GAP));
		var filters = new Span(search.right() + GAP, filter);
		var stops = new Span(filters.right() + GAP, stop);
		return new BiomeAuditLayout(new Span[] { search, filters, stops, new Span(stops.right() + GAP, export) }, toolbarY, margin, statusY,
			new Span(width - margin - barWidth, barWidth), statusY + 2, new Span(margin, room), listY, editor.footerY() - (compact ? 3 : 4) - listY, editor.footerY(),
			new Span((width - backWidth) / 2, backWidth), editor.buttonY(), compact);
	}

	/** From the left edge of the list to its rows. */
	int rowInset() {
		return 6;
	}

	int rowWidth() {
		return this.list.width() - 22;
	}

	/** From one row to the next; a row is one lower than that. */
	int rowPitch() {
		return this.compact ? 20 : 21;
	}

	/** The same for a biome with a reason below its name. */
	int reasonPitch() {
		return this.compact ? 30 : 31;
	}

	/** How far a biome is set in below its mod. */
	int indent() {
		return this.compact ? 12 : 16;
	}

	int locateWidth() {
		return this.compact ? 34 : 38;
	}
}
