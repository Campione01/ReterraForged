package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.TabButton;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.FormattedCharSequence;
import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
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

	@Test
	void theScreensOwnHoverTextsKeepTheirFrameOnTheScreen() throws ReflectiveOperationException {
		HydrologyScreen screen = this.open(new RecordingHook());
		screen.setTooltipForNextRenderPass(List.of(FormattedCharSequence.EMPTY));
		// The game keeps the next hover text in a private record; its positioner places the frame.
		Field deferred = Screen.class.getDeclaredField("deferredTooltipRendering");
		deferred.setAccessible(true);
		Object rendering = deferred.get(screen);
		Method positioner = rendering.getClass().getDeclaredMethod("positioner");
		positioner.setAccessible(true);
		assertInstanceOf(HydrologyTooltipPositioner.class, positioner.invoke(rendering));
	}

	private HydrologyScreen open(RecordingHook hook) {
		return this.open(hook, 640, 400, font());
	}

	private HydrologyScreen open(RecordingHook hook, int width, int height, Font font) {
		HydrologyScreen screen = new HydrologyScreen(null, hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, this.clock::get);
		screen.width = width;
		screen.height = height;
		screen.font = font;
		screen.init();
		return screen;
	}

	private static HydrologyLayout.Rect rect(AbstractWidget widget) {
		return new HydrologyLayout.Rect(widget.getX(), widget.getY(), widget.getWidth(), widget.getHeight());
	}

	private static HydrologyLayout.Rect rect(int x, int y, int width, int height) {
		return new HydrologyLayout.Rect(x, y, width, height);
	}

	// Every tab of the screen in tab order: the stacked screen's map first.
	private static List<HydrologyScreen.Panel> panels(HydrologyScreen screen) {
		List<HydrologyScreen.Panel> panels = new ArrayList<>();
		if (screen.mapTab() != null) panels.add(screen.mapTab());
		panels.addAll(List.of(screen.landmassTab(), screen.queueTab(), screen.settingsTab()));
		return panels;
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
		int[][] sizes = { { 320, 240 }, { 360, 240 }, { 360, 320 }, { 400, 240 }, { 427, 240 }, { 480, 270 }, { 600, 259 }, { 640, 360 }, { 640, 400 },
			{ 768, 480 }, { 960, 540 }, { 1920, 1080 } };
		int checked = 0;
		for (int[] size : sizes) {
			HydrologyScreen screen = new HydrologyScreen(null, new RecordingHook(), 0.0D, 0.0D, this.clock::get);
			screen.width = size[0];
			screen.height = size[1];
			screen.font = font();
			screen.init();
			// Once with nothing selected, once with a landmass selected: a short tab lays itself out again for the details.
			for (boolean selected : new boolean[] { false, true }) {
				if (selected) {
					screen.selectTab(screen.landmassTab());
					var list = screen.landmassTab().list;
					list.setSelected(list.children().get(7));
					screen.tick();
				}
				for (HydrologyScreen.Panel panel : panels(screen)) {
					screen.selectTab(panel);
					List<AbstractWidget> shown = new ArrayList<>();
					for (GuiEventListener child : screen.children()) {
						if (child instanceof AbstractWidget widget && widget.visible) {
							String where = size[0] + "x" + size[1] + (selected ? " selected " : " ") + panel.getClass().getSimpleName() + " "
								+ widget.getClass().getSimpleName() + " " + widget.getRectangle();
							assertTrue(widget.getWidth() >= 0 && widget.getHeight() >= 0, where);
							assertTrue(widget.getX() >= 0 && widget.getY() >= 0 && widget.getRight() <= size[0] && widget.getBottom() <= size[1], where);
							for (AbstractWidget other : shown) {
								assertTrue(widget.getRectangle().intersection(other.getRectangle()) == null, where + " overlaps " + other.getRectangle());
							}
							shown.add(widget);
							checked++;
						}
					}
				}
			}
		}
		assertTrue(checked > 300, "widgets checked: " + checked);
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
		assertFalse(screen.landmassTab().computeFull.visible || screen.landmassTab().computeQuick.visible);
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
		assertTrue(screen.landmassTab().computeFull.active && screen.landmassTab().computeQuick.active, "a landmass that is not computed can be queued either way");
		screen.landmassTab().computeFull.onPress();
		assertEquals(new HydrologyControlRequest.PregenerateLandmass(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID, HydrologySnapshot.FastMode.STANDARD),
			hook.controls.getLast().control());

		click(screen.mapWidget(), onMap(screen, 1)[0], onMap(screen, 1)[1]);
		assertEquals(FixtureHydrologyScreenHook.READY_LANDMASS_ID, screen.landmassTab().list.getSelected().landmass().id());
		assertFalse(screen.landmassTab().computeFull.active || screen.landmassTab().computeQuick.active, "a ready landmass has nothing to compute");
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
			((TranslatableContents) HydrologyScreen.detail(null, null, owner, ZoneId.of("UTC")).lines().getFirst().text().getContents()).getKey());
		assertTrue(screen.landmassTab().computeQuick.active, "an uncomputed landmass from another page can be queued");
		assertFalse(screen.landmassTab().showOnMap.active, "its bounds are on the other page");
		screen.landmassTab().computeQuick.onPress();
		assertEquals(new HydrologyControlRequest.PregenerateLandmass(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID, HydrologySnapshot.FastMode.FAST),
			hook.controls.getLast().control());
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

	// Seen live: a 1 x 1 islet's own map cell showed its big neighbour, so Show on map seemed to frame the neighbour, with no
	// ripple and no legend entry. The view now centres on the islet, the map marks it with a brass frame of at least one cell and
	// the swatch of its state at the islet itself, and the legend keys that state while it is selected.
	@Test
	void showOnMapMarksAnIsletSmallerThanAMapCellBesideABigLandmass() {
		String islet = "ee0000000000000000000000000000ee";
		int x = 3172, z = 2148;
		RecordingHook hook = new RecordingHook(Runnable::run, body -> body instanceof HydrologySnapshot page
			&& page.entries().stream().anyMatch(row -> row.id().equals(FixtureHydrologyScreenHook.READY_LANDMASS_ID))
			? new HydrologySnapshot(page.activity(), page.settings(), java.util.stream.Stream.concat(page.entries().stream(), java.util.stream.Stream.of(
				new HydrologySnapshot.Landmass(islet, new HydrologySnapshot.Point(x, z), new HydrologySnapshot.Bounds(x, z, x, z), HydrologySnapshot.State.REFUSED,
					HydrologySnapshot.QueueState.NONE, null, null, -1, 0, null, 0, -1, -1, -1, HydrologySnapshot.Reason.NO_COASTAL_BASIN,
					HydrologySnapshot.Origin.COMMITTED_METADATA))).toList(), page.nextAfter(), page.indexComplete(), page.pending(), page.tileStates())
			: body);
		HydrologyScreen screen = this.open(hook);
		assertEquals(FixtureHydrologyScreenHook.READY_LANDMASS_ID, screen.model().ownerAt(x, z).id(), "the islet's cell shows landmass 1's ground");
		var list = screen.landmassTab().list;
		list.setSelected(list.children().stream().filter(row -> row.landmass().id().equals(islet)).findFirst().orElseThrow());
		screen.tick();
		assertTrue(screen.landmassTab().showOnMap.active);
		screen.landmassTab().showOnMap.onPress();
		screen.tick();
		assertEquals(HydrologyLimits.TILE_BLOCKS / 4, screen.mapView().span(), "as close as the map zooms");
		assertEquals(x + 0.5D, screen.mapView().centerX(), 1e-9, "centred on the islet itself");
		assertEquals(z + 0.5D, screen.mapView().centerZ(), 1e-9, "centred on the islet itself");

		HydrologyMapWidget map = screen.mapWidget();
		HydrologyMapWidget.Mark mark = map.mark();
		assertNotNull(mark, "no sample of the islet can be ringed, so the map marks it");
		HydrologyLayout.Rect frame = mark.frame();
		double px = map.getX() + screen.mapView().shareX(x + 0.5D) * map.getWidth(), pz = map.getY() + screen.mapView().shareZ(z + 0.5D) * map.getHeight();
		assertTrue(frame.contains(px, pz), frame + " holds the islet at " + px + ", " + pz);
		double cell = HydrologyLimits.GRID_SPACING / (double) screen.mapView().span() * map.getWidth();
		assertTrue(frame.width() >= Math.floor(cell) && frame.height() >= Math.floor(cell) && frame.width() <= Math.ceil(cell) + 1, frame + " is the islet's cell of " + cell);
		assertTrue(frame.x() >= map.getX() && frame.right() <= map.getRight() && frame.y() >= map.getY() && frame.bottom() <= map.getBottom(), "in the map");
		assertEquals(HydrologySnapshot.State.RTF_RIVERS, mark.state(), "the swatch shows the islet's ripples");
		assertTrue(mark.swatchX() >= frame.x() + 4 && mark.swatchX() + HydrologyLegend.SWATCH <= frame.right() - 4, "the swatch sits inside the frame");
		assertTrue(mark.swatchY() >= frame.y() + 4 && mark.swatchY() + HydrologyLegend.SWATCH <= frame.bottom() - 4, "the swatch sits inside the frame");
		assertTrue(Math.abs(mark.swatchX() + HydrologyLegend.SWATCH / 2 - px) <= HydrologyLegend.SWATCH, "the swatch is at the islet");
		assertTrue(screen.presence().states().contains(HydrologySnapshot.State.RTF_RIVERS), "the legend keys the islet's state while it is selected");

		// At the widest zoom a cell is a few pixels across; the mark keeps its least size about the islet.
		screen.mapView().zoom(-2, screen.mapView().centerX(), screen.mapView().centerZ());
		HydrologyLayout.Rect wide = map.mark().frame();
		assertEquals(List.of(HydrologyMapWidget.MARK_MIN, HydrologyMapWidget.MARK_MIN), List.of(wide.width(), wide.height()));
		assertTrue(wide.contains(map.getX() + screen.mapView().shareX(x + 0.5D) * map.getWidth(), map.getY() + screen.mapView().shareZ(z + 0.5D) * map.getHeight()));

		// The big landmass under the same cell is ringed by the map itself: no mark, and its pick drops the islet's legend entry.
		click(map, px, pz);
		assertEquals(FixtureHydrologyScreenHook.READY_LANDMASS_ID, list.getSelected().landmass().id());
		assertNull(map.mark(), "the ring shows landmass 1");
		screen.tick();
		assertFalse(screen.presence().states().contains(HydrologySnapshot.State.RTF_RIVERS), "nothing in view or selected is an islet");
	}

	// The band's queued count is the landmasses waiting for a worker; the queue tab is the pregeneration requests, and its title
	// counts those, as the band's request count does, so a band reading three queued beside a tab of none is no contradiction.
	@Test
	void theQueueTabCountsTheRequestsAndTheBandCountsTheLandmassesWaiting() {
		HydrologyScreen fixture = this.open(new RecordingHook());
		assertEquals(4, fixture.requestCount(), "the fixture's four requests");
		assertEquals(List.of(4), args(fixture.tabButtons().get(1).getMessage()));
		RecordingHook noRequests = new RecordingHook(Runnable::run, body -> body instanceof HydrologySnapshot page
			? new HydrologySnapshot(new HydrologySnapshot.Activity(false, false, 1, 3, 0, 0, 0, 0, 13, 2, 2, 1), page.settings(),
				page.entries(), page.nextAfter(), page.indexComplete(), List.of(), page.tileStates())
			: body);
		HydrologyScreen screen = this.open(noRequests);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_TAB_QUEUE, ((TranslatableContents) screen.tabButtons().get(1).getMessage().getContents()).getKey());
		assertEquals(List.of(0), args(screen.tabButtons().get(1).getMessage()), "no requests");
		assertEquals(3, screen.model().activity().queued(), "three landmasses queued");
		assertEquals(" \u00b7 " + RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_ACTIVE, HydrologyScreen.summary(screen.model().activity(), false).getFirst().text(),
			"the band counts them as queued work");
	}

	private static List<Object> args(net.minecraft.network.chat.Component component) {
		return List.of(((TranslatableContents) component.getContents()).getArgs());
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
		screen.queueTab().queueQuick.onPress();
		var key = new HydrologyControlRequest.RequestKey(x, z, 700);
		assertEquals(new HydrologyControlRequest.Pregenerate(key, HydrologySnapshot.FastMode.FAST), hook.controls.getLast().control());
		assertEquals(FixtureHydrologyScreenHook.SESSION_ID, hook.controls.getLast().sessionId());
		screen.queueTab().queueFull.onPress();
		assertEquals(new HydrologyControlRequest.Pregenerate(key, HydrologySnapshot.FastMode.STANDARD), hook.controls.getLast().control());
	}

	@Test
	void anOutOfRangeRequestIsRefusedOnScreenAndNotSent() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook);
		screen.selectTab(screen.queueTab());
		screen.queueTab().x.setValue("10");
		screen.queueTab().z.setValue("10");
		screen.queueTab().radius.setValue("4097");
		screen.queueTab().queueFull.onPress();
		screen.queueTab().queueQuick.onPress();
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
	// first, then the tab panel is one charcoal glass panel inside an ink edge, its top closed by the tabs, clear of the status,
	// the map, the legend and the footer's buttons; the widgets keep their places.
	@Test
	void theWorldIsDimmedAndTheTabPanelIsGlass() {
		int[][] sizes = { { 320, 240 }, { 360, 240 }, { 427, 240 }, { 480, 270 }, { 640, 360 }, { 640, 400 }, { 768, 480 }, { 960, 540 }, { 1920, 1080 } };
		for (int[] size : sizes) {
			String where = size[0] + "x" + size[1];
			HydrologyScreen screen = this.open(new RecordingHook(), size[0], size[1], font());
			List<String> before = places(screen);
			RecordingCanvas canvas = new RecordingCanvas();
			screen.drawPanels(canvas);
			assertEquals(before, places(screen), where + ": nothing moves");
			RecordingCanvas.Op scrim = canvas.ops.getFirst();
			assertEquals(List.of(0, 0, size[0], size[1], HydrologyPalette.SCRIM), List.of(scrim.x(), scrim.y(), scrim.width(), scrim.height(), scrim.color()),
				where + ": the whole screen is dimmed first");
			HydrologyLayout layout = screen.layout();
			HydrologyLayout.Rect panel = layout.panel();
			List<RecordingCanvas.Op> glass = canvas.of("fill").stream().filter(op -> op.color() == HydrologyPalette.PANEL).toList();
			assertEquals(1, glass.size(), where + ": one glass panel");
			RecordingCanvas.Op ground = glass.getFirst();
			assertEquals(List.of(panel.x() + 1, panel.y(), panel.right() - 1, panel.bottom() - 1), List.of(ground.x(), ground.y(), ground.right(), ground.bottom()),
				where + ": glass inside its edge, open at the top");
			List<RecordingCanvas.Op> edges = canvas.of("fill").stream().filter(op -> op.color() == HydrologyPalette.EDGE).toList();
			assertEquals(3, edges.size(), where + ": left, right and bottom edges");
			assertTrue(edges.stream().noneMatch(op -> op.height() == 1 && op.y() == panel.y()), where + ": no edge across the tabs");
			assertEquals(layout.tabs().bottom(), panel.y(), where + ": the tabs close the panel's top");
			assertTrue(panel.x() >= 0 && panel.right() <= size[0] && panel.bottom() <= layout.footer().donePaired().y() - 4, where + ": over the footer");
			assertTrue(apart(panel, layout.status()) && apart(panel, layout.pause()), where + ": under the status band");
			if (layout.mapBesideColumn()) {
				assertTrue(apart(panel, layout.map()) && apart(panel, layout.legend()), where + ": beside the map and its legend");
			} else {
				assertTrue(panel.contains(layout.map().x(), layout.map().y()), where + ": the stacked map sits in the panel");
			}
		}
	}

	// A guest's page has its own two panels, why and the totals; a world without hydrology says why on one panel in the middle.
	@Test
	void aGuestAndAWorldWithoutHydrologyGetTheirOwnGlassPanels() {
		for (int[] size : new int[][] { { 640, 400 }, { 427, 240 }, { 360, 240 } }) {
			String where = size[0] + "x" + size[1];
			HydrologyScreen guest = this.open(RecordingHook.guest(), size[0], size[1], font());
			RecordingCanvas canvas = new RecordingCanvas();
			guest.drawPanels(canvas);
			HydrologyScreen.GuestPanels panels = guest.guestPanels();
			assertEquals(size[0] >= 480, panels.beside(), where);
			assertEquals(2, canvas.of("fill").stream().filter(op -> op.color() == HydrologyPalette.PANEL).count(), where + ": the reason's and the totals' glass");
			assertTrue(apart(panels.reason(), panels.totals()), where);
			HydrologyLayout.Rect content = guest.layout().content();
			for (HydrologyLayout.Rect area : List.of(panels.reason(), panels.totals())) {
				assertTrue(area.x() >= content.x() && area.right() <= content.right() && area.y() >= content.y() && area.bottom() <= content.bottom(), where + " " + area);
			}
			int rows = Math.max(HydrologyScreen.RUNTIME_COUNTS.length, HydrologyScreen.TOTAL_COUNTS.length);
			assertTrue(panels.totals().height() >= 2 * 6 + 9 + 4 + rows * guest.layout().line(), where + ": the totals fit");
			assertTrue(apart(panels.totals(), guest.layout().status()), where);
		}
		RecordingHook gone = new RecordingHook(Runnable::run,
			body -> body instanceof HydrologySnapshot ? new HydrologyUpdate.Availability(HydrologyAvailability.WORLD_UNAVAILABLE) : body);
		HydrologyScreen unavailable = this.open(gone, 640, 400, font());
		assertEquals(HydrologyScreen.Mode.UNAVAILABLE, unavailable.mode());
		RecordingCanvas canvas = new RecordingCanvas();
		unavailable.drawPanels(canvas);
		HydrologyLayout.Rect message = unavailable.messagePanel();
		List<RecordingCanvas.Op> glass = canvas.of("fill").stream().filter(op -> op.color() == HydrologyPalette.PANEL).toList();
		assertEquals(1, glass.size());
		assertEquals(List.of(message.x() + 1, message.y() + 1), List.of(glass.getFirst().x(), glass.getFirst().y()));
		assertEquals(640 - message.right(), message.x(), "centred");
		assertFalse(unavailable.mapWidget().visible);
		assertFalse(unavailable.pauseButton().visible, "nothing to pause");
		for (TabButton tab : unavailable.tabButtons()) assertFalse(tab.visible);
		assertEquals(unavailable.layout().footer().doneAlone(), rect(unavailable.doneButton()), "Done alone in the middle");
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
			if (!screen.mapShown()) {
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
			int lastTop = area.y() + HydrologyScreen.CAPTION_TEXT_TOP + (caption.lines().size() - 1) * layout.line();
			assertTrue(area.bottom() - (lastTop + 9) >= 2, where + ": the last line clears the frame's two-pixel bottom edge: " + area);
			assertTrue(area.height() <= inMap.height() / 2, where + ": at most half the map");
			assertTrue(apart(area, layout.legend()), where + ": clear of the legend");
			HydrologyLayout.Rect beside = layout.mapBesideColumn() ? layout.body() : layout.aside();
			assertTrue(apart(area, beside) && apart(area, layout.status()) && area.y() >= layout.content().y(), where + ": clear of the lists and the title");

			keyboard[0] = false;
			assertNull(screen.mapCaption(-1, -1), where + ": a mouse user gets no key caption");
			map.setFocused(false);
		}
		assertTrue(withMap.contains("640x400") && withMap.contains("320x240") && withMap.size() == sizes.length, "sizes with a map: " + withMap);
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
			// The list keeps whole rows; what is left of a row goes between it and the pager, on a short tab where the pager keeps
			// to the buttons.
			int pagerGap = screen.landmassTab().previous.getY() - screen.landmassTab().list.getBottom();
			assertTrue(pagerGap >= 4 && pagerGap < 4 + HydrologyRows.ROW_HEIGHT, size[0] + "x" + size[1] + ": the pager sits under the list, " + pagerGap);
			if (!screen.landmassTab().shortTab()) assertEquals(4, pagerGap, size[0] + "x" + size[1] + ": right under it on a tall tab");
			screen.selectTab(screen.queueTab());
			int cancelGap = screen.queueTab().cancel.getY() - screen.queueTab().list.getBottom();
			assertTrue(cancelGap >= 2 && cancelGap < 4 + HydrologyRows.ROW_HEIGHT, size[0] + "x" + size[1] + ": Cancel sits under the list, " + cancelGap);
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

	// The owner plays at 3840x2400 with the Unicode font, a 640x400 GUI: there the landmass list keeps six whole rows, and the
	// details keep the head and three lines under the pager, the rest on hover.
	@Test
	void theOwnersScreenKeepsSixLandmassRowsAndTheDetails() {
		HydrologyScreen screen = this.open(new RecordingHook(), 640, 400, font());
		screen.selectTab(screen.landmassTab());
		assertEquals(HydrologyLayout.Mode.WIDE, screen.layout().mode());
		assertFalse(screen.landmassTab().shortTab());
		HydrologyRows.SelectionList<?> list = screen.landmassTab().list;
		assertTrue((list.getHeight() - 4) / HydrologyRows.ROW_HEIGHT >= 6, "whole rows at 640x400: " + list.getHeight());
		HydrologyLayout.Rect detail = screen.landmassTab().detailArea();
		assertTrue(detail.y() > screen.landmassTab().previous.getBottom() && detail.bottom() < screen.landmassTab().computeFull.getY(), "between the pager and the buttons");
		int pitch = HydrologyScreen.detailPitch(detail.height());
		assertTrue((detail.height() - 9) / pitch >= 3, "the head and three lines at 640x400: " + detail);
	}

	// The reference 768 x 480 screen puts every widget where the design's table does.
	@Test
	void theReferenceScreenPlacesEveryWidgetWhereTheDesignDoes() {
		HydrologyScreen screen = this.open(new RecordingHook(), 768, 480, font(1));
		assertEquals(HydrologyLayout.Mode.WIDE, screen.layout().mode());
		assertNull(screen.mapTab(), "the map stands beside the column");
		assertEquals(List.of(rect(406, 54, 116, 22), rect(522, 54, 116, 22), rect(638, 54, 116, 22)), screen.tabButtons().stream().map(HydrologyScreenTest::rect).toList());
		assertEquals(rect(682, 28, 72, 20), rect(screen.pauseButton()));
		assertEquals(screen.layout().map(), rect(screen.mapWidget()));
		assertEquals(screen.landmassTab(), screen.currentTab(), "the landmasses open first");
		var landmasses = screen.landmassTab();
		assertEquals(rect(414, 82, 332, 244), rect(landmasses.list), "ten whole rows");
		assertEquals(rect(704, 330, 20, 20), rect(landmasses.previous));
		assertEquals(rect(726, 330, 20, 20), rect(landmasses.next));
		assertEquals(rect(414, 361, 332, 51), landmasses.detailArea());
		assertEquals(rect(414, 418, 164, 20), rect(landmasses.showOnMap));
		assertEquals(rect(582, 418, 80, 20), rect(landmasses.computeFull));
		assertEquals(rect(666, 418, 80, 20), rect(landmasses.computeQuick));

		screen.selectTab(screen.queueTab());
		var queue = screen.queueTab();
		assertEquals(rect(414, 82, 332, 244), rect(queue.list));
		assertEquals(rect(626, 330, 120, 20), rect(queue.cancel));
		for (var box : List.of(queue.x, queue.z, queue.radius)) {
			assertEquals(386, box.getY());
			assertEquals(20, box.getHeight());
		}
		assertTrue(queue.x.getX() > 414 && queue.x.getRight() + 6 <= queue.z.getX() && queue.z.getRight() + 6 <= queue.radius.getX() && queue.radius.getRight() == 746,
			"three groups across the column");
		assertEquals(rect(414, 418, 164, 20), rect(queue.queueFull));
		assertEquals(rect(582, 418, 164, 20), rect(queue.queueQuick));
		assertNull(queue.pickOnMap, "the map beside the column takes the point");

		screen.selectTab(screen.settingsTab());
		var settings = screen.settingsTab();
		assertEquals(rect(414, 98, 332, 20), rect(settings.startAhead));
		assertEquals(rect(414, 122, 164, 20), rect(settings.busy));
		assertEquals(rect(582, 122, 164, 20), rect(settings.idle));
		assertEquals(rect(414, 146, 164, 20), rect(settings.fastMode));
		assertEquals(rect(582, 146, 164, 20), rect(settings.quality));
		assertEquals(rect(414, 192, 164, 20), rect(settings.idleEnabled));
		assertEquals(rect(582, 192, 164, 20), rect(settings.idleNeighbours));
		assertEquals(rect(414, 216, 164, 20), rect(settings.idleTarget));
		assertEquals(rect(582, 216, 164, 20), rect(settings.idleDuty));
		assertFalse(settings.scrollable(), "no scrolling at 768 x 480");
	}

	@Test
	void longerLabelsOfTheTwoWaysToComputeTakeTwoThirdsOfTheRow() {
		var tab = this.open(new RecordingHook(), 768, 480, font(2)).landmassTab();
		assertEquals(rect(414, 418, 108, 20), rect(tab.showOnMap));
		assertEquals(rect(526, 418, 108, 20), rect(tab.computeFull));
		assertEquals(rect(638, 418, 108, 20), rect(tab.computeQuick));
	}

	// At 427 x 240 the landmass tab folds its details away until something is selected; then two lines show over the buttons, the
	// pager moves up and the list gives up a row.
	@Test
	void aShortTabFoldsItsDetailsAwayUntilSomethingIsSelected() {
		HydrologyScreen screen = this.open(new RecordingHook(), 427, 240, font(1));
		assertEquals(HydrologyLayout.Mode.COMPACT, screen.layout().mode());
		var tab = screen.landmassTab();
		assertTrue(tab.shortTab());
		assertEquals(rect(184, 70, 233, 76), rect(tab.list), "three whole rows");
		assertEquals(rect(375, 162, 20, 20), rect(tab.previous));
		assertEquals(rect(397, 162, 20, 20), rect(tab.next));
		assertEquals(0, tab.detailArea().height(), "no details to show");
		assertEquals(rect(184, 186, 114, 20), rect(tab.showOnMap));
		assertEquals(rect(302, 186, 55, 20), rect(tab.computeFull));
		assertEquals(rect(361, 186, 56, 20), rect(tab.computeQuick));

		tab.list.setSelected(tab.list.children().get(7));
		screen.tick();
		assertEquals(rect(184, 160, 233, 22), tab.detailArea(), "two lines over the buttons");
		assertEquals(136, tab.previous.getY());
		assertEquals(rect(184, 70, 233, 52), rect(tab.list), "two whole rows");
		assertEquals(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID, tab.list.getSelected().landmass().id(), "the selection survives the fold");
		assertEquals(rect(184, 186, 114, 20), rect(tab.showOnMap), "the buttons stay put");

		tab.list.setSelected(null);
		screen.tick();
		assertEquals(76, tab.list.getHeight(), "and folds again");

		screen.selectTab(screen.queueTab());
		var queue = screen.queueTab();
		assertEquals(rect(184, 70, 233, 52), rect(queue.list));
		assertEquals(rect(184, 124, 233, 20), rect(queue.cancel));
		assertEquals(156, queue.x.getY());
		assertEquals(rect(184, 186, 114, 20), rect(queue.queueFull));
		assertEquals(rect(302, 186, 115, 20), rect(queue.queueQuick));
		assertEquals(417, queue.radius.getRight());
	}

	// Below 400 wide the map gets a tab of its own: four joined tabs, the map with its legend and the selection beside it. Show on
	// map opens it; on it, View details opens the list and Pregenerate sends. The queue picks its point there and comes back.
	@Test
	void aStackedScreenGivesTheMapItsOwnTabAndSwitchesToIt() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreen screen = this.open(hook, 360, 240, font(1));
		assertEquals(HydrologyLayout.Mode.STACKED, screen.layout().mode());
		HydrologyScreen.MapTab mapTab = screen.mapTab();
		assertNotNull(mapTab);
		assertEquals(List.of(rect(6, 46, 87, 20), rect(93, 46, 87, 20), rect(180, 46, 87, 20), rect(267, 46, 87, 20)),
			screen.tabButtons().stream().map(HydrologyScreenTest::rect).toList());
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_TAB_MAP, ((TranslatableContents) screen.tabButtons().getFirst().getMessage().getContents()).getKey());
		assertEquals(mapTab, screen.currentTab(), "the map opens first");
		assertTrue(screen.mapShown() && screen.mapWidget().visible);
		assertEquals(rect(11, 71, 134, 134), rect(screen.mapWidget()));
		assertEquals(rect(154, 162, 196, 20), rect(mapTab.viewDetail));
		assertEquals(rect(154, 186, 96, 20), rect(mapTab.computeFull));
		assertEquals(rect(254, 186, 96, 20), rect(mapTab.computeQuick));
		assertFalse(mapTab.confirm.visible);

		screen.selectTab(screen.landmassTab());
		assertFalse(screen.mapShown() || screen.mapWidget().visible, "the map hides with its tab");
		var list = screen.landmassTab().list;
		list.setSelected(list.children().get(7));
		screen.tick();
		assertTrue(screen.landmassTab().showOnMap.active);
		screen.landmassTab().showOnMap.onPress();
		assertEquals(mapTab, screen.currentTab(), "show on map opens the map");
		assertTrue(screen.mapWidget().visible);
		assertEquals(14336.5D, screen.mapView().centerX(), 1e-9, "centred on the landmass");
		assertTrue(mapTab.computeFull.active && mapTab.computeQuick.active, "an uncomputed landmass can be queued from the map either way");
		mapTab.computeQuick.onPress();
		assertEquals(new HydrologyControlRequest.PregenerateLandmass(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID, HydrologySnapshot.FastMode.FAST),
			hook.controls.getLast().control());
		assertTrue(mapTab.viewDetail.active);
		mapTab.viewDetail.onPress();
		assertEquals(screen.landmassTab(), screen.currentTab(), "View details opens the list");

		screen.selectTab(screen.queueTab());
		var queue = screen.queueTab();
		assertNotNull(queue.pickOnMap);
		assertEquals(rect(10, 186, 96, 20), rect(queue.pickOnMap));
		assertEquals(rect(110, 186, 118, 20), rect(queue.queueFull));
		assertEquals(rect(232, 186, 118, 20), rect(queue.queueQuick));
		queue.pickOnMap.onPress();
		assertEquals(mapTab, screen.currentTab());
		assertTrue(screen.pickMode());
		assertTrue(mapTab.confirm.visible && !mapTab.computeFull.visible && !mapTab.computeQuick.visible && !mapTab.viewDetail.visible, "only Use point while picking");
		assertFalse(mapTab.confirm.active, "no point yet");
		HydrologyMapWidget map = screen.mapWidget();
		double x = map.getX() + map.getWidth() / 2.0D + 3, y = map.getY() + map.getHeight() / 2.0D - 5;
		click(map, x, y);
		int blockX = map.blockXAt(x), blockZ = map.blockZAt(y);
		assertTrue(mapTab.confirm.active);
		assertEquals(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID, list.getSelected().landmass().id(), "a pick does not change the selection");
		mapTab.confirm.onPress();
		assertEquals(screen.queueTab(), screen.currentTab(), "back to the queue");
		assertFalse(screen.pickMode());
		assertEquals(Integer.toString(blockX), queue.x.getValue());
		assertEquals(Integer.toString(blockZ), queue.z.getValue());

		screen.selectTab(mapTab);
		assertFalse(screen.pickMode(), "opening the map by its tab does not pick");
		assertTrue(mapTab.computeFull.visible && mapTab.computeQuick.visible && !mapTab.confirm.visible);
	}

	// A landmass picked on the stacked map before its list was ever opened is in view when View details opens the list.
	@Test
	void viewDetailsShowsALandmassPickedOnTheStackedMap() {
		HydrologyScreen screen = this.open(new RecordingHook(), 360, 240, font(1));
		HydrologyScreen.MapTab mapTab = screen.mapTab();
		assertNotNull(mapTab);
		assertEquals(mapTab, screen.currentTab());
		HydrologyMapWidget map = screen.mapWidget();
		screen.mapView().moveTo(2048.5D, 2048.5D);
		click(map, map.getX() + map.getWidth() / 2.0D, map.getY() + map.getHeight() / 2.0D);
		var list = screen.landmassTab().list;
		assertNotNull(list.getSelected());
		assertEquals(FixtureHydrologyScreenHook.READY_LANDMASS_ID, list.getSelected().landmass().id(), "the map pick selects the first row");
		screen.tick();
		mapTab.viewDetail.onPress();
		screen.tick();
		assertEquals(screen.landmassTab(), screen.currentTab());
		int index = list.children().indexOf(list.getSelected());
		assertTrue(list.showsRow(index), "the selected row shows, at scroll " + list.getScrollAmount() + " in " + rect(list));
	}

	// A button that cannot be used says why on hover; one that can, says what it does.
	@Test
	void disabledButtonsSayWhyOnHover() {
		HydrologyScreen screen = this.open(new RecordingHook());
		var tab = screen.landmassTab();
		assertFalse(tab.showOnMap.active);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_SHOW_ON_MAP_DISABLED, screen.tooltipKey(tab.showOnMap));
		assertNotNull(tab.showOnMap.getTooltip());
		for (var compute : List.of(tab.computeFull, tab.computeQuick)) {
			assertFalse(compute.active);
			assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_PREGENERATE_DISABLED, screen.tooltipKey(compute));
		}
		tab.list.setSelected(tab.list.children().get(7));
		screen.tick();
		assertTrue(tab.showOnMap.active && tab.computeFull.active && tab.computeQuick.active);
		assertNull(screen.tooltipKey(tab.showOnMap));
		assertNull(tab.showOnMap.getTooltip());
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_FULL_TOOLTIP, screen.tooltipKey(tab.computeFull));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_COMPUTE_QUICK_TOOLTIP, screen.tooltipKey(tab.computeQuick));
		tab.list.setSelected(tab.list.children().get(0));
		screen.tick();
		for (var compute : List.of(tab.computeFull, tab.computeQuick)) {
			assertFalse(compute.active, "a ready landmass has nothing to compute");
			assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_PREGENERATE_DISABLED, screen.tooltipKey(compute));
		}
	}

	// The band reads the state and the counts that matter now; the rest wait in its tooltip, all twelve in two sections. The
	// islets that keep RTF's rivers count apart from the refusals, beside them, and the landmasses unavailable for now, whose
	// state the legend shows, count beside the locating.
	@Test
	void theStatusBandSaysWhatMattersAndItsTooltipHoldsAllTwelveCounts() {
		String dot = " \u00b7 ";
		var idle = new HydrologySnapshot.Activity(false, false, 0, 0, 0, 0, 0, 0, 66, 34, 27, 0);
		assertEquals(List.of(new HydrologyScreen.Segment(dot + RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_IDLE, HydrologyPalette.TEXT_DIM)), HydrologyScreen.summary(idle, false));
		assertEquals(List.of(new HydrologyScreen.Segment(dot + RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_COMPACT, HydrologyPalette.TEXT_DIM)), HydrologyScreen.summary(idle, true));
		var busy = new HydrologySnapshot.Activity(false, false, 2, 4, 1, 1, 1, 3, 66, 34, 27, 1);
		assertEquals(List.of(new HydrologyScreen.Segment(dot + RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_ACTIVE, HydrologyPalette.TEXT_DIM),
			new HydrologyScreen.Segment(dot + RTFTranslationKeys.GUI_HYDROLOGY_COUNT_LOCATING + " 1", HydrologyPalette.TEXT_DIM),
			new HydrologyScreen.Segment(dot + RTFTranslationKeys.GUI_HYDROLOGY_COUNT_SUSPENDED + " 1", HydrologyPalette.ATTENTION.text()),
			new HydrologyScreen.Segment(dot + RTFTranslationKeys.GUI_HYDROLOGY_COUNT_MEMORY + " 1", HydrologyPalette.ATTENTION.text()),
			new HydrologyScreen.Segment(dot + RTFTranslationKeys.GUI_HYDROLOGY_COUNT_DAMAGED + " 1", HydrologyPalette.DAMAGED.text()),
			new HydrologyScreen.Segment(dot + RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REQUESTS + " 3", HydrologyPalette.WAITING.text())), HydrologyScreen.summary(busy, false));
		assertEquals(List.of(new HydrologyScreen.Segment(" 2" + dot + RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_COMPACT, HydrologyPalette.TEXT_DIM)),
			HydrologyScreen.summary(busy, true), "the computing count leads the narrow form");
		var locating = new HydrologySnapshot.Activity(false, false, 0, 0, 0, 0, 1, 0, 66, 34, 27, 0);
		assertEquals(dot + RTFTranslationKeys.GUI_HYDROLOGY_SUMMARY_ACTIVE, HydrologyScreen.summary(locating, false).getFirst().text(), "a locate is work");

		HydrologyScreen screen = this.open(new RecordingHook());
		List<String> lines = screen.statusTooltip().stream().map(HydrologyScreenTest::plain).toList();
		assertEquals(8, lines.size(), String.join("\n", lines));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_SECTION_RUNTIME, lines.get(0));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_SECTION_TOTALS, lines.get(4));
		String all = String.join("\n", lines);
		for (String label : HydrologyScreen.RUNTIME_COUNTS) assertTrue(all.contains(label + " "), label);
		for (String label : HydrologyScreen.TOTAL_COUNTS) assertTrue(all.contains(label + " "), label);
		assertTrue(lines.get(1).contains(RTFTranslationKeys.GUI_HYDROLOGY_COUNT_COMPUTING + " 2"), lines.get(1));
		assertTrue(lines.get(5).contains(RTFTranslationKeys.GUI_HYDROLOGY_COUNT_KNOWN + " 13"), lines.get(5));
		assertEquals(lines.get(1).indexOf(RTFTranslationKeys.GUI_HYDROLOGY_COUNT_QUEUED), lines.get(2).indexOf(RTFTranslationKeys.GUI_HYDROLOGY_COUNT_MEMORY),
			"the second count of each line starts at the same place");
		assertTrue(lines.get(3).startsWith("  " + RTFTranslationKeys.GUI_HYDROLOGY_COUNT_LOCATING), lines.get(3));
		assertTrue(lines.get(3).contains(RTFTranslationKeys.GUI_HYDROLOGY_COUNT_UNAVAILABLE + " 1"), "the fixture's landmass 11: " + lines.get(3));
		assertEquals(lines.get(1).indexOf(RTFTranslationKeys.GUI_HYDROLOGY_COUNT_QUEUED), lines.get(3).indexOf(RTFTranslationKeys.GUI_HYDROLOGY_COUNT_UNAVAILABLE));
		var unavailable = new HydrologySnapshot.Activity(false, false, 0, 0, 0, 0, 0, 0, 103, 60, 8, 0, 35, 4);
		assertArrayEquals(new int[] { 0, 0, 0, 0, 0, 4 }, HydrologyScreen.runtime(unavailable));
		assertTrue(lines.get(6).startsWith("  " + RTFTranslationKeys.GUI_HYDROLOGY_COUNT_REFUSED + " ") && lines.get(6).contains(RTFTranslationKeys.GUI_HYDROLOGY_COUNT_ISLETS + " "),
			lines.get(6));
		var islets = new HydrologySnapshot.Activity(false, false, 0, 0, 0, 0, 0, 0, 103, 60, 8, 0, 35);
		assertArrayEquals(new int[] { 103, 60, 8, 35, 0, 0 }, HydrologyScreen.totals(islets), "refused and the islets apart");
	}
}
