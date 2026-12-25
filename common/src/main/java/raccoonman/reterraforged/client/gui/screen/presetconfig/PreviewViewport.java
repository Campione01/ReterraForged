package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/** Camera and controls carried between pages of a single preset. Never stored in the preset itself. */
final class PreviewViewport {
	final FitIslandView mapFit = new FitIslandView();
	final FitIslandView isometricFit = new FitIslandView();
	double mapZoom = 67.0D / 99.0D;
	double isometricZoom = mapZoom;
	RenderMode mapMode = RenderMode.BIOME_TYPE;
	RenderMode isometricMode = RenderMode.HYPSOMETRIC;
	@Nullable private PreviewPan.Centre browsed;

	void pan(int x, int z) {
		this.browsed = new PreviewPan.Centre(x, z);
	}

	PreviewPan.Centre center(int spawnX, int spawnZ) {
		return this.browsed == null ? new PreviewPan.Centre(spawnX, spawnZ) : this.browsed;
	}

	boolean navigate(int button, Supplier<PreviewPan.Centre> pick, Runnable refresh) {
		if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
			PreviewPan.Centre target = pick.get();
			if (target == null) return false;
			this.browsed = target;
		} else if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
			this.browsed = null;
		} else {
			return false;
		}
		refresh.run();
		return true;
	}
}
