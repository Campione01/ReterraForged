package raccoonman.reterraforged.world.worldgen.cell;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;

public interface CellLookup {
	Cell lookup(int blockX, int blockZ);

	/** A missing neighbour supplies no landform. */
	default byte landform(int blockX, int blockZ) {
		Cell cell = this.lookup(blockX, blockZ);
		return cell == null ? FluvialLandform.NONE : cell.fluvialLandform;
	}
}
