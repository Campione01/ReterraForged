package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * How the preview looks at the land: the block in its middle, the zoom, the colours, and whether it is flat or 3D. Both kinds share it. The
 * middle is the spawn, wherever that goes, until the player looks elsewhere.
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
	private int centerX;
	private int centerZ;
	private boolean elsewhere;

	int centerX() {
		return this.centerX;
	}

	int centerZ() {
		return this.centerZ;
	}

	void look(int x, int z) {
		this.elsewhere = true;
		this.centerX = x;
		this.centerZ = z;
	}

	private void lookAtSpawn(int x, int z) {
		this.elsewhere = false;
		this.centerX = x;
		this.centerZ = z;
	}

	/** The view is of another preset: the middle is its spawn, wherever that is, and no island is fitted. */
	void returnToSpawn() {
		this.elsewhere = false;
		this.fit.manualZoom();
	}

	/** The spawn is at this block now. Returns whether the view has moved with it. */
	boolean followSpawn(int x, int z) {
		if (this.elsewhere || this.centerX == x && this.centerZ == z) return false;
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
