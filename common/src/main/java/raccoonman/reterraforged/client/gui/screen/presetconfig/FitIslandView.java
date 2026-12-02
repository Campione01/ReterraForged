package raccoonman.reterraforged.client.gui.screen.presetconfig;

final class FitIslandView {
	private static final int MAX_SPAN = 65_536;
	private int fittedSpan;

	static Choice choose(int[] box) {
		long extent = Math.max((long) box[2] - box[0], (long) box[3] - box[1]) + 1;
		long required = Math.ceilDiv(extent * 11, 10);
		for (int zoom = (int) PreviewScale.MAX_ZOOM; zoom >= (int) PreviewScale.MIN_ZOOM; zoom--) {
			int span = PreviewScale.worldSpan(zoom);
			if (span >= required) return new Choice(zoom, span);
		}
		long rounded = Math.ceilDiv(required, PreviewScale.MAP_SAMPLE_RESOLUTION) * PreviewScale.MAP_SAMPLE_RESOLUTION;
		return new Choice((int) PreviewScale.MIN_ZOOM, (int) Math.min(MAX_SPAN, rounded));
	}

	void fit(Choice choice) {
		this.fittedSpan = choice.span();
	}

	boolean manualZoom() {
		boolean wasFitted = this.fittedSpan != 0;
		this.fittedSpan = 0;
		return wasFitted;
	}

	boolean fitted() {
		return this.fittedSpan != 0;
	}

	int span(double zoom) {
		return this.fitted() ? this.fittedSpan : PreviewScale.worldSpan(zoom);
	}

	record Choice(int zoom, int span) {
	}

	/** The fitted raster is drawn at one pixel per half-cell, then scaled into the widget without cropping. */
	record Projection(int width, int height, int halfWidth, int halfHeight) {
		static Projection fitted(int tileSize, int maxLift) {
			int span = 2 * (tileSize + 1);
			return new Projection(span, span + 2 * maxLift, 1, 1);
		}

		int left(int dx, int dz) {
			return this.width / 2 + (dx - dz) * this.halfWidth;
		}

		int top(int dx, int dz) {
			return this.height / 2 + (dx + dz) * this.halfHeight;
		}

		float isometricX(double dx, int viewportWidth) {
			return (float) (dx * this.width / viewportWidth / this.halfWidth);
		}

		float isometricZ(double dy, int viewportHeight) {
			return (float) (dy * this.height / viewportHeight / this.halfHeight);
		}
	}
}
