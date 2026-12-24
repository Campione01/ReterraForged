package raccoonman.reterraforged.client.gui.screen.hydrology;

import org.jetbrains.annotations.Nullable;
import org.joml.Vector2i;
import org.joml.Vector2ic;

import com.mojang.blaze3d.platform.Window;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;

/**
 * Where the screen's own hover texts go: beside the pointer as the game puts them, with the whole frame on the screen. The game's
 * placement keeps only the text on the screen, so the frame's outer line, four units past the text, can fall off the bottom or the
 * right edge; and at a GUI scale that does not divide the window, the last row of units is only partly shown.
 */
record HydrologyTooltipPositioner(int visibleWidth, int visibleHeight) implements ClientTooltipPositioner {
	/** The frame the game draws round a tooltip reaches this far past its text. */
	static final int EDGE = 4;
	/** How far the game puts a tooltip from the pointer. */
	private static final int OFFSET = 12;

	/** For the window as it is: the units shown in full, which can be one fewer than the screen's size. */
	static HydrologyTooltipPositioner of(@Nullable Minecraft minecraft) {
		if (minecraft == null) return new HydrologyTooltipPositioner(Integer.MAX_VALUE, Integer.MAX_VALUE);
		Window window = minecraft.getWindow();
		return new HydrologyTooltipPositioner(visible(window.getWidth(), window.getGuiScale()), visible(window.getHeight(), window.getGuiScale()));
	}

	/** The GUI units a window's pixels show in full. */
	static int visible(int pixels, double guiScale) {
		return (int) (pixels / guiScale);
	}

	@Override
	public Vector2ic positionTooltip(int screenWidth, int screenHeight, int mouseX, int mouseY, int width, int height) {
		int right = Math.min(screenWidth, this.visibleWidth);
		int bottom = Math.min(screenHeight, this.visibleHeight);
		int x = mouseX + OFFSET;
		if (x + width + EDGE > right) x = mouseX - OFFSET - width;
		return new Vector2i(clamp(x, width, right), clamp(mouseY - OFFSET, height, bottom));
	}

	/** Moves a frame onto the screen; one larger than the screen keeps its start, so its first line shows. */
	static int clamp(int start, int size, int end) {
		return Math.max(EDGE, Math.min(start, end - size - EDGE));
	}
}
