package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

/**
 * The one place that decides whether a memory refusal is final for a landmass on this machine. A step down to the simpler mode and
 * RTF's own rivers are kept in the world for good, so both need a {@link Ground}. Every other shortage is one of the moment: the
 * landmass stays open. What the game's own collections leave free is never a ground, because it still counts garbage.
 */
public final class MemoryVerdict {
	/** One completed collection decides alone when the step lacks more than this part of the maximum heap. */
	private static final int CLEAR_GAP_DIVISOR = 10;
	/** Below that, the game may just hold more than usual: a second one has to agree, at least this much later. */
	static final long APART_NANOS = TimeUnit.SECONDS.toNanos(20);
	/** The game's own data changes, so the last round must not be older. */
	static final long FRESH_NANOS = TimeUnit.SECONDS.toNanos(60);

	private MemoryVerdict() {}

	/** Why a refusal is final. */
	public enum Ground {
		MAXIMUM_HEAP(true, "it needs more than the maximum heap less its reserve"),
		ONE_COLLECTION(true, "a completed collection left it short by more than a tenth of the maximum heap"),
		TWO_COLLECTIONS(true, "two completed collections left it short"),
		NO_COLLECTION_COMPLETED(false, "collection could not be completed"),
		LONGEST_WAIT(false, "the longest wait for memory is over");

		private final boolean certain;
		private final String reason;

		Ground(boolean certain, String reason) {
			this.certain = certain;
			this.reason = reason;
		}

		/** Whether the landmass cannot fit here at all. The other grounds only give the wait of a player an end. */
		public boolean certain() { return this.certain; }

		/** For the log. */
		public String reason() { return this.reason; }
	}

	/**
	 * What one round of collections for a waiting player has shown about a refused step.
	 *
	 * @param missingBytes how much the step still lacked when nobody else computed or held memory; zero or less when it fitted
	 * @param atNanos when the round ended, on the clock of its {@link AdmissionCollector}
	 * @param completed whether a full collection was seen to complete. Otherwise short-lived arrays have only provoked the game's own
	 */
	public record Round(long missingBytes, long atNanos, boolean completed) {}

	/**
	 * @param needBytes what the refused step needs in all, with what it already held; negative when unknown
	 * @param roomBytes the most it can ever get here: the maximum heap, minus the reserve its admission keeps free
	 * @param rounds those made for the step, in any order
	 * @param nanoClock the clock of {@link Round#atNanos}, read only when there are rounds
	 * @return null when the refusal is one of the moment
	 */
	static @Nullable Ground ground(long needBytes, long roomBytes, long maxHeapBytes, List<Round> rounds, LongSupplier nanoClock) {
		if (needBytes > roomBytes) return Ground.MAXIMUM_HEAP;
		if (rounds.isEmpty()) return null;
		long now = nanoClock.getAsLong();
		Ground weaker = null;
		for (var last : rounds) {
			if (last.missingBytes <= 0L || now - last.atNanos > FRESH_NANOS) continue;
			if (last.completed && last.missingBytes > maxHeapBytes / CLEAR_GAP_DIVISOR) return Ground.ONE_COLLECTION;
			for (var earlier : rounds) {
				if (earlier == last || earlier.missingBytes <= 0L) continue;
				if (!last.completed || !earlier.completed) weaker = Ground.NO_COLLECTION_COMPLETED;
				else if (last.atNanos - earlier.atNanos >= APART_NANOS) return Ground.TWO_COLLECTIONS;
			}
		}
		return weaker;
	}
}
