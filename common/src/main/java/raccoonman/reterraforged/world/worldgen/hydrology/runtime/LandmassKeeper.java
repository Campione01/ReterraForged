package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.IOException;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Where the landmasses of a world are kept once they are decided: only in memory for one session ({@link #inMemory}), or in the
 * world's landmass store ({@link StoredLandmassKeeper}). The lazy overlay asks it first whenever a landmass is first needed, and
 * hands it every computed landmass and every refusal of the world before anything may read them: what {@link #keep} and
 * {@link #refuse} return is as durable as this keeper makes it.
 * <p>
 * Called from any thread; for one landmass from one thread at a time.
 */
public interface LandmassKeeper extends AutoCloseable {

	/**
	 * What is kept of one landmass.
	 *
	 * @param island its read layer, when it is ready
	 * @param refusal why it keeps RTF's own rivers, when it does: the world's refusal, or what is wrong with its files
	 * @param damaged whether the refusal says that the kept files cannot be used; such a refusal is of this keeper, not of the world
	 * @param recalled whether the keeper already had it, as opposed to having been handed it in this session
	 * @param nodeBudget the node budget it was computed or refused with; 0 when unknown
	 * @param storedFormHash the content hash of its stored form, when it is ready
	 * @param bytes the size of its files, 0 when it has none, -1 when unknown
	 * @param profile the actual solver of the committed island, independent of current settings
	 */
	record Kept(@Nullable RealisticFluvialOverlay.Island island, @Nullable LandmassSource.Refused refusal, boolean damaged, boolean recalled, int nodeBudget,
		@Nullable String storedFormHash, long bytes, ComputationProfile profile) {
		public Kept(@Nullable RealisticFluvialOverlay.Island island, @Nullable LandmassSource.Refused refusal, boolean damaged,
				boolean recalled, int nodeBudget, @Nullable String storedFormHash, long bytes) {
			this(island, refusal, damaged, recalled, nodeBudget, storedFormHash, bytes, ComputationProfile.STANDARD);
		}

		private static final Kept ORPHANED = new Kept(null, null, false, true, 0, null, -1L);

		/**
		 * Files of the landmass without their entry, left by a writer that was interrupted: nothing was ever read from them. The
		 * landmass is computed again, and a computation that gives the same files completes them.
		 */
		public static Kept orphan() {
			return ORPHANED;
		}

		public boolean orphaned() {
			return this.island == null && this.refusal == null;
		}
	}

	/** The keeper holds the landmass in another form than the one it was handed. */
	final class Conflict extends Exception {
		private static final long serialVersionUID = 1L;

		public Conflict(String message, Throwable cause) {
			super(message, cause);
		}
	}

	/**
	 * What is kept of the landmass, or null when nothing is and it has to be computed.
	 *
	 * @throws IOException the keeper could not be read now; nothing is known and nothing is remembered
	 */
	@Nullable
	Kept recall(LandmassSource.Plan plan) throws IOException;

	/** Whether a recall would find the landmass finished, from what the keeper knows without opening it. */
	default boolean keeps(LandmassSource.Plan plan) throws IOException {
		return false;
	}

	/** A recall that can report that a previously committed STANDARD domain was cleared for recomputation. */
	record Recall(@Nullable Kept kept, boolean standardRepair) {
	}

	default Recall recallForComputation(LandmassSource.Plan plan) throws IOException {
		return new Recall(this.recall(plan), false);
	}

	/**
	 * Keeps a computed landmass and returns its read layer.
	 *
	 * @param workers threads the keeper may use
	 * @throws IOException it could not be kept now; it stays not computed
	 * @throws Conflict the keeper holds other files of this landmass
	 */
	Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers) throws IOException, Conflict;

	/**
	 * As above, for a keeper that asks for memory before it opens what it has just stored.
	 *
	 * @throws LandmassUnavailableException {@link LandmassUnavailableException#landmassStored} when that memory is not there: the landmass is
	 *         kept, and {@link #recall} opens it
	 */
	default Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers, OpeningRoom room)
		throws IOException, Conflict {
		return this.keep(plan, nodeBudget, computed, workers);
	}

	/** The heap for opening a landmass whose files are written, when their real sizes are known. */
	@FunctionalInterface
	interface OpeningRoom {
		OpeningRoom UNLIMITED = bytes -> {};

		/**
		 * Asks once and does not wait for the memory of others.
		 *
		 * @param bytes everything the opening allocates that is live at one time
		 * @throws HeapReservations.Shortage it is not there
		 */
		void atLeast(long bytes);
	}

	/** Keeps the world's refusal of a landmass. */
	Kept refuse(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Refused refusal) throws IOException, Conflict;

	/** The keeper can recall finished results after the overlay retires its local copy. */
	default boolean canRecallEvicted() {
		return false;
	}

	@Override
	default void close() {
	}

	/** Keeps landmasses for this session only, their stored forms whole in memory. */
	static LandmassKeeper inMemory() {
		return new LandmassKeeper() {
			@Override
			public Kept recall(LandmassSource.Plan plan) {
				return null;
			}

			@Override
			public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers) throws IOException {
				StoredForm stored = computed.stored();
				int[] box = RealisticFluvialOverlay.ownedBox(stored);
				if (box == null) {
					throw new IOException("Landmass " + plan.id() + " owns no node");
				}
				return new Kept(new RealisticFluvialOverlay.Island(new FluvialReader(stored), box[0], box[1], box[2], box[3],
					computed.riverContinents(), null, computed.rills() == null ? RillPlan.EMPTY : computed.rills()), null, false, false, nodeBudget, computed.storedFormHash().value(), 0L, computed.profile());
			}

			@Override
			public Kept refuse(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Refused refusal) {
				return new Kept(null, refusal, false, false, nodeBudget, null, 0L);
			}
		};
	}
}
