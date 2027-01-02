package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Supplier;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/**
 * Where a preview draws the frame it already has while its view has moved on, and how a drag moves the isometric view. A frame is
 * shifted by the distance between its own centre and the view's, so the picture follows the mouse until the new frame arrives. After
 * a zoom about the mouse the frame and the view differ in scale, and the frame is laid so that the point zoomed about matches.
 */
final class PreviewPan {
	private PreviewPan() {
	}

	/**
	 * The point of the land at {@code height} that a picture centred on (frameX, frameZ), drawn shifted, shows at (x, y) widget pixels from
	 * the middle of the widget.
	 */
	static Anchor under(Lens picture, int frameX, int frameZ, Offset shift, double x, double y, double height) {
		double pictureX = x - shift.x(), pictureY = y - shift.y();
		return new Anchor(frameX + picture.blocksX(pictureX, pictureY, height), frameZ + picture.blocksZ(pictureX, pictureY, height), height);
	}

	/**
	 * Widget pixels at which a frame is drawn so that the anchor lies where a picture of the view would show it. With both of one scale this
	 * is the distance between the two centres, as in {@link #mapOffset} and {@link #isometricOffset}.
	 */
	static Offset anchoredOffset(Lens view, double viewX, double viewZ, Lens picture, int frameX, int frameZ, Anchor anchor) {
		double viewEast = anchor.x() - viewX, viewSouth = anchor.z() - viewZ;
		double frameEast = anchor.x() - frameX, frameSouth = anchor.z() - frameZ;
		return new Offset((float) (view.screenX(viewEast, viewSouth) - picture.screenX(frameEast, frameSouth)),
			(float) (view.screenY(viewEast, viewSouth, anchor.height()) - picture.screenY(frameEast, frameSouth, anchor.height())));
	}

	/** Widget pixels at which a map frame centred on (frameX, frameZ) is drawn while the view is centred on (viewX, viewZ). */
	static Offset mapOffset(int frameX, int frameZ, int viewX, int viewZ, int span, int width, int height) {
		int worldSpan = Math.max(1, span);
		return new Offset((float) ((double) (frameX - viewX) * width / worldSpan), (float) ((double) (frameZ - viewZ) * height / worldSpan));
	}

	/** The view centre after dragging the isometric view by (dx, dy) widget pixels from a centre of (startX, startZ). */
	static Centre isometricDrag(FitIslandView.Projection projection, float sampleScale, double dx, double dy, int width, int height, int startX, int startZ) {
		return Lens.isometric(projection, sampleScale, 0.0F, width, height).drag(dx, dy, startX, startZ);
	}

	/** Widget pixels at which an isometric frame centred on (frameX, frameZ) is drawn while the view is centred on (viewX, viewZ). */
	static Offset isometricOffset(FitIslandView.Projection projection, float sampleScale, int frameX, int frameZ, int viewX, int viewZ, int width, int height) {
		return Lens.isometric(projection, sampleScale, 0.0F, width, height).offset(frameX, frameZ, viewX, viewZ);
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

	/** A point of the land: blocks, not rounded, and its height as a column of the 3D picture counts it, 0 on the map. */
	record Anchor(double x, double z, double height) {
	}

	/**
	 * How a picture lays the land out in its widget: the pixel, from the widget's middle, at which it shows a point some blocks east and south
	 * of its centre and some height up. The shifts place the middle sample at its painted centre after a turn. Rise is pixels up per unit of height.
	 */
	record Lens(double eastX, double southX, double eastY, double southY, double shiftX, double shiftY, double rise) {
		/** The map, {@code span} blocks from one side to the other. */
		static Lens map(int span, int width, int height) {
			double blocks = Math.max(1, span);
			return new Lens(width / blocks, 0.0D, 0.0D, height / blocks, 0.0D, 0.0D, 0.0D);
		}

		static Lens isometric(FitIslandView.Projection projection, float sampleScale, float heightScaleFactor, int width, int height) {
			return isometric(projection, sampleScale, heightScaleFactor, width, height, PreviewTurn.SOUTH);
		}

		static Lens isometric(FitIslandView.Projection projection, float sampleScale, float heightScaleFactor, int width, int height, PreviewTurn turn) {
			double cellX = (double) projection.halfWidth() * width / projection.width();
			double across = cellX / sampleScale;
			double down = (double) projection.halfHeight() * height / projection.height() / sampleScale;
			double rise = 2.0D * projection.halfWidth() * heightScaleFactor * height / projection.height();
			int difference = turn.cosine - turn.sine, sum = turn.cosine + turn.sine;
			int size = PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION;
			var middle = turn.column(projection, size / 2, size / 2, size, 0);
			double shiftX = (middle.left() + middle.halfWidth() - projection.width() / 2.0D) * width / projection.width();
			double shiftY = (middle.top() + middle.halfHeight() - projection.height() / 2.0D) * height / projection.height();
			return new Lens(across * difference, -across * sum, down * sum, down * difference, shiftX, shiftY, rise);
		}

		Centre drag(double dx, double dy, int startX, int startZ) {
			return new Centre(startX - NoiseUtil.round((float) this.blocksX(dx + this.shiftX, dy + this.shiftY, 0.0D)),
				startZ - NoiseUtil.round((float) this.blocksZ(dx + this.shiftX, dy + this.shiftY, 0.0D)));
		}

		Offset offset(int frameX, int frameZ, int viewX, int viewZ) {
			double east = (double) frameX - viewX, south = (double) frameZ - viewZ;
			return new Offset((float) (this.screenX(east, south) - this.shiftX), (float) (this.screenY(east, south, 0.0D) - this.shiftY));
		}

		double screenX(double east, double south) {
			return this.eastX * east + this.southX * south + this.shiftX;
		}

		double screenY(double east, double south, double height) {
			return this.eastY * east + this.southY * south + this.shiftY - this.rise * height;
		}

		/** Blocks east of the centre of the point at that height which is shown at (x, y). */
		double blocksX(double x, double y, double height) {
			return (this.southY * (x - this.shiftX) - this.southX * (y - this.shiftY + this.rise * height)) / this.determinant();
		}

		/** Blocks south of it. */
		double blocksZ(double x, double y, double height) {
			return (this.eastX * (y - this.shiftY + this.rise * height) - this.eastY * (x - this.shiftX)) / this.determinant();
		}

		private double determinant() {
			return this.eastX * this.southY - this.southX * this.eastY;
		}
	}

	/** The middle of the view after the mouse has moved by (dx, dy) from a middle of (fromX, fromZ), at the scale of the picture on display. */
	@FunctionalInterface
	interface PictureDrag {
		Centre to(double dx, double dy, int fromX, int fromZ);
	}

	/** The left button held on a picture: where it took hold, and whether the mouse has taken the view elsewhere. */
	static final class Grip {
		private double mouseX;
		private double mouseY;
		private double fromX;
		private double fromZ;
		/** The view's middle is another one than where the grip took hold. */
		private boolean away;
		/** The same before the wheel has turned under this grip. */
		private boolean pulledBefore;

		/** The button goes down. */
		void take(double mouseX, double mouseY, PreviewView view) {
			this.pulledBefore = false;
			this.hold(mouseX, mouseY, view);
		}

		/** The wheel has zoomed while the button is held: the drag begins anew from the new middle. */
		void again(double mouseX, double mouseY, PreviewView view) {
			this.pulledBefore |= this.away;
			this.hold(mouseX, mouseY, view);
		}

		private void hold(double mouseX, double mouseY, PreviewView view) {
			this.mouseX = mouseX;
			this.mouseY = mouseY;
			this.fromX = view.exactX();
			this.fromZ = view.exactZ();
			this.away = false;
		}

		/** The mouse is here now. Once the wheel has zoomed, the ground follows it at the view's scale, which the picture may not have yet. */
		void drag(double mouseX, double mouseY, PreviewView view, PictureDrag picture, Supplier<Lens> scale) {
			double dx = mouseX - this.mouseX, dy = mouseY - this.mouseY;
			int startX = (int) Math.round(this.fromX), startZ = (int) Math.round(this.fromZ);
			if (view.anchor() == null) {
				Centre centre = picture.to(dx, dy, startX, startZ);
				view.drag(centre.x(), centre.z());
			} else {
				Lens lens = scale.get();
				view.drag(this.fromX - lens.blocksX(dx + lens.shiftX(), dy + lens.shiftY(), 0.0D), this.fromZ - lens.blocksZ(dx + lens.shiftX(), dy + lens.shiftY(), 0.0D));
			}
			this.away = view.centerX() != startX || view.centerZ() != startZ;
		}

		/** Whether the drag has moved the view, so that letting go is no click. */
		boolean pulled() {
			return this.pulledBefore || this.away;
		}
	}
}
