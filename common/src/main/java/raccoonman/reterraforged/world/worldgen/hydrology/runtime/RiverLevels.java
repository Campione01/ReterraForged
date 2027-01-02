package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBounds;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/**
 * How high the water of a landmass's rivers can stand, from its stored lines alone. No column is read, and no land is looked at but that of
 * the asking column. A tile can outlive it in memory. Then it is fetched again, as it is for a single column there, unless a wrapper says
 * in its owns that it is not there.
 */
public final class RiverLevels {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private static final AtomicBoolean TOLD = new AtomicBoolean();

	private RiverLevels() {}

	/**
	 * The highest level, in blocks, that moving water of the landmass at column (x, z) can have in a box, NEGATIVE_INFINITY where none
	 * can stand and POSITIVE_INFINITY where nothing is known. Other landmasses in the box do not count: the sea parts their water from
	 * this one's, and so the answer is the same before and after they are there.
	 *
	 * @param view the overlay of a world, of a tile or of another dimension, also behind a wrapper that passes on searchOwner
	 * @param box minX, minZ, maxX and maxZ in blocks, both ends included
	 * @param broad only rivers of new land that are wide enough for {@code RiverDeposit.LARGE}
	 */
	public static double highest(FluvialOverlay view, int x, int z, int[] box, boolean broad) {
		return highest(view, owner(view, x, z), box, broad);
	}

	/** The bound for a feeder row follows the same producer as the column that asks for it. */
	public static int highestBlock(FluvialOverlay view, int x, int z, int[] box, boolean broad, Levels levels) {
		var island = owner(view, x, z);
		return WaterSurfaceResolver.storedTop(highest(view, island, box, broad), levels,
			island != null && island.reader().header().read.gradedFills);
	}

	private static RealisticFluvialOverlay.Island owner(FluvialOverlay view, int x, int z) {
		RealisticFluvialOverlay.Island island;
		FluvialOverlay source = view.searchOwner();
		if (source instanceof LazyFluvialOverlay lazy) {
			// The way to the source leads past a wrapper, and it may hold back land that is not ready: by its answer or by an exception.
			var owner = view == source || view.owns(x, z) ? lazy.ownerAt(x, z) : null;
			island = owner == null ? null : owner.kept.island();
		} else if (source instanceof RealisticFluvialOverlay fixed) {
			var islands = fixed.islands();
			int owner = new RealisticFluvialOverlay.IslandOwners(islands).indexAt(x, z);
			island = owner < 0 ? null : islands.get(owner);
		} else {
			island = null;
			if (!TOLD.getAndSet(true)) {
				LOGGER.warn("{} does not pass on FluvialOverlay.searchOwner. The water is the same, but lakes and wide rivers take much longer to plan",
					source.getClass().getName());
			}
		}
		return island;
	}

	private static double highest(FluvialOverlay view, RealisticFluvialOverlay.Island island, int[] box, boolean broad) {
		if (island == null) return view.mayWetRiver(box[0], box[1], box[2], box[3]) ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
		if (!broad && island.rills().mayWet(box[0], box[1], box[2], box[3])) return Double.POSITIVE_INFINITY;
		return RiverBounds.highest(island.reader(), box[0], box[1], box[2], box[3], broad);
	}
}
