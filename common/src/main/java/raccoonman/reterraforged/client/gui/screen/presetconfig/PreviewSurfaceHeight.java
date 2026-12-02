package raccoonman.reterraforged.client.gui.screen.presetconfig;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;

final class PreviewSurfaceHeight {
	private PreviewSurfaceHeight() {
	}

	static float top(Cell cell, boolean realistic) {
		return realistic && FluvialLandform.holdsWater(cell.fluvialLandform)
			? Math.max(cell.height, cell.fluvialWaterLevel) : cell.height;
	}
}
