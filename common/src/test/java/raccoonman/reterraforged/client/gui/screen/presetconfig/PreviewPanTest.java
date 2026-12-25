package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** While a drag waits for its new frame, the frame on display moves with the mouse, in the map and in the isometric view. */
class PreviewPanTest {
	private static final int WIDTH = 320;
	private static final int HEIGHT = 320;

	@Test
	void theMapFrameFollowsTheMouse() {
		int span = 12_800;
		int startX = 1_000, startZ = -2_000;
		for (int[] drag : List.of(new int[] { 40, 0 }, new int[] { -25, 60 }, new int[] { 3, -7 }, new int[] { 150, 150 })) {
			// Preview.pan: the centre moves against the drag by the span the widget shows.
			int viewX = startX - NoiseUtil.round((float) (drag[0] * (double) span / WIDTH));
			int viewZ = startZ - NoiseUtil.round((float) (drag[1] * (double) span / HEIGHT));
			PreviewPan.Offset offset = PreviewPan.mapOffset(startX, startZ, viewX, viewZ, span, WIDTH, HEIGHT);
			assertEquals(drag[0], offset.x(), 1.0F, "x of drag " + drag[0] + "," + drag[1]);
			assertEquals(drag[1], offset.y(), 1.0F, "y of drag " + drag[0] + "," + drag[1]);
		}
		assertEquals(PreviewPan.Offset.NONE, PreviewPan.mapOffset(5, 6, 5, 6, span, WIDTH, HEIGHT), "no drag, no shift");
	}

	@Test
	void theIsometricFrameFollowsTheMouseInBothProjections() {
		int tile = PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION;
		var unfitted = new FitIslandView.Projection(WIDTH, HEIGHT, PreviewScale.isometricHalfWidth(WIDTH, tile), PreviewScale.isometricHalfHeight(WIDTH, tile));
		var fitted = FitIslandView.Projection.fitted(tile, 40);
		for (var projection : List.of(unfitted, fitted)) {
			for (float scale : new float[] { 4.0F, 50.0F, 200.0F }) {
				for (int[] drag : List.of(new int[] { 40, 0 }, new int[] { 0, 40 }, new int[] { -30, 25 }, new int[] { 120, -90 })) {
					PreviewPan.Centre centre = PreviewPan.isometricDrag(projection, scale, drag[0], drag[1], WIDTH, HEIGHT, 700, 900);
					PreviewPan.Offset offset = PreviewPan.isometricOffset(projection, scale, 700, 900, centre.x(), centre.z(), WIDTH, HEIGHT);
					// Rounding the centre to whole blocks is the only error.
					float tolerance = 1.0F + (float) (projection.halfWidth() + projection.halfHeight()) * WIDTH / projection.width() / scale;
					assertEquals(drag[0], offset.x(), tolerance, projection + " scale " + scale + " drag x " + drag[0] + "," + drag[1]);
					assertEquals(drag[1], offset.y(), tolerance, projection + " scale " + scale + " drag y " + drag[0] + "," + drag[1]);
				}
			}
		}
	}
}
