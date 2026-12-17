package raccoonman.reterraforged.client.gui.fluvialui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;

class FluvialUiKitTest {
	private static final String SPRITES = "/assets/reterraforged/textures/gui/sprites/fluvial/";
	private static final double[] MARKS = {0.25D, 0.50D, 0.75D};

	@Test
	void gaugeWidthIsThePanelLessItsMarginsWithinLimits() {
		assertEquals(158, FluvialProgressBar.width(178), "normal: 10 px each side");
		assertEquals(156, FluvialProgressBar.width(176), "the 640x400 preview");
		assertEquals(85, FluvialProgressBar.width(97), "very narrow: 6 px each side");
		assertEquals(82, FluvialProgressBar.width(94));
		assertEquals(296 - 24, FluvialProgressBar.width(296), "12 px each side from 220");
		assertEquals(FluvialProgressBar.MIN_WIDTH, FluvialProgressBar.width(40), "never under 56");
		assertEquals(FluvialProgressBar.MAX_WIDTH, FluvialProgressBar.width(400), "never over 280");
	}

	@Test
	void anyProgressShowsTheMeniscusAndFullFillsTheChannel() {
		assertEquals(0, FluvialProgressBar.filled(158, 0.0D));
		assertEquals(0, FluvialProgressBar.filled(158, Double.NaN));
		assertEquals(2, FluvialProgressBar.filled(158, 0.001D), "two pixels of water as soon as it starts");
		assertEquals(77, FluvialProgressBar.filled(158, 0.5D));
		assertEquals(154, FluvialProgressBar.filled(158, 1.0D));
		assertEquals(154, FluvialProgressBar.filled(158, 1.5D));
	}

	@Test
	void waterDriftsOnePixelEvery140MillisecondsAndCancellingStandsStill() {
		assertEquals(0, FluvialProgressBar.drift(FluvialProgressBar.Mode.WATER, 40, 82, 0L));
		assertEquals(0, FluvialProgressBar.drift(FluvialProgressBar.Mode.WATER, 40, 82, 139L));
		assertEquals(1, FluvialProgressBar.drift(FluvialProgressBar.Mode.WATER, 40, 82, 140L));
		assertEquals(7, FluvialProgressBar.drift(FluvialProgressBar.Mode.WATER, 40, 82, 7 * 140L));
		assertEquals(0, FluvialProgressBar.drift(FluvialProgressBar.Mode.WATER, 40, 82, 8 * 140L), "an eight pixel pattern");
		assertEquals(3, FluvialProgressBar.drift(FluvialProgressBar.Mode.PUBLISHING, 40, 82, 3 * 140L));
		for (long t = 0; t < 2000; t += 70) {
			assertEquals(0, FluvialProgressBar.drift(FluvialProgressBar.Mode.CANCELLING, 40, 82, t), "cancelling is frozen at " + t);
			assertEquals(0, FluvialProgressBar.drift(FluvialProgressBar.Mode.WATER, 78, 82, t), "a full channel is still at " + t);
		}
	}

	@Test
	void cancellingDrawsTheSameAtEveryMomentAndWaterMoves() {
		assertEquals(draw(FluvialProgressBar.Mode.CANCELLING, 0L), draw(FluvialProgressBar.Mode.CANCELLING, 140L * 3));
		assertNotEquals(draw(FluvialProgressBar.Mode.WATER, 0L), draw(FluvialProgressBar.Mode.WATER, 140L));
		assertNotEquals(draw(FluvialProgressBar.Mode.PUBLISHING, 0L), draw(FluvialProgressBar.Mode.PUBLISHING, 140L));
	}

	@Test
	void theGaugeIsTwelveOrTenPixelsWithBrassMarksAndAMeniscus() {
		for (FluvialProgressBar.Size size : List.of(FluvialProgressBar.Size.STANDARD, FluvialProgressBar.Size.COMPACT)) {
			RecordingCanvas canvas = new RecordingCanvas();
			FluvialProgressBar.draw(canvas, 0, 0, 82, size, FluvialProgressBar.Mode.WATER, 40, MARKS, 1, 0L);
			var frame = canvas.ops.getFirst();
			assertEquals(size == FluvialProgressBar.Size.STANDARD ? 12 : 10, frame.height());
			assertEquals(82, frame.width());
			assertEquals(FluvialUiPalette.EDGE_OUTER, frame.color());
			var marks = canvas.of("fill").stream().filter(op -> op.width() == 1 && op.height() == (size == FluvialProgressBar.Size.STANDARD ? 3 : 2)).toList();
			assertEquals(List.of(2 + 20, 2 + 39, 2 + 59), marks.stream().map(RecordingCanvas.Op::x).toList(), "a mark at each quarter of the channel");
			assertEquals(FluvialUiPalette.BRASS_PASSED, marks.get(0).color(), "the passed mark is bright");
			assertEquals(FluvialUiPalette.BRASS_DIM, marks.get(1).color());
			int water = size.water;
			assertTrue(canvas.of("fill").stream().anyMatch(op -> op.x() == 2 + 39 && op.width() == 1 && op.height() == water
				&& op.color() == FluvialProgressBar.Mode.WATER.foam), "the meniscus's bright front");
			int rows = canvas.of("region").stream().mapToInt(RecordingCanvas.Op::height).distinct().sum();
			assertEquals(size == FluvialProgressBar.Size.STANDARD ? 8 : 5 + 1, rows, "four bands, the compact gauge keeping rows 0-4 and 6");
		}
	}

	// A row's inline gauge: five pixels, a one-pixel ink edge round the texture's surface, main and deep rows, no bevel or marks.
	@Test
	void theMiniGaugeIsFivePixelsOfInkRoundThreeRowsOfWater() {
		RecordingCanvas canvas = new RecordingCanvas();
		FluvialProgressBar.draw(canvas, 0, 0, 60, FluvialProgressBar.Size.MINI, FluvialProgressBar.Mode.WATER, 30, new double[0], 0, 0L);
		var frame = canvas.ops.getFirst();
		assertEquals(List.of(60, 5, FluvialUiPalette.EDGE_OUTER), List.of(frame.width(), frame.height(), frame.color()));
		var well = canvas.of("fill").get(1);
		assertEquals(List.of(1, 1, 58, 3, FluvialUiPalette.WELL_BG), List.of(well.x(), well.y(), well.width(), well.height(), well.color()),
			"the channel inside a one-pixel edge");
		assertTrue(canvas.of("fill").stream().noneMatch(op -> op.color() == FluvialUiPalette.BEVEL_SHADOW || op.color() == FluvialUiPalette.WELL_LIP),
			"no bevel");
		assertEquals(List.of(0, 3, 6), canvas.of("region").stream().map(RecordingCanvas.Op::v).distinct().toList(), "surface, main and deep rows");
		assertEquals(List.of(1, 2, 3), canvas.of("region").stream().map(RecordingCanvas.Op::y).distinct().toList(), "one row each");
		assertTrue(canvas.of("fill").stream().anyMatch(op -> op.x() == 1 + 29 && op.height() == 3 && op.color() == FluvialProgressBar.Mode.WATER.foam),
			"the meniscus");
		assertEquals(58, FluvialProgressBar.Size.MINI.inner(60));
	}

	@Test
	void legendScaleKeepsEveryFontPixelOnWholeScreenPixels() {
		assertEquals(4.0F / 6, FluvialText.integerSafeScale(true, 6), 1e-6F, "GUI 6: 4/6");
		assertEquals(3.0F / 4, FluvialText.integerSafeScale(true, 4), 1e-6F, "GUI 4: 3/4");
		assertEquals(3.0F / 5, FluvialText.integerSafeScale(true, 5), 1e-6F);
		assertEquals(2.0F / 3, FluvialText.integerSafeScale(true, 3), 1e-6F);
		assertEquals(1.0F, FluvialText.integerSafeScale(true, 2));
		assertEquals(1.0F, FluvialText.integerSafeScale(true, 1));
		for (int guiScale = 1; guiScale <= 8; guiScale++) {
			float scale = FluvialText.integerSafeScale(true, guiScale);
			double pixels = scale * guiScale;
			assertEquals(Math.rint(pixels), pixels, 1e-5, "GUI " + guiScale + ": whole screen pixels");
			assertTrue(pixels >= 2 || scale == 1.0F, "GUI " + guiScale + ": at least two screen pixels a font pixel");
			assertEquals(1.0F, FluvialText.integerSafeScale(false, guiScale), "Chinese stays at full size at GUI " + guiScale);
		}
		assertTrue(FluvialText.ascii(List.of("Area: ", "512x512")));
		assertFalse(FluvialText.ascii(List.of("Area: ", "区域")));
	}

	@Test
	void cutTextEndsInAnEllipsisAndNumbersKeepTheirUnits() {
		assertEquals("abc", FluvialText.fit(RecordingCanvas.GAME_WIDTH, "abc", 18));
		assertEquals("ab…", FluvialText.fit(RecordingCanvas.GAME_WIDTH, "abcdef", 18));
		assertEquals("", FluvialText.fit(RecordingCanvas.GAME_WIDTH, "abcdef", 5));
		assertEquals("needs 1200 MiB, 800 MiB free, 45 %", FluvialText.keepUnits("needs 1200 MiB, 800 MiB free, 45 %"));
	}

	@Test
	void everyTextColourReadsOnEveryGroundItIsDrawnOn() {
		int scrimOverSnow = over(FluvialUiPalette.PANEL_SCRIM, 0xFFFFFFFF);
		int scrimOverNight = over(FluvialUiPalette.PANEL_SCRIM, 0xFF000000);
		int[] grounds = {FluvialUiPalette.PANEL_SOLID, FluvialUiPalette.WELL_BG, scrimOverSnow, scrimOverNight};
		int[] texts = {FluvialUiPalette.TEXT_PRIMARY, FluvialUiPalette.TEXT_SECONDARY, FluvialUiPalette.TEXT_MUTED, FluvialUiPalette.TEXT_SECTION};
		for (int ground : grounds) {
			for (int text : texts) assertReadable(text, ground);
			for (StatusTone tone : StatusTone.values()) {
				assertReadable(tone.accent, ground);
				assertReadable(tone.badgeText, ground);
			}
		}
		for (StatusTone tone : StatusTone.values()) {
			assertReadable(tone.badgeText, tone.badgeBackground);
			assertReadable(FluvialUiPalette.TEXT_PRIMARY, tone.badgeBackground);
		}
	}

	@Test
	void everyToneHasTheSpecColoursAndItsOwnIcon() {
		Map<StatusTone, int[]> spec = Map.of(
			StatusTone.IDLE, new int[] {0xFFC8D6E3, 0xFF1F2A36, 0xFFD2DEE8, 0},
			StatusTone.COMPUTING, new int[] {0xFF7CE0FA, 0xFF123040, 0xFF9CE9FF, 1},
			StatusTone.QUEUED, new int[] {0xFF96C2FA, 0xFF182A42, 0xFFA8CEFF, 3},
			StatusTone.READY, new int[] {0xFF7CE3AC, 0xFF143328, 0xFF96EDBE, 4},
			StatusTone.STALE, new int[] {0xFFF7D26A, 0xFF382B14, 0xFFFCE08B, 5},
			StatusTone.REFUSED, new int[] {0xFFFFA37A, 0xFF3D2116, 0xFFFFBA99, 6},
			StatusTone.FAILED, new int[] {0xFFFF9191, 0xFF401A1D, 0xFFFFACAC, 7},
			StatusTone.DAMAGED, new int[] {0xFFDF9FF2, 0xFF321D3D, 0xFFE8B3F7, 8});
		Set<Integer> slots = new HashSet<>();
		for (StatusTone tone : StatusTone.values()) {
			int[] expected = spec.get(tone);
			assertEquals(expected[0], tone.accent, tone + " accent");
			assertEquals(expected[1], tone.badgeBackground, tone + " badge ground");
			assertEquals(expected[2], tone.badgeText, tone + " badge text");
			assertEquals(expected[3], tone.iconSlot, tone + " icon");
			assertTrue(slots.add(tone.iconSlot), tone + " shares an icon");
		}
		assertEquals(0xFF6E5724, StatusTone.STALE.frameTint);
		assertEquals(0xFF6E3B2B, StatusTone.REFUSED.frameTint);
		assertEquals(0xFF7A3236, StatusTone.FAILED.frameTint);
		assertEquals(1, FluvialUiSprites.iconSlot(StatusTone.COMPUTING, 0L));
		assertEquals(2, FluvialUiSprites.iconSlot(StatusTone.COMPUTING, 400L), "the computing icon's second frame");
		assertEquals(1, FluvialUiSprites.iconSlot(StatusTone.COMPUTING, 800L));
		assertEquals(5, FluvialUiSprites.iconSlot(StatusTone.STALE, 400L));
	}

	@Test
	void spritesHaveTheirSizesAndEveryIconCellIsDrawn() throws IOException {
		BufferedImage frame = image("fluvial_panel_frame.png");
		BufferedImage water = image("bar_water_fill.png");
		BufferedImage icons = image("status_icons.png");
		assertEquals(List.of(16, 16, 16, 8, 64, 16), List.of(frame.getWidth(), frame.getHeight(), water.getWidth(), water.getHeight(),
			icons.getWidth(), icons.getHeight()));
		assertEquals(0xFF090E14, frame.getRGB(0, 0), "the frame's ink edge");
		assertEquals(0xFFC49E5A, frame.getRGB(2, 2), "the brass corner");
		assertEquals(0, frame.getRGB(8, 8) >>> 24, "a clear centre");
		assertEquals(FluvialProgressBar.Mode.WATER.surface, water.getRGB(0, 0));
		assertEquals(FluvialProgressBar.Mode.WATER.foam, water.getRGB(1, 0));
		assertEquals(FluvialProgressBar.Mode.WATER.upper, water.getRGB(0, 1));
		assertEquals(FluvialProgressBar.Mode.WATER.main, water.getRGB(0, 3));
		assertEquals(FluvialProgressBar.Mode.WATER.deep, water.getRGB(0, 7));
		for (int slot = 0; slot <= 8; slot++) {
			assertTrue(drawn(icons, slot), "icon cell " + slot);
		}
		int bytes = 0;
		for (String name : List.of("fluvial_panel_frame.png", "fluvial_panel_frame.png.mcmeta", "bar_water_fill.png", "status_icons.png")) {
			try (InputStream in = resource(name)) {
				bytes += in.readAllBytes().length;
			}
		}
		assertTrue(bytes < 2048, "all three sprites with the metadata under 2 KB: " + bytes);
	}

	@Test
	void theFrameIsNineSlicedWithItsCornersWhole() throws IOException {
		JsonObject meta;
		try (InputStream in = resource("fluvial_panel_frame.png.mcmeta")) {
			meta = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
		}
		JsonObject scaling = meta.getAsJsonObject("gui").getAsJsonObject("scaling");
		assertEquals("nine_slice", scaling.get("type").getAsString());
		assertEquals(16, scaling.get("width").getAsInt());
		assertEquals(16, scaling.get("height").getAsInt());
		int border = scaling.get("border").getAsInt();
		assertTrue(border >= 7 && border * 2 < 16, "the 5 px brass corners at 2 px fit inside the corner slices: " + border);
	}

	private static List<RecordingCanvas.Op> draw(FluvialProgressBar.Mode mode, long now) {
		RecordingCanvas canvas = new RecordingCanvas();
		FluvialProgressBar.draw(canvas, 0, 0, 82, FluvialProgressBar.Size.COMPACT, mode, 40, MARKS, 1, now);
		return canvas.ops;
	}

	private static boolean drawn(BufferedImage icons, int slot) {
		for (int y = 0; y < 8; y++) {
			for (int x = 0; x < 8; x++) {
				if (icons.getRGB(slot % 8 * 8 + x, slot / 8 * 8 + y) >>> 24 != 0) return true;
			}
		}
		return false;
	}

	private static BufferedImage image(String name) throws IOException {
		try (InputStream in = resource(name)) {
			return ImageIO.read(in);
		}
	}

	private static InputStream resource(String name) {
		InputStream in = FluvialUiKitTest.class.getResourceAsStream(SPRITES + name);
		assertNotNull(in, name);
		return in;
	}

	// WCAG 2 contrast, computed here from the sRGB values.
	static void assertReadable(int text, int ground) {
		double ratio = contrast(text, ground);
		assertTrue(ratio >= 4.5, String.format("%08X on %08X is %.2f:1", text, ground, ratio));
	}

	static double contrast(int a, int b) {
		double la = luminance(a);
		double lb = luminance(b);
		return (Math.max(la, lb) + 0.05D) / (Math.min(la, lb) + 0.05D);
	}

	private static double luminance(int argb) {
		return 0.2126D * channel(argb >> 16) + 0.7152D * channel(argb >> 8) + 0.0722D * channel(argb);
	}

	private static double channel(int value) {
		double c = (value & 0xFF) / 255.0D;
		return c <= 0.04045D ? c / 12.92D : Math.pow((c + 0.055D) / 1.055D, 2.4D);
	}

	private static int over(int top, int bottom) {
		double alpha = (top >>> 24) / 255.0D;
		int color = 0xFF000000;
		for (int shift = 0; shift <= 16; shift += 8) {
			double mixed = alpha * (top >> shift & 0xFF) + (1 - alpha) * (bottom >> shift & 0xFF);
			color |= (int) Math.round(mixed) << shift;
		}
		return color;
	}
}
