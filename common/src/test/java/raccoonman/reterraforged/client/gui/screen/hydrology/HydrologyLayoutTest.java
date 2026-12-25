package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyLayout.Rect;

/** The screen's fixed places at the reference 640 x 400 size and at the sizes around it. */
class HydrologyLayoutTest {
	// The legend at about 280 px wide takes three rows, at 200 px four, below that five.
	private static int legendRows(int width) {
		return width >= 280 ? 3 : width >= 200 ? 4 : 5;
	}

	private static boolean overlap(Rect a, Rect b) {
		return a.x() < b.right() && b.x() < a.right() && a.y() < b.bottom() && b.y() < a.bottom();
	}

	private static void assertInside(Rect outer, Rect inner, String name) {
		assertTrue(inner.x() >= outer.x() && inner.y() >= outer.y() && inner.right() <= outer.right() && inner.bottom() <= outer.bottom(),
			name + " " + inner + " lies inside " + outer);
	}

	@Test
	void theOwnersScreenGetsASquareMapBesideAWideEnoughColumn() {
		HydrologyLayout layout = HydrologyLayout.of(640, 400, HydrologyLayoutTest::legendRows);
		assertTrue(layout.mapShown());
		assertEquals(layout.map().width(), layout.map().height());
		assertEquals(legendRows(layout.map().width()) * HydrologyLayout.LINE, layout.legend().height(), "the legend has the rows it needs");
		assertTrue(layout.map().width() >= 280, "the map is " + layout.map().width());
		assertTrue(layout.status().width() >= HydrologyLayout.MIN_COLUMN);
		assertEquals(layout.content().bottom(), layout.legend().bottom(), "the legend closes the content area");
		for (Rect part : List.of(layout.map(), layout.legend(), layout.status(), layout.tabs(), layout.body())) {
			assertInside(layout.content(), part, "part");
		}
		List<Rect> parts = List.of(layout.map(), layout.legend(), layout.status(), layout.tabs(), layout.body());
		for (int i = 0; i < parts.size(); i++) {
			for (int j = i + 1; j < parts.size(); j++) {
				assertFalse(overlap(parts.get(i), parts.get(j)), parts.get(i) + " and " + parts.get(j));
			}
		}
		assertTrue(layout.done().y() >= 400 - HydrologyLayout.FOOTER, "Done sits in the footer");
	}

	@Test
	void largerScreensGrowTheMapAndNarrowOnesDropIt() {
		HydrologyLayout owner = HydrologyLayout.of(640, 400, HydrologyLayoutTest::legendRows);
		HydrologyLayout wide = HydrologyLayout.of(960, 600, HydrologyLayoutTest::legendRows);
		assertTrue(wide.map().width() > owner.map().width());
		HydrologyLayout smallest = HydrologyLayout.of(320, 240, HydrologyLayoutTest::legendRows);
		assertTrue(smallest.mapShown(), "Minecraft's smallest screen still has room for a map");
		assertTrue(smallest.status().width() >= HydrologyLayout.MIN_COLUMN);
		HydrologyLayout narrow = HydrologyLayout.of(300, 240, HydrologyLayoutTest::legendRows);
		assertFalse(narrow.mapShown());
		assertEquals(narrow.content().x(), narrow.status().x(), "without a map the column takes the whole width");
		assertEquals(narrow.content().width(), narrow.body().width());
	}

	@Test
	void aWiderLegendNeverPushesTheMapPastTheContent() {
		for (int rows = 1; rows <= 6; rows++) {
			int fixed = rows;
			HydrologyLayout layout = HydrologyLayout.of(640, 400, width -> fixed);
			assertEquals(fixed * HydrologyLayout.LINE, layout.legend().height());
			assertTrue(layout.legend().bottom() <= layout.content().bottom());
		}
	}
}
