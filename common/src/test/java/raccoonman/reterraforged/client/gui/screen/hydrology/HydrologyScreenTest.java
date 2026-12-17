package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.RecordingCanvas;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The screen at the reference 640 x 400 size, on the fixture: places, permissions, picks and the controls they send. */
class HydrologyScreenTest {
	private final AtomicLong clock = new AtomicLong(50_000);

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	// Six pixels a character, so widths are known without the game's font files.
	static Font font() {
		return font(6);
	}

	// A wider or narrower character changes how far the notes wrap.
	static Font font(int px) {
		return new Font(id -> null, false) {
			@Override
			public int width(String text) {
				return text.length() * px;
			}

			@Override
			public int width(FormattedText text) {
				return text.getString().length() * px;
			}

			@Override
			public int width(FormattedCharSequence text) {
				StringBuilder out = new StringBuilder();
				text.accept((index, style, codePoint) -> {
					out.appendCodePoint(codePoint);
					return true;
				});
				return out.length() * px;
			}

			@Override
			public String plainSubstrByWidth(String text, int maxWidth, boolean tail) {
				int count = Math.max(0, Math.min(text.length(), maxWidth / px));
				return tail ? text.substring(text.length() - count) : text.substring(0, count);
			}

			@Override
			public String plainSubstrByWidth(String text, int maxWidth) {
				return this.plainSubstrByWidth(text, maxWidth, false);
			}

			@Override
			public FormattedText substrByWidth(FormattedText text, int maxWidth) {
				String all = text.getString();
				return FormattedText.of(all.substring(0, Math.max(0, Math.min(all.length(), maxWidth / px))));
			}

			@Override
			public List<FormattedCharSequence> split(FormattedText text, int maxWidth) {
				String all = text.getString();
				int each = Math.max(1, maxWidth / px);
				List<FormattedCharSequence> lines = new ArrayList<>();
				for (int start = 0; start < all.length(); start += each) {
					lines.add(FormattedCharSequence.forward(all.substring(start, Math.min(all.length(), start + each)), Style.EMPTY));
				}
				return lines;
			}
		};
	}

	private HydrologyScreen open(RecordingHook hook) {
		HydrologyScreen screen = new HydrologyScreen(null, hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, this.clock::get);
		screen.width = 640;
		screen.height = 400;
		screen.font = font();
		screen.init();
		return screen;
	}

	private static List<String> places(HydrologyScreen screen) {
		List<String> places = new ArrayList<>();
		for (GuiEventListener child : screen.children()) {
			if (child instanceof AbstractWidget widget) {
				places.add(widget.getClass().getSimpleName() + " " + widget.getX() + "," + widget.getY() + " " + widget.getWidth() + "x" + widget.getHeight());
			}
		}
		return places;
	}

	// The centre of the fixture's landmass with this 1-based number, on the map.
	private static double[] onMap(HydrologyScreen screen, int number) {
		int index = number - 1;
		HydrologyMapWidget map = screen.mapWidget();
		double x = (8 + index % 4 * 16 + 0.5D) * HydrologyLimits.GRID_SPACING, z = (8 + index / 4 * 16 + 0.5D) * HydrologyLimits.GRID_SPACING;
		return new double[] { map.getX() + screen.mapView().shareX(x) * map.getWidth(), map.getY() + screen.mapView().shareZ(z) * map.getHeight() };
	}

	private static void click(AbstractWidget widget, double x, double y) {
		assertTrue(widget.mouseClicked(x, y, 0), widget.getClass().getSimpleName() + " takes the click");
		widget.mouseReleased(x, y, 0);
	}

	// The fixture computes two landmasses, so the pill says so; a page with nothing but one locate names the players' exploration.
	@Test
	void thePillFollowsThePage() {
		assertEquals(HydrologyStatus.COMPUTING, this.open(new RecordingHook()).status());
		RecordingHook exploring = new RecordingHook(Runnable::run, body -> body instanceof HydrologySnapshot page
			? new HydrologySnapshot(new HydrologySnapshot.Activity(false, false, 0, 0, 0, 0, 1, 0, 126, 110, 0, 0), page.settings(),
				page.entries(), page.nextAfter(), page.indexComplete(), List.of(), page.tileStates())
			: body);
		assertEquals(HydrologyStatus.EXPLORING, this.open(exploring).status(), "a lone locate is the players' exploration");
	}

	@Test
	void nothingMovesWhenTheFirstPageArrives() {
		List<Runnable> gameThread = new ArrayList<>();
		RecordingHook hook = new RecordingHook(gameThread::add, body -> body);
		HydrologyScreen screen = this.open(hook);
		assertEquals(HydrologyScreenModel.Access.NONE, screen.model().access());
		List<String> before = places(screen);
		List.copyOf(gameThread).forEach(Runnable::run);
		screen.tick();
		assertEquals(HydrologyScreenModel.Access.OPERATOR, screen.model().access());
		assertEquals(before, places(screen), "no widget moves when data arrives");
		assertEquals(11, screen.landmassTab().list.children().size());
	}

	@Test
	void fromTheSmallestScreenUpEveryWidgetStaysOnScreenAndApart() {
		int[][] sizes = { { 320, 240 }, { 427, 240 }, { 480, 270 }, { 640, 360 }, { 640, 400 }, { 768, 480 }, { 960, 540 }, { 1920, 1080 } };
		for (int[] size : sizes) {
			HydrologyScreen screen = new HydrologyScreen(null, new RecordingHook(), 0.0D, 0.0D, this.clock::get);
			screen.width = size[0];
			screen.height = size[1];
			screen.font = font();
			screen.init();
			for (HydrologyScreen.Panel panel : new HydrologyScreen.Panel[] { screen.landmassTab(), screen.queueTab(), screen.settingsTab() }) {
				screen.selectTab(panel);
				List<AbstractWidget> shown = new ArrayList<>();
				for (GuiEventListener child : screen.children()) {
					if (child instanceof AbstractWidget widget && widget.visible) {
						String where = size[0] + "x" + size[1] + " " + widget.getClass().getSimpleName() + " " + widget.getRectangle();
						assertTrue(widget.getWidth() >= 0 && widget.getHeight() >= 0, where);
						assertTrue(widget.getX() >= 0 && widget.getY() >= 0 && widget.getRight() <= size[0] && widget.getBottom() <= size[1], where);
						for (AbstractWidget other : shown) {
							assertTrue(widget.getRectangle().intersection(other.getRectangle()) == null, where + " overlaps " + other.getRectangle());
						}
						shown.add(widget);
					}
				}
			}
		}
	}

	@Test
	void anOperatorGetsTheMapTheTabsAndTheControls() {
		HydrologyScreen screen = this.open(new RecordingHook());
		assertTrue(screen.mapWidget().visible);
		assertTrue(screen.mapWidget().active);
		for (TabButton tab : screen.tabButtons()) assertTrue(tab.visible);
		assertTrue(screen.pauseButton().active);
		assertTrue(screen.landmassTab().list.visible);
		assertTrue(screen.landmassTab().next.active, "the fixture has a second page");
		assertFalse(screen.landmassTab().previous.active);
	}

	@Test
	void aGuestSeesNeitherMapNorTabsAndCannotPause() {
		HydrologyScreen screen = this.open(RecordingHook.guest());
		assertEquals(HydrologyScreenModel.Access.GUEST, screen.model().access());
		assertFalse(screen.mapWidget().visible, "a guest sees no map");
		for (TabButton tab : screen.tabButtons()) assertFalse(tab.visible, "a guest sees no tabs");
		assertFalse(screen.landmassTab().list.visible, "a guest sees no list");
		assertFalse(screen.landmassTab().compute.visible);
		assertTrue(screen.pauseButton().visible, "the state stays readable");
		assertFalse(screen.pauseButton().active);
	}

	@Test
	void pickingALandmassOnTheMapSelectsItsRowAndComputeNowSendsIt() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		double[] point = onMap(screen, 8);
		click(screen.mapWidget(), point[0], point[1]);
		HydrologyRows.LandmassList.Row row = screen.landmassTab().list.getSelected();
		assertNotNull(row);
		assertEquals(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID, row.landmass().id());
		assertTrue(screen.landmassTab().compute.active, "a landmass that is not computed can be queued");
		screen.landmassTab().compute.onPress();
		HydrologyControlRequest.PregenerateLandmass sent = assertInstanceOf(HydrologyControlRequest.PregenerateLandmass.class, hook.controls.getLast().control());
		assertEquals(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID, sent.id());

		click(screen.mapWidget(), onMap(screen, 1)[0], onMap(screen, 1)[1]);
		assertEquals(FixtureHydrologyScreenHook.READY_LANDMASS_ID, screen.landmassTab().list.getSelected().landmass().id());
		assertFalse(screen.landmassTab().compute.active, "a ready landmass has nothing to compute");
	}

	@Test
	void aLandmassPickedFromAnotherPageIsShownFromTheMap() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.landmassTab().next.onPress();
		double[] point = onMap(screen, 8);
		click(screen.mapWidget(), point[0], point[1]);
		assertEquals(null, screen.landmassTab().list.getSelected(), "landmass 8 is on page 1");
		HydrologyMapTile.Owner owner = screen.model().owner(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID);
		assertNotNull(owner);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_OTHER_PAGE,
			((TranslatableContents) HydrologyScreen.ownerDetailLine(owner, 1).getContents()).getKey());
		assertTrue(screen.landmassTab().compute.active, "an uncomputed landmass from another page can be queued");
		assertFalse(screen.landmassTab().showOnMap.active, "its bounds are on the other page");
		screen.landmassTab().compute.onPress();
		HydrologyControlRequest.PregenerateLandmass sent = assertInstanceOf(HydrologyControlRequest.PregenerateLandmass.class, hook.controls.getLast().control());
		assertEquals(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID, sent.id());
	}

	@Test
	void showOnMapFramesTheSelectedLandmass() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		var list = screen.landmassTab().list;
		list.setSelected(list.children().get(7));
		screen.tick();
		assertTrue(screen.landmassTab().showOnMap.active);
		screen.landmassTab().showOnMap.onPress();
		// Landmass 8's bounds are 2561 blocks across: the closest zoom whose span still leaves a margin is 4096.
		assertEquals(HydrologyLimits.TILE_BLOCKS / 4, screen.mapView().span(), "zoomed to the landmass");
		assertEquals(14336.5D, screen.mapView().centerX(), 1e-9, "centred on its bounds");
		assertEquals(6144.5D, screen.mapView().centerZ(), 1e-9, "centred on its bounds");
	}

	@Test
	void onTheQueueTabTheMapFillsThePointAndQueueSendsIt() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.selectTab(screen.queueTab());
		double[] point = onMap(screen, 3);
		click(screen.mapWidget(), point[0], point[1]);
		int x = screen.mapWidget().blockXAt(point[0]), z = screen.mapWidget().blockZAt(point[1]);
		assertEquals(Integer.toString(x), screen.queueTab().x.getValue(), "the map fills X");
		assertEquals(Integer.toString(z), screen.queueTab().z.getValue());
		assertEquals("0", screen.queueTab().radius.getValue());
		screen.queueTab().radius.setValue("700");
		screen.queueTab().queue.onPress();
		HydrologyControlRequest.Pregenerate sent = assertInstanceOf(HydrologyControlRequest.Pregenerate.class, hook.controls.getLast().control());
		assertEquals(new HydrologyControlRequest.RequestKey(x, z, 700), sent.key());
		assertEquals(FixtureHydrologyScreenHook.SESSION_ID, hook.controls.getLast().sessionId());
	}

	@Test
	void anOutOfRangeRequestIsRefusedOnScreenAndNotSent() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.selectTab(screen.queueTab());
		screen.queueTab().x.setValue("10");
		screen.queueTab().z.setValue("10");
		screen.queueTab().radius.setValue("4097");
		screen.queueTab().queue.onPress();
		assertTrue(hook.controls.isEmpty());
		assertEquals(null, HydrologyScreen.QueueTab.parse("1", "", "0"));
		assertEquals(new HydrologyControlRequest.RequestKey(-5, 6, 0), HydrologyScreen.QueueTab.parse("-5", "6", ""));
		assertEquals(null, HydrologyScreen.QueueTab.parse(Integer.toString(HydrologyLimits.WORLD_LIMIT + 1), "0", "0"));
	}

	@Test
	void aSelectedRequestIsCancelledByItsKey() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.selectTab(screen.queueTab());
		assertFalse(screen.queueTab().cancel.active, "nothing selected");
		var list = screen.queueTab().list;
		list.setSelected(list.children().get(1));
		screen.tick();
		assertTrue(screen.queueTab().cancel.active);
		screen.queueTab().cancel.onPress();
		HydrologyControlRequest.Cancel sent = assertInstanceOf(HydrologyControlRequest.Cancel.class, hook.controls.getLast().control());
		assertEquals(list.children().get(1).pending().key(), sent.key());
	}

	@Test
	void aTabButtonOpensItsTabByClickOrKey() {
		HydrologyScreen screen = this.open(new RecordingHook());
		screen.tabButtons().get(1).onClick(0, 0);
		assertTrue(screen.children().contains(screen.queueTab().list), "a click opens the queue");
		assertFalse(screen.children().contains(screen.landmassTab().list));
		assertTrue(screen.tabButtons().get(2).keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, 0, 0));
		assertTrue(screen.children().contains(screen.settingsTab().startAhead), "Enter opens the settings");
	}

	@Test
	void pagesTurnWithTheirButtons() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.landmassTab().next.onPress();
		assertEquals(2, screen.landmassTab().list.children().size());
		assertNotNull(hook.requests.getLast().afterLandmassId());
		assertTrue(screen.landmassTab().previous.active);
		assertFalse(screen.landmassTab().next.active);
		screen.landmassTab().previous.onPress();
		assertEquals(11, screen.landmassTab().list.children().size());
	}

	@Test
	void pauseSendsTheOppositeOfTheShownStateOnceUntilAnswered() {
		List<Runnable> gameThread = new ArrayList<>();
		RecordingHook hook = new RecordingHook(gameThread::add, body -> body);
		HydrologyScreen screen = this.open(hook);
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.tick();
		screen.pauseButton().onPress();
		assertEquals(new HydrologyControlRequest.SetPaused(true), hook.controls.getLast().control());
		assertFalse(screen.pauseButton().active, "one pause in flight at a time");
		gameThread.forEach(Runnable::run);
		screen.tick();
		assertTrue(screen.pauseButton().active);
	}

	@Test
	void slidersShowTheServersSettingsAndSendWhatThePlayerSets() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.selectTab(screen.settingsTab());
		assertEquals(2048, screen.settingsTab().startAhead.intValue());
		assertEquals(4, screen.settingsTab().busy.intValue());
		assertEquals(8, screen.settingsTab().idle.intValue());
		screen.settingsTab().busy.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertEquals(new HydrologyControlRequest.SetWorkers(5, 8), hook.controls.getLast().control());
	}

	// Both worker settings travel in one write. Until a snapshot shows the applied pair, the other slider must not fall back to the
	// old snapshot, or the second write would send the old value again and undo the first.
	@Test
	void aSecondWorkerChangeBeforeTheNextSnapshotKeepsTheFirst() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.selectTab(screen.settingsTab());
		var tab = screen.settingsTab();
		assertEquals(4, tab.busy.intValue());
		assertEquals(8, tab.idle.intValue());
		tab.busy.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertEquals(new HydrologyControlRequest.SetWorkers(5, 8), hook.controls.getLast().control());
		screen.tick();
		assertEquals(5, tab.busy.intValue(), "the applied value stays until a snapshot shows it");
		tab.idle.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT, 0, 0);
		assertEquals(new HydrologyControlRequest.SetWorkers(5, 9), hook.controls.getLast().control());
	}

	@Test
	void closingTheScreenClosesTheViewAndLetsGoOfTheHook() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.removed();
		assertEquals(List.of("CLOSE " + screen.session().viewId(), "unsubscribe"), hook.calls.subList(hook.calls.size() - 2, hook.calls.size()));
	}

	private static String plain(FormattedCharSequence text) {
		StringBuilder out = new StringBuilder();
		text.accept((index, style, codePoint) -> {
			out.appendCodePoint(codePoint);
			return true;
		});
		return out.toString();
	}

	// Seen live (c4): the counters, tabs and lists sat on the blurred world, white text on snow or sky. The world is now dimmed
	// first, then the map with its legend and the status, tabs and tab body each sit on a solid chassis, clear of the header, the
	// footer's buttons and each other; the widgets keep their places.
	@Test
	void theWorldIsDimmedAndBothHalvesSitOnSolidChassis() {
		int[][] sizes = { { 320, 240 }, { 427, 240 }, { 480, 270 }, { 640, 360 }, { 640, 400 }, { 768, 480 }, { 960, 540 }, { 1920, 1080 } };
		List<String> split = new ArrayList<>();
		for (int[] size : sizes) {
			String where = size[0] + "x" + size[1];
			HydrologyScreen screen = new HydrologyScreen(null, new RecordingHook(), 0.0D, 0.0D, this.clock::get);
			screen.width = size[0];
			screen.height = size[1];
			screen.font = font();
			screen.init();
			List<String> before = places(screen);
			RecordingCanvas canvas = new RecordingCanvas();
			screen.drawBackdrop(canvas);
			assertEquals(before, places(screen), where + ": nothing moves");
			RecordingCanvas.Op scrim = canvas.ops.getFirst();
			assertEquals(List.of(0, 0, size[0], size[1], HydrologyPalette.SCRIM), List.of(scrim.x(), scrim.y(), scrim.width(), scrim.height(), scrim.color()),
				where + ": the whole screen is dimmed first");
			HydrologyLayout layout = screen.layout();
			List<HydrologyLayout.Rect> chassis = layout.chassis(false);
			List<RecordingCanvas.Op> floors = canvas.of("fill").stream().filter(op -> op.color() == FluvialUiPalette.PANEL_SOLID).toList();
			assertEquals(chassis.size(), floors.size(), where + ": a solid floor for each chassis");
			for (int i = 0; i < chassis.size(); i++) {
				HydrologyLayout.Rect box = chassis.get(i);
				RecordingCanvas.Op floor = floors.get(i);
				assertEquals(List.of(box.x() + 1, box.y() + 1, box.right() - 1, box.bottom() - 1), List.of(floor.x(), floor.y(), floor.right(), floor.bottom()),
					where + ": chassis " + box + " is solid inside its edge");
				assertTrue(box.x() >= 0 && box.right() <= size[0] && box.y() >= HydrologyLayout.HEADER && box.bottom() <= size[1] - HydrologyLayout.FOOTER,
					where + ": " + box + " clear of the header, the footer's buttons and the screen's edge");
			}
			HydrologyLayout.Rect column = chassis.getLast();
			for (HydrologyLayout.Rect area : List.of(layout.status(), layout.tabs(), layout.body())) {
				assertOnChassis(where, column, area);
			}
			if (layout.mapShown()) {
				split.add(where);
				assertEquals(2, chassis.size(), where + ": the map's and the column's");
				assertTrue(apart(chassis.get(0), chassis.get(1)), where + ": the two chassis apart");
				assertOnChassis(where, chassis.get(0), layout.map());
				HydrologyLayout.Rect legend = layout.legend();
				// A swatch's outline starts a pixel left of the legend.
				assertOnChassis(where, chassis.get(0), new HydrologyLayout.Rect(legend.x() - 1, legend.y(), legend.width() + 1, legend.height()));
			}
		}
		assertTrue(split.contains("480x270") && split.contains("640x400"), "both checked sizes have the map: " + split);
	}

	// Inside the chassis' two-pixel edge.
	private static void assertOnChassis(String where, HydrologyLayout.Rect chassis, HydrologyLayout.Rect area) {
		assertTrue(area.x() >= chassis.x() + 2 && area.y() >= chassis.y() + 2 && area.right() <= chassis.right() - 2 && area.bottom() <= chassis.bottom() - 2,
			where + ": " + area + " on the chassis " + chassis);
	}

	private static boolean apart(HydrologyLayout.Rect a, HydrologyLayout.Rect b) {
		return a.right() <= b.x() || b.right() <= a.x() || a.bottom() <= b.y() || b.bottom() <= a.y();
	}

	@Test
	void theMapsKeysShowAsACaptionInsideTheMapOnlyWhileItHasKeyboardFocus() {
		int[][] sizes = { { 320, 240 }, { 427, 240 }, { 480, 270 }, { 640, 360 }, { 640, 400 }, { 768, 480 }, { 960, 540 }, { 1920, 1080 } };
		List<String> withMap = new ArrayList<>();
		for (int[] size : sizes) {
			String where = size[0] + "x" + size[1];
			HydrologyScreen screen = new HydrologyScreen(null, new RecordingHook(), HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, this.clock::get);
			screen.width = size[0];
			screen.height = size[1];
			screen.font = font();
			screen.init();
			HydrologyLayout layout = screen.layout();
			if (!layout.mapShown()) {
				continue;
			}
			withMap.add(where);
			HydrologyMapWidget map = screen.mapWidget();
			assertNull(map.getTooltip(), where + ": the map has no tooltip to cover the title, the legend or the lists");
			assertNull(screen.mapCaption(-1, -1), where + ": no caption without the keyboard or the pointer");

			boolean[] keyboard = { true };
			map.useKeyboardInput(() -> keyboard[0]);
			map.setFocused(true);
			HydrologyScreen.Caption caption = screen.mapCaption(-1, -1);
			assertNotNull(caption, where + ": the keys show while the map has keyboard focus");
			StringBuilder text = new StringBuilder();
			caption.lines().forEach(line -> text.append(plain(line.text())));
			assertTrue(text.toString().contains(RTFTranslationKeys.GUI_HYDROLOGY_MAP_KEYS), where + ": the caption names the keys: " + text);
			HydrologyScreen.CaptionLine last = caption.lines().getLast();
			assertTrue(last.color() != HydrologyPalette.TEXT_NOTE, where + ": its last line is the place under the cross, not the keys");
			if (size[0] == 640 && size[1] == 400) {
				// The test has no language, so the line starts with the coordinates key; the fake font cuts it at the map's width.
				assertTrue(plain(last.text()).startsWith(RTFTranslationKeys.GUI_HYDROLOGY_MAP_COORDINATES.substring(0, 30)), where + ": the place under the cross: " + plain(last.text()));
			}
			HydrologyLayout.Rect area = caption.area();
			HydrologyLayout.Rect inMap = layout.map();
			assertTrue(area.x() >= inMap.x() && area.y() >= inMap.y() && area.right() <= inMap.right() && area.bottom() <= inMap.bottom(),
				where + ": the caption " + area + " stays inside the map " + inMap);
			assertEquals(inMap.bottom(), area.bottom(), where + ": along the map's bottom edge");
			assertTrue(area.height() <= inMap.height() / 2, where + ": at most half the map");
			assertTrue(apart(area, layout.legend()), where + ": clear of the legend");
			assertTrue(apart(area, layout.body()) && apart(area, layout.status()) && area.y() >= HydrologyLayout.HEADER, where + ": clear of the lists and the title");

			keyboard[0] = false;
			assertNull(screen.mapCaption(-1, -1), where + ": a mouse user gets no key caption");
			map.setFocused(false);
		}
		assertTrue(withMap.contains("640x400") && withMap.size() >= 5, "sizes with a map: " + withMap);
	}

	// Every row of a list is either whole in view or not drawn at all: its text never crosses the list's edge.
	private static void wholeRowsOnly(HydrologyRows.SelectionList<?> list, String where) {
		for (int i = 0; i < list.children().size(); i++) {
			int top = list.rowTop(i);
			boolean inside = top - 2 >= list.getY() && top + HydrologyRows.ROW_HEIGHT - 2 <= list.getBottom();
			// A row's text runs from its top to 4 pixels short of the next row.
			boolean touches = top + HydrologyRows.ROW_HEIGHT - 4 > list.getY() && top < list.getBottom();
			assertTrue(!touches || inside, where + ": row " + i + " at " + top + " is cut by the list " + list.getY() + ".." + list.getBottom());
			assertEquals(inside, list.showsRow(i), where + ": row " + i + " is drawn exactly when it is whole");
		}
	}

	@Test
	void theListsShowWholeRowsAndScrollARowAtATime() {
		int[][] sizes = { { 320, 240 }, { 427, 240 }, { 480, 270 }, { 640, 360 }, { 640, 400 }, { 768, 480 }, { 960, 540 }, { 1920, 1080 } };
		int scrolled = 0;
		for (int[] size : sizes) {
			HydrologyScreen screen = new HydrologyScreen(null, new RecordingHook(), 0.0D, 0.0D, this.clock::get);
			screen.width = size[0];
			screen.height = size[1];
			screen.font = font();
			screen.init();
			screen.selectTab(screen.landmassTab());
			assertEquals(screen.landmassTab().list.getBottom() + 4, screen.landmassTab().previous.getY(), size[0] + "x" + size[1] + ": the pager sits under the list");
			screen.selectTab(screen.queueTab());
			assertEquals(screen.queueTab().list.getBottom() + 4, screen.queueTab().cancel.getY(), size[0] + "x" + size[1] + ": Cancel sits under the list");
			List<HydrologyRows.SelectionList<?>> lists = List.of(screen.landmassTab().list, screen.queueTab().list);
			for (HydrologyRows.SelectionList<?> list : lists) {
				String where = size[0] + "x" + size[1] + " " + list.getClass().getSimpleName();
				int height = list.getHeight();
				assertTrue(height == 0 || (height - 4) % HydrologyRows.ROW_HEIGHT == 0, where + ": the list holds whole rows, not " + height);
				wholeRowsOnly(list, where);
				list.setScrollAmount(13);
				assertEquals(0.0D, list.getScrollAmount() % HydrologyRows.ROW_HEIGHT, where + ": every scroll ends on a whole row");
				wholeRowsOnly(list, where);
				if (list.getMaxScroll() <= 0) {
					continue;
				}
				scrolled++;
				double x = list.getX() + 10, y = list.getY() + 10;
				list.setScrollAmount(0);
				list.mouseScrolled(x, y, 0, -1);
				assertEquals(HydrologyRows.ROW_HEIGHT, list.getScrollAmount(), where + ": the wheel moves one row a notch");
				wholeRowsOnly(list, where);
				list.mouseScrolled(x, y, 0, 1);
				assertEquals(0.0D, list.getScrollAmount(), where + ": and back");
				int bar = list.getScrollbarPosition() + 2;
				list.mouseClicked(bar, y, 0);
				for (int i = 0; i < 12; i++) {
					list.mouseDragged(bar, y + 2 * (i + 1), 0, 0, 2);
				}
				assertTrue(list.getScrollAmount() >= HydrologyRows.ROW_HEIGHT, where + ": small drags of the scrollbar add up to whole rows");
				assertEquals(0.0D, list.getScrollAmount() % HydrologyRows.ROW_HEIGHT, where + ": and stop on a whole row");
				list.mouseReleased(bar, y, 0);
				wholeRowsOnly(list, where);
			}
		}
		assertTrue(scrolled >= 3, "the scrolling checks ran on " + scrolled + " lists");
	}

	@Test
	void aResizeKeepsTheChosenTabAndTheView() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.selectTab(screen.queueTab());
		screen.width = 960;
		screen.height = 600;
		screen.init();
		assertTrue(screen.queueTab().list.visible);
		assertEquals(1, hook.calls.stream().filter(call -> call.equals("subscribe")).count(), "one subscription for the screen's life");
		assertEquals(1, hook.calls.stream().filter(call -> call.startsWith("OPEN")).count());
	}

	// The owner plays at 3840x2400 with the Unicode font, a 640x400 GUI: there the landmass list keeps five whole rows under the
	// counters, and the details keep their four lines under the pager.
	@Test
	void theOwnersScreenKeepsFiveLandmassRowsAndTheDetails() {
		HydrologyScreen screen = new HydrologyScreen(null, new RecordingHook(), 0.0D, 0.0D, this.clock::get);
		screen.width = 640;
		screen.height = 400;
		screen.font = font();
		screen.init();
		screen.selectTab(screen.landmassTab());
		assertTrue(screen.layout().counters(), "the counters show at 640x400");
		HydrologyRows.SelectionList<?> list = screen.landmassTab().list;
		assertTrue((list.getHeight() - 4) / HydrologyRows.ROW_HEIGHT >= 5, "whole rows at 640x400: " + list.getHeight());
		int detailTop = screen.landmassTab().previous.getBottom() + 4;
		int detailLines = (screen.landmassTab().compute.getY() - 4 - detailTop) / HydrologyLayout.LINE;
		assertTrue(detailLines >= 4, "detail lines at 640x400: " + detailLines);
	}
}
