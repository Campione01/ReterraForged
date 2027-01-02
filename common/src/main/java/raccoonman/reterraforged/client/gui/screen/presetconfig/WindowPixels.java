package raccoonman.reterraforged.client.gui.screen.presetconfig;

import net.minecraft.client.Minecraft;

/**
 * The pixels of the window behind the units of the GUI. A widget lies {@code scale} pixels to a unit; the mouse is given in shares of the
 * window's width and height, which are a little less than that to a unit where the scale does not divide them.
 *
 * @param mouseX pixels of the window to one unit of the mouse, from left to right
 * @param mouseY the same from the top down
 */
record WindowPixels(int scale, double mouseX, double mouseY) {
	// The way of a whole pixel to the units and back can end just below it.
	private static final double ROUNDING = 1.0E-6D;

	static WindowPixels now() {
		var window = Minecraft.getInstance().getWindow();
		return new WindowPixels((int) Math.max(1, Math.round(window.getGuiScale())), (double) window.getWidth() / window.getGuiScaledWidth(),
			(double) window.getHeight() / window.getGuiScaledHeight());
	}

	/** Where the mouse is in the units that the widgets lie in, not rounded. */
	double unitX(double x) {
		return x * this.mouseX / this.scale;
	}

	double unitY(double y) {
		return y * this.mouseY / this.scale;
	}

	/** The pixel under the mouse, from the left edge of a widget at {@code left}. */
	int fromLeft(double x, int left) {
		return (int) Math.floor(this.unitX(x) * this.scale + ROUNDING) - left * this.scale;
	}

	/** The same from its upper edge. */
	int fromTop(double y, int top) {
		return (int) Math.floor(this.unitY(y) * this.scale + ROUNDING) - top * this.scale;
	}

	/** The unit of the GUI that this pixel belongs to, from the left edge of a widget at {@code left}. */
	int unitFromLeft(double x, int left) {
		return Math.floorDiv(this.fromLeft(x, left), this.scale);
	}

	int unitFromTop(double y, int top) {
		return Math.floorDiv(this.fromTop(y, top), this.scale);
	}

	/** Where the mouse is, as a click gives it. A frame of the game has it cut to whole units, which hides all but one pixel of each. */
	static double exactX(int shown) {
		var minecraft = Minecraft.getInstance();
		return exact(shown, minecraft.mouseHandler.xpos() * minecraft.getWindow().getGuiScaledWidth() / minecraft.getWindow().getScreenWidth());
	}

	static double exactY(int shown) {
		var minecraft = Minecraft.getInstance();
		return exact(shown, minecraft.mouseHandler.ypos() * minecraft.getWindow().getGuiScaledHeight() / minecraft.getWindow().getScreenHeight());
	}

	/** A frame that has the mouse elsewhere, as under another screen, keeps it there. */
	static double exact(int shown, double mouse) {
		return (int) mouse == shown ? mouse : shown;
	}
}
