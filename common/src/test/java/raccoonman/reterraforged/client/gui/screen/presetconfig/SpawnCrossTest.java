package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.RecordingCanvas;

/**
 * E5: the spawn cross on the 3D preview was a thin red line that vanished on red and brown ground. It is drawn on both previews in a
 * one-pixel dark outline, outline first, so every arm pixel has ink on both sides.
 */
class SpawnCrossTest {
	@Test
	void theCrossIsOutlinedAndDrawnOverItsOutline() {
		RecordingCanvas canvas = new RecordingCanvas();
		SpawnCross.draw(canvas, 100, 50, SpawnCross.SELECTED);
		List<RecordingCanvas.Op> fills = canvas.of("fill");
		assertEquals(4, fills.size());
		assertEquals(SpawnCross.OUTLINE, fills.get(0).color());
		assertEquals(SpawnCross.OUTLINE, fills.get(1).color());
		assertEquals(SpawnCross.SELECTED, fills.get(2).color());
		assertEquals(SpawnCross.SELECTED, fills.get(3).color());

		int[][] pixels = new int[30][30];
		for (var fill : fills) {
			for (int x = fill.x(); x < fill.right(); x++) {
				for (int y = fill.y(); y < fill.bottom(); y++) {
					pixels[x - 85][y - 35] = fill.color();
				}
			}
		}
		int arm = 0;
		for (int x = 0; x < 30; x++) {
			for (int y = 0; y < 30; y++) {
				if (pixels[x][y] != SpawnCross.SELECTED) continue;
				arm++;
				boolean horizontal = y == 15;
				int across0 = horizontal ? pixels[x][y - 1] : pixels[x - 1][y];
				int across1 = horizontal ? pixels[x][y + 1] : pixels[x + 1][y];
				if (x != 15 || y != 15) {
					assertEquals(SpawnCross.OUTLINE, across0, "ink beside " + x + "," + y);
					assertEquals(SpawnCross.OUTLINE, across1, "ink beside " + x + "," + y);
				}
			}
		}
		assertEquals(4 * SpawnCross.ARM + 1, arm, "an 11 x 11 cross");
		assertEquals(SpawnCross.OUTLINE, pixels[15 - SpawnCross.ARM - 1][15], "the arm ends are capped");
		assertEquals(SpawnCross.OUTLINE, pixels[15][15 + SpawnCross.ARM + 1]);
	}

	@Test
	void bothMarkerColoursStandOffTheirOutline() {
		for (int color : new int[] {SpawnCross.SELECTED, SpawnCross.SEARCH_START}) {
			assertTrue(luminance(color) - luminance(SpawnCross.OUTLINE) > 0.25D, Integer.toHexString(color));
		}
		assertEquals(FluvialUiPalette.EDGE_OUTER, SpawnCross.OUTLINE);
	}

	private static double luminance(int argb) {
		return (0.2126D * ((argb >> 16) & 0xFF) + 0.7152D * ((argb >> 8) & 0xFF) + 0.0722D * (argb & 0xFF)) / 255.0D;
	}
}
