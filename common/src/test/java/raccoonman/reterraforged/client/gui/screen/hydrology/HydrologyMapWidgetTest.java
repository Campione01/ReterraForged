package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Mouse and keyboard on the map: a click picks, a drag pans, scrolling and +/- zoom, arrows pan, Enter picks the cross. */
class HydrologyMapWidgetTest {
	private static final int SIDE = 256;
	private final List<int[]> picks = new ArrayList<>();
	private final HydrologyMapView view = new HydrologyMapView(HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D);
	private final HydrologyMapWidget map = new HydrologyMapWidget(new HydrologyScreenModel(HydrologyAvailability.AVAILABLE), this.view,
		(x, z) -> this.picks.add(new int[] { x, z }));

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	HydrologyMapWidgetTest() {
		this.map.setRectangle(SIDE, SIDE, 10, 20);
	}

	@Test
	void aClickPicksTheBlockUnderThePointer() {
		this.map.mouseClicked(10 + 64, 20 + 192, 0);
		this.map.mouseReleased(10 + 64, 20 + 192, 0);
		assertEquals(1, this.picks.size());
		assertEquals(HydrologyLimits.TILE_BLOCKS / 4, this.picks.getFirst()[0]);
		assertEquals(HydrologyLimits.TILE_BLOCKS * 3 / 4, this.picks.getFirst()[1]);
	}

	@Test
	void aShakyClickIsStillAClick() {
		this.map.mouseClicked(100, 100, 0);
		this.map.mouseDragged(101, 101, 0, 1, 1);
		this.map.mouseReleased(101, 101, 0);
		assertEquals(1, this.picks.size(), "a shake is a click");
		assertEquals(HydrologyLimits.TILE_BLOCKS / 2.0D, this.view.centerX(), "a shake does not pan");
	}

	@Test
	void aDragPansAndPicksNothing() {
		this.map.mouseClicked(100, 100, 0);
		this.map.mouseDragged(110, 100, 0, 10, 0);
		this.map.mouseDragged(132, 100, 0, 22, 0);
		this.map.mouseReleased(132, 100, 0);
		assertTrue(this.picks.isEmpty(), "a drag picks nothing");
		assertEquals(HydrologyLimits.TILE_BLOCKS / 2.0D - 32.0D / SIDE * HydrologyLimits.TILE_BLOCKS, this.view.centerX(), 1e-9,
			"the ground follows the pointer");
	}

	@Test
	void otherButtonsAndClicksOutsideAreNotTheMaps() {
		assertFalse(this.map.mouseClicked(100, 100, 1));
		assertFalse(this.map.mouseClicked(5, 5, 0));
		assertFalse(this.map.mouseReleased(100, 100, 0));
		assertTrue(this.picks.isEmpty());
	}

	@Test
	void scrollingZoomsAboutThePointer() {
		double blockX = this.view.blockX(0.25D), blockZ = this.view.blockZ(0.75D);
		assertTrue(this.map.mouseScrolled(10 + 64, 20 + 192, 0, 1));
		assertEquals(HydrologyLimits.TILE_BLOCKS / 2, this.view.span());
		assertEquals(blockX, this.view.blockX(0.25D), 1e-9);
		assertEquals(blockZ, this.view.blockZ(0.75D), 1e-9);
		assertTrue(this.map.mouseScrolled(10 + 64, 20 + 192, 0, -1));
		assertEquals(HydrologyLimits.TILE_BLOCKS, this.view.span());
		assertFalse(this.map.mouseScrolled(5, 5, 0, 1), "scrolling beside the map is someone else's");
	}

	@Test
	void theKeyboardPansZoomsAndPicksOnlyWhenTheMapHasFocus() {
		assertFalse(this.map.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0), "keys reach the map only with focus");
		this.map.setFocused(true);
		double x = this.view.centerX();
		assertTrue(this.map.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0));
		assertEquals(x + this.view.span() / 8.0D, this.view.centerX(), 1e-9);
		assertTrue(this.map.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0));
		assertTrue(this.map.keyPressed(GLFW.GLFW_KEY_EQUAL, 0, 0));
		assertEquals(HydrologyLimits.TILE_BLOCKS / 2, this.view.span());
		assertTrue(this.map.keyPressed(GLFW.GLFW_KEY_MINUS, 0, 0));
		assertEquals(HydrologyLimits.TILE_BLOCKS, this.view.span());
		assertTrue(this.map.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
		assertEquals(List.of((int) Math.floor(this.view.centerX()), (int) Math.floor(this.view.centerZ())),
			List.of(this.picks.getLast()[0], this.picks.getLast()[1]));
		assertFalse(this.map.keyPressed(GLFW.GLFW_KEY_A, 0, 0), "other keys go on to the screen");
	}

	@Test
	void anInactiveMapTakesNoInput() {
		this.map.active = false;
		assertFalse(this.map.mouseClicked(100, 100, 0));
		assertFalse(this.map.mouseScrolled(100, 100, 0, 1));
		this.map.setFocused(true);
		assertFalse(this.map.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
		assertTrue(this.picks.isEmpty());
	}
}
