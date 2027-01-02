package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

/** The stored rule at a dry column. A new wet neighbour says nothing about the age of this land. */
public final class SoftWaterColumns {
	private SoftWaterColumns() {}

	public static boolean at(FluvialOverlay view, int x, int z) {
		FluvialOverlay source = view.searchOwner();
		if (source instanceof LazyFluvialOverlay lazy) {
			// As in RiverLevels: a wrapper is asked before the way leads past it.
			var owner = view == source || view.owns(x, z) ? lazy.ownerAt(x, z) : null;
			return owner != null && owner.kept.island().reader().header().read.softWaters;
		}
		if (source instanceof RealisticFluvialOverlay fixed) {
			var islands = fixed.islands();
			int owner = new RealisticFluvialOverlay.IslandOwners(islands).indexAt(x, z);
			return owner >= 0 && islands.get(owner).reader().header().read.softWaters;
		}
		return false;
	}
}
