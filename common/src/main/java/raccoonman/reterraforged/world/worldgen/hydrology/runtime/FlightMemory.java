package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryNeed;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryVerdict.Ground;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryVerdict.Round;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryWaiter;

/**
 * What one flight has learnt about the memory of its landmass, and its wait for that memory. A shortage of the moment decides nothing
 * about a landmass. When somebody waits for it, the refused computation unwinds and is parked with this as its room.
 * <p>
 * <b>What ends the wait.</b> The refused step fits beside everything reserved; its refusal has become final ({@link Ground}); or nobody
 * waits any more, and the flight goes on as background work. Until then {@link HeapReservations#makeRoom} asks others to give way and has
 * garbage collected. Memory held by computations somebody else waits for comes back when they end. If the server stands still for it, or a
 * player has only asked for the landmass by hand, the wait lasts five minutes at most. A stopping server ends the wait itself
 * ({@link ServerStop}); from then on only the maximum heap is final.
 * <p>
 * Used by the running body, and by the scheduler's check while the body is parked, never by both.
 */
final class FlightMemory implements LandmassScheduler.Room {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	/** The dedicated server's watchdog leaves no more than this out of a tick. */
	static final long LONGEST_STANDSTILL_NANOS = CanonicalLandmassSource.FLOOD_ROOM_WAIT_NANOS;
	private static final long BACKOFF_NANOS = TimeUnit.SECONDS.toNanos(1);
	private static final int BACKOFF_STEPS = 5, FREE_RETRIES = 3;

	private final String landmassId;
	private final HeapReservations account;
	private final Supplier<MemoryWaiter> waiter;
	private final BooleanSupplier serverStops;
	/** Of the refusals that were not final, the one that needs the most in this mode. */
	private @Nullable LandmassUnavailableException refusal;
	/** The mode of the last refusal; null when it came from a read of the store. */
	private @Nullable ComputationProfile mode;
	private @Nullable LandmassUnavailableException judged;
	/** The last refusal that was final, unless the maximum heap was the reason. The result of the flight then follows from it. */
	private @Nullable LandmassUnavailableException decided;
	/** The rounds of collections made for a refused step of this mode itself. The account knows those of the wait. */
	private final List<Round> rounds = new ArrayList<>();
	/** The round right before this run. It says something only about a refusal that names no amount. */
	private @Nullable Round roundBefore;
	/** Whether one was made for this flight. The rounds of others alone never end its wait without certainty. */
	private boolean collected;
	/** All waits until the last look at them, and the last part of them in which the server stood still. */
	private long waitedNanos, standstillNanos;
	private long lookedAt, notBefore;
	/** How often the flight was parked since its mode last changed. */
	private int tries;
	private boolean besideOthers;

	/**
	 * @param waiter who waits for the flight now
	 * @param serverStops whether the server of the world has begun to stop
	 */
	FlightMemory(String landmassId, HeapReservations account, Supplier<MemoryWaiter> waiter, BooleanSupplier serverStops) {
		this.landmassId = Objects.requireNonNull(landmassId);
		this.account = Objects.requireNonNull(account);
		this.waiter = Objects.requireNonNull(waiter);
		this.serverStops = Objects.requireNonNull(serverStops);
	}

	MemoryWaiter waiter() { return this.waiter.get(); }

	long waitedNanos() { return this.waitedNanos; }

	/**
	 * Why this refusal is final for the landmass in this mode; null when it is one of the moment, which is remembered then.
	 *
	 * @param mode null for a read of the store
	 */
	@Nullable Ground judge(@Nullable ComputationProfile mode, LandmassUnavailableException failure) {
		MemoryNeed need = failure.memoryNeed();
		boolean same = this.judged != null && Objects.equals(mode, this.mode);
		if (!same) this.rounds.clear();
		Round shown = need.round() != null ? need.round() : need.known() || !this.account.vacant() ? null : this.roundBefore;
		if (shown != null && !this.rounds.contains(shown)) this.rounds.add(shown);
		this.collected |= shown != null;
		this.roundBefore = null;
		this.mode = mode;
		this.judged = failure;
		var ground = this.ground(need);
		if (ground != null) {
			LOGGER.warn("REALISTIC landmass {} cannot have the memory it needs: mode={} requiredBytes={} besideReserve={} freeBytes={} "
				+ "maxHeapBytes={} reservedByOthersBytes={} waitedMillis={} waiter={} certain={} reason={}: {}", this.landmassId,
				mode == null ? "READ" : mode.isFast() ? "QUICK" : "FULL", need.bytes(), need.besideReserve(), this.account.freeBytes(),
				this.account.heapLimitBytes(), this.account.reserved(), TimeUnit.NANOSECONDS.toMillis(this.waitedNanos), this.waiter.get(),
				ground.certain(), ground.reason(), failure.getMessage());
			this.refusal = this.judged = null;
			this.decided = ground == Ground.MAXIMUM_HEAP ? null : failure;
			return ground;
		}
		same &= this.refusal != null && !this.refusal.memoryNeed().forecast();
		if (!same) this.tries = 0;
		if (!same || !need.known() || need.bytes() >= this.refusal.memoryNeed().bytes()) this.refusal = failure;
		return null;
	}

	/** For a step that is refused now. */
	private @Nullable Ground ground(MemoryNeed need) {
		var ground = this.account.ground(need, this.rounds);
		if (ground != Ground.MAXIMUM_HEAP && this.serverStops.getAsBoolean()) return null;
		if (ground != null && ground.certain()) return ground;
		var asking = this.waiter.get();
		if (!asking.endsInDecision()) return null;
		long limitedNanos = asking == MemoryWaiter.REQUEST ? this.waitedNanos : asking.serverStands() ? this.standstillNanos : 0L;
		if (!need.forecast() && limitedNanos >= LONGEST_STANDSTILL_NANOS) return Ground.LONGEST_WAIT;
		return this.collected ? ground : null;
	}

	/**
	 * Once the server stops, no result may be kept that follows from a shortage, unless the landmass needs more than the maximum heap.
	 *
	 * @return the refusal such a result follows from, once: it is one of the moment again, and the flight starts over. Null otherwise
	 */
	@Nullable LandmassUnavailableException takeBack() {
		var shortage = this.decided;
		if (shortage == null || !this.serverStops.getAsBoolean()) return null;
		this.decided = null;
		return shortage;
	}

	private boolean fits(MemoryNeed need) { return need.known() && this.account.fits(need); }

	/** Before a try in this mode: the refusal the flight was parked with, if it has become final for the mode since. Then a try is no use. */
	@Nullable LandmassUnavailableException finalRefusal(ComputationProfile mode) {
		// What the full mode gives follows from no shortage.
		if (!mode.isFast()) this.decided = null;
		var known = this.refusal;
		if (known == null || !mode.equals(this.mode) || this.fits(known.memoryNeed())) return null;
		return this.ground(known.memoryNeed()) != null ? known : null;
	}

	/** Whether waiting can still help after this failure of a run, which may also come from a read of the store. */
	boolean mayFitLater(LandmassUnavailableException failure) {
		// A refusal that has become final for the mode ends a request by hand. Judged again as a read, it would lose what its rounds showed.
		return failure == this.judged || failure != this.decided && this.judge(null, failure) == null;
	}

	/** Ends a refused run that has given everything back, after {@link #mayFitLater}. The body runs again when {@link #open} says so. */
	LandmassScheduler.Parked park(LandmassUnavailableException failure) {
		MemoryNeed need = failure.memoryNeed();
		LOGGER.info("REALISTIC landmass {} waits for memory: requiredBytes={} reservedByOthersBytes={}: {}", this.landmassId, need.bytes(),
			this.account.reserved(), failure.getMessage());
		this.lookedAt = this.account.nanoTime();
		this.notBefore = this.tries == 0 ? this.lookedAt : this.lookedAt + (BACKOFF_NANOS << Math.min(this.tries - 1, BACKOFF_STEPS));
		this.tries++;
		this.besideOthers = !need.alone();
		return new LandmassScheduler.Parked(this, failure);
	}

	@Override
	public boolean open() {
		this.look();
		String ended = this.waitEnded();
		if (ended == null) return false;
		LOGGER.info("REALISTIC landmass {} goes on after waiting {} ms for memory in all: {}", this.landmassId,
			TimeUnit.NANOSECONDS.toMillis(this.waitedNanos), ended);
		return true;
	}

	private void look() {
		long now = this.account.nanoTime(), passed = now - this.lookedAt;
		this.lookedAt = now;
		this.waitedNanos += passed;
		this.standstillNanos = this.waiter.get().serverStands() ? this.standstillNanos + passed : 0L;
	}

	/** What has ended the wait, for the log; null while it goes on. */
	private @Nullable String waitEnded() {
		if (!this.waiter.get().waits()) return "nobody waits for it";
		MemoryNeed need = Objects.requireNonNull(this.refusal).memoryNeed();
		if (need.forecast()) return "it was refused as background work, before the player came";
		if (this.fits(need)) {
			// A step can fail although its need seemed to fit. It is tried less and less often then, unless the others have left since.
			boolean othersLeft = this.besideOthers && this.tries <= FREE_RETRIES && this.account.vacant();
			return this.lookedAt - this.notBefore >= 0L || othersLeft ? "it fits" : null;
		}
		var ground = this.ground(need);
		if (ground != null) return ground.reason();
		Round round = this.account.makeRoom(need, this.waiter, this.waitedNanos);
		if (round == null) return null;
		this.look();
		this.collected = true;
		if (!need.known()) {
			// It can only be tried once more in the heap as it is now.
			this.roundBefore = round;
			return "the garbage is gone";
		}
		if (this.fits(need)) return "it fits";
		ground = this.ground(need);
		return ground == null ? null : ground.reason();
	}
}
