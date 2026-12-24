package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import org.junit.jupiter.api.Test;

class PreviewLegendLayoutTest {
	private static final ToIntFunction<String> WIDTH = text -> text.codePoints().map(c -> c < 128 ? 5 : 8).sum();
	// A 3840x2400 screen at guiScale 5 with the Unicode font, which rounds it up to 6.
	private static final double OWNER_SCALE = 6;
	private static final List<String> ENGLISH = List.of("Area: ", "Terrain: ", "Biome: ", "Spawn: ");
	private static final List<String> CHINESE = List.of("\u533A\u57DF\uFF1A", "\u5730\u5F62\uFF1A", "\u751F\u7269\u7FA4\u7CFB\uFF1A", "\u51FA\u751F\u70B9\uFF1A");
	private static final String KEY = "Not computed (RTF terrain)";

	// Frame 1135: at 1280x800 and guiScale 2 the English legend was drawn at 0.55, its glyphs 8.8 screen pixels tall, half the height
	// of the screen's other text. Its glyphs now come to at least 12 screen pixels in either font, up to the screen's own text size.
	@Test
	void legendGlyphsAreAtLeastTwelveScreenPixelsTall() {
		for (double guiScale : new double[] { 2, 3, 4, 5, 6 }) {
			for (List<String> labels : List.of(ENGLISH, CHINESE, List.of(KEY))) {
				float scale = PreviewLegendLayout.scale(labels, guiScale);
				String at = "guiScale " + guiScale + " " + labels.getFirst();
				assertTrue(PreviewLegendLayout.glyphHeight(scale, guiScale) >= 12, at);
				assertTrue(scale <= 1.0F, at + ": never larger than the screen's own text");
				assertTrue(PreviewLegendLayout.topOffset(PreviewColumnsLayout.LEGEND_HEIGHT, 4, scale) >= 0, at + ": four lines fit the room below the preview");
			}
		}
		assertEquals(1.0F, PreviewLegendLayout.scale(ENGLISH, 2), "1280x800 at guiScale 2 with the Unicode font, frame 1135: 16 px");
		assertEquals(1.0F, PreviewLegendLayout.scale(ENGLISH, 1), "capped at the screen's own text size");
	}

	// At 1080p in the default font, guiScale 2 left the glyphs 8.8 screen pixels tall, as in frame 1135. Raised text takes whole steps
	// of two screen pixels per font pixel, so it stays as sharp as the rest of the screen.
	@Test
	void theDefaultFontIsRaisedInWholeTwoPixelSteps() {
		assertEquals(1.0F, PreviewLegendLayout.scale(ENGLISH, 2), "1080p at guiScale 2 in the default font: 16 px");
		assertEquals(2.0F / 3, PreviewLegendLayout.scale(ENGLISH, 3), 1e-6F, "1080p at guiScale 3 in the default font: 16 px");
		assertEquals(0.75F, PreviewLegendLayout.scale(ENGLISH, 4), "guiScale 4: three whole screen pixels a font pixel, 24 px glyphs");
		for (double guiScale : new double[] { 2, 3 }) {
			assertEquals(2.0, PreviewLegendLayout.scale(ENGLISH, guiScale) * guiScale, 1e-6, "guiScale " + guiScale + ": two whole screen pixels per font pixel");
		}
	}

	// At 0.55 a font pixel of the English legend covered 3.3 screen pixels on the owner's 4K screen, so its strokes were smeared over
	// pixel edges. Four sixths puts each on four whole screen pixels.
	@Test
	void theOwners4kLegendSitsOnWholeScreenPixels() {
		assertEquals(4.0F / 6, PreviewLegendLayout.scale(ENGLISH, OWNER_SCALE), 1e-6F);
		assertEquals(1.0F, PreviewLegendLayout.scale(CHINESE, OWNER_SCALE));
		assertEquals(4.0F / 6, PreviewLegendLayout.scale(List.of(KEY), OWNER_SCALE), 1e-6F, "the key as well");
		assertEquals(48.0, PreviewLegendLayout.glyphHeight(PreviewLegendLayout.scale(CHINESE, OWNER_SCALE), OWNER_SCALE), 1e-6);
		assertEquals(32.0, PreviewLegendLayout.glyphHeight(PreviewLegendLayout.scale(ENGLISH, OWNER_SCALE), OWNER_SCALE), 1e-3);
	}

	// The key in the preview's corner keeps one line where it fits, and wraps rather than running past the preview where it does not.
	@Test
	void theKeyWrapsToTwoLinesAndNeverRunsPastItsBox() {
		assertEquals(List.of(KEY), PreviewLegendLayout.keyLines(KEY, WIDTH, 300, Locale.US));
		List<String> lines = PreviewLegendLayout.keyLines(KEY, WIDTH, 80, Locale.US);
		assertEquals(List.of("Not computed", "(RTF terrain)"), lines, "the bracket stays whole");
		List<String> tight = PreviewLegendLayout.keyLines(KEY, WIDTH, 40, Locale.US);
		assertEquals(2, tight.size());
		assertTrue(tight.get(1).endsWith("\u2026"), "a rest that needs a third line is cut short");
		for (String line : tight) assertTrue(WIDTH.applyAsInt(line) <= 40, line);
	}

	@Test
	void scalesOnlyAllPlainAsciiLabelsAndFitsFourLinesAtActualSize() {
		assertEquals(4.0F / 6, PreviewLegendLayout.scale(List.of("Area: ", "Terrain: ", "Biome: ", "Spawn: "), OWNER_SCALE), 1e-6F);
		float scale = PreviewLegendLayout.scale(List.of("Area: ", "Terrain: ", "\u751F\u7269\u7FA4\u7CFB\uFF1A", "Spawn: "), OWNER_SCALE);
		assertEquals(1.0F, scale);
		assertEquals(0.0F, PreviewLegendLayout.topOffset(40, 4, scale));
		assertEquals(40, PreviewLegendLayout.LINE_HEIGHT * 4);
		assertEquals(56, PreviewLegendLayout.textWidth(64, scale), "4 px inside the well on each side");
		assertEquals(84, PreviewLegendLayout.textWidth(64, 4.0F / 6));
	}

	@Test
	void longValuesHaveAnEllipsisAndNeverOverflowEitherAlignment() {
		var labels = List.of("\u533A\u57DF\uFF1A", "\u5730\u5F62\uFF1A", "\u751F\u7269\u7FA4\u7CFB\uFF1A", "\u51FA\u751F\u70B9\uFF1A");
		String value = "very_long_biome_identifier";
		int availableWidth = PreviewLegendLayout.textWidth(64, PreviewLegendLayout.scale(labels, OWNER_SCALE));
		int labelWidth = PreviewLegendLayout.labelWidth(labels, availableWidth, WIDTH);
		String left = PreviewLegendLayout.shorten(value, availableWidth - labelWidth, WIDTH);
		var right = PreviewLegendLayout.fitRight(labels.get(2), value, availableWidth, WIDTH);
		assertTrue(left.endsWith("\u2026"));
		assertTrue(labelWidth + WIDTH.applyAsInt(left) <= availableWidth);
		assertTrue(right.value().endsWith("\u2026"));
		assertTrue(right.valueX() >= 0);
		assertEquals(right.suffixX(), right.valueX() + WIDTH.applyAsInt(right.value()));
		assertEquals(availableWidth, right.suffixX() + WIDTH.applyAsInt(right.suffix()));
		assertEquals(" (\u751F\u7269\u7FA4\u7CFB)", right.suffix());
	}

	@Test
	void keepsExactFitsAndNeverSplitsASurrogatePair() {
		assertEquals("area", PreviewLegendLayout.shorten("area", 20, WIDTH));
		assertEquals("\uD83D\uDE80\u2026", PreviewLegendLayout.shorten("\uD83D\uDE80abc", 16, WIDTH));
		assertEquals("", PreviewLegendLayout.shorten("area", 7, WIDTH));
		var line = PreviewLegendLayout.fitRight("Spawn: ", "x0", 80, WIDTH);
		assertEquals("x0", line.value());
		assertEquals(" (Spawn)", line.suffix());
	}
}
