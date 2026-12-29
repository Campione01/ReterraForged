package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The view of the preview: the player looks around without moving the spawn, and the view stays from tab to tab. */
class PreviewViewTest {
	private static final MapViews.Offer ALL = new MapViews.Offer(true, true, true), NO_MODS = new MapViews.Offer(false, true, true);
	private static final PreviewPan.Centre SPAWN = new PreviewPan.Centre(100, -200);
	private static final PreviewPan.Centre PLACE = new PreviewPan.Centre(1024, -768);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theViewStaysAtTheSpawnUntilThePlayerLooksElsewhere() {
		var view = new PreviewView();
		assertFalse(view.followSpawn(0, 0), "already there");
		assertTrue(view.followSpawn(100, -200));
		assertFalse(view.followSpawn(100, -200));
		assertTrue(view.followSpawn(300, 40), "the spawn has moved");
		view.look(-5, 6);
		assertFalse(view.followSpawn(900, 900));
		assertCentre(-5, 6, view);
	}

	@Test
	void theRightButtonLooksAroundAndTheMiddleOneReturnsToTheSpawn() {
		var view = new PreviewView();
		view.followSpawn(SPAWN.x(), SPAWN.z());
		assertTrue(view.click(GLFW.GLFW_MOUSE_BUTTON_RIGHT, () -> PLACE, () -> SPAWN));
		assertCentre(PLACE.x(), PLACE.z(), view);
		assertFalse(view.click(GLFW.GLFW_MOUSE_BUTTON_RIGHT, () -> null, () -> SPAWN), "no ground under the mouse");
		assertFalse(view.click(GLFW.GLFW_MOUSE_BUTTON_LEFT, () -> SPAWN, () -> SPAWN), "that one drags and sets the spawn");
		assertCentre(PLACE.x(), PLACE.z(), view);
		assertTrue(view.click(GLFW.GLFW_MOUSE_BUTTON_MIDDLE, () -> null, () -> SPAWN), "also beside the ground");
		assertCentre(SPAWN.x(), SPAWN.z(), view);
		assertTrue(view.followSpawn(7, 8), "and stays with the spawn again");
	}

	@Test
	void anotherPresetIsSeenAtItsSpawnWithTheSameZoomAndColours() {
		var view = new PreviewView();
		view.look(PLACE.x(), PLACE.z());
		view.zoom = 0.25D;
		view.mode = RenderMode.TEMPERATURE;
		view.isometric = true;
		view.fit.fit(new FitIslandView.Choice(1, 43_264));
		view.returnToSpawn();
		assertTrue(view.followSpawn(SPAWN.x(), SPAWN.z()));
		assertCentre(SPAWN.x(), SPAWN.z(), view);
		assertFalse(view.fit.fitted(), "the island belongs to the other preset");
		assertEquals(0.25D, view.zoom);
		assertEquals(RenderMode.TEMPERATURE, view.mode);
		assertTrue(view.isometric);
	}

	@Test
	void theWheelKeepsTheBlockUnderTheMouse() {
		var view = new PreviewView();
		view.followSpawn(SPAWN.x(), SPAWN.z());
		var map = new PreviewMapStandIn(view);
		var block = map.shown(90, -60);
		assertTrue(map.turn(1.0D, 90, -60));
		assertPoint(block, map.viewed(90, -60), 1.0E-3D, "under the mouse after the zoom");
		assertPoint(block, map.shown(90, -60), 1.0E-3D, "the picture on display has not jumped");
		assertFalse(view.followSpawn(SPAWN.x(), SPAWN.z()), "the middle has left the spawn");
		map.frameArrives();
		assertPoint(block, map.shown(90, -60), 0.5D, "and in the new picture");
		double x = view.exactX(), z = view.exactZ();
		assertTrue(map.slider.scroll(1.0D, null, 140, 0, map::viewLens), "beside the land");
		assertEquals(x, view.exactX(), "about the middle");
		assertEquals(z, view.exactZ());
	}

	@Test
	void aTurnPastAnEndOfTheZoomMovesNothing() {
		var view = new PreviewView();
		view.zoom = 0.97D;
		view.followSpawn(SPAWN.x(), SPAWN.z());
		var map = new PreviewMapStandIn(view);
		assertTrue(map.turn(1.0D, 90, -60));
		assertEquals(1.0D, view.zoom);
		assertTrue(view.exactX() != SPAWN.x(), "the last step still zooms about the mouse");
		double x = view.exactX(), z = view.exactZ();
		assertTrue(map.turn(1.0D, -100, 80));
		assertEquals(1.0D, view.zoom);
		assertEquals(x, view.exactX());
		assertEquals(z, view.exactZ());

		var far = new PreviewView();
		far.zoom = 0.0D;
		far.followSpawn(SPAWN.x(), SPAWN.z());
		assertTrue(new PreviewMapStandIn(far).turn(-1.0D, 90, -60));
		assertEquals(0.0D, far.zoom);
		assertTrue(far.followSpawn(7, 8), "nothing has moved, so the view still follows the spawn");
	}

	@Test
	void aFastTurnOfSeveralStepsDoesNotDrift() {
		var view = new PreviewView();
		view.followSpawn(SPAWN.x(), SPAWN.z());
		var map = new PreviewMapStandIn(view);
		var block = map.shown(77, -53);
		for (int step = 0; step < 6; step++) {
			assertTrue(map.turn(-1.0D, 77, -53));
			// One frame comes in the middle of the turn, the rest is read from it.
			if (step == 2) map.frameArrives();
		}
		assertPoint(block, map.viewed(77, -53), 0.01D, "six steps out");
		for (int step = 0; step < 6; step++) assertTrue(map.turn(1.0D, 77, -53));
		assertEquals(SPAWN.x(), view.exactX(), 0.01D, "and six back");
		assertEquals(SPAWN.z(), view.exactZ(), 0.01D);
	}

	@Test
	void theColoursStayFromTabToTabAndTheMapOfTheModsComesWhereThePlayerHasNoOtherView() {
		assertEquals(RenderMode.BIOME_TYPE, MapViews.opening(null, false));
		assertEquals(RenderMode.BIOME_MOD, MapViews.opening(null, true));
		assertEquals(RenderMode.TEMPERATURE, MapViews.opening(RenderMode.TEMPERATURE, true));
		assertEquals(RenderMode.TEMPERATURE, MapViews.opening(RenderMode.TEMPERATURE, false));
		assertEquals(RenderMode.BIOME_TYPE, MapViews.button(() -> NO_MODS, MapViews.opening(RenderMode.BIOME_MOD, false), (button, value) -> { }).getValue());
	}

	@Test
	void anotherWindowSizeKeepsTheViewOnDisplay() {
		assertEquals(RenderMode.BIOME_MOD, MapViews.laidOut(null, null, true), "the editor opens");
		for (RenderMode view : new RenderMode[] { RenderMode.BIOME_TYPE, RenderMode.BIOME_MOD, RenderMode.TEMPERATURE }) {
			CycleButton<RenderMode> before = MapViews.button(() -> ALL, view, (button, value) -> { });
			assertEquals(view, MapViews.button(() -> ALL, MapViews.laidOut(before, view, true), (button, value) -> { }).getValue());
		}
		CycleButton<RenderMode> mods = MapViews.button(() -> ALL, RenderMode.BIOME_MOD, (button, value) -> { });
		assertEquals(RenderMode.BIOME_TYPE, MapViews.button(() -> NO_MODS, MapViews.laidOut(mods, null, false), (button, value) -> { }).getValue(), "where there is no such view any more");
	}

	@Test
	void theSpawnButtonOfTheWorldTabFollowsASpawnSetOnTheMap() {
		var preset = TestContexts.preset();
		preset.world().properties.spawnType = SpawnType.CONTINENT_CENTER;
		var group = new WorldGroup(new EditorStandIn(preset));
		var button = (CycleButton<?>) EditorStandIn.row(EditorStandIn.rows(group), RTFTranslationKeys.GUI_BUTTON_SPAWN_TYPE);
		assertEquals(SpawnType.CONTINENT_CENTER, button.getValue());
		group.spawnSelected();
		assertEquals(SpawnType.USER_SELECTED, button.getValue());
	}

	private static void assertPoint(PreviewPan.Anchor expected, PreviewPan.Anchor actual, double tolerance, String what) {
		assertEquals(expected.x(), actual.x(), tolerance, what + ", x");
		assertEquals(expected.z(), actual.z(), tolerance, what + ", z");
	}

	private static void assertCentre(int x, int z, PreviewView view) {
		assertEquals(new PreviewPan.Centre(x, z), new PreviewPan.Centre(view.centerX(), view.centerZ()));
	}
}
