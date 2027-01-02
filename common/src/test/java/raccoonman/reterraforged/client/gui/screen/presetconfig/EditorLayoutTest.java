package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import raccoonman.reterraforged.client.gui.screen.presetconfig.EditorLayout.Span;

/** The numbers of the design at the two sizes it is drawn for, and nothing over anything else at any size. */
class EditorLayoutTest {
	@Test
	void aLargeScreenStandsAsItIsDrawn() {
		var layout = EditorLayout.of(640, 400);
		assertEquals(26, layout.tabX());
		assertEquals(84, layout.tabWidth());
		assertEquals("12 27 334 341", layout.settingsX() + " " + layout.settingsY() + " " + layout.settingsWidth() + " " + layout.settingsHeight());
		assertEquals(308, layout.settingsRowWidth());
		assertEquals("23 19 12", layout.rowPitch() + " " + layout.foldedRowHeight() + " " + layout.landformIndent());
		assertEquals("358 270", layout.sideX() + " " + layout.sideWidth());
		assertEquals("358 50 270", layout.mapX() + " " + layout.mapY() + " " + layout.mapSize());
		assertEquals("324 347 2", layout.seedY() + " " + layout.infoY() + " " + layout.infoLines());
		assertEquals("372 376", layout.footerY() + " " + layout.buttonY());
		assertSpans("358+218 580+48", layout.viewRow(0, false));
		assertSpans("358+154 516+48 568+60", layout.viewRow(40, false));
		assertSpans("358+186 548+28 580+48", layout.viewRow(0, true));
		assertSpans("358+126 488+24 516+48 568+60", layout.viewRow(40, true));
		assertSpans("358+128 488+20 512+116", layout.seedRow());
		assertSpans("206+110 324+110", layout.buttonRow(0));
		assertSpans("168+100 274+96 376+96", layout.buttonRow(60));
	}

	@Test
	void aSmallScreenStandsAsItIsDrawn() {
		var layout = EditorLayout.of(480, 270);
		assertTrue(layout.compact());
		assertEquals(9, layout.tabX());
		assertEquals(66, layout.tabWidth());
		assertEquals("8 27 276 214", layout.settingsX() + " " + layout.settingsY() + " " + layout.settingsWidth() + " " + layout.settingsHeight());
		assertEquals(256, layout.settingsRowWidth());
		assertEquals("22 16 10", layout.rowPitch() + " " + layout.foldedRowHeight() + " " + layout.landformIndent());
		assertEquals("292 180", layout.sideX() + " " + layout.sideWidth());
		assertEquals("303 50 158", layout.mapX() + " " + layout.mapY() + " " + layout.mapSize());
		assertEquals(1, layout.infoLines());
		assertEquals("244 247", layout.footerY() + " " + layout.buttonY());
		assertSpans("292+138 434+38", layout.viewRow(0, false));
		assertSpans("292+108 404+32 440+32", layout.viewRow(20, false));
		assertSpans("292+110 406+24 434+38", layout.viewRow(0, true));
		assertSpans("292+84 380+20 404+32 440+32", layout.viewRow(20, true));
		assertSpans("292+78 372+20 396+76", layout.seedRow());
		assertSpans("144+92 244+92", layout.buttonRow(0));
		assertSpans("94+112 212+84 302+84", layout.buttonRow(60));
		assertFalse(EditorLayout.splits(480, 270));
	}

	@Test
	void twoMapsStandAsTheyAreDrawn() {
		assertTrue(EditorLayout.splits(640, 400));
		var layout = EditorLayout.split(640, 400);
		assertEquals("26 84", layout.tabX() + " " + layout.tabWidth());
		assertEquals("8 27 204 341", layout.settingsX() + " " + layout.settingsY() + " " + layout.settingsWidth() + " " + layout.settingsHeight());
		assertEquals(186, layout.settingsRowWidth());
		assertSpans("220+203", new Span[] { layout.flatView() });
		assertSpans("429+123 556+28 588+44", layout.solidRow());
		assertEquals("220 429 50 203", layout.mapX() + " " + layout.pair().solidMapX() + " " + layout.mapY() + " " + layout.mapSize());
		assertEquals(257, layout.pair().zoomY());
		assertSpans("220+203 429+203", layout.zoomRow());
		assertEquals(281, layout.seedY());
		assertSpans("220+179 403+20", layout.seedRow());
		assertSpans("429+66", new Span[] { layout.pairFit(40) });
		assertEquals("307 320", layout.infoY() + " " + (layout.infoY() + layout.infoStep()));
		assertEquals("372 376", layout.footerY() + " " + layout.buttonY());
		assertEquals(201, EditorLayout.split(640, 360).mapSize());
	}

	@ParameterizedTest
	@CsvSource({ "560, 330", "640, 400", "640, 360", "960, 540", "860, 360", "1280, 400", "1920, 1080" })
	void nothingOfTwoMapsStandsOverAnythingElse(int width, int height) {
		var layout = EditorLayout.split(width, height);
		var pair = layout.pair();
		assertTrue(layout.settingsRowWidth() + layout.settingsX() <= layout.settingsBarX(), "the scrollbar beside the rows");
		assertTrue(layout.settingsX() + layout.settingsWidth() < layout.sideX(), "the settings beside the maps");
		assertTrue(layout.mapX() >= layout.sideX() && layout.mapX() + layout.mapSize() <= layout.sideX() + pair.columnWidth());
		assertTrue(pair.solidMapX() >= pair.solidX() && pair.solidMapX() + layout.mapSize() <= pair.solidX() + pair.columnWidth());
		assertTrue(layout.sideX() + pair.columnWidth() < pair.solidX(), "one map beside the other");
		assertEquals(width - 8, pair.solidX() + pair.columnWidth());
		assertTrue(layout.viewY() + EditorLayout.CONTROL_HEIGHT < layout.mapY());
		assertTrue(layout.mapY() + layout.mapSize() < pair.zoomY());
		assertTrue(pair.zoomY() + EditorLayout.CONTROL_HEIGHT < layout.seedY());
		assertTrue(layout.seedY() + EditorLayout.CONTROL_HEIGHT < layout.infoY());
		assertTrue(layout.infoY() + layout.infoStep() + 9 <= layout.footerY(), "the last line of text above the buttons");
		for (Span[] row : new Span[][] { layout.solidRow(), layout.zoomRow(), layout.seedRow() }) assertApart(row);
	}

	@ParameterizedTest
	@CsvSource({ "640, 400", "480, 270", "640, 360", "427, 240", "960, 540", "768, 480", "320, 240", "1920, 1080" })
	void nothingStandsOverAnythingElse(int width, int height) {
		var layout = EditorLayout.of(width, height);
		assertTrue(layout.tabX() >= 0 && layout.tabX() + layout.tabWidth() * EditorTab.values().length <= width);
		assertTrue(layout.settingsRowWidth() + layout.settingsX() <= layout.settingsBarX(), "the scrollbar beside the rows");
		assertTrue(layout.settingsX() + layout.settingsWidth() < layout.sideX(), "the settings beside the map");
		assertTrue(layout.sideX() + layout.sideWidth() <= width);
		assertTrue(layout.mapX() >= layout.sideX() && layout.mapX() + layout.mapSize() <= layout.sideX() + layout.sideWidth());
		assertTrue(layout.viewY() + EditorLayout.CONTROL_HEIGHT < layout.mapY());
		assertTrue(layout.mapY() + layout.mapSize() < layout.seedY());
		assertTrue(layout.seedY() + EditorLayout.CONTROL_HEIGHT < layout.infoY());
		assertTrue(layout.infoY() + (layout.infoLines() - 1) * EditorLayout.INFO_STEP + 9 <= layout.footerY(), "the last line of text above the buttons");
		assertTrue(layout.buttonY() + EditorLayout.CONTROL_HEIGHT <= height);
		for (Span[] row : new Span[][] { layout.viewRow(0, false), layout.viewRow(44, false), layout.viewRow(0, true), layout.viewRow(44, true), layout.seedRow() }) {
			assertEquals(layout.sideX(), row[0].x());
			assertEquals(layout.sideX() + layout.sideWidth(), row[row.length - 1].right(), "a row is as wide as the side");
			assertApart(row);
		}
		assertApart(layout.buttonRow(0));
		assertApart(layout.buttonRow(108));
	}

	@Test
	void aLabelThatNeedsMoreGetsIt() {
		assertSpans("292+95 391+22 417+55", EditorLayout.of(480, 270).viewRow(47, false));
		assertEquals(128, EditorLayout.of(480, 270).buttonRow(120)[0].width(), "the computation's button");
	}

	private static void assertApart(Span[] row) {
		for (Span span : row) assertTrue(span.width() > 0, "a control of " + span.width());
		for (int i = 1; i < row.length; i++) assertTrue(row[i - 1].right() < row[i].x());
	}

	private static void assertSpans(String expected, Span[] row) {
		var shown = new StringBuilder();
		for (Span span : row) shown.append(shown.isEmpty() ? "" : " ").append(span.x()).append('+').append(span.width());
		assertEquals(expected, shown.toString());
	}
}
