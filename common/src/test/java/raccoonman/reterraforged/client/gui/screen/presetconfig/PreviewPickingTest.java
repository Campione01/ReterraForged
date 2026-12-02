package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Stage G: coordinates and the spawn pick stay on the pixel shown after a pan or a resize, and the 3D pick sees heights. */
class PreviewPickingTest {
	private static final int TILE = 256;
	private static final int ZOOM = 50;
	private static final int SPAN = TILE * ZOOM;
	private static final int FRAME_X = 1_000;
	private static final int FRAME_Z = 2_000;

	@Test
	void aMapPickAfterAPanReadsTheFrameOnDisplay() {
		int size = 300;
		int dragX = 60, dragZ = -35;
		// Preview.pan moved the view; the frame for it has not arrived yet.
		int viewX = FRAME_X - NoiseUtil.round((float) (dragX * (double) SPAN / size));
		int viewZ = FRAME_Z - NoiseUtil.round((float) (dragZ * (double) SPAN / size));
		PreviewPan.Offset shift = PreviewPan.mapOffset(FRAME_X, FRAME_Z, viewX, viewZ, SPAN, size, size);
		// The preview sits at (40, 30); the mouse is over its middle.
		PreviewPicking.Pick pick = PreviewPicking.mapUnderMouse(40 + 150, 30 + 150, 40, 30, size, shift, TILE, ZOOM, FRAME_X, FRAME_Z);
		assertNotNull(pick);
		// The view's own mapping puts its centre under the middle of the widget.
		float tolerance = ZOOM + (float) SPAN / size;
		assertEquals(viewX, pick.worldX(), tolerance, "x under the mouse is the block shown there");
		assertEquals(viewZ, pick.worldZ(), tolerance, "z under the mouse is the block shown there");
	}

	@Test
	void aMapPickAfterAResizeKeepsItsCell() {
		PreviewPicking.Pick before = PreviewPicking.map(120, 40, 300, TILE, ZOOM, FRAME_X, FRAME_Z);
		PreviewPicking.Pick after = PreviewPicking.map(180, 60, 450, TILE, ZOOM, FRAME_X, FRAME_Z);
		assertEquals(before, after, "the same point of the picture is the same cell at any widget size");
		assertEquals(FRAME_X + (102 - TILE / 2) * ZOOM, before.worldX(), "the cell's corner, counted from the frame's centre");
	}

	@Test
	void groundADragUncoveredHasNoPick() {
		PreviewPan.Offset shift = new PreviewPan.Offset(60.0F, 0.0F);
		assertNull(PreviewPicking.mapUnderMouse(40 + 30, 30 + 100, 40, 30, 300, shift, TILE, ZOOM, FRAME_X, FRAME_Z), "left of the shifted frame");
		assertNull(PreviewPicking.mapUnderMouse(40 + 100, 30 + 300, 40, 30, 300, shift, TILE, ZOOM, FRAME_X, FRAME_Z), "below the preview");
	}

	@Test
	void theIsometricPickLandsOnTheRaisedCellShown() {
		var projection = new FitIslandView.Projection(64, 64, 2, 1);
		int tile = 8;
		PreviewPicking picking = paint(projection, tile, 4, 4, 12);
		int raised = 4 * tile + 4;
		// Its top face is drawn twelve pixels above the ground, where the ground plane holds no cell of the tile.
		assertEquals(raised, picking.cellAt(33, 20), "the top face of the raised cell");
		assertEquals(raised, picking.cellAt(32, 28), "its slope, drawn down to the ground");
		assertEquals(5 * tile + 4, picking.cellAt(33, 33), "a cell in front covers its foot");
		// The ground-plane inverse the picking replaces finds nothing at the top face.
		float isoX = projection.isometricX(33 - 32, 64);
		float isoZ = projection.isometricZ(20 - 32, 64);
		int groundX = NoiseUtil.round((isoX + isoZ) / 2.0F) + tile / 2;
		assertTrue(groundX < 0 || groundX >= tile, "the old inverse missed the tile: " + groundX);
	}

	@Test
	void theIsometricPickFollowsTheShiftedFrame() {
		var projection = new FitIslandView.Projection(64, 64, 2, 1);
		PreviewPicking picking = paint(projection, 8, 4, 4, 12);
		int before = picking.cellAt(33, 20);
		// A drag of (10, 6) widget pixels shifts the frame by as much until the new one arrives.
		PreviewPan.Offset shift = new PreviewPan.Offset(10.0F, 6.0F);
		int[] raster = PreviewPicking.rasterUnderMouse(5 + 33 + 10, 7 + 20 + 6, 5, 7, shift, 64, 64, projection);
		assertEquals(before, picking.cellAt(raster[0], raster[1]), "the mouse that followed the picture still points at the same cell");
	}

	@Test
	void columnsPastTheRastersEdgesAreClipped() {
		// The unfitted view draws the tile's diamond larger than the widget, so columns reach past every edge.
		var projection = new FitIslandView.Projection(20, 20, 4, 2);
		PreviewPicking picking = new PreviewPicking(projection.width(), projection.height());
		assertDoesNotThrow(() -> {
			for (int z = -12; z <= 12; z++) {
				for (int x = -12; x <= 12; x++) {
					picking.paint(PreviewPicking.column(projection, x, z, 3), (z + 12) * 25 + x + 12);
				}
			}
		}, "a column past the raster's edge is clipped");
		assertDoesNotThrow(() -> picking.paint(new PreviewPicking.Column(25, 18, 19, 4, 2), 7), "a column wholly right of the last row is clipped");
		assertEquals(-1, picking.cellAt(20, 19), "nothing outside the raster");
		assertTrue(picking.cellAt(19, 19) >= 0, "the raster's corner still records the column drawn there");
	}

	@Test
	void aFittedRasterMapsIntoTheWidget() {
		var fitted = new FitIslandView.Projection(514, 600, 1, 1);
		int[] raster = PreviewPicking.rasterPoint(150, 75, 300, 300, fitted);
		assertEquals(257, raster[0]);
		assertEquals(150, raster[1]);
	}

	// The isometric painter's order: rows from the back, each from the left; one cell raised, the rest on the ground.
	private static PreviewPicking paint(FitIslandView.Projection projection, int tile, int raisedX, int raisedZ, int lift) {
		PreviewPicking picking = new PreviewPicking(projection.width(), projection.height());
		for (int z = 0; z < tile; z++) {
			for (int x = 0; x < tile; x++) {
				int cellLift = x == raisedX && z == raisedZ ? lift : 0;
				picking.paint(PreviewPicking.column(projection, x - tile / 2, z - tile / 2, cellLift), z * tile + x);
			}
		}
		return picking;
	}
}
