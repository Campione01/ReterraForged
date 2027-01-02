package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class AtlasGoldTest {
	private static final int LAND = 0xFF646464;
	private static final int OTHER = 0x01646464;
	private static final int SHADOW = 0xFF20262A;

	@Test
	void physicalThicknessAndNorthwestFallbackApplyOnEitherAxisAtEveryScale() {
		for (int scale = 1; scale <= 4; scale++) {
			int gold = scale <= 2 ? 1 : 2;
			for (int span = 1; span <= 8; span++) {
				rectangle(scale, gold, span, 12);
				rectangle(scale, gold, 12, span);
			}
		}
	}

	private static void rectangle(int scale, int gold, int across, int down) {
		int width = across + 4, height = down + 4;
		int[] overlay = AtlasGold.overlay(width, height, scale, (x, y) ->
			x >= 2 && y >= 2 && x < across + 2 && y < down + 2 ? LAND : OTHER, 0L, () -> true);
		int span = Math.min(across, down);
		boolean full = span >= 2 * gold + 2;
		for (int y = -2; y < down + 2; y++) {
			for (int x = -2; x < across + 2; x++) {
				int color = overlay[(y + 2) * width + x + 2];
				boolean insideX = x >= 0 && x < across, insideY = y >= 0 && y < down;
				if (insideX && insideY) {
					assertEquals(255, color >>> 24);
					boolean edge = full ? x < gold || y < gold || x >= across - gold || y >= down - gold : span >= 3 && (x == 0 || y == 0);
					assertEquals(edge, (color & 255) >= 228, "the red channel separates gold from the grey interior");
				} else {
					boolean northWest = insideX && y == -1 || insideY && x == -1;
					boolean southEast = insideX && y == down || insideY && x == across;
					assertEquals(span >= 3 && (northWest || full && southEast) ? SHADOW : 0, color);
				}
			}
		}
	}

	@Test
	void aOnePixelNeckBetweenBroadPatchesKeepsItsOwnLightAndNoLine() {
		int width = 20;
		int[] result = AtlasGold.overlay(width, 10, 4, (x, y) -> {
			boolean patches = y >= 2 && y < 8 && (x >= 2 && x < 8 || x >= 12 && x < 18);
			boolean neck = y == 4 && x >= 8 && x < 12;
			return patches || neck ? LAND : OTHER;
		}, 0L, () -> true);
		assertEquals(SHADOW, result[4 * width + 1]);
		assertEquals(SHADOW, result[4 * width + 18]);
		assertEquals(0, result[3 * width + 9]);
		assertEquals(0, result[5 * width + 10]);
		assertEquals(0xFF70787A, result[4 * width + 9]);
	}

	@Test
	void goldBreathesBetweenTheSpecifiedInksWithASmallDiagonalDelay() {
		int width = 70, height = 8;
		AtlasGold.PixelSource selected = (x, y) -> LAND;
		var start = AtlasGold.overlay(width, height, 1, selected, 0L, () -> true);
		var crest = AtlasGold.overlay(width, height, 1, selected, 600L, () -> true);
		var low = AtlasGold.overlay(width, height, 1, selected, 1800L, () -> true);
		assertEquals(0xFF5BCFF4, start[0]);
		assertEquals(0xFF84E4FF, crest[0]);
		assertEquals(0xFF44BAE4, low[0]);
		assertNotEquals(start[0], start[32]);
		assertArrayEquals(start, AtlasGold.overlay(width, height, 1, selected, 2400L, () -> true));
		assertEquals(0xFF6C6D6D, start[3 * width + 61]);
		assertEquals(0xFF7B7F80, start[3 * width + 29]);
		assertEquals(0xFF7B7F80, crest[3 * width + 61]);
		assertEquals(0xFF6C6D6D, crest[3 * width + 29]);
	}

	@Test
	void lightChangesAtTheSnowThresholdAndOnNarrowAndThreadlikeValleys() {
		assertEquals(0xFFCFD0D0, interior(8, 0xFFCDCDCD, 0L));
		assertEquals(0xFFD0CFCC, interior(8, 0xFFCECECE, 0L));
		assertEquals(0xFF6E7070, interior(3, LAND, 0L));
		assertEquals(0xFF7B7F80, interior(3, LAND, 600L));
		assertEquals(0xFF70787A, interior(1, LAND, 0L));
		assertEquals(0xFF788689, interior(2, LAND, 600L));
		assertEquals(0xFFFFFBF5, interior(2, 0xFFFFFFFF, 0L));
		assertEquals(0xFFFFF9ED, interior(1, 0xFFFFFFFF, 600L));
	}

	private static int interior(int width, int base, long millis) {
		int x = width / 2, y = 64 - x;
		return AtlasGold.overlay(width, 70, 1, (col, row) -> base, millis, () -> true)[y * width + x];
	}

	@Test
	void protectedPixelsStayClearAndSeveralEdgesCastJustOneShadowIntoAHole() {
		int side = 15, center = 7 * side + 7;
		var dark = AtlasGold.overlay(side, side, 2, (x, y) -> x == 7 && y == 7 ? OTHER : LAND, 0L, () -> true);
		var clear = AtlasGold.overlay(side, side, 2, (x, y) -> x == 7 && y == 7 ? 0 : LAND, 0L, () -> true);
		assertEquals(SHADOW, dark[center]);
		assertEquals(0, clear[center]);
	}

	@Test
	void reuseClearsOldPixelsAndEachDisplayedPixelIsReadOnlyOnce() {
		int[] target = new int[90];
		Arrays.fill(target, 0xFF00FFFF);
		var reads = new AtomicInteger();
		assertSame(target, AtlasGold.overlay(target, 10, 9, 3, (x, y) -> {
			assertEquals(y * 10 + x, reads.getAndIncrement());
			return LAND;
		}, 0L, () -> true));
		assertEquals(90, reads.get());
		assertNotEquals(0, target[89]);
		assertSame(target, AtlasGold.overlay(target, 8, 7, 3, (x, y) -> x % 2 == 0 ? OTHER : 0, 33L, () -> true));
		assertArrayEquals(new int[90], target);
		assertThrows(IllegalArgumentException.class, () -> AtlasGold.overlay(target, 10, 10, 1, (x, y) -> LAND, 0L, () -> true));
	}

	@Test
	void supersededWorkStopsBeforeReadingAnotherRow() {
		var reads = new AtomicInteger();
		assertThrows(CancellationException.class, () -> AtlasGold.overlay(12, 200, 4, (x, y) -> {
			reads.incrementAndGet();
			return LAND;
		}, 0L, () -> reads.get() < 24));
		assertEquals(24, reads.get());
	}
}
