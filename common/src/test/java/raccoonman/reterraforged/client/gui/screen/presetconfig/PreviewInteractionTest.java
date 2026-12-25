package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetEditorPage.PreviewZoomSlider;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class PreviewInteractionTest {
	private TestScreen screen;
	private WorldSettingsPage world;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@BeforeEach
	void setup() {
		this.screen = new TestScreen();
		this.world = new WorldSettingsPage(this.screen, entry());
		this.screen.open(this.world);
	}

	private static PresetEntry entry() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		return new PresetEntry(Component.literal("Preview"), preset, false, button -> {});
	}

	@Test
	void selectionUpdatesTheRealCycleButtonAndNavigationDoesNotChangeSpawn() {
		var properties = this.world.preset.getPreset().world().properties;
		properties.spawnType = SpawnType.CONTINENT_CENTER;
		var control = this.world.createSpawnControl(properties);
		var target = new PreviewPan.Centre(1024, -768);
		assertTrue(this.world.navigatePreview(GLFW.GLFW_MOUSE_BUTTON_RIGHT, () -> target));
		assertEquals(target, this.world.viewport.center(45, 99));
		assertEquals(SpawnType.CONTINENT_CENTER, control.getValue());
		assertEquals(SpawnType.CONTINENT_CENTER, properties.spawnType);
		assertFalse(this.world.navigatePreview(GLFW.GLFW_MOUSE_BUTTON_RIGHT, () -> null));
		assertFalse(this.world.navigatePreview(GLFW.GLFW_MOUSE_BUTTON_LEFT, () -> fail("left click is for dragging/selection")));
		assertEquals(target, this.world.viewport.center(45, 99));
		assertTrue(this.world.selectPreviewSpawn(-74, 86));
		assertEquals(SpawnType.USER_SELECTED, control.getValue());
		assertEquals(SpawnType.USER_SELECTED, properties.spawnType);
		assertTrue(this.world.navigatePreview(GLFW.GLFW_MOUSE_BUTTON_MIDDLE, () -> fail("reset works over empty pixels")));
		assertEquals(new PreviewPan.Centre(-74, 86), this.world.viewport.center(properties.spawnX, properties.spawnZ));
		assertTrue(this.world.navigatePreview(GLFW.GLFW_MOUSE_BUTTON_RIGHT, () -> target));
		assertEquals(-74, properties.spawnX);
		assertEquals(86, properties.spawnZ);
	}

	@Test
	void bothWidgetsRouteMouseEventsOnlyWithinThePreviewAndKeepLeftDrag() {
		for (boolean isometric : new boolean[] {false, true}) {
			var drags = new AtomicInteger();
			var refreshes = new AtomicInteger();
			var zoom = new PreviewZoomSlider(this.world.viewport, isometric, refreshes::incrementAndGet);
			var widget = this.world.new PreviewButton(10, 20, 100, 100) {
				@Override PreviewZoomSlider slider() { return zoom; }
				@Override void beginPan(double x, double y) { drags.incrementAndGet(); }
				@Override PreviewPan.Centre pick(int x, int y) { return x < 20 ? null : new PreviewPan.Centre(x * 2, -y); }
			};
			assertFalse(widget.mouseClicked(0, 0, GLFW.GLFW_MOUSE_BUTTON_RIGHT));
			assertFalse(widget.mouseClicked(12, 45, GLFW.GLFW_MOUSE_BUTTON_RIGHT));
			assertTrue(widget.mouseClicked(25, 45, GLFW.GLFW_MOUSE_BUTTON_RIGHT));
			assertEquals(new PreviewPan.Centre(50, -45), this.world.viewport.center(1, 2));
			assertTrue(widget.mouseClicked(12, 45, GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
			assertEquals(new PreviewPan.Centre(1, 2), this.world.viewport.center(1, 2));
			assertTrue(widget.mouseClicked(25, 45, GLFW.GLFW_MOUSE_BUTTON_LEFT));
			assertEquals(1, drags.get());
			assertFalse(widget.mouseScrolled(0, 0, 0, 1));
			assertFalse(widget.mouseScrolled(25, 45, 1, 0));
			assertTrue(widget.mouseScrolled(25, 45, 0, 1));
			assertEquals(1, refreshes.get());
		}
	}

	@Test
	void wheelCommitsBeforeRefreshAndSurvivesPageRebuildIndependentlyForBothPanes() {
		var view = this.world.viewport;
		double original = view.mapZoom;
		var calls = new AtomicInteger();
		var map = new PreviewZoomSlider(view, false, () -> {
			assertEquals(original + 0.05D, view.mapZoom);
			calls.incrementAndGet();
		});
		var iso = new PreviewZoomSlider(view, true, calls::incrementAndGet);
		assertFalse(map.scroll(0));
		assertTrue(map.scroll(1));
		assertTrue(iso.scroll(-1));
		assertEquals(2, calls.get());
		view.pan(-100, 400);
		var next = new SurfaceSettingsPage(this.screen, this.world.preset);
		this.screen.setPage(next);
		assertEquals(new PreviewPan.Centre(-100, 400), next.viewport.center(0, 0));
		assertEquals(original + 0.05D, new PreviewZoomSlider(next.viewport, false, () -> {}).getValue());
		assertEquals(original - 0.05D, new PreviewZoomSlider(next.viewport, true, () -> {}).getValue());
	}

	@Test
	void wheelAtLimitLeavesFitOnlyOnAnActualVerticalGesture() {
		var view = this.world.viewport;
		view.mapZoom = 0;
		view.mapFit.fit(new FitIslandView.Choice(1, 65536));
		var calls = new AtomicInteger();
		var slider = new PreviewZoomSlider(view, false, calls::incrementAndGet);
		assertFalse(slider.scroll(0));
		assertTrue(view.mapFit.fitted());
		assertTrue(slider.scroll(-1));
		assertFalse(view.mapFit.fitted());
		assertTrue(slider.scroll(-1));
		assertEquals(1, calls.get());
		assertEquals(0.0D, view.mapZoom);
	}

	@Test
	void firstFramePixelsSurvivePageChangeAndResizeButNotAnotherPreset() {
		int[] pixels = {1, 2, 3, 4};
		this.screen.setPreviewPixels(pixels);
		this.screen.setPreview3DPixels(2, 2, pixels);
		this.screen.setPage(new SurfaceSettingsPage(this.screen, this.world.preset));
		assertArrayEquals(pixels, this.screen.getPreviewPixels(4));
		assertArrayEquals(pixels, this.screen.getPreview3DPixels(2, 2));
		assertArrayEquals(new int[] {1, 1, 2, 2, 3, 3, 4, 4}, this.screen.getPreview3DPixels(4, 2));
		this.screen.setPage(new WorldSettingsPage(this.screen, entry()));
		assertNull(this.screen.getPreviewPixels(4));
		assertNull(this.screen.getPreview3DPixels(2, 2));
	}

	private static final class TestScreen extends PresetConfigScreen {
		TestScreen() {
			super(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), Runnable::run, Runnable::run, null);
		}

		void open(WorldSettingsPage page) {
			this.currentPage = page;
		}

		@Override public void rebuildWidgets() { /* No GPU context in unit tests. */ }
	}
}
