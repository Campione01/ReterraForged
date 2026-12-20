package raccoonman.reterraforged.client.gui.screen.presetconfig;

import org.joml.Vector2i;
import org.joml.Vector2ic;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
import net.minecraft.client.gui.screens.inventory.tooltip.MenuTooltipPositioner;

/**
 * Where a tall widget's tooltip goes. The game puts a tooltip that does not fit below its widget above it, which for a preview
 * nearly as tall as the screen is past the top edge. Such a tooltip goes next to the pointer instead, with every edge of its frame
 * on the screen; a tooltip taller than the screen keeps its top line.
 */
record ScreenEdgeTooltipPositioner(ScreenRectangle widget) implements ClientTooltipPositioner {
	/** The frame the game draws round a tooltip reaches this far past its text. */
	static final int EDGE = 4;

	@Override
	public Vector2ic positionTooltip(int screenWidth, int screenHeight, int mouseX, int mouseY, int width, int height) {
		Vector2ic beside = new MenuTooltipPositioner(this.widget).positionTooltip(screenWidth, screenHeight, mouseX, mouseY, width, height);
		if (inside(beside.y(), height, screenHeight)) return beside;
		Vector2ic atPointer = DefaultTooltipPositioner.INSTANCE.positionTooltip(screenWidth, screenHeight, mouseX, mouseY, width, height);
		return new Vector2i(atPointer.x(), clampTop(atPointer.y(), height, screenHeight));
	}

	static boolean inside(int top, int height, int screenHeight) {
		return top >= EDGE && top + height + EDGE <= screenHeight;
	}

	static int clampTop(int top, int height, int screenHeight) {
		return Math.max(EDGE, Math.min(top, screenHeight - height - EDGE));
	}
}
