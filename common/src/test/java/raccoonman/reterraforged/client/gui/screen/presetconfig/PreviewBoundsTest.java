package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/** Love's preview bounds: Fit frames the whole sampled island with a margin, and ground the result does not cover is marked. */
class PreviewBoundsTest {
	private static final int[] OWNED = { 0, 0, 999, 999 };
	private static final int[] SAMPLED = { -400, -300, 1_500, 1_300 };

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void fitFramesTheSamplingBoundsWithAMargin() {
		int[] box = PresetEditorPage.fitBox(result(OWNED, SAMPLED));
		assertArrayEquals(SAMPLED, box, "Fit frames the sampled lattice, shore and guard band included");
		FitIslandView.Choice choice = FitIslandView.choose(box);
		long extent = Math.max((long) SAMPLED[2] - SAMPLED[0], (long) SAMPLED[3] - SAMPLED[1]) + 1;
		assertTrue(choice.span() * 10L >= extent * 11L, "at least a tenth of margin: span " + choice.span() + " for extent " + extent);
	}

	@Test
	void withoutSamplingBoundsFitFallsBackToTheOwnedBox() {
		assertArrayEquals(OWNED, PresetEditorPage.fitBox(result(OWNED, null)), "falls back to the owned box");
		assertEquals(null, PresetEditorPage.fitBox(null));
	}

	@Test
	void theSamplingBoxCoversEveryNodeAndHalfASpacingAround() {
		assertArrayEquals(new int[] { 96, -54, 192, 122 }, RealisticPreparation.samplingBox(100, -50, 12, 22, 8), "every node and half a spacing around");
	}

	@Test
	void uncomputedGroundIsDarkenedAndHatched() {
		int grass = 0xFF3E8C5E;
		assertEquals(UncomputedShade.HATCH, UncomputedShade.apply(grass, 0, 0), "on a hatch diagonal");
		assertEquals(UncomputedShade.HATCH, UncomputedShade.apply(grass, 3, 1));
		int dimmed = UncomputedShade.apply(grass, 1, 0);
		assertEquals(0xFF000000 | (0x3E * 2 / 5) << 16 | (0x8C * 2 / 5) << 8 | 0x5E * 2 / 5, dimmed, "off the diagonals the colour is darkened");
		assertNotEquals(RenderMode.waterColor(), UncomputedShade.HATCH, "distinct from water");
		assertNotEquals(UncomputedShade.HATCH, UncomputedShade.apply(RenderMode.waterColor(), 1, 0));
	}

	@Test
	void marksKnowWhichPixelsNoIslandOwns() {
		RealisticMarks all = new RealisticMarks(2, new boolean[4], new boolean[] { true, true, true, true });
		assertFalse(all.anyUncomputed(), "an island fills the frame");
		RealisticMarks edge = new RealisticMarks(2, new boolean[4], new boolean[] { true, false, true, true });
		assertTrue(edge.anyUncomputed(), "the frame reaches past the island");
		assertFalse(edge.owned(1, 0));
		assertTrue(edge.owned(0, 1));
	}

	private static FluvialResult result(int[] owned, int[] sampled) {
		return new FluvialResult() {
			@Override
			public FluvialResultIdentity identity() {
				return new FluvialResultIdentity("manifest", "hash", 1L, "input", "settings");
			}

			@Override
			public boolean ownsAnchor(int x, int z) {
				return true;
			}

			@Override
			public FluvialOverlay overlay() {
				return null;
			}

			@Override
			public int[] primaryIslandBox() {
				return owned;
			}

			@Override
			public int[] primarySamplingBox() {
				return sampled;
			}

			@Override
			public FluvialBundle bundle() {
				return java.util.List::of;
			}

			@Override
			public void release() {
			}
		};
	}
}
