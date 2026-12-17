package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PreviewColumnsLayoutTest {
	@ParameterizedTest
	@CsvSource({
		"640, 360, 176, 176, 460, 206, 248",
		"427, 240, 64, 88, 318, 135, 177",
		"960, 540, 284, 284, 672, 312, 354",
		"480, 270, 94, 118, 352, 152, 194",
		"320, 240, 64, 70, 246, 99, 141"
	})
	void equalSquaresAndFortyPixelLegendsFitBothModes(int width, int height, int realisticSize, int flatSize, int rightX,
		int settingsX, int settingsWidth) {
		for (boolean realistic : new boolean[] {false, true}) {
			// BisectedPage places the original columns 10 px from each edge, padded by 4 px on each side.
			// The first WidgetList's row-left inset consists of 10 px plus the vanilla 2 px row offset.
			int totalWidth = Math.round((width - 20) * 0.7F) + Math.round((width - 20) * 0.3F) - 8;
			var layout = PreviewColumnsLayout.fit(width, height, 22, totalWidth, 30, realistic);
			assertEquals(realistic ? realisticSize : flatSize, layout.size());
			assertEquals(settingsX, layout.settingsX());
			assertEquals(settingsWidth, layout.settingsWidth());
			assertEquals(new PreviewColumnsLayout.Column(6, 35, 2, false), layout.left());
			boolean paired = realistic && layout.size() >= PreviewColumnsLayout.PAIRED_MIN_SIZE;
			assertEquals(new PreviewColumnsLayout.Column(rightX, 11, realistic && !paired ? 4 : 3, paired), layout.right());
			assertInside(layout.left(), layout.size(), width, height);
			assertInside(layout.right(), layout.size(), width, height);
			assertTrue(layout.left().x() + layout.size() <= layout.settingsX());
			assertTrue(layout.right().x() >= layout.settingsX() + layout.settingsWidth());
		}
	}

	// The REALISTIC Fit island button took a fourth row in the 3D column, so that preview sat 24 px below the 2D one. Beside the 3D
	// zoom, where the column is wide enough, both previews are level and the other controls keep their rows.
	@ParameterizedTest
	@CsvSource({ "640, 400", "640, 360", "960, 540" })
	void fitIslandSharesTheZoomRowAndThePreviewsAreLevel(int width, int height) {
		int totalWidth = Math.round((width - 20) * 0.7F) + Math.round((width - 20) * 0.3F) - 8;
		var flat = PreviewColumnsLayout.fit(width, height, 22, totalWidth, 30, false);
		var realistic = PreviewColumnsLayout.fit(width, height, 22, totalWidth, 30, true);
		assertTrue(realistic.right().paired());
		assertEquals(realistic.left().previewY(), realistic.right().previewY(), "level previews");
		assertEquals(flat.right(), new PreviewColumnsLayout.Column(realistic.right().x(), realistic.right().controlsY(), 3, false), "same rows as without it");
		assertEquals(flat.size(), realistic.size());
		int fit = PreviewColumnsLayout.pairedWidth(realistic.size());
		int zoom = realistic.size() - fit - PreviewColumnsLayout.PAIR_GAP;
		assertTrue(fit >= 78 && zoom >= fit, "both controls stay wide enough to read: " + zoom + " + " + fit);
	}

	@Test
	void aSmallScreenKeepsFitIslandOnARowOfItsOwn() {
		int totalWidth = Math.round(460 * 0.7F) + Math.round(460 * 0.3F) - 8;
		var layout = PreviewColumnsLayout.fit(480, 270, 22, totalWidth, 30, true);
		assertFalse(layout.right().paired(), "a 118 px pair would cut the zoom's text");
		assertEquals(4, layout.right().controlCount());
		assertEquals(94, layout.size());
	}

	private static void assertInside(PreviewColumnsLayout.Column column, int size, int width, int height) {
		assertTrue(column.x() >= 4);
		assertTrue(column.x() + size <= width - 4);
		assertTrue(column.previewY() + size + 40 <= height - 25 - 4);
		for (int i = 0; i < column.controlCount(); i++) {
			assertTrue(column.controlY(i) >= 4);
			assertTrue(column.controlY(i) + 20 < column.controlY(i + 1));
		}
	}
}
