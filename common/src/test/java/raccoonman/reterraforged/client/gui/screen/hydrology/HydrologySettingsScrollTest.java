package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.world.worldgen.TestContexts;

// The settings tab keeps every control reachable on a short screen: it shows them, or scrolls to them.
class HydrologySettingsScrollTest {
	private static final int[][] SIZES = { { 320, 240 }, { 360, 262 }, { 400, 300 }, { 427, 240 }, { 480, 270 }, { 640, 360 }, { 640, 400 }, { 1920, 1080 } };
	private final AtomicLong clock = new AtomicLong(1_750_000_200_000L);

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	private HydrologyScreen open(int width, int height) {
		return this.open(width, height, new RecordingHook());
	}

	private HydrologyScreen open(int width, int height, RecordingHook hook) {
		HydrologyScreen screen = new HydrologyScreen(null, hook, 0.0D, 0.0D, this.clock::get);
		screen.width = width;
		screen.height = height;
		screen.font = HydrologyScreenTest.font();
		screen.init();
		screen.selectTab(screen.settingsTab());
		screen.tick();
		return screen;
	}

	private static List<AbstractWidget> controls(HydrologyScreen.SettingsTab tab) {
		List<AbstractWidget> all = new ArrayList<>(List.of(tab.startAhead, tab.busy, tab.idle, tab.fastMode, tab.quality));
		all.addAll(tab.idleControls());
		return all;
	}

	// The controls that show at some scroll position, each wholly inside the tab body when it does.
	private static Set<AbstractWidget> reachable(HydrologyScreen screen) {
		var tab = screen.settingsTab();
		var body = screen.layout().body();
		Set<AbstractWidget> seen = new LinkedHashSet<>();
		int guard = 0;
		while (tab.scrollBy(-1) && guard++ < 100) {
		}
		do {
			for (AbstractWidget control : controls(tab)) {
				if (control.visible) {
					String where = screen.width + "x" + screen.height + " " + control.getRectangle() + " in " + body;
					assertTrue(control.getX() >= body.x() && control.getRight() <= body.right() && control.getY() >= body.y() && control.getBottom() <= body.bottom(), where);
					seen.add(control);
				}
			}
		} while (tab.scrollBy(1) && guard++ < 200);
		assertTrue(guard < 100, "scrolling ends");
		return seen;
	}

	@Test
	void everyControlIsShownOrScrolledToAtTheNarrowSizes() {
		for (int[] size : SIZES) {
			HydrologyScreen screen = this.open(size[0], size[1]);
			Set<AbstractWidget> seen = reachable(screen);
			for (AbstractWidget control : controls(screen.settingsTab())) {
				assertTrue(seen.contains(control), size[0] + "x" + size[1] + " cannot reach " + control.getClass().getSimpleName() + " " + control.getMessage().getString());
			}
		}
	}

	// 400 x 300 has the compact column beside the map: the sliders stack, one to a row, beside the scrollbar, and the idle block
	// keeps its two pairs under them.
	@Test
	void at400x300TheCompactColumnStacksItsSlidersAndKeepsTheIdlePairs() {
		HydrologyScreen screen = this.open(400, 300);
		assertEquals(HydrologyLayout.Mode.COMPACT, screen.layout().mode());
		var tab = screen.settingsTab();
		var body = screen.layout().body();
		assertEquals(0, tab.scroll());
		assertTrue(tab.scrollable());
		for (AbstractWidget slider : List.of(tab.startAhead, tab.busy, tab.idle)) {
			assertEquals(body.x(), slider.getX());
			assertEquals(body.width() - HydrologyScreen.SettingsTab.SCROLLBAR, slider.getWidth(), "one to a row beside the scrollbar");
		}
		assertTrue(tab.busy.getBottom() < tab.idle.getY(), "the worker sliders stack");
		assertTrue(tab.fastMode.getBottom() <= tab.quality.getY() || tab.fastMode.getRight() < tab.quality.getX());
		assertEquals(tab.idleEnabled.getY(), tab.idleNeighbours.getY(), "the idle controls pair up");
		assertTrue(tab.idleEnabled.getRight() < tab.idleNeighbours.getX());
		assertEquals(tab.idleTarget.getY(), tab.idleDuty.getY());
		assertTrue(tab.idleEnabled.getY() > tab.quality.getBottom());
	}

	@Test
	void at360x262TheColumnScrollsAndTheQualityButtonIsOneWheelStepAway() {
		HydrologyScreen screen = this.open(360, 262);
		var tab = screen.settingsTab();
		assertTrue(tab.scrollable());
		assertTrue(tab.startAhead.visible, "the top control shows first");
		int before = tab.scroll();
		assertEquals(0, before);
		assertTrue(screen.mouseScrolled(screen.layout().body().x() + 10, screen.layout().body().y() + 10, 0.0D, -1.0D), "the wheel scrolls down");
		assertTrue(tab.scroll() > 0);
		assertTrue(screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_UP, 0, 0), "Page Up scrolls back");
		assertEquals(0, tab.scroll());
		assertFalse(screen.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D), "the wheel outside the body does nothing");
	}

	// Seen live at 360x262: the wheel and Page Up and Down scrolled the column, but a drag on its scroll bar did nothing. The thumb
	// now follows a drag, settling on whole steps or the end, and a press on the track above or below it moves a page.
	@Test
	void at360x262TheScrollBarDragsAndItsTrackPages() {
		HydrologyScreen screen = this.open(360, 262);
		var tab = screen.settingsTab();
		int max = tab.maxScroll();
		assertTrue(max > HydrologyScreen.SettingsTab.STEP, "more than one step to scroll");
		HydrologyLayout.Rect track = tab.track();
		HydrologyLayout.Rect thumb = tab.thumb();
		assertEquals(track.y(), thumb.y(), "the thumb starts at the top");
		double x = track.x() + track.width() / 2.0D;
		int left = org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;

		assertTrue(screen.mouseClicked(x, track.bottom() - 1, left), "a press on the track below the thumb is taken");
		int page = Math.max(1, track.height() / HydrologyScreen.SettingsTab.STEP) * HydrologyScreen.SettingsTab.STEP;
		assertEquals(Math.min(max, page), tab.scroll(), "it moved a page");
		screen.mouseReleased(x, track.bottom() - 1, left);
		assertFalse(screen.mouseDragged(x, track.y(), left, 0.0D, -50.0D), "a track press holds no drag");
		assertTrue(screen.mouseClicked(x, track.y(), left), "a press on the track above the thumb");
		assertEquals(0, tab.scroll(), "and a page back up");
		screen.mouseReleased(x, track.y(), left);

		thumb = tab.thumb();
		double grab = thumb.y() + 3;
		assertTrue(screen.mouseClicked(x, grab, left), "a press on the thumb");
		assertEquals(0, tab.scroll(), "a press on the thumb does not move it");
		assertTrue(screen.mouseDragged(x, grab + track.height(), left, 0.0D, track.height()), "the drag is the scroll bar's");
		assertEquals(max, tab.scroll(), "dragged to the bottom: the end of the notes");
		assertEquals(track.bottom(), tab.thumb().bottom(), "the thumb sits at the bottom");
		assertTrue(screen.mouseDragged(x, grab - track.height(), left, 0.0D, -track.height()));
		assertEquals(0, tab.scroll(), "dragged to the top");
		int travel = track.height() - thumb.height();
		assertTrue(screen.mouseDragged(x, grab + travel / 2.0D, left, 0.0D, travel / 2.0D));
		int middle = tab.scroll();
		assertTrue(middle > 0 && middle < max, "halfway: " + middle);
		assertTrue(middle % HydrologyScreen.SettingsTab.STEP == 0, "the column settles on a whole step: " + middle);
		assertTrue(screen.mouseReleased(x, grab + travel / 2.0D, left), "the release ends the drag");
		assertFalse(screen.mouseDragged(x, grab + track.height(), left, 0.0D, track.height()), "no drag after the release");
		assertEquals(middle, tab.scroll());

		HydrologyScreen roomy = this.open(768, 480);
		assertEquals(HydrologyLayout.Rect.EMPTY, roomy.settingsTab().track(), "no scroll bar where nothing scrolls");
	}

	@Test
	void aRoomyScreenDoesNotScroll() {
		// 768x480 is a 3840x2400 display at GUI scale 5.
		for (int[] size : new int[][] { { 768, 480 }, { 1920, 1080 } }) {
			HydrologyScreen screen = this.open(size[0], size[1]);
			String where = size[0] + "x" + size[1];
			assertFalse(screen.settingsTab().scrollable(), where);
			assertFalse(screen.mouseScrolled(screen.layout().body().x() + 5, screen.layout().body().y() + 5, 0.0D, -1.0D), where);
			assertEquals(0, screen.settingsTab().scroll(), where);
			for (AbstractWidget control : controls(screen.settingsTab())) {
				assertTrue(control.visible, where + " " + control.getMessage().getString());
			}
		}
	}

	// The notes under the controls (effective workers, idle state, node budget, saving) count as content: at 400x300 the nine
	// controls fill the column exactly, and the notes below them must still be reachable.
	@Test
	void theLastHelpLineIsReachableAsWellAsEveryControl() {
		for (int[] size : new int[][] { { 400, 300 }, { 360, 262 }, { 320, 240 } }) {
			HydrologyScreen screen = this.open(size[0], size[1]);
			var tab = screen.settingsTab();
			String where = size[0] + "x" + size[1];
			assertTrue(tab.contentEnd() > screen.layout().body().height(), where + " the notes lie below the column");
			assertTrue(tab.scrollable(), where + " scrolls to the notes");
			int guard = 0;
			while (tab.scrollBy(1) && guard++ < 100) {
			}
			assertTrue(tab.contentEnd() - tab.scroll() <= screen.layout().body().height(), where + " the end of the last line is in the column");
			Set<AbstractWidget> seen = reachable(screen);
			for (AbstractWidget control : controls(tab)) {
				assertTrue(seen.contains(control), where + " cannot reach " + control.getMessage().getString());
			}
		}
	}

	// The screen sends keys to the focused widget whether it is shown or not (ContainerEventHandler.keyPressed), and
	// AbstractSliderButton.keyPressed does not look at visibility: a slider scrolled out of sight must lose the focus and refuse keys.
	@Test
	void aSliderScrolledOutOfSightLosesTheFocusAndWritesNothing() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(400, 300, hook);
		var slider = screen.settingsTab().startAhead;
		assertTrue(slider.visible);
		int value = slider.intValue();
		focus(screen, slider);
		assertSame(slider, screen.getFocused());
		int sent = hook.controls.size();
		assertTrue(screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_DOWN, 0, 0));
		assertFalse(slider.visible, "one page down scrolls the first control out of the column");
		assertNotSame(slider, screen.getFocused(), "it gave up the focus");
		screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertEquals(value, slider.intValue());
		assertEquals(sent, hook.controls.size(), "nothing was sent");
	}

	// A hidden control is not under the pointer, so the release of a drag that began before it scrolled away never reaches it (and if it
	// did, it would send a value chosen while the slider was out of sight). The drag ends when the slider leaves the view.
	@Test
	void aDragThatScrolledOutOfSightIsCancelledAndTheServerValueShowsLater() {
		int[] served = { 2048 };
		RecordingHook hook = new RecordingHook(Runnable::run, body -> body instanceof HydrologySnapshot page && page.settings() != null
			? new HydrologySnapshot(page.activity(), withStartAhead(page.settings(), served[0]), page.entries(), page.nextAfter(),
				page.indexComplete(), page.pending(), page.tileStates())
			: body);
		HydrologyScreen screen = this.open(400, 300, hook);
		var slider = screen.settingsTab().startAhead;
		assertEquals(2048, slider.intValue());
		slider.onClick(slider.getX() + slider.getWidth() * 3 / 4.0D, slider.getY() + slider.getHeight() / 2.0D);
		assertTrue(slider.intValue() > 2048, "the handle followed the pointer");
		int sent = hook.controls.size();
		assertTrue(screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_DOWN, 0, 0));
		assertFalse(slider.visible);
		assertEquals(2048, slider.intValue(), "the last confirmed value is back");
		slider.released();
		assertEquals(2048, slider.intValue());
		assertEquals(sent, hook.controls.size(), "a late release sends nothing");
		assertTrue(screen.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_PAGE_UP, 0, 0));
		assertTrue(slider.visible);
		served[0] = 4096;
		hook.requestStatus(hook.requests.getLast());
		screen.tick();
		assertEquals(4096, slider.intValue(), "the server's value is shown again");
		assertEquals(sent, hook.controls.size(), "nothing was sent");
	}

	private static HydrologySnapshot.Settings withStartAhead(HydrologySnapshot.Settings settings, int blocks) {
		return new HydrologySnapshot.Settings(blocks, settings.busyWorkers(), settings.idleWorkers(), settings.effectiveBusyWorkers(),
			settings.effectiveIdleWorkers(), settings.blockingWorkers(), settings.concurrency(), settings.qualityMode(), settings.effectiveQuality(),
			settings.nodeBudget(), settings.fastMode(), settings.effectiveFastMode(), settings.pendingFastMode());
	}

	@Test
	void aHiddenSliderRefusesKeysEvenWithTheFocus() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(400, 300, hook);
		var slider = screen.settingsTab().startAhead;
		slider.visible = false;
		int value = slider.intValue();
		int sent = hook.controls.size();
		assertFalse(slider.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT, 0, 0));
		assertEquals(value, slider.intValue());
		assertEquals(sent, hook.controls.size());
	}

	// More wrapped lines in the notes (here from a wider character) turn scrolling on, fewer turn it off, and the layout settles at once.
	@Test
	void theScrollStateFollowsTheNumberOfNoteLinesBothWays() {
		int height = 0;
		for (int h = 300; h < 1000 && height == 0; h++) {
			if (!this.open(640, h).settingsTab().scrollable()) height = h;
		}
		assertTrue(height > 0, "a screen tall enough for the notes exists");
		HydrologyScreen screen = this.open(640, height);
		var tab = screen.settingsTab();
		assertFalse(tab.scrollable());
		for (int px : new int[] { 12, 6, 12, 6 }) {
			screen.font = HydrologyScreenTest.font(px);
			screen.tick();
			List<String> placed = rectangles(tab);
			screen.tick();
			assertEquals(placed, rectangles(tab), px + " px: the layout does not move again");
			boolean tall = px > 6;
			assertEquals(tall, tab.scrollable(), px + " px per character");
			assertEquals(tall, tab.contentEnd() > screen.layout().body().height(), px + " px per character");
			Set<AbstractWidget> seen = reachable(screen);
			for (AbstractWidget control : controls(tab)) {
				assertTrue(seen.contains(control), px + " px: cannot reach " + control.getMessage().getString());
			}
			assertTrue(tab.contentEnd() - tab.scroll() <= screen.layout().body().height() || !tall, px + " px: the last line is reachable");
		}
	}

	// Sets the focus the way a click would, without the game instance that AbstractSliderButton.setFocused(true) asks for.
	private static void focus(HydrologyScreen screen, AbstractWidget widget) {
		try {
			var field = net.minecraft.client.gui.components.events.AbstractContainerEventHandler.class.getDeclaredField("focused");
			field.setAccessible(true);
			field.set(screen, widget);
		} catch (ReflectiveOperationException failure) {
			throw new AssertionError(failure);
		}
	}

	private static List<String> rectangles(HydrologyScreen.SettingsTab tab) {
		List<String> out = new ArrayList<>();
		for (AbstractWidget control : controls(tab)) out.add(control.getRectangle() + "/" + control.visible);
		return out;
	}
}
