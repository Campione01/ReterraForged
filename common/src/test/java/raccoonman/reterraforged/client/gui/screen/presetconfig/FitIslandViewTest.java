package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FitIslandViewTest {
	@Test
	void fitsLargestAxisWithMarginUsingClosestOrdinaryStep() {
		var choice = FitIslandView.choose(box(1_000, 30_000));
		assertEquals(15, choice.zoom());
		assertEquals(33_024, choice.span());
		assertEquals(PreviewScale.worldSpan(choice.zoom()), choice.span());
		assertTrue(PreviewScale.worldSpan(choice.zoom() + 1) < 33_000);
	}

	@Test
	void extendsTheSpanOnlyWhenOrdinaryZoomCannotFit() {
		assertEquals(new FitIslandView.Choice(1, 43_264), FitIslandView.choose(box(39_296, 10_000)));
		assertEquals(new FitIslandView.Choice(1, 58_624), FitIslandView.choose(box(10_000, 53_248)));
		assertEquals(new FitIslandView.Choice(1, 65_536), FitIslandView.choose(box(60_000, 1)));
		assertEquals(38_400, PreviewScale.worldSpan(1));
	}

	@Test
	void firstManualZoomClearsOnlyItsOwnFittedPreviewEvenAtSliderLimit() {
		var map = new FitIslandView();
		var isometric = new FitIslandView();
		var choice = FitIslandView.choose(box(39_296, 1));
		map.fit(choice);
		isometric.fit(choice);
		assertEquals(43_264, map.span(choice.zoom()));
		assertEquals(map.span(choice.zoom()), isometric.span(choice.zoom()));
		assertTrue(map.manualZoom());
		assertEquals(38_400, map.span(choice.zoom()));
		assertEquals(43_264, isometric.span(choice.zoom()));
		assertFalse(map.manualZoom());
		assertTrue(isometric.manualZoom());
		assertEquals(PreviewScale.worldSpan(6), isometric.span(6));
	}

	@Test
	void fittedProjectionKeepsTheWholeSampleGridAndLiftInBounds() {
		int tileSize = PreviewScale.ISOMETRIC_SAMPLE_RESOLUTION;
		int maxLift = 47;
		var projection = FitIslandView.Projection.fitted(tileSize, maxLift);
		int low = -tileSize / 2, high = low + tileSize - 1;
		for (int x : new int[] { low, high }) {
			for (int z : new int[] { low, high }) {
				int left = projection.left(x, z), top = projection.top(x, z);
				assertTrue(left >= 0);
				assertTrue(left + 2 * projection.halfWidth() <= projection.width());
				assertTrue(top - maxLift >= 0);
				assertTrue(top + maxLift + 2 * projection.halfHeight() <= projection.height());
				for (int viewport : new int[] { 96, 184 }) {
					double viewportX = (left - projection.width() / 2) * (double) viewport / projection.width();
					double viewportY = (top - projection.height() / 2) * (double) viewport / projection.height();
					float isoX = projection.isometricX(viewportX, viewport);
					float isoZ = projection.isometricZ(viewportY, viewport);
					assertEquals(x, (isoX + isoZ) * 0.5F, 0.01F);
					assertEquals(z, (isoZ - isoX) * 0.5F, 0.01F);
				}
			}
		}
	}

	private static int[] box(int width, int depth) {
		return new int[] { -20_000, -10_000, -20_000 + width - 1, -10_000 + depth - 1 };
	}
}
