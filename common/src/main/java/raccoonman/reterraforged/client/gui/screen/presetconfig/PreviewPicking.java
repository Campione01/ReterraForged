package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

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

	/** The map cell under the mouse in a preview at (left, top), its frame drawn shifted by a drag; null outside the frame. */
	@Nullable
	static Pick mapUnderMouse(double mouseX, double mouseY, int left, int top, int size, PreviewPan.Offset shift, int tileSize, int sampleScale,
		int frameCenterX, int frameCenterZ) {
		if (mouseX < left || mouseY < top || mouseX >= left + size || mouseY >= top + size) {
			return null;
		}
		return map((float) (mouseX - left - shift.x()), (float) (mouseY - top - shift.y()), size, tileSize, sampleScale, frameCenterX, frameCenterZ);
	}

	/** The raster pixel under the mouse in an isometric preview at (left, top), its frame drawn shifted by a drag. */
	static int[] rasterUnderMouse(double mouseX, double mouseY, int left, int top, PreviewPan.Offset shift, int width, int height,
		FitIslandView.Projection projection) {
		return rasterPoint((float) (mouseX - left - shift.x()), (float) (mouseY - top - shift.y()), width, height, projection);
	}

	/** A map pixel's cell and the world block of its corner; null outside the frame on display. */
	@Nullable
	static Pick map(float widgetX, float widgetY, float size, int tileSize, int sampleScale, int frameCenterX, int frameCenterZ) {
		if (!(size > 0) || widgetX < 0 || widgetY < 0 || widgetX >= size || widgetY >= size) {
			return null;
		}
		int cellX = Math.min(tileSize - 1, (int) (widgetX / size * tileSize));
		int cellZ = Math.min(tileSize - 1, (int) (widgetY / size * tileSize));
		int half = tileSize / 2;
		return new Pick(cellX, cellZ, frameCenterX + (cellX - half) * sampleScale, frameCenterZ + (cellZ - half) * sampleScale);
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
		this.fill(column.left(), column.top(), column.left() + column.blockWidth(), column.top() + column.blockHeight(), cell);
		this.fill(column.left(), column.top() + column.blockHeight(), column.left() + column.halfWidth(), column.ground() + column.blockHeight(), cell);
		this.fill(column.left() + column.halfWidth(), column.top() + column.blockHeight(), column.left() + column.blockWidth(), column.ground() + column.blockHeight(), cell);
	}

	// Clipped to the raster like the painter's own fill: the unfitted view draws columns past every edge.
	private void fill(int startX, int startY, int endX, int endY, int cell) {
		int left = Math.max(0, startX);
		int right = Math.min(this.width, endX);
		if (left >= right) {
			return;
		}
		for (int y = Math.max(0, startY); y < Math.min(this.height, endY); y++) {
			Arrays.fill(this.cells, y * this.width + left, y * this.width + right, cell);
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
