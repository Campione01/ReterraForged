package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile.Key;

/** The map's window onto the world: tiles it touches, zoom about a point, the world's edge. */
class HydrologyMapViewTest {
	private static final int TILE = HydrologyLimits.TILE_BLOCKS;

	@Test
	void tilesAndSamplesUseFloorDivision() {
		assertEquals(new Key(0, 0), HydrologyMapView.tileAt(0, TILE - 1));
		assertEquals(new Key(-1, -1), HydrologyMapView.tileAt(-1, -TILE));
		assertEquals(new Key(-2, 1), HydrologyMapView.tileAt(-TILE - 1, TILE));
		assertEquals(0, HydrologyMapView.sampleIndex(HydrologyLimits.GRID_SPACING - 1));
		assertEquals(1, HydrologyMapView.sampleIndex(HydrologyLimits.GRID_SPACING));
		assertEquals(HydrologyLimits.TILE_SIDE - 1, HydrologyMapView.sampleIndex(TILE - 1));
	}

	@Test
	void theWidestViewTouchesAtMostTheFourTilesARequestMayName() {
		HydrologyMapView centred = new HydrologyMapView(TILE / 2.0D, TILE / 2.0D);
		assertEquals(List.of(new Key(0, 0)), List.copyOf(centred.visibleTiles()), "a view on one tile exactly");
		HydrologyMapView corner = new HydrologyMapView(0.0D, 0.0D);
		assertEquals(List.of(new Key(-1, -1), new Key(0, -1), new Key(-1, 0), new Key(0, 0)), List.copyOf(corner.visibleTiles()));
		assertTrue(corner.visibleTiles().size() <= HydrologyLimits.MAX_TILES);
	}

	@Test
	void zoomingKeepsTheBlockUnderThePointer() {
		HydrologyMapView view = new HydrologyMapView(TILE / 2.0D, TILE / 2.0D);
		double focusX = 3000, focusZ = 12000;
		double shareX = view.shareX(focusX), shareZ = view.shareZ(focusZ);
		assertTrue(view.zoom(1, focusX, focusZ));
		assertEquals(TILE / 2, view.span());
		assertEquals(shareX, view.shareX(focusX), 1e-9, "the block under the pointer stays");
		assertEquals(shareZ, view.shareZ(focusZ), 1e-9, "the block under the pointer stays");
		assertTrue(view.zoom(1, focusX, focusZ));
		assertFalse(view.zoom(1, focusX, focusZ), "already as close as it goes");
		assertEquals(HydrologyMapView.SPANS[HydrologyMapView.SPANS.length - 1], view.span());
		assertTrue(view.zoom(-5, focusX, focusZ));
		assertEquals(TILE, view.span());
		assertFalse(view.zoom(-1, focusX, focusZ));
	}

	@Test
	void panningMovesByAShareOfTheSpan() {
		HydrologyMapView view = new HydrologyMapView(0.0D, 0.0D);
		view.pan(0.125D, -0.25D);
		assertEquals(TILE / 8.0D, view.centerX(), 1e-9);
		assertEquals(-TILE / 4.0D, view.centerZ(), 1e-9);
		assertEquals(0.5D, view.shareX(view.centerX()), 1e-9);
		assertEquals(view.centerX(), view.blockX(0.5D), 1e-9);
	}

	@Test
	void theViewStopsAtTheWorldsEdge() {
		HydrologyMapView view = new HydrologyMapView(HydrologyLimits.WORLD_LIMIT * 2.0D, -HydrologyLimits.WORLD_LIMIT * 2.0D);
		assertEquals(HydrologyLimits.WORLD_LIMIT - TILE / 2.0D, view.centerX(), 1e-9, "clamped to the world");
		assertEquals(-HydrologyLimits.WORLD_LIMIT + TILE / 2.0D, view.centerZ(), 1e-9, "clamped to the world");
		view.visibleTiles();
		view.pan(10, -10);
		assertEquals(HydrologyLimits.WORLD_LIMIT - TILE / 2.0D, view.centerX(), 1e-9);
		view.visibleTiles();
	}
}
