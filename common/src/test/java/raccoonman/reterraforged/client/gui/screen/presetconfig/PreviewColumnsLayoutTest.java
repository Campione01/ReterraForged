package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
			assertEquals(new PreviewColumnsLayout.Column(6, 35, 2), layout.left());
			assertEquals(new PreviewColumnsLayout.Column(rightX, 11, realistic ? 4 : 3), layout.right());
			assertInside(layout.left(), layout.size(), width, height);
			assertInside(layout.right(), layout.size(), width, height);
			assertTrue(layout.left().x() + layout.size() <= layout.settingsX());
			assertTrue(layout.right().x() >= layout.settingsX() + layout.settingsWidth());
		}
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
