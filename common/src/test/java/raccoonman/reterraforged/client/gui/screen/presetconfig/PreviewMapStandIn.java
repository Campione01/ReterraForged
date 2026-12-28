package raccoonman.reterraforged.client.gui.screen.presetconfig;

/**
 * The flat preview without its texture: the frame on display, where it is drawn and what a turn of the wheel does over it, with the sums of
 * {@link MapPreview} and {@link PreviewCanvas}. Mouse positions are widget pixels from the middle of the picture.
 */
final class PreviewMapStandIn {
	static final int SIZE = 300;
	final PreviewView view;
	final ViewportRequests requests = new ViewportRequests();
	final PreviewZoomSlider slider;
	private int frameX;
	private int frameZ;
	private int frameSpan;

	PreviewMapStandIn(PreviewView view) {
		this.view = view;
		this.slider = new PreviewZoomSlider(view, this.requests, () -> 0L);
		this.frameArrives();
	}

	/** The frame of the view as it is now comes. */
	void frameArrives() {
		this.frameX = this.view.centerX();
		this.frameZ = this.view.centerZ();
		this.frameSpan = this.viewSpan();
	}

	private int viewSpan() {
		return PreviewScale.worldSpan(this.slider.getLerpedValue());
	}

	PreviewPan.Lens viewLens() {
		return PreviewPan.Lens.map(this.viewSpan(), SIZE, SIZE);
	}

	private PreviewPan.Lens frameLens() {
		return PreviewPan.Lens.map(this.frameSpan, SIZE, SIZE);
	}

	PreviewPan.Offset offset() {
		if (this.view.anchor() == null) {
			return PreviewPan.mapOffset(this.frameX, this.frameZ, this.view.centerX(), this.view.centerZ(), this.frameSpan, SIZE, SIZE);
		}
		return PreviewPan.anchoredOffset(this.viewLens(), this.view.exactX(), this.view.exactZ(), this.frameLens(), this.frameX, this.frameZ, this.view.anchor());
	}

	/** The point the picture on display shows there. */
	PreviewPan.Anchor shown(double x, double y) {
		return PreviewPan.under(this.frameLens(), this.frameX, this.frameZ, this.offset(), x, y, 0.0D);
	}

	/** The point a picture of the view as it is now has there. */
	PreviewPan.Anchor viewed(double x, double y) {
		PreviewPan.Lens lens = this.viewLens();
		return new PreviewPan.Anchor(this.view.exactX() + lens.blocksX(x, y, 0.0D), this.view.exactZ() + lens.blocksZ(x, y, 0.0D), 0.0D);
	}

	boolean turn(double scrollY, double x, double y) {
		return this.slider.scroll(scrollY, this.shown(x, y), x, y, this::viewLens);
	}

	PreviewPan.Centre dragged(double dx, double dy, int fromX, int fromZ) {
		return new PreviewPan.Centre(fromX - (int) Math.round(dx * this.frameSpan / SIZE), fromZ - (int) Math.round(dy * this.frameSpan / SIZE));
	}

	void drag(PreviewPan.Grip grip, double x, double y) {
		grip.drag(x, y, this.view, this::dragged, this::viewLens);
	}
}
