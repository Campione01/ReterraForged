package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;

/**
 * What a lazy overlay knows and is doing at one moment, for a screen or a command: every landmass it has located, and the state
 * of the scheduler. A copy; taking it waits for nothing and changes nothing.
 *
 * @param landmasses in the order they were located
 * @param paused whether background work is held
 * @param idle whether background work has the idle workers
 * @param concurrency landmasses computed at one time
 * @param computing computations running now
 * @param queued computations waiting for their turn
 * @param nodeBudget the node budget landmasses are computed with from now on
 * @param quality the quality of that budget, when it is one
 */
public record ExplorationStatus(List<Entry> landmasses, boolean paused, boolean idle, int concurrency, int computing, int queued, int nodeBudget,
	@Nullable FluvialQuality quality) {

	public enum State {
		/** Located, and nothing has needed it yet. */
		TO_COME,
		/** Needed: being looked up, or waiting for its computation's turn. */
		QUEUED,
		COMPUTING,
		READY,
		/** The world refused it: it keeps RTF's own rivers. */
		LEGACY_RIVERS,
		/** Its stored files cannot be used: it keeps RTF's own rivers. */
		DAMAGED
	}

	/**
	 * One landmass.
	 *
	 * @param id its id, as its files and its store entry carry it
	 * @param startBlockX the block of its canonical start
	 * @param coarseNodes its size in identity land nodes at {@code identitySpacing}
	 * @param priority the most urgent reason it is wanted for, while it is queued or computing
	 * @param reason what asked for it, when that was said
	 * @param stage the stage of the computation, while it is computing
	 * @param progress how far the computation has come, 0 to 1
	 * @param workers the workers the computation may use
	 * @param starts how often the computation was started: more than once after it was stopped for more urgent work or a pause
	 * @param nodeBudget the node budget it was computed or refused with; 0 while that is not decided or not known
	 * @param quality the quality of that budget, when it is one
	 * @param computeMillis the time of the computation: so far while computing, the whole of it when it was computed in this
	 *        session, -1 otherwise
	 * @param bytes the size of its files; 0 when it has none, -1 when unknown
	 * @param recalled whether it was found already kept, as opposed to decided in this session
	 * @param refusalKind why it keeps RTF's own rivers
	 * @param identityKind the canonical identity namespace; null for a legacy source
	 * @param identitySpacing the spacing in blocks of the identity land nodes
	 */
	public record Entry(String id, int startBlockX, int startBlockZ, int coarseNodes, State state, @Nullable LandmassPriority priority, @Nullable String reason,
		String stage, double progress, int workers, int starts, int nodeBudget, @Nullable FluvialQuality quality, long computeMillis, long bytes, boolean recalled,
		@Nullable String refusalKind, @Nullable String refusalDetail, @Nullable LandmassKind identityKind, int identitySpacing) {
		public Entry(String id, int startBlockX, int startBlockZ, int coarseNodes, State state, @Nullable LandmassPriority priority, @Nullable String reason,
			String stage, double progress, int workers, int starts, int nodeBudget, @Nullable FluvialQuality quality, long computeMillis, long bytes, boolean recalled,
			@Nullable String refusalKind, @Nullable String refusalDetail) {
			this(id, startBlockX, startBlockZ, coarseNodes, state, priority, reason, stage, progress, workers, starts, nodeBudget, quality, computeMillis,
				bytes, recalled, refusalKind, refusalDetail, null, CoarseLandBitmap.SPACING);
		}
	}

	/** The quality whose node budget this is, or null. */
	@Nullable
	public static FluvialQuality quality(int nodeBudget) {
		for (FluvialQuality quality : FluvialQuality.values()) {
			if (quality.nodeBudget() == nodeBudget) {
				return quality;
			}
		}
		return null;
	}
}
