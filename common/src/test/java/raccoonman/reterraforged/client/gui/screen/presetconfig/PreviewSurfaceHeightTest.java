package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.SyntheticOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

class PreviewSurfaceHeightTest {
	@Test
	void rendersTheComposedChannelAndLakeAtTheirSurfaceWithoutMovingOtherCells() {
		var overlay = new SyntheticOverlay(SyntheticOverlay.Mode.FULL, 0, 0, new Levels(256, 63));
		var cell = new Cell();
		for (float[] wet : new float[][] {{SyntheticOverlay.CHANNEL_X0, SyntheticOverlay.CHANNEL_Z0}, {SyntheticOverlay.LAKE_X, SyntheticOverlay.LAKE_Z}}) {
			overlay.mark(cell.reset(), wet[0], wet[1]);
			assertTrue(overlay.compose(cell, wet[0], wet[1]));
			assertTrue(cell.fluvialWaterLevel > cell.height);
			assertEquals(cell.fluvialWaterLevel, PreviewSurfaceHeight.top(cell, true));
			assertEquals(cell.height, PreviewSurfaceHeight.top(cell, false));
		}
		cell.reset().height = 0.75F;
		assertEquals(0.75F, PreviewSurfaceHeight.top(cell, true));
	}
}
