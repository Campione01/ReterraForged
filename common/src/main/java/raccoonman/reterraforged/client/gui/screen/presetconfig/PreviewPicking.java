package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;

/**
 * What the mouse points at in a preview: the cell actually drawn under it. The map maps a widget pixel back through the shift a drag
 * gives its frame; the isometric view keeps, for every raster pixel, the cell its painter drew there last, so a pick lands on the bank,
 * slope or top face that is shown rather than on the ground plane behind it.
 */
final class PreviewPicking {
	private final int width;
	private final int height;
	private final int[] cells;

	PreviewPicking(int width, int height) {
		this.width = Math.max(0, width);
		this.height = Math.max(0, height);
		this.cells = new int[this.width * this.height];
		Arrays.fill(this.cells, -1);
	}

	/**
	 * The map cell under the mouse in a preview at (left, top), its frame drawn shifted by a drag; null outside the frame. The texture has more
	 * samples than the widget has units, so it is read by the pixels of the window, on which the game draws it and {@link AtlasHighlight} its line.
	 */
	@Nullable
	static Pick mapUnderMouse(WindowPixels window, double mouseX, double mouseY, int left, int top, int size, PreviewPan.Offset shift, int tileSize, int sampleScale,
		int frameCenterX, int frameCenterZ) {
		int x = window.fromLeft(mouseX, left), y = window.fromTop(mouseY, top), side = size * window.scale();
		if (x < 0 || y < 0 || x >= side || y >= side) {
			return null;
		}
		return map(x - shift.pixelX() * window.scale(), y - shift.pixelY() * window.scale(), side, tileSize, sampleScale, frameCenterX, frameCenterZ);
	}

	/** The raster pixel under the mouse in an isometric preview at (left, top), its frame drawn shifted by a drag. The 3D picture has one pixel to a unit of the GUI. */
	static int[] rasterUnderMouse(WindowPixels window, double mouseX, double mouseY, int left, int top, PreviewPan.Offset shift, int width, int height,
		FitIslandView.Projection projection) {
		return new int[] { sample(window.unitFromLeft(mouseX, left) - shift.pixelX(), width, projection.width()),
			sample(window.unitFromTop(mouseY, top) - shift.pixelY(), height, projection.height()) };
	}

	/** The source under the centre of a displayed pixel, including when a fitted raster has been filtered down. */
	static int sample(int pixel, int size, int sourceSize) {
		return (int) Math.floor((pixel + 0.5D) * sourceSize / Math.max(1, size));
	}

	/** The cell a map pixel shows and the block its tile has sampled for it; null outside the frame on display. */
	@Nullable
	static Pick map(int pixelX, int pixelY, int size, int tileSize, int sampleScale, int frameCenterX, int frameCenterZ) {
		if (pixelX < 0 || pixelY < 0 || pixelX >= size || pixelY >= size) {
			return null;
		}
		int cellX = sample(pixelX, size, tileSize);
		int cellZ = sample(pixelY, size, tileSize);
		var samples = ReadyPreviewBase.Viewport.ofTile(frameCenterX, frameCenterZ, sampleScale, tileSize);
		return new Pick(cellX, cellZ, samples.blockX(cellX), samples.blockZ(cellZ));
	}

	/**
	 * The pixel of the window, from the corner of a map of {@code size} units, that the middle of the block's sample lies in: the way back from
	 * {@link #mapUnderMouse}, which finds that sample there whenever a pixel shows it at all. Null outside the map.
	 */
	@Nullable
	static int[] mapPixelOf(ReadyPreviewBase.Viewport samples, int blockX, int blockZ, int size, int scale, PreviewPan.Offset shift) {
		int side = size * scale;
		int x = middle(samples.columnOf(blockX), side, samples.columns()) + shift.pixelX() * scale;
		int y = middle(samples.rowOf(blockZ), side, samples.rows()) + shift.pixelY() * scale;
		return x < 0 || y < 0 || x >= side || y >= side ? null : new int[] { x, y };
	}

	private static int middle(int cell, int size, int cells) {
		return (int) Math.floor((cell + 0.5D) * size / cells);
	}

	/**
	 * The pixel of the picture, {@code width} by {@code height}, that shows this column nearest to the middle of its top face: the columns in
	 * front cover that middle itself even on level ground. The middle where they hide the whole column.
	 */
	int[] pixelOf(Column column, int cell, int width, int height) {
		int middleX = column.left() + column.halfWidth(), middleY = column.top() + column.halfHeight();
		int bottom = Math.max(column.top(), column.ground()) + column.blockHeight();
		int fromX = Math.max(0, Math.floorDiv(column.left() * width, this.width)), toX = Math.min(width - 1, Math.floorDiv((column.left() + column.blockWidth()) * width, this.width));
		int fromY = Math.max(0, Math.floorDiv(column.top() * height, this.height)), toY = Math.min(height - 1, Math.floorDiv(bottom * height, this.height));
		int[] nearest = null;
		double least = Double.POSITIVE_INFINITY;
		for (int y = fromY; y <= toY; y++) {
			int row = sample(y, height, this.height);
			for (int x = fromX; x <= toX; x++) {
				int across = sample(x, width, this.width);
				if (this.cellAt(across, row) != cell) continue;
				double distance = Math.hypot(across + 0.5D - middleX, row + 0.5D - middleY);
				if (distance > least) continue;
				least = distance;
				nearest = new int[] { x, y };
			}
		}
		return nearest != null ? nearest : new int[] { Math.round(middleX * (float) width / this.width), Math.round(middleY * (float) height / this.height) };
	}

	/** The rectangles the isometric painter fills for the cell (dx, dz) from the tile's centre, its top lifted by lift pixels. */
	static Column column(FitIslandView.Projection projection, int dx, int dz, int lift) {
		int ground = projection.top(dx, dz);
		return new Column(projection.left(dx, dz), ground - lift, ground, projection.halfWidth(), projection.halfHeight());
	}

	/** How high on a painted column of this {@code height} the raster row {@code y} lies: its top face, or part of the way up its side. */
	static double heightOnColumn(Column column, double height, int y) {
		int lift = column.ground() - column.top();
		if (lift <= 0 || y < column.top() + column.blockHeight()) return height;
		return height * Math.max(0, Math.min(lift, column.ground() + column.halfHeight() - y)) / lift;
	}

	/** Records the column as painted, over whatever an earlier cell left there. */
	void paint(Column column, int cell) {
		this.paint(column, cell, null, 0, 0, 0);
	}

	/** Write the colour and the owner of each face together so clipped and overlapping faces always agree. */
	void paint(Column column, int cell, @Nullable int[] pixels, int topColor, int leftColor, int rightColor) {
		int middle = column.left() + column.halfWidth(), right = column.left() + column.blockWidth();
		int sides = column.top() + column.blockHeight(), bottom = column.ground() + column.blockHeight();
		this.fill(column.left(), column.top(), right, sides, cell, pixels, topColor);
		this.fill(column.left(), sides, middle, bottom, cell, pixels, leftColor);
		this.fill(middle, sides, right, bottom, cell, pixels, rightColor);
	}

	void water(Column column, int surfaceY, int cell, int[] pixels, int color) {
		this.fill(column.left(), surfaceY, column.left() + column.blockWidth(), column.top() + column.blockHeight(), cell, pixels, color);
	}

	private void fill(int startX, int startY, int endX, int endY, int cell, @Nullable int[] pixels, int color) {
		int left = Math.max(0, startX), right = Math.min(this.width, endX);
		if (left >= right) return;
		for (int y = Math.max(0, startY); y < Math.min(this.height, endY); y++) {
			int from = y * this.width + left, to = y * this.width + right;
			Arrays.fill(this.cells, from, to, cell);
			if (pixels != null) Arrays.fill(pixels, from, to, color);
		}
	}

	/** The cell (z * tileSize + x) drawn at the raster pixel, or -1 where nothing is. */
	int cellAt(int x, int y) {
		if (x < 0 || y < 0 || x >= this.width || y >= this.height) {
			return -1;
		}
		return this.cells[y * this.width + x];
	}

	/** The raster pixel under a widget pixel, for a raster of the projection's size scaled into the widget. */
	static int[] rasterPoint(float widgetX, float widgetY, int widgetWidth, int widgetHeight, FitIslandView.Projection projection) {
		return new int[] { (int) Math.floor(widgetX * projection.width() / Math.max(1, widgetWidth)), (int) Math.floor(widgetY * projection.height() / Math.max(1, widgetHeight)) };
	}

	record Column(int left, int top, int ground, int halfWidth, int halfHeight) {
		int blockWidth() {
			return this.halfWidth * 2;
		}

		int blockHeight() {
			return this.halfHeight * 2;
		}
	}

	record Pick(int cellX, int cellZ, int worldX, int worldZ) {
	}
}
