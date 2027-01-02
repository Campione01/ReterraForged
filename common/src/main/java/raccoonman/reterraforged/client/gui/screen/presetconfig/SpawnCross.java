package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;

/**
 * The spawn marker on both previews: an 11 x 11 pixel cross in its colour inside a one-pixel ink outline, so it reads on bright and
 * dark ground alike.
 */
final class SpawnCross {
	/** The selected spawn. */
	static final int SELECTED = 0xFFFF4040;
	/** Where the spawn search begins on a continent-centre spawn. */
	static final int SEARCH_START = 0xFFFFFF40;
	static final int OUTLINE = FluvialUiPalette.EDGE_OUTER;
	static final int ARM = 5;

	private SpawnCross() {
	}

	/** Draws the cross with its middle on a pixel of the window, counted from a widget at (left, top): a unit of the GUI can lie over several samples of the map. */
	static void drawAtPixel(GuiGraphics graphics, int left, int top, int x, int y, int scale, int color) {
		graphics.pose().pushPose();
		graphics.pose().translate(left + start(x, scale) / (float) scale, top + start(y, scale) / (float) scale, 0.0F);
		draw(FluvialCanvas.of(graphics, Minecraft.getInstance().font), 0, 0, color);
		graphics.pose().popPose();
	}

	/** The first pixel of the middle square, which is one unit wide, so that its middle lies on this pixel. */
	static int start(int pixel, int scale) {
		return pixel - scale / 2;
	}

	/** Draws the cross centred on the pixel (x, y): first the outline of both arms, then the arms over it. */
	static void draw(FluvialCanvas canvas, int x, int y, int color) {
		canvas.fill(x - ARM - 1, y - 1, x + ARM + 2, y + 2, OUTLINE);
		canvas.fill(x - 1, y - ARM - 1, x + 2, y + ARM + 2, OUTLINE);
		canvas.fill(x - ARM, y, x + ARM + 1, y + 1, color);
		canvas.fill(x, y - ARM, x + 1, y + ARM + 1, color);
	}
}
