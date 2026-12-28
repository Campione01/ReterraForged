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
	private double centerX;
	private double centerZ;
	private boolean elsewhere;
	/** The point the wheel last zoomed about, by which a frame of another zoom is laid under the view; null if the wheel has not zoomed it. */
	@Nullable
	private PreviewPan.Anchor anchor;

	int centerX() {
		return (int) Math.round(this.centerX);
	}

	int centerZ() {
		return (int) Math.round(this.centerZ);
	}

	double exactX() {
		return this.centerX;
	}

	double exactZ() {
		return this.centerZ;
	}

	@Nullable
	PreviewPan.Anchor anchor() {
		return this.anchor;
	}

	void look(int x, int z) {
		this.elsewhere = true;
		this.anchor = null;
		this.centerX = x;
		this.centerZ = z;
	}

	/** A drag moves the middle; a wheel zoom before it stays in effect. */
	void drag(double x, double z) {
		this.elsewhere = true;
		this.centerX = x;
		this.centerZ = z;
	}

	/** The view stays where it is, wherever the spawn goes from here. */
	void stay() {
		this.elsewhere = true;
	}

	/** The wheel has zoomed: {@code point} stays (x, y) widget pixels from the middle of a picture with the lens the view has now. */
	void zoomedAbout(PreviewPan.Anchor point, double x, double y, PreviewPan.Lens lens) {
		int beforeX = this.centerX(), beforeZ = this.centerZ();
		this.centerX = point.x() - lens.blocksX(x, y, point.height());
		this.centerZ = point.z() - lens.blocksZ(x, y, point.height());
		this.anchor = point;
		if (this.centerX() != beforeX || this.centerZ() != beforeZ) this.elsewhere = true;
	}

	/** The wheel has zoomed beside the land, so about the middle. */
	void zoomedAboutMiddle() {
		this.anchor = new PreviewPan.Anchor(this.centerX, this.centerZ, 0.0D);
	}

	/** The slider or a key has zoomed, about the middle. */
	void forgetAnchor() {
		this.anchor = null;
	}

	private void lookAtSpawn(int x, int z) {
		this.elsewhere = false;
		this.anchor = null;
		this.centerX = x;
		this.centerZ = z;
	}

	/** The view is of another preset: the middle is its spawn, wherever that is, and no island is fitted. */
	void returnToSpawn() {
		this.elsewhere = false;
		this.anchor = null;
		this.fit.manualZoom();
	}

	/** The spawn is at this block now. Returns whether the view has moved with it. */
	boolean followSpawn(int x, int z) {
		if (this.elsewhere || this.centerX() == x && this.centerZ() == z) return false;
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
