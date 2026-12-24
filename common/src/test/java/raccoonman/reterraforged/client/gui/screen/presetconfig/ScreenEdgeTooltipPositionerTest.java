package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Vector2ic;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.inventory.tooltip.MenuTooltipPositioner;

/**
 * E4: at 4K (GUI 767 x 470) the hover text of a preview under the calculation's panel had its top cut off: the game puts a tooltip
 * that does not fit below its widget above it, past the screen's top. The preview's hover text stays on the screen.
 */
class ScreenEdgeTooltipPositionerTest {
	private static final int WIDTH = 767;
	private static final int HEIGHT = 470;
	// Frame 1104: the 2D preview at that size and its eight-line hover text during a run.
	private static final ScreenRectangle PREVIEW = new ScreenRectangle(9, 101, 208, 210);
	private static final int TOOLTIP_WIDTH = 206;
	private static final int TOOLTIP_HEIGHT = 92;

	@Test
	void aTallPreviewsHoverTextStaysOnTheScreen() {
		for (int mouseY = PREVIEW.top(); mouseY < PREVIEW.bottom(); mouseY += 8) {
			for (int mouseX : new int[] {PREVIEW.left() + 2, PREVIEW.left() + 120, PREVIEW.right() - 2}) {
				Vector2ic placed = new ScreenEdgeTooltipPositioner(PREVIEW).positionTooltip(WIDTH, HEIGHT, mouseX, mouseY, TOOLTIP_WIDTH, TOOLTIP_HEIGHT);
				String at = mouseX + "," + mouseY + " -> " + placed;
				assertTrue(placed.y() >= ScreenEdgeTooltipPositioner.EDGE, at);
				assertTrue(placed.y() + TOOLTIP_HEIGHT + ScreenEdgeTooltipPositioner.EDGE <= HEIGHT, at);
				assertTrue(placed.x() >= ScreenEdgeTooltipPositioner.EDGE && placed.x() + TOOLTIP_WIDTH + ScreenEdgeTooltipPositioner.EDGE <= WIDTH, at);
			}
		}
	}

	@Test
	void theGamesPlacementIsWhatCutItAndIsKeptWhereItFits() {
		Vector2ic game = new MenuTooltipPositioner(PREVIEW).positionTooltip(WIDTH, HEIGHT, 47, 108, TOOLTIP_WIDTH, TOOLTIP_HEIGHT);
		assertTrue(game.y() < 0, "the game's placement goes past the top: " + game);
		ScreenRectangle button = new ScreenRectangle(9, 60, 208, 20);
		Vector2ic below = new MenuTooltipPositioner(button).positionTooltip(WIDTH, HEIGHT, 47, 70, TOOLTIP_WIDTH, TOOLTIP_HEIGHT);
		assertEquals(below, new ScreenEdgeTooltipPositioner(button).positionTooltip(WIDTH, HEIGHT, 47, 70, TOOLTIP_WIDTH, TOOLTIP_HEIGHT),
			"a short widget's tooltip goes where the game puts it");
	}

	@Test
	void aTooltipTallerThanTheScreenKeepsItsTopLine() {
		Vector2ic placed = new ScreenEdgeTooltipPositioner(PREVIEW).positionTooltip(WIDTH, 120, 47, 108, TOOLTIP_WIDTH, 200);
		assertEquals(ScreenEdgeTooltipPositioner.EDGE, placed.y());
	}
}
