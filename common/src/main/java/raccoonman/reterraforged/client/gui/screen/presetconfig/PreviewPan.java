package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Where a preview draws the frame it already has while its view has moved on, and how a drag moves the isometric view. A frame is
 * shifted by the distance between its own centre and the view's, so the picture follows the mouse until the new frame arrives.
 */
final class PreviewPan {
	private PreviewPan() {
	}

	/** Widget pixels at which a map frame centred on (frameX, frameZ) is drawn while the view is centred on (viewX, viewZ). */
	static Offset mapOffset(int frameX, int frameZ, int viewX, int viewZ, int span, int width, int height) {
		int worldSpan = Math.max(1, span);
		return new Offset((float) ((double) (frameX - viewX) * width / worldSpan), (float) ((double) (frameZ - viewZ) * height / worldSpan));
	}

	/** The view centre after dragging the isometric view by (dx, dy) widget pixels from a centre of (startX, startZ). */
	static Centre isometricDrag(FitIslandView.Projection projection, float sampleScale, double dx, double dy, int width, int height, int startX, int startZ) {
		float isoX = projection.isometricX(dx, width);
		float isoZ = projection.isometricZ(dy, height);
		return new Centre(startX - NoiseUtil.round((isoX + isoZ) * 0.5F * sampleScale), startZ - NoiseUtil.round((isoZ - isoX) * 0.5F * sampleScale));
	}

	/** Widget pixels at which an isometric frame centred on (frameX, frameZ) is drawn while the view is centred on (viewX, viewZ). */
	static Offset isometricOffset(FitIslandView.Projection projection, float sampleScale, int frameX, int frameZ, int viewX, int viewZ, int width, int height) {
		double cellsX = (viewX - frameX) / (double) sampleScale;
		double cellsZ = (viewZ - frameZ) / (double) sampleScale;
		double rasterX = -(cellsX - cellsZ) * projection.halfWidth();
		double rasterY = -(cellsX + cellsZ) * projection.halfHeight();
		return new Offset((float) (rasterX * width / projection.width()), (float) (rasterY * height / projection.height()));
	}

	record Offset(float x, float y) {
		static final Offset NONE = new Offset(0.0F, 0.0F);

		int pixelX() {
			return Math.round(this.x);
		}

		int pixelY() {
			return Math.round(this.y);
		}
	}

	record Centre(int x, int z) {
	}
}
