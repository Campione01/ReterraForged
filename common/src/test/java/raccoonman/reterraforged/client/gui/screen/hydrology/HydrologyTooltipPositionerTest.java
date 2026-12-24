package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Vector2ic;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;

/**
 * Formal 530d8736, item 6: at GUI 599 x 379 (a 2396 x 1514 window at scale 4) the legend's hover text touched the bottom of the
 * screen and lost the lower line of its frame. The screen's hover texts keep the whole frame on the screen at any size.
 */
class HydrologyTooltipPositionerTest {
	// The game's size, the units shown in full and the window: the owner's 640 x 400, the finding's, the reference 768 x 480.
	private static final int[][] SIZES = { { 640, 400, 640, 400 }, { 599, 379, 599, 378 }, { 768, 480, 768, 480 } };
	// The legend's hover text (fourteen lines) and a one-line note.
	private static final int[][] TOOLTIPS = { { 260, 140 }, { 60, 8 } };

	@Test
	void everyFrameStaysOnTheScreenWithThePointerNearAnyEdge() {
		int checked = 0;
		for (int[] size : SIZES) {
			HydrologyTooltipPositioner positioner = new HydrologyTooltipPositioner(size[2], size[3]);
			for (int[] tooltip : TOOLTIPS) {
				for (int mouseX : near(size[0])) {
					for (int mouseY : near(size[1])) {
						Vector2ic placed = positioner.positionTooltip(size[0], size[1], mouseX, mouseY, tooltip[0], tooltip[1]);
						String at = size[0] + "x" + size[1] + " pointer " + mouseX + "," + mouseY + " tooltip " + tooltip[0] + "x" + tooltip[1] + " -> " + placed;
						assertTrue(placed.x() - HydrologyTooltipPositioner.EDGE >= 0 && placed.x() + tooltip[0] + HydrologyTooltipPositioner.EDGE <= size[2], at);
						assertTrue(placed.y() - HydrologyTooltipPositioner.EDGE >= 0 && placed.y() + tooltip[1] + HydrologyTooltipPositioner.EDGE <= size[3], at);
						checked++;
					}
				}
			}
		}
		assertEquals(SIZES.length * TOOLTIPS.length * 64, checked);
	}

	@Test
	void theGamesPlacementCutTheFrameAndIsKeptWhereItFits() {
		Vector2ic game = DefaultTooltipPositioner.INSTANCE.positionTooltip(599, 379, 200, 370, 260, 140);
		assertTrue(game.y() + 140 + HydrologyTooltipPositioner.EDGE > 378, "the game's placement lets the frame's lower line off the screen: " + game);
		HydrologyTooltipPositioner positioner = new HydrologyTooltipPositioner(599, 378);
		assertEquals(378 - 140 - HydrologyTooltipPositioner.EDGE, positioner.positionTooltip(599, 379, 200, 370, 260, 140).y());
		assertEquals(DefaultTooltipPositioner.INSTANCE.positionTooltip(599, 379, 100, 200, 260, 140), positioner.positionTooltip(599, 379, 100, 200, 260, 140),
			"away from the edges the hover text goes where the game puts it");
		assertEquals(400 - 12 - 260, new HydrologyTooltipPositioner(599, 378).positionTooltip(599, 379, 400, 200, 260, 140).x(),
			"near the right edge it goes left of the pointer, as the game's does");
	}

	@Test
	void aFrameLargerThanTheScreenKeepsItsFirstLine() {
		Vector2ic placed = new HydrologyTooltipPositioner(320, 120).positionTooltip(320, 120, 300, 110, 260, 200);
		assertEquals(HydrologyTooltipPositioner.EDGE, placed.y());
	}

	@Test
	void theUnitsShownInFullAreTheWindowsPixelsOverTheScale() {
		assertEquals(378, HydrologyTooltipPositioner.visible(1514, 4.0D), "the game counts 379, the last only half shown");
		assertEquals(400, HydrologyTooltipPositioner.visible(800, 2.0D));
		assertEquals(400, HydrologyTooltipPositioner.visible(2400, 6.0D));
		assertEquals(Integer.MAX_VALUE, HydrologyTooltipPositioner.of(null).visibleHeight());
	}

	// Pointer places along one side: at and next to both edges, a frame's reach from them, and the middle.
	private static int[] near(int size) {
		return new int[] { 0, 1, 4, 12, size / 2, size - 13, size - 5, size - 1 };
	}
}
