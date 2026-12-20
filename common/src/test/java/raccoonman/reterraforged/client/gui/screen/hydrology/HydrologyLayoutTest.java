package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyLayout.Mode;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyLayout.Rect;

/** The screen's fixed places: the design's coordinates at 768 x 480, 427 x 240 and 360 x 240, and sound places at every size around them. */
class HydrologyLayoutTest {
	private static final int[][] SIZES = { { 320, 240 }, { 360, 240 }, { 360, 270 }, { 360, 320 }, { 399, 240 }, { 400, 240 }, { 427, 240 },
		{ 427, 270 }, { 480, 270 }, { 599, 300 }, { 600, 259 }, { 600, 260 }, { 640, 360 }, { 640, 400 }, { 768, 480 }, { 960, 600 },
		{ 1920, 1080 } };

	private static boolean overlap(Rect a, Rect b) {
		return a.x() < b.right() && b.x() < a.right() && a.y() < b.bottom() && b.y() < a.bottom();
	}

	private static void assertInside(Rect outer, Rect inner, String name) {
		assertTrue(inner.x() >= outer.x() && inner.y() >= outer.y() && inner.right() <= outer.right() && inner.bottom() <= outer.bottom(),
			name + " " + inner + " lies inside " + outer);
	}

	private static void assertRect(int x, int y, int width, int height, Rect actual, String name) {
		assertEquals(new Rect(x, y, width, height), actual, name);
	}

	@Test
	void theReferenceScreenHasTheDesignsCoordinates() {
		HydrologyLayout layout = HydrologyLayout.of(768, 480);
		assertEquals(Mode.WIDE, layout.mode());
		assertRect(14, 28, 740, 416, layout.content(), "content");
		assertRect(14, 28, 380, 380, layout.map(), "map");
		assertRect(14, 414, 380, 30, layout.legend(), "legend");
		assertRect(406, 28, 270, 20, layout.status(), "status band");
		assertRect(682, 28, 72, 20, layout.pause(), "pause");
		assertRect(406, 54, 348, 22, layout.tabs(), "tab row");
		assertRect(406, 76, 348, 368, layout.panel(), "tab panel");
		assertRect(414, 82, 332, 356, layout.body(), "tab body");
		assertRect(277, 453, 88, 20, layout.footer().export(), "export");
		assertRect(371, 453, 120, 20, layout.footer().donePaired(), "done beside export");
		assertRect(324, 453, 120, 20, layout.footer().doneAlone(), "done alone");
		assertEquals(14, layout.titleX());
		assertEquals(10, layout.titleY());
		assertEquals(6, layout.feedbackY());
		assertEquals(17, layout.feedbackHeight());
		assertEquals(12, layout.line());
		assertEquals(layout.panel().bottom(), layout.legend().bottom(), "the legend and the panel end on one line");
	}

	@Test
	void a427ScreenKeepsTwoColumnsWithAOneRowLegend() {
		HydrologyLayout layout = HydrologyLayout.of(427, 240);
		assertEquals(Mode.COMPACT, layout.mode());
		assertRect(6, 22, 168, 168, layout.map(), "map");
		assertRect(6, 194, 168, 16, layout.legend(), "legend");
		assertRect(180, 22, 179, 20, layout.status(), "status band");
		assertRect(363, 22, 58, 20, layout.pause(), "pause");
		assertRect(180, 46, 241, 20, layout.tabs(), "tab row");
		assertRect(180, 66, 241, 144, layout.panel(), "tab panel");
		assertRect(184, 70, 233, 136, layout.body(), "tab body");
		assertRect(123, 216, 76, 20, layout.footer().export(), "export");
		assertRect(203, 216, 100, 20, layout.footer().donePaired(), "done beside export");
		assertEquals(6, layout.titleX());
		assertEquals(7, layout.titleY());
		assertEquals(3, layout.feedbackY());
		assertEquals(16, layout.feedbackHeight());
		assertEquals(11, layout.line());
	}

	@Test
	void a360ScreenStacksAndGivesTheMapATab() {
		HydrologyLayout layout = HydrologyLayout.of(360, 240);
		assertEquals(Mode.STACKED, layout.mode());
		assertFalse(layout.mapBesideColumn());
		assertRect(6, 22, 284, 20, layout.status(), "status band");
		assertRect(294, 22, 60, 20, layout.pause(), "pause");
		assertRect(6, 46, 348, 20, layout.tabs(), "tab row");
		assertRect(6, 66, 348, 144, layout.panel(), "tab panel");
		assertRect(10, 70, 340, 136, layout.body(), "tab body");
		assertRect(11, 71, 134, 134, layout.map(), "map");
		assertRect(154, 70, 196, 136, layout.aside(), "beside the map");
		assertRect(154, 70, 196, 66, layout.legend(), "two-column legend");
		assertRect(87, 216, 80, 20, layout.footer().export(), "export");
		assertRect(173, 216, 100, 20, layout.footer().donePaired(), "done beside export");
	}

	@Test
	void theStackedMapGrowsWithATallerScreenAndKeepsRoomBesideIt() {
		HydrologyLayout taller = HydrologyLayout.of(360, 320);
		assertTrue(taller.map().width() > 134 && taller.map().width() <= HydrologyLayout.MAX_STACKED_MAP, "the map is " + taller.map().width());
		assertTrue(taller.aside().width() >= HydrologyLayout.MIN_ASIDE, "the side keeps " + taller.aside().width());
		HydrologyLayout large = HydrologyLayout.of(399, 600);
		assertEquals(HydrologyLayout.MAX_STACKED_MAP, large.map().width(), "the map stops growing");
	}

	@Test
	void theModeFollowsTheBreakpoints() {
		assertEquals(Mode.WIDE, HydrologyLayout.mode(600, 260));
		assertEquals(Mode.WIDE, HydrologyLayout.mode(640, 400));
		assertEquals(Mode.COMPACT, HydrologyLayout.mode(599, 400), "under 600 wide");
		assertEquals(Mode.COMPACT, HydrologyLayout.mode(600, 259), "under 260 tall");
		assertEquals(Mode.COMPACT, HydrologyLayout.mode(400, 240));
		assertEquals(Mode.STACKED, HydrologyLayout.mode(399, 240), "under 400 wide");
		assertEquals(Mode.STACKED, HydrologyLayout.mode(427, 209), "under 210 tall");
		assertEquals(Mode.STACKED, HydrologyLayout.mode(400, 210), "a compact map would be under " + HydrologyLayout.MIN_COMPACT_MAP);
		assertEquals(Mode.STACKED, HydrologyLayout.mode(320, 240), "Minecraft's smallest screen");
	}

	@Test
	void everySizeGetsASquareMapAndPartsThatNeitherOverlapNorLeaveTheScreen() {
		for (int[] size : SIZES) {
			HydrologyLayout layout = HydrologyLayout.of(size[0], size[1]);
			String where = size[0] + "x" + size[1] + " " + layout.mode();
			Rect screen = new Rect(0, 0, size[0], size[1]);
			assertEquals(layout.map().width(), layout.map().height(), where + ": the map is square");
			assertTrue(layout.map().width() >= 100, where + ": the map is " + layout.map().width());
			List<Rect> parts = new ArrayList<>(List.of(layout.status(), layout.pause(), layout.tabs(), layout.panel()));
			if (layout.mapBesideColumn()) {
				parts.add(layout.map());
				parts.add(layout.legend());
			} else {
				assertInside(layout.body(), layout.map(), where + " map");
				assertInside(layout.aside(), layout.legend(), where + " legend");
				assertFalse(overlap(layout.map(), layout.aside()), where + ": the map and its side");
			}
			for (Rect part : parts) {
				assertInside(layout.content(), part, where + " part");
			}
			for (int i = 0; i < parts.size(); i++) {
				for (int j = i + 1; j < parts.size(); j++) {
					assertFalse(overlap(parts.get(i), parts.get(j)), where + ": " + parts.get(i) + " and " + parts.get(j));
				}
			}
			assertInside(layout.panel(), layout.body(), where + " body");
			assertEquals(layout.tabs().bottom(), layout.panel().y(), where + ": the tabs close the panel's top");
			assertEquals(layout.status().y(), layout.pause().y(), where + ": the band and Pause share a row");
			assertEquals(layout.status().height(), layout.pause().height(), where);
			HydrologyLayout.Footer footer = layout.footer();
			for (Rect button : List.of(footer.export(), footer.donePaired(), footer.doneAlone())) {
				assertInside(screen, button, where + " footer");
				assertTrue(button.y() >= layout.content().bottom() + 4, where + ": the footer is under the content");
			}
			assertFalse(overlap(footer.export(), footer.donePaired()), where);
			int pairLeft = footer.export().x(), pairRight = footer.donePaired().right();
			assertTrue(Math.abs(pairLeft - (size[0] - pairRight)) <= 1, where + ": Export and Done are centred together");
			assertTrue(Math.abs(footer.doneAlone().x() - (size[0] - footer.doneAlone().right())) <= 1, where + ": Done alone is centred");
		}
	}

	@Test
	void largerScreensGrowTheMap() {
		assertTrue(HydrologyLayout.of(960, 600).map().width() > HydrologyLayout.of(768, 480).map().width());
		assertTrue(HydrologyLayout.of(768, 480).map().width() > HydrologyLayout.of(640, 400).map().width());
		HydrologyLayout owner = HydrologyLayout.of(640, 400);
		assertTrue(owner.map().width() >= 280, "the owner's map is " + owner.map().width());
		assertTrue(owner.body().width() >= 300, "the owner's column is " + owner.body().width());
	}
}
