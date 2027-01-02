package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * How the preview looks at the land: the block in its middle, the zoom, the colours, and whether it is flat or 3D. Both kinds share it. The
 * middle is the spawn, wherever that goes, until the player looks elsewhere. It is kept unrounded, so that turns of the wheel do not add up
 * what rounding to a block loses.
 */
final class PreviewView {
	final FitIslandView fit = new FitIslandView();
	/** Where the zoom slider stands, from 0 to 1. */
	double zoom = (68.0D - PreviewScale.MIN_ZOOM) / (PreviewScale.MAX_ZOOM - PreviewScale.MIN_ZOOM);
	/** The colours the player has chosen; null before the first choice. */
	@Nullable
	RenderMode mode;
	/** Whether the land is shown in 3D. */
	boolean isometric;
	private final Position position;

	PreviewView() {
		this.position = new Position();
	}

	PreviewView(PreviewView flat) {
		this.position = flat.position;
		this.isometric = true;
		this.mode = RenderMode.HYPSOMETRIC;
		this.zoom = (95.0D - PreviewScale.MIN_ZOOM) / (PreviewScale.MAX_ZOOM - PreviewScale.MIN_ZOOM);
	}

	private static final class Position {
		double x, z;
		boolean elsewhere;
	}

	/** The point the wheel last zoomed about, by which a frame of another zoom is laid under the view; null if the wheel has not zoomed it. */
	@Nullable
	private PreviewPan.Anchor anchor;

	int centerX() {
		return (int) Math.round(this.position.x);
	}

	int centerZ() {
		return (int) Math.round(this.position.z);
	}

	double exactX() {
		return this.position.x;
	}

	double exactZ() {
		return this.position.z;
	}

	@Nullable
	PreviewPan.Anchor anchor() {
		return this.anchor;
	}

	void look(int x, int z) {
		this.position.elsewhere = true;
		this.anchor = null;
		this.position.x = x;
		this.position.z = z;
	}

	/** A drag moves the middle; a wheel zoom before it stays in effect. */
	void drag(double x, double z) {
		this.position.elsewhere = true;
		this.position.x = x;
		this.position.z = z;
	}

	/** The view stays where it is, wherever the spawn goes from here. */
	void stay() {
		this.position.elsewhere = true;
	}

	/** The wheel has zoomed: {@code point} stays (x, y) widget pixels from the middle of a picture with the lens the view has now. */
	void zoomedAbout(PreviewPan.Anchor point, double x, double y, PreviewPan.Lens lens) {
		int beforeX = this.centerX(), beforeZ = this.centerZ();
		this.position.x = point.x() - lens.blocksX(x, y, point.height());
		this.position.z = point.z() - lens.blocksZ(x, y, point.height());
		this.anchor = point;
		if (this.centerX() != beforeX || this.centerZ() != beforeZ) this.position.elsewhere = true;
	}

	/** The wheel has zoomed beside the land, so about the middle. */
	void zoomedAboutMiddle() {
		this.anchor = new PreviewPan.Anchor(this.position.x, this.position.z, 0.0D);
	}

	/** The slider or a key has zoomed, about the middle. */
	void forgetAnchor() {
		this.anchor = null;
	}

	private void lookAtSpawn(int x, int z) {
		this.position.elsewhere = false;
		this.anchor = null;
		this.position.x = x;
		this.position.z = z;
	}

	/** The view is of another preset: the middle is its spawn, wherever that is, and no island is fitted. */
	void returnToSpawn() {
		this.position.elsewhere = false;
		this.anchor = null;
		this.fit.manualZoom();
	}

	/** The spawn is at this block now. Returns whether the view has moved with it. */
	boolean followSpawn(int x, int z) {
		if (this.position.elsewhere || this.centerX() == x && this.centerZ() == z) return false;
		this.lookAtSpawn(x, z);
		return true;
	}

	/**
	 * The right button looks at the place under the mouse, which is null beside the ground, and the middle one at the spawn. Neither moves the
	 * spawn. Returns whether the view has been set.
	 */
	boolean click(int button, Supplier<PreviewPan.Centre> underMouse, Supplier<PreviewPan.Centre> spawn) {
		if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
			PreviewPan.Centre place = underMouse.get();
			if (place == null) return false;
			this.look(place.x(), place.z());
			return true;
		}
		if (button != GLFW.GLFW_MOUSE_BUTTON_MIDDLE) return false;
		PreviewPan.Centre place = spawn.get();
		this.lookAtSpawn(place.x(), place.z());
		return true;
	}
}
