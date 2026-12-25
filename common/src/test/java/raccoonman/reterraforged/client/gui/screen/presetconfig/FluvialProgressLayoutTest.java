package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FluvialProgressLayoutTest {
	@Test
	void smallerBoxDropsTimeBeforeIsland() {
		var layout = FluvialProgressLayout.fit(96, 2, 3, 2, 3);
		assertTrue(layout.showIsland());
		assertFalse(layout.showTime());
		assertEquals(1.0F, layout.textScale());
		assertInside(96, layout, 2, 5);

		var wrapped = FluvialProgressLayout.fit(96, 3, 3, 2, 3);
		assertFalse(wrapped.showTime());
		assertFalse(wrapped.showIsland());
		assertInside(96, wrapped, 3, 3);
	}

	@Test
	void normalBoxShowsAllLinesAtFullSize() {
		var layout = FluvialProgressLayout.fit(184, 3, 3, 2, 3);
		assertTrue(layout.showIsland());
		assertTrue(layout.showTime());
		assertEquals(1.0F, layout.textScale());
		assertInside(184, layout, 3, 8);
	}

	@Test
	void narrowestSupportedPreviewKeepsTheTitleBarAndAllStageLines() {
		var layout = FluvialProgressLayout.fit(64, 3, 3, 2, 3);
		assertFalse(layout.showIsland());
		assertFalse(layout.showTime());
		assertTrue(layout.textScale() < 1.0F);
		assertInside(64, layout, 3, 3);
	}

	private static void assertInside(int height, FluvialProgressLayout layout, int title, int details) {
		float step = FluvialProgressLayout.LINE * layout.textScale();
		assertTrue(layout.titleY() >= 3.999F);
		assertTrue(layout.titleY() + title * step < layout.barY());
		assertTrue(layout.barY() + FluvialProgressLayout.BAR < layout.detailsY());
		assertTrue(layout.detailsY() + details * step <= height - 3.999F);
	}
}
