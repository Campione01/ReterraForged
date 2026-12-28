package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * One process-wide account for the temporary workspaces of canonical region floods and exact solves.
 * A solve keeps its reservation across worker checkpoints, including in-place suspension.
 * <p>
 * <b>What is reserved.</b> An owner's temporary workspace of at least {@link #FLOOR_BYTES}; each requirement carries headroom
 * for smaller allocations. A flood that waits for another flood reports an empty workspace and reserves nothing.
 * <p>
 * <b>Nothing is counted twice.</b> A lookup reads free heap once, when it begins, and takes {@link #snapshot()} then. What
 * another reservation certainly held allocated at that moment is missing from that reading already; only what it holds beyond
 * that counts against the lookup. For the same reason a requirement that exceeds the reading is not refused outright when the
 * reading plus what the others held in it would cover it: it waits for them.
 * <p>
 * <b>Garbage is not in the way.</b> A reading counts garbage as used, and the JVM collects it only when it needs the room. So a request of the
 * running game also passes when everything reserved with it fits beside the reserve and beside what the game held after the last collection
 * ({@link GameHeap}). That evidence only ever admits: a shortage of the moment stays one, and it makes no refusal final.
 * <p>
 * <b>Who gives way.</b> Reservations are ordered by the stamp their owner took when it began ({@link #stamp()}), matching the
 * order in which region floods win each other's tiles. A {@link Shortage} names the workspaces that block an allocation that
 * would otherwise fit. Floods unwind, wait for those workspaces to close ({@link #awaitRoom}), and try once with the same stamp
 * ({@link Shortage#seniority}). A senior flood whose next table growth would not fit beside juniors can revoke their leases.
 * A revoked owner sees the shortage at its next cancellation check ({@link Reservation#revoked}).
 * <p>
 * A reservation is closed when its work ends; its peak is reported to the {@link AdmissionCollector}, whose
 * next refusal may then collect once.
 * <p>
 * <b>Who a player waits for.</b> A request that holds nothing can ask the owners of the open reservations to give way
 * ({@link #askForRoom}), can have garbage collected for it ({@link #makeRoom}) and can learn whether its shortage is final
 * ({@link #ground}).
 */
public final class HeapReservations {
	/** A workspace smaller than this is not reserved. */
	public static final long FLOOR_BYTES = 1L << 20;
	private static final HeapReservations SHARED = new HeapReservations(AdmissionCollector.shared(), System::nanoTime,
		Runtime.getRuntime().maxMemory(), AdmissionCollector::freeHeap, LockSupport::parkNanos, new HeapCeiling.Jvm());
	private final AdmissionCollector collector;
	private final LongSupplier clock;
	private final long maxHeap;
	private final @Nullable LongSupplier measuredFreeHeap;
	private final @Nullable LongConsumer park;
	private final List<Reservation> open = new ArrayList<>();
	private final HeapCeiling ceiling;
	private final GameHeap game;
	private final HeapRegions regions;
	private long total, peakTotal;
	/** How often a reservation has begun to hold memory, and how often one has given some back. */
	private long holdings;
	private volatile long releases;
	/** The threads that compute a landmass now, and how many computations have begun. */
	private final List<Thread> computing = new ArrayList<>();
	private long computations;
	private final java.util.concurrent.atomic.AtomicLong stamps = new java.util.concurrent.atomic.AtomicLong();
	private volatile Snapshot snapshot = Snapshot.EMPTY;

	public HeapReservations(AdmissionCollector collector) { this(collector, System::nanoTime); }

	/** Tests supply the clock {@link #awaitRoom} measures its bound with. */
	public HeapReservations(AdmissionCollector collector, LongSupplier nanoClock) {
		this(collector, nanoClock, 0L, null);
	}

	HeapReservations(AdmissionCollector collector, LongSupplier nanoClock, long maxHeap, @Nullable LongSupplier measuredFreeHeap) {
		this(collector, nanoClock, maxHeap, measuredFreeHeap, null);
	}

	/** An injected heap can also supply the passage of time and natural reclamation. */
	HeapReservations(AdmissionCollector collector, LongSupplier nanoClock, long maxHeap, @Nullable LongSupplier measuredFreeHeap,
			@Nullable LongConsumer park) {
		this(collector, nanoClock, maxHeap, measuredFreeHeap, park, HeapCeiling.Collections.NONE);
	}

	/** @param collections the collections of the heap that {@code measuredFreeHeap} reads */
	HeapReservations(AdmissionCollector collector, LongSupplier nanoClock, long maxHeap, @Nullable LongSupplier measuredFreeHeap,
			@Nullable LongConsumer park, HeapCeiling.Collections collections) {
		this.park = park;
		this.collector = Objects.requireNonNull(collector);
		this.clock = Objects.requireNonNull(nanoClock);
		this.maxHeap = maxHeap;
		this.measuredFreeHeap = measuredFreeHeap;
		this.ceiling = new HeapCeiling(collector::nanoTime, heapLimitBytes(), this::measuredFreeBytes, collections);
		this.game = new GameHeap(collections);
		this.regions = new HeapRegions(collections.regionBytes());
	}

	public static HeapReservations shared() { return SHARED; }

	/** How this heap stores large arrays. Requests to this account, and what they say is there already, count such arrays with their ends. */
	public HeapRegions regions() { return this.regions; }

	/** The maximum heap in bytes. */
	public long heapLimitBytes() { return this.maxHeap == 0L ? Runtime.getRuntime().maxMemory() : this.maxHeap; }

	/** A thread that owns reservations and can be asked to give them up. */
	public interface Holder {
		/** The landmass for the current attempt, read without taking any lock. */
		default @Nullable String landmassId() { return null; }

		/** Reservation delta in bytes, under the account monitor. Only update counters here. */
		default void grantChanged(long delta) {}

		/**
		 * A player waits for memory this thread's reservations hold. Background work stops at its next safe point, closes them and is
		 * queued again. Work a player waits for, and work that is writing its result, keeps them and ends by itself. It returns at
		 * once and is called without this account's monitor.
		 */
		void giveWay();

		/**
		 * Whether this thread gives its memory back some day while the caller stays where it computes. It returns at once and is called without
		 * this account's monitor.
		 *
		 * @param asked whether it is asked to give way meanwhile
		 */
		boolean goesOn(boolean asked);
	}

	/** Asks the owners of all memory that others hold now, and all other computations, to give way; see {@link Holder#giveWay}. */
	public void askForRoom() {
		List<Holder> holders = new ArrayList<>();
		synchronized (this) {
			for (var reservation : this.open) {
				if (reservation.bytes > 0L && reservation.owner != null && reservation.owner != Thread.currentThread()
					&& !holders.contains(reservation.owner)) holders.add(reservation.owner);
			}
			for (var thread : this.computing) {
				if (thread != Thread.currentThread() && thread instanceof Holder holder && !holders.contains(holder)) holders.add(holder);
			}
		}
		holders.forEach(Holder::giveWay);
	}

	/** Ends with {@link #close}, on the thread that began it. */
	public interface Computation extends AutoCloseable {
		@Override void close();
	}

	/**
	 * The calling thread computes a landmass until the result is closed. Between its reservations, a solved landmass for one is in the heap
	 * without any. So nothing read meanwhile shows how much the heap can hold, and {@link #askForRoom} asks this thread too.
	 */
	public Computation compute() {
		Thread self = Thread.currentThread();
		synchronized (this) {
			boolean first = this.total == 0L && this.computing.isEmpty();
			this.computing.add(self);
			this.computations++;
			if (first) this.ceiling.busy();
		}
		return () -> {
			synchronized (this) {
				if (this.computing.remove(self) && this.total == 0L && this.computing.isEmpty()) this.ceiling.quiet();
			}
		};
	}

	/** Whether no reservation holds memory and no other thread computes. */
	public synchronized boolean vacant() { return this.total == 0L && !othersCompute(); }

	private boolean othersCompute() {
		return this.computing.stream().anyMatch(thread -> thread != Thread.currentThread());
	}

	/** Grows whenever a workspace gives memory back, in part or as a whole. */
	public long releases() { return this.releases; }

	/** Whether the step would be admitted now, beside everything the open workspaces hold. */
	public boolean fits(MemoryNeed need) {
		if (!need.besideReserve()) return measuredFreeBytes() >= need.bytes();
		synchronized (this) {
			long reserve = Origin.OTHER.headroom(heapLimitBytes());
			var beside = new Beside(null, 0L, measuredFreeBytes() - reserve, this.snapshot);
			return Math.max(beside.alone - beside.seniors - beside.juniors, roomAfterCollection(null, 0L, reserve)) >= need.bytes();
		}
	}

	/**
	 * Under the monitor: the room for one workspace beside all others and beside a reserve, by what the last collection of the JVM has left and not
	 * by the free heap of this moment.
	 *
	 * @param self the workspace that asks, null for a request that holds nothing
	 * @param certainBytes what the owner of that workspace certainly holds now, if it has let go of something since it last told
	 * @return bytes, {@link Long#MIN_VALUE} when no collection is known
	 */
	private long roomAfterCollection(@Nullable Reservation self, long certainBytes, long reserveBytes) {
		long held = this.game.mostBytes(self, certainBytes);
		return held == GameHeap.UNKNOWN ? Long.MIN_VALUE : this.maxHeap - reserveBytes - held - (this.total - (self == null ? 0L : self.bytes));
	}

	/**
	 * Whether a request that exceeds its reading of the free heap fits all the same once the JVM collects, as its last collection shows. Like that
	 * reading it is compared without the reserve.
	 *
	 * @param self the workspace of the request, null when it has none
	 */
	public synchronized boolean fitsAfterCollection(@Nullable Reservation self, long required) {
		return required <= roomAfterCollection(self, Long.MAX_VALUE, 0L);
	}

	/** Whether the JVM tells of the collections of this heap, so that a wait can end with one and garbage does not hide the room for long. */
	public boolean seesCollections() { return this.game.observed(); }

	/** Grows with each of those collections. */
	long collections() { return this.game.collections(); }

	/** The number of the one that the account goes by. A pause that only marks can leave it at an earlier one. */
	long countedCollection() { return this.game.counted(); }

	/** Whether that collection has left less than half of the reserve free, whoever holds the rest. */
	boolean crowded() {
		long used = this.game.usedBytes();
		return used != GameHeap.UNKNOWN && this.maxHeap - used < withinReserve(Origin.OTHER.headroom(this.maxHeap));
	}

	/** The free heap the step needs while nobody else holds memory, in bytes; {@link Long#MAX_VALUE} when it named no amount. */
	long freeBytesFor(MemoryNeed need) {
		if (!need.known()) return Long.MAX_VALUE;
		long reserve = need.besideReserve() ? Origin.OTHER.headroom(heapLimitBytes()) : 0L;
		return Math.min(need.bytes(), Long.MAX_VALUE - reserve) + reserve;
	}

	/** Whether the step needs more than this heap has beside the reserve with no other workspace in it and all garbage gone. */
	public boolean exceedsHeap(MemoryNeed need) { return need.known() && freeBytesFor(need) > heapLimitBytes(); }

	/** Whether the step probably cannot fit now, however long the game's own collections go on. A hint, which decides nothing. */
	boolean hopeless(MemoryNeed need) { return need.known() && freeBytesFor(need) > this.ceiling.likelyFreeBytes(); }

	/** The same beside what the open workspaces hold. */
	private boolean blockedByOthers(MemoryNeed need) {
		long held = reserved();
		return held > 0L && need.known() && freeBytesFor(need) > Math.min(heapLimitBytes(), this.ceiling.likelyFreeBytes()) - held;
	}

	/**
	 * The verdict on a refused step ({@link MemoryVerdict}): why it is final for the landmass on this machine, or null while it is one
	 * of the moment. A forecast is never final.
	 *
	 * @param rounds made for the same step before, beside {@link MemoryNeed#round}. Those of {@link #makeRoom} are known here
	 */
	public MemoryVerdict.@Nullable Ground ground(MemoryNeed need, List<MemoryVerdict.Round> rounds) {
		if (need.forecast()) return null;
		var known = new ArrayList<>(rounds);
		if (need.round() != null && !known.contains(need.round())) known.add(need.round());
		if (need.known()) known.addAll(this.ceiling.rounds(freeBytesFor(need)));
		long max = heapLimitBytes();
		return MemoryVerdict.ground(need.bytes(), need.besideReserve() ? max - Origin.OTHER.headroom(max) : max, max, known,
			this.collector::nanoTime);
	}

	/** Whether the step can never fit here, even with no other workspace and with all garbage gone. */
	public boolean certain(MemoryNeed need) {
		var ground = ground(need, List.of());
		return ground != null && ground.certain();
	}

	/**
	 * What a player's wait does for its memory each time it looks. While others compute or hold memory, background work is asked to give
	 * way. Once nobody does, only garbage can be in the way: as soon as the wait allows it, a round of collections is made
	 * ({@link AdmissionCollector#collectForPlayer}), which can take about twelve seconds on the calling thread. That thread computes
	 * nothing and holds no lock.
	 *
	 * @param waiter who waits now
	 * @param waitedNanos how long the wait has lasted
	 * @return what the round has shown about this step, {@code missingBytes} being 1 when the step named no amount; null when none was
	 *         made or it shows nothing, because others have used the heap or nobody waits any more
	 */
	public MemoryVerdict.@Nullable Round makeRoom(MemoryNeed need, Supplier<MemoryWaiter> waiter, long waitedNanos) {
		var asking = waiter.get();
		long before;
		synchronized (this) { before = vacant() ? this.holdings + this.computations : -1L; }
		if (before < 0L) {
			if (waitedNanos >= MemoryWaiter.SERVER.graceNanos || asking == MemoryWaiter.STOPPING || blockedByOthers(need)) askForRoom();
			return null;
		}
		if (this.collector.untilRoundNanos(asking, waitedNanos, hopeless(need)) > 0L) return null;
		long needed = freeBytesFor(need);
		var round = this.collector.collectForPlayer(this::measuredFreeBytes, needed, heapLimitBytes(), waiter);
		if (round == null) return null;
		synchronized (this) {
			// Work that came and went meanwhile spoils the one reading of a completed collection. A provoked round takes seconds and keeps
			// its best reading, so it only has to end with nobody in the way.
			if (!vacant() || round.collectionCompleted() && this.holdings + this.computations != before) return null;
			this.ceiling.shown(round, needed);
			return new MemoryVerdict.Round(need.known() ? needed - round.available() : 1L, round.endNanos(), round.collectionCompleted());
		}
	}

	/**
	 * The refusal of a step for which its owner has just made a round while nobody else used the heap.
	 *
	 * @param heldBytes the most that the owner itself may have held in that reading. It counts as free: the account does not know every
	 *        array of a running solve, so only what is missing even then shows that the step does not fit
	 */
	Shortage refusedAfter(AdmissionCollector.Reading round, Shortage refusal, long heldBytes) {
		long missing = freeBytesFor(refusal.need) - round.available() - heldBytes;
		return refusal.after(new MemoryVerdict.Round(missing, round.endNanos(), round.collectionCompleted()));
	}

	/** Another world opens, or the last one has closed: nothing that was read about the heap until now counts any more. */
	public void forgetReadings() {
		this.ceiling.forget();
		this.game.forget();
	}

	/** Free heap now in bytes, with the reserve and with what the open workspaces have not allocated yet. */
	public long freeBytes() { return measuredFreeBytes(); }

	/** The time on the clock of this account, in nanoseconds. */
	public long nanoTime() { return this.clock.getAsLong(); }

	/** Whether the server stands still; see {@link AdmissionCollector#serverStands}. */
	public boolean serverStands() { return this.collector.serverStands(); }

	/** Passes at most this much time of a wait for memory, in nanoseconds of {@link #nanoTime}. The caller holds no lock. */
	public void pause(long nanos) {
		if (this.park != null) this.park.accept(nanos);
		else LockSupport.parkNanos(nanos);
	}

	/** Under the monitor: the only place where the size of a reservation changes. */
	private void charge(Reservation reservation, long bytes) {
		long before = this.total;
		if (reservation.bytes == 0L && bytes > 0L) {
			this.holdings++;
			reservation.holdings++;
		}
		if (bytes < reservation.bytes) this.releases++;
		if (reservation.owner != null) reservation.owner.grantChanged(bytes - reservation.bytes);
		this.total += bytes - reservation.bytes;
		reservation.bytes = bytes;
		if (!this.computing.isEmpty()) return;
		if (before == 0L && this.total > 0L) this.ceiling.busy();
		else if (before > 0L && this.total == 0L) this.ceiling.quiet();
	}

	boolean observesReclamation() { return this.measuredFreeHeap != null && this.park != null; }

	/** Whether readings follow the real heap. Otherwise a reading is a fixed budget, which no allocation reduces. */
	boolean measuresHeap() { return this.measuredFreeHeap != null; }

	public synchronized long reserved() { return this.total; }
	public synchronized int live() { return this.open.size(); }
	/** The largest sum of live reservations so far. */
	public synchronized long peakReserved() { return this.peakTotal; }

	/** What the live reservations certainly hold allocated now. */
	public synchronized long settled() {
		long sum = 0;
		for (var reservation : this.open) sum += reservation.settled;
		return sum;
	}

	/** Test hook: the stamps of the live reservations, in the order they were opened. */
	public synchronized List<Long> ranks() {
		List<Long> ranks = new ArrayList<>(this.open.size());
		for (var reservation : this.open) ranks.add(reservation.rank);
		return ranks;
	}

	/** What every non-empty reservation certainly held allocated at this moment; taken together with a free-heap reading. */
	public Snapshot snapshot() { return this.snapshot; }

	long maxHeapBytes() { return this.maxHeap; }

	/**
	 * Whether measured heap use and the unallocated part of current reservations have reached the 80% limit, with garbage left out as far as the
	 * last collection shows it.
	 */
	public boolean underPressure() {
		return underPressureFor(null);
	}

	/** Only the active idle coordinator can use its own last admitted window. It is asked under foreign locks and takes no monitor of this account. */
	public boolean underPressureFor(@Nullable Thread coordinator) {
		if (this.measuredFreeHeap == null) return false;
		var current = this.snapshot;
		long pending = current.pending, reserve = Origin.OTHER.headroom(this.maxHeap);
		boolean window = false;
		if (coordinator != null && current.credits != null) {
			for (var credit : current.credits) {
				if (credit != null && credit.coordinator == coordinator) {
					pending -= credit.bytes - credit.joinUse + credit.liveBytes() + credit.reservedForAbort;
					window = true;
					break;
				}
			}
		}
		if (this.measuredFreeHeap.getAsLong() - reserve > pending) return false;
		long held = this.game.mostBytes(null, 0L);
		return held == GameHeap.UNKNOWN || this.maxHeap - current.reserved - held <= (window ? withinReserve(reserve) : reserve);
	}

	/**
	 * What of the reserve has to stay free beside a request that stays within its reservation. That was granted beside the whole reserve, which is
	 * there for what the game takes afterwards. A computation that has come this far goes on until half of it is gone.
	 */
	private static long withinReserve(long reserveBytes) { return reserveBytes / 2L; }

	record Forecast(long peak, long available, long maxHeap, long used, boolean collected) {
		Forecast withPeak(long bytes) {
			return new Forecast(bytes, this.available, this.maxHeap, this.used, this.collected);
		}

		void warn(String stage) {
			warn(stage, false, "");
		}

		void warn(String stage, boolean quick, String fields) {
			long minimum = minimumHeap(quick ? Origin.OTHER : Origin.EDITOR);
			org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").warn(
				"REALISTIC heap refusal: work={} requiredBytes={} availableBytes={} stage={} heapMaxBytes={} heapUsedBytes={} collectionRequested={} forecast=true origin=EDITOR minimumHeapBytes={} displayedHeapMiB={} mode={}{}",
				"Landmass computation", this.peak, Math.max(0L, this.available), stage, this.maxHeap, this.used, this.collected,
				minimum, FluvialPreparationRefusedException.displayedHeapMiB(minimum), quick ? "QUICK" : "FULL", fields);
		}

		long minimumHeap(Origin origin) {
			return origin.heapFor(this.maxHeap - origin.headroom(this.maxHeap) - this.available + this.peak);
		}
	}

	/** The live comparison is for unallocated work. Geometry is already in the reading. */
	record Handoff(long fixed, long pending, long held) {}

	record Binding(Handoff first, long upper, Forecast reading, long fixedBudget, long liveBudget, boolean proved) {
		boolean refused() { return first.fixed > fixedBudget || first.pending > liveBudget; }
		boolean guaranteed() { return proved && !refused() && upper <= reading.available(); }
	}

	/** Measure on the preparation worker. The editor already collects once on a shortfall,
	 * including large gaps caused by garbage. Wait for completion as on the in-game near-miss path. */
	public EditorMemory.Heap measureEditorHeap(long requiredBytes, boolean quick, BooleanSupplier cancelled) {
		return measureEditorHeap(requiredBytes, quick, cancelled, Long.MAX_VALUE);
	}

	EditorMemory.Heap measureEditorHeap(long requiredBytes, boolean quick, BooleanSupplier cancelled, long fixedLimit) {
		LatticeSampler.checkCancelled(cancelled);
		var first = editorReading(fixedLimit, false, false);
		if (requiredBytes <= first.availableBytes(quick) || requiredBytes > fixedLimit) return first;
		var gc = this.collector.outsidePlay().collectNearMiss(this::measuredFreeBytes, requiredBytes, cancelled);
		LatticeSampler.checkCancelled(cancelled);
		var after = editorReading(fixedLimit, gc.collectionRequested(), gc.collectionCompleted());
		org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").info(
			"REALISTIC editor heap: mode={} requiredBytes={} beforeAvailableBytes={} afterAvailableBytes={} collectionCompleted={}",
			quick ? "QUICK" : "FULL", requiredBytes, first.availableBytes(quick), after.availableBytes(quick), after.collectionCompleted());
		return after;
	}

	long measuredFreeBytes() {
		return this.measuredFreeHeap == null ? AdmissionCollector.freeHeap() : this.measuredFreeHeap.getAsLong();
	}

	private synchronized EditorMemory.Heap editorReading(long fixedLimit, boolean requested, boolean completed) {
		long max = this.maxHeap == 0 ? Runtime.getRuntime().maxMemory() : this.maxHeap;
		long free = measuredFreeBytes();
		var beside = new Beside(null, 0L, free, this.snapshot);
		long pending = beside.seniors + beside.juniors - (beside.alone - free);
		return new EditorMemory.Heap(max, max - free, pending, fixedLimit, requested, completed);
	}

	Forecast editorForecast(long peak, boolean collect) {
		var heap = collect ? measureEditorHeap(peak, false, () -> false) : editorReading(Long.MAX_VALUE, false, false);
		return heap.forecast(peak, false);
	}

	// Match the reservation snapshot to the free-space reading. The discovery owner's own
	// allocation is already included in its total raw requirement.
	Forecast discoveryForecast(@Nullable Reservation self, long peak, long free, Snapshot baseline, boolean collected) {
		return forecast(self, peak, free, baseline, Origin.EDITOR, collected);
	}

	synchronized Forecast forecast(@Nullable Reservation self, long peak, long free, Snapshot baseline, Origin origin, boolean collected) {
		long max = this.maxHeap == 0 ? Runtime.getRuntime().maxMemory() : this.maxHeap;
		var beside = new Beside(self, 0L, free - origin.headroom(max), baseline);
		return new Forecast(peak, beside.alone - beside.seniors - beside.juniors, max, max - free, collected);
	}

	enum DiscoveryCause { FIXED, PROJECTION, REVOKED }

	/** Values only. Blockers remain useful for retry, but can close before a warning is emitted. */
	record DiscoveryDecision(DiscoveryCause cause, long requested, long peerBytes, long safety, long free,
		long revokedBy, Forecast forecast) {}

	/** Keep the existing flood check and its refusal receipt in the same account critical section. */
	synchronized void checkDiscovery(Reservation owner, long required, long workspace, long allowance, long free,
		Snapshot baseline, Origin origin, boolean collected) {
		try {
			if (required > free) throw owner.refusal(required, free, baseline);
			owner.admitFlood(required, workspace, allowance, free, baseline);
		} catch (Shortage shortage) {
			long max = this.maxHeap == 0 ? Runtime.getRuntime().maxMemory() : this.maxHeap;
			long safety = origin.headroom(max);
			Forecast projection = shortage.projection;
			DiscoveryCause cause;
			long revoker = 0;
			Forecast reading;
			if (projection != null) {
				cause = DiscoveryCause.PROJECTION;
				free = max - projection.used();
				reading = new Forecast(projection.peak(), projection.available(), max, projection.used(), collected);
			} else {
				if (owner.revokedBy != null && shortage.blockers.contains(owner.revokedBy)) revoker = owner.revokedBy.rank;
				cause = revoker == 0 ? DiscoveryCause.FIXED : DiscoveryCause.REVOKED;
				var beside = new Beside(owner, owner.rank, free - safety, baseline);
				reading = new Forecast(required, beside.alone - beside.seniors - beside.juniors, max, max - free, collected);
			}
			long peers = free - safety - reading.available();
			var decision = new DiscoveryDecision(cause, required, peers, safety, free, revoker, reading);
			throw new Shortage(shortage.seniority, shortage.required, shortage.available, shortage.heldByOthers,
				shortage.blockers, projection, decision, shortage.need);
		}
	}

	/** A place in the order of seniority, taken when a lookup begins the work it may later reserve heap for; earlier is senior. */
	public long stamp() { return this.stamps.incrementAndGet(); }

	public Reservation open() { return open(stamp()); }

	/** @param stamp the owner's {@link #stamp()} */
	public Reservation open(long stamp) { return open(stamp, Origin.OTHER); }

	Reservation open(Origin origin) { return open(stamp(), origin); }

	private synchronized Reservation open(long stamp, Origin origin) {
		var reservation = new Reservation(stamp, origin, origin.headroom(this.maxHeap), this.total > 0L, this.holdings);
		this.open.add(reservation);
		return reservation;
	}

	/**
	 * For a lookup that holds no reservation and whose requirement exceeds its free-heap reading: the shortage to refuse it with.
	 * It names the reservations whose workspaces are missing from that reading when the requirement would fit without them.
	 *
	 * @param stamp the lookup's {@link #stamp()}, or 0 when it has taken none
	 */
	public Shortage refusal(long stamp, long required, long available, Snapshot baseline) { return refusal(null, stamp, required, available, baseline); }

	private synchronized Shortage refusal(@Nullable Reservation self, long stamp, long required, long available, Snapshot baseline) {
		var beside = new Beside(self, stamp, available, baseline);
		Shortage shortage = beside.refusal(required);
		return shortage != null ? shortage
			: new Shortage(stamp, required, available, beside.seniors + beside.juniors, List.of(), beside.undisturbed);
	}

	/**
	 * After a {@link Shortage}: waits until every reservation it names has closed, so the retry runs after the floods that held
	 * the heap, not beside them. False when cancelled, interrupted or after {@code timeoutNanos}.
	 */
	public boolean awaitRoom(Shortage shortage, BooleanSupplier cancelled, long timeoutNanos) {
		return awaitRoomUntil(shortage, cancelled, this.clock.getAsLong() + timeoutNanos, null);
	}

	/** Yield a drained solve outside the account monitor. Dispatch consumes the same timeout as the wait. */
	public boolean awaitRoom(Shortage shortage, BooleanSupplier cancelled, long timeoutNanos, Predicate<BooleanSupplier> admission) {
		return awaitRoom(shortage, cancelled, timeoutNanos, admission, null);
	}

	/** The fixed lookup requirement and the live heap and priority. Both suppliers run under the account monitor. */
	public record Restore(long required, LongSupplier freeHeap, BooleanSupplier blocking, @Nullable RestoreLog log) {}

	public record Blocker(@Nullable String landmassId, long rank, long bytes) {}

	public interface RestoreLog {
		void restoreWaiting(long bytes, List<Blocker> blockers);
		void restoreWaitEnded(long nanos, String reason);
	}

	public boolean awaitRoom(Shortage shortage, BooleanSupplier cancelled, long timeoutNanos, Predicate<BooleanSupplier> admission,
			@Nullable Restore restore) {
		long deadline = this.clock.getAsLong() + timeoutNanos;
		synchronized (this) {
			if (shortage.blockers.stream().noneMatch(blocker -> !blocker.closed)) return true;
		}
		return admission.test(() -> awaitRoomUntil(shortage, cancelled, deadline, restore));
	}

	private boolean awaitRoomUntil(Shortage shortage, BooleanSupplier cancelled, long deadline, @Nullable Restore restore) {
		var need = restore == null ? null : new MemoryNeed(Math.max(restore.required, shortage.need().bytes()), true, false);
		RestoreLog log = restore == null ? null : restore.log;
		long started = 0L;
		boolean waiting = false;
		String reason = "cancelled";
		try {
			for (;;) {
				List<Blocker> blockers;
				synchronized (this) {
					if (shortage.blockers.stream().noneMatch(b -> !b.closed)) {
						reason = "blockers closed";
						return true;
					}
					if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) return false;
					long now = this.clock.getAsLong();
					if (now >= deadline) {
						reason = "timeout";
						return false;
					}
					// A retry still takes its own grant. A senior flood must keep its turn even if it shrinks.
					if (restore != null && restore.blocking.getAsBoolean() && shortage.blockers.stream().allMatch(b -> b.closed || b.solve)
						&& restore.freeHeap.getAsLong() >= restore.required && fits(need)) {
						reason = "room";
						return true;
					}
					if (log == null || waiting) {
						try {
							this.wait(25);
						} catch (InterruptedException interrupted) {
							Thread.currentThread().interrupt();
							return false;
						}
						continue;
					}
					started = now;
					blockers = shortage.blockers.stream().filter(b -> !b.closed)
						.map(b -> new Blocker(b.owner == null ? null : b.owner.landmassId(), b.rank, b.bytes)).toList();
				}
				log.restoreWaiting(need.bytes(), blockers);
				waiting = true;
				// A release during logging may already have notified the account.
			}
		} finally {
			if (waiting) log.restoreWaitEnded(this.clock.getAsLong() - started, reason);
		}
	}

	/** Under the monitor: the reservations that hold something, with what each certainly has allocated. */
	private void publish() {
		int count = 0;
		for (var reservation : this.open) if (reservation.bytes > 0) count++;
		if (count == 0) {
			this.snapshot = Snapshot.EMPTY;
			return;
		}
		var who = new Reservation[count];
		long[] settled = new long[count];
		IdleCredit[] credits = null;
		long pending = 0L;
		int at = 0;
		for (var reservation : this.open) {
			if (reservation.bytes == 0) continue;
			if (reservation.idleCredit != null) {
				if (credits == null) credits = new IdleCredit[count];
				credits[at] = reservation.idleCredit;
			}
			who[at] = reservation;
			settled[at++] = reservation.settled;
			// Retired graph data cannot be allocated again, and retained pages already reduce
			// measured free heap. Neither credit changes the settled snapshot for peers.
			pending += reservation.bytes - reservation.settled - reservation.publicationCompleted
				- reservation.publicationPages - reservation.partLive;
		}
		this.snapshot = new Snapshot(who, settled, pending, this.total, credits);
	}

	/** Only an explicitly reported allocation in the current window can reduce its owner's
	 * remaining demand. The owner clears the reference when it stops using the array. */
	private static final class IdleCredit {
		final Thread coordinator;
		final long bytes, coarseLimit, indexLimit;
		final boolean returnedPages;
		boolean afterNetwork;
		volatile @Nullable LiveArrays workspace;
		volatile boolean indexRetired;
		volatile long reservedForAbort;
		volatile long joinUse;

		IdleCredit(long bytes, long coarseLimit, long indexLimit) {
			this(Thread.currentThread(), bytes, coarseLimit, indexLimit, false);
		}

		IdleCredit(Thread coordinator, long bytes, long coarseLimit, long indexLimit, boolean returnedPages) {
			this.coordinator = coordinator;
			this.bytes = bytes;
			this.coarseLimit = coarseLimit;
			this.indexLimit = indexLimit;
			this.returnedPages = returnedPages;
		}

		long liveBytes() {
			var current = this.workspace;
			if (current != null && current.index) return Math.min(this.indexLimit, current.bytes());
			long retired = this.indexRetired ? this.indexLimit : 0L;
			return retired + (current == null ? 0L : Math.min(this.coarseLimit, current.bytes()));
		}
	}

	static int referenceBytes(boolean compressed) { return compressed ? 4 : 8; }

	private static int referenceBytes() {
		// Credit only proven live payload, independently of the 8 B reservation.
		if (!"64".equals(System.getProperty("sun.arch.data.model"))) return 4;
		var vm = java.lang.management.ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
		if (vm == null) return 4;
		try {
			return referenceBytes(!"false".equals(vm.getVMOption("UseCompressedOops").getValue()));
		} catch (IllegalArgumentException unavailable) {
			return 4;
		}
	}

	private record LiveArrays(int[] primary, Object[] columns, boolean index) {
		static final int REFERENCE_BYTES = referenceBytes();

		long bytes() {
			long bytes = (long) Integer.BYTES * this.primary.length;
			for (var column : this.columns) {
				bytes += switch (column) {
					case byte[] mask -> mask.length;
					case int[] indices -> (long) Integer.BYTES * indices.length;
					case float[] levels -> (long) Float.BYTES * levels.length;
					case double[] positions -> (long) Double.BYTES * positions.length;
					// Only the reference slots are new. The indexed routes already belong to their owner.
					case Object[] routes -> (long) REFERENCE_BYTES * routes.length;
					default -> throw new IllegalArgumentException("Unknown live solver column");
				};
			}
			return bytes;
		}
	}

	/** See {@link #snapshot()}. */
	public static final class Snapshot {
		static final Snapshot EMPTY = new Snapshot(new Reservation[0], new long[0], 0L, 0L, null);
		private final Reservation[] who;
		private final long[] settled;
		private final long pending, reserved;

		private final @Nullable IdleCredit[] credits;

		private Snapshot(Reservation[] who, long[] settled, long pending, long reserved, @Nullable IdleCredit[] credits) {
			this.credits = credits;
			this.who = who;
			this.settled = settled;
			this.pending = pending;
			this.reserved = reserved;
		}

		private long settledOf(Reservation reservation) {
			for (int i = 0; i < this.who.length; i++) if (this.who[i] == reservation) return this.settled[i];
			return 0;
		}

		boolean hasLiveWorkspace() {
			if (this.credits != null) {
				for (var credit : this.credits) if (credit != null && credit.workspace != null) return true;
			}
			return false;
		}
	}

	/**
	 * Under the monitor: the other reservations as one requester sees them. {@code alone} is the heap it would have with all of
	 * them gone: its reading plus what they held in it. Seniors and juniors are what they hold now.
	 */
	private final class Beside {
		final long stamp, available, alone;
		final boolean undisturbed;
		long seniors, juniors;
		final List<Reservation> senior = new ArrayList<>(), junior = new ArrayList<>();

		Beside(@Nullable Reservation self, long stamp, long available, Snapshot baseline) {
			this.stamp = stamp;
			long inReading = 0;
			for (var other : open) {
				if (other == self || other.bytes == 0) continue;
				if (!other.samplesReleased) inReading += Math.min(other.bytes, baseline.settledOf(other));
				if (self != null && other.rank > self.rank) {
					this.juniors += other.bytes;
					this.junior.add(other);
				} else {
					this.seniors += other.bytes;
					this.senior.add(other);
				}
			}
			this.available = available;
			this.alone = available > Long.MAX_VALUE - inReading ? Long.MAX_VALUE : available + inReading;
			this.undisturbed = self == null ? total == 0L : self.undisturbed();
		}

		@Nullable Shortage refusal(long required) {
			if (required > this.alone) return new Shortage(this.stamp, required, this.available, this.seniors + this.juniors, List.of(), this.undisturbed);
			if (required > this.alone - this.seniors) return new Shortage(this.stamp, required, this.available, this.seniors, this.senior, false);
			// Juniors that have not given way in time: the fallback is to give way to them.
			if (required > this.alone - this.seniors - this.juniors) return new Shortage(this.stamp, required, this.available, this.seniors + this.juniors, this.junior, false);
			return null;
		}
	}

	/**
	 * The heap that a workspace had as a whole when its owner last named everything it held.
	 *
	 * @param available what was free then beside the reserve, with what the workspace held already, in bytes
	 */
	private record Room(long available, Snapshot baseline) {}

	public final class Reservation implements AutoCloseable {
		/** bytes: reserved now. settled: the part known to be allocated. */
		private long bytes, settled, peak, publicationCompleted, publicationPages;
		private boolean samplesReleased;
		private @Nullable IdleCredit idleCredit;
		/** Asked for the whole workspace last. A worker can change a part of it. */
		private Thread coordinator = Thread.currentThread();
		/** The owner's stamp: a lower one is senior. */
		private final long rank;
		private boolean closed, solve;
		private volatile @Nullable Reservation revokedBy;

		private final long headroom;
		/** Of the running game. The editor measures the heap in its own way. */
		private final boolean inGame;
		// The protected amount includes this island's geometry and allowance. The
		// active phase may shrink independently of the amount seen by other jobs.
		private long protectedPeak, phaseBytes, rollbackFloor, kept;
		private boolean keeps;
		private long partBytes, partLive, optionalGrant;
		private boolean partsChanged;
		private @Nullable Room room;
		/** The most that a whole admission has found for this workspace with all others gone, in bytes. */
		private long mostRoom;
		private boolean withinRoom;
		/** The workspaces this one waits for while it keeps its memory. */
		private List<Reservation> awaited = List.of();
		private final @Nullable Holder owner = Thread.currentThread() instanceof Holder holder ? holder : null;
		private final boolean besideOthers;
		private final long holdingsBefore;
		private long holdings;

		private Reservation(long rank, Origin origin, long headroom, boolean besideOthers, long holdingsBefore) {
			this.rank = rank;
			this.inGame = origin == Origin.OTHER;
			this.headroom = headroom;
			this.besideOthers = besideOthers;
			this.holdingsBefore = holdingsBefore;
		}

		/** Whether no other workspace has held memory since this reservation was opened. */
		boolean undisturbed() {
			synchronized (HeapReservations.this) {
				return !this.besideOthers && HeapReservations.this.holdings - this.holdingsBefore == this.holdings;
			}
		}

		public long bytes() { synchronized (HeapReservations.this) { return this.bytes; } }

		/** A hint only. The synchronized admission still checks the heap and all other reservations. */
		long freeForProjection() {
			return measuredFreeHeap == null ? Long.MAX_VALUE : measuredFreeHeap.getAsLong() - this.headroom;
		}

		/** Compare net bytes after the reserve and outstanding peer claims. Round the permissible deficit down. */
		boolean nearMiss(Shortage shortage) {
			var projection = shortage.projection;
			if (projection == null || shortage.othersInTheWay()) return false;
			long required = projection.peak();
			return required > 0 && required <= maxHeap - this.headroom && projection.available() < required
				&& projection.available() >= required - required / 5;
		}

		/** Live allowance after headroom and peers. The locked grant still checks both budgets. */
		long projectedAvailable(long free) {
			synchronized (HeapReservations.this) { return roomIn(free - this.headroom, snapshot); }
		}

		/** What a reading leaves for this workspace beside all others, in bytes. */
		long roomIn(long available, Snapshot baseline) {
			synchronized (HeapReservations.this) {
				var beside = new Beside(this, this.rank, available, baseline);
				return beside.alone - beside.seniors - beside.juniors;
			}
		}

		private long roomIn(Room found) { return roomIn(found.available, found.baseline); }

		private long roomAlone(Room found) { return roomIn(found) + HeapReservations.this.total - this.bytes; }

		/**
		 * How much of that room a request that is refused for its own sake finds no more.
		 *
		 * @param found by the free heap of now
		 * @param whole whether that reading credits all that the owner holds; if not, the last one that did is worth more
		 */
		private long lost(long required, Room found, long certain, boolean whole) {
			long others = HeapReservations.this.total - this.bytes;
			long alone = Math.max(roomAlone(found), roomAfterCollection(certain, this.headroom) + others);
			if (!whole && this.room != null) alone = Math.max(alone, roomAlone(this.room));
			return alone < required ? Math.max(0L, this.mostRoom - alone) : 0L;
		}

		private long roomAfterCollection(long certainBytes, long reserveBytes) {
			return this.inGame ? HeapReservations.this.roomAfterCollection(this, certainBytes, reserveBytes) : Long.MIN_VALUE;
		}

		/** What the account knows this workspace to hold, in bytes. */
		long creditedBytes() {
			synchronized (HeapReservations.this) {
				return this.settled + this.publicationCompleted + this.publicationPages + this.partLive;
			}
		}

		/**
		 * Makes a mandatory request between two admissions of the whole workspace. What the owner has allocated since the last one is missing
		 * from the free heap, and nothing tells it from what the game has taken: the live check counts it a second time and would refuse a
		 * step that fits. So this request also passes when the whole workspace with it had fitted at that admission, as if it had been part
		 * of it. The next admission sees what the game has taken since.
		 */
		void withinRoom(Runnable request) {
			synchronized (HeapReservations.this) {
				this.withinRoom = true;
				try {
					request.run();
				} finally {
					this.withinRoom = false;
				}
			}
		}

		/**
		 * A mark for {@link #onlyOneSince}: negative while another workspace holds memory or another thread computes. The owner's
		 * coordinator asks.
		 */
		long onlyOne() {
			synchronized (HeapReservations.this) {
				return total != this.bytes || othersCompute() ? -1L : HeapReservations.this.holdings - this.holdings + computations;
			}
		}

		/** Whether nobody else has used the heap since the mark was taken, that moment included. */
		boolean onlyOneSince(long mark) { return mark >= 0L && onlyOne() == mark; }

		/** This solve keeps its memory and waits for the workspaces that the refusal names; null once the wait is over. */
		void waitsFor(@Nullable Shortage refused) {
			synchronized (HeapReservations.this) { this.awaited = refused == null ? List.of() : refused.blockers; }
		}

		/** Whether a refused step of this workspace lacks more than half of the reserve, as the last collection of the JVM shows it. */
		boolean farOff(Shortage refused) {
			synchronized (HeapReservations.this) {
				return refused.need.bytes() > roomAfterCollection(Long.MAX_VALUE, withinReserve(this.headroom));
			}
		}

		/** Whether a landmass that holds memory cannot go on as long as this solve keeps its place; see {@link Holder#goesOn}. */
		boolean holdsUpAnother(boolean asked) {
			List<Holder> others = new ArrayList<>();
			synchronized (HeapReservations.this) {
				for (var other : open) if (other != this && other.bytes > 0L && other.owner != null) others.add(other.owner);
			}
			return others.stream().anyMatch(other -> !other.goesOn(asked));
		}

		/** Whether a solve that began earlier waits for this one. When two wait for each other, the later one starts over. */
		boolean blocksAnEarlierWait() {
			synchronized (HeapReservations.this) {
				for (var other : open) if (other.rank < this.rank && other.awaited.contains(this)) return true;
				return false;
			}
		}

		boolean soleHolder() {
			synchronized (HeapReservations.this) {
				return total == this.bytes;
			}
		}

		/** The caller can supply a fixed workspace cap smaller than the JVM reserve.
		 * Only the live measurement pays the reserve. Each view credits peer allocations
		 * already present in its own snapshot, just as admitSolve does under this lock. */
		Forecast initialRoom(long peak, long available, Snapshot baseline, boolean collected) {
			synchronized (HeapReservations.this) {
				var fixed = new Beside(this, this.rank, available, baseline);
				long fixedBudget = fixed.alone - fixed.seniors - fixed.juniors;
				if (measuredFreeHeap == null) return new Forecast(peak, fixedBudget, maxHeap, 0L, collected);
				long free = measuredFreeHeap.getAsLong();
				long room = Math.max(Math.min(fixedBudget, projectedAvailable(free)), roomAfterCollection(Long.MAX_VALUE, this.headroom));
				return new Forecast(peak, room, maxHeap, maxHeap - free, collected);
			}
		}

		/** At graph completion, compare the original budget and a fresh live projection.
		 * Restore only known resident payload to the latter. Reserve under the same lock
		 * as the decision so no flood can spend or revoke the promised capacity. */
		Binding bind(long lower, long upper, long held, long available, Snapshot baseline, boolean collected) {
			return bind(new Handoff(lower, Math.max(0, lower - held), held), upper, available, baseline, collected, true);
		}

		Binding bind(Handoff first, long upper, long available, Snapshot baseline, boolean collected, boolean proved) {
			synchronized (HeapReservations.this) {
				checkOpen();
				var revoked = revoked();
				if (revoked != null) throw revoked;
				var fixed = new Beside(this, this.rank, available, baseline);
				long free = freeForProjection();
				var live = new Beside(this, this.rank, free, snapshot);
				long liveBudget = measuredFreeHeap == null ? Long.MAX_VALUE : live.alone - live.seniors - live.juniors;
				long fixedBudget = fixed.alone - fixed.seniors - fixed.juniors;
				long net = Math.min(fixedBudget, measuredFreeHeap == null ? Long.MAX_VALUE : Math.addExact(liveBudget, first.held));
				var reading = new Forecast(first.fixed, net, maxHeap, measuredFreeHeap == null ? 0 : maxHeap - headroom - free, collected);
				// Reusing a smaller existing grant cannot certify a larger schedule.
				boolean complete = proved && upper >= first.fixed && upper >= first.pending
					&& (this.protectedPeak == 0 || upper <= this.protectedPeak);
				var decision = new Binding(first, upper, reading, fixedBudget, liveBudget, complete);
				if (decision.guaranteed() && this.protectedPeak == 0) {
					this.protectedPeak = upper;
					resize(this.phaseBytes, this.settled);
				}
				return decision;
			}
		}

		/** Named capacity lives alongside the ordinary phase reservation. Only this
		 * owner can use the live credit; peers see the complete reserved capacity. */
		void parts(long capacity, long live, long overhead, long allowance, long available, Snapshot baseline) {
			exchange(capacity, live, overhead, allowance, available, baseline, 0);
		}

		long exchange(long capacity, long live, long overhead, long allowance, long available, Snapshot baseline, long returnable) {
			synchronized (HeapReservations.this) {
				checkOpen();
				if (capacity < 0 || live < 0 || live > capacity) throw new IllegalArgumentException("Invalid island balance");
				if (returnable < 0) throw new IllegalArgumentException("Negative unused grant");
				long reclaimed = Math.min(this.optionalGrant, returnable);
				long phase = Math.subtractExact(this.phaseBytes, reclaimed);
				if (capacity > this.partBytes) {
					long total = Math.addExact(chargeBase(phase), capacity);
					long required = Math.addExact(overhead, total);
					if (required > this.protectedPeak) {
						if (this.protectedPeak > 0) throw overflow(required);
						long certain = this.settled + this.publicationPages + live;
						checkRoom(required, certain, available, baseline);
						long retired = this.idleCredit != null && this.idleCredit.afterNetwork ? this.idleCredit.bytes : 0;
						checkProjection(total, allowance, creditedBytes() + retired, certain, false);
					}
				}
				this.partsChanged = this.partLive != live;
				this.partBytes = capacity;
				this.partLive = live;
				this.optionalGrant -= reclaimed;
				resize(phase, this.settled, this.publicationCompleted, this.publicationPages, this.idleCredit);
				return reclaimed;
			}
		}

		private Shortage overflow(long required) {
			return new Shortage(this.rank, required, this.protectedPeak, 0, List.of(), undisturbed());
		}

		/** A synchronous graph call may shrink its phase, but cannot give an open
		 * transaction's rollback space to a different job. */
		void holdRollback(long workspace) {
			synchronized (HeapReservations.this) {
				checkOpen();
				this.rollbackFloor = workspace;
				resize(this.phaseBytes, this.settled, this.publicationCompleted, this.publicationPages, this.idleCredit);
			}
		}

		/**
		 * While {@code on}, the reservation stays at its largest size, whatever a phase or a part gives back. The solve needs most of it
		 * again, and another one could have taken it in between. What it does not need counts in no check of its own.
		 */
		void keep(boolean on) {
			synchronized (HeapReservations.this) {
				checkOpen();
				this.keeps = on;
				if (!on) this.kept = 0;
				resize(this.phaseBytes, this.settled, this.publicationCompleted, this.publicationPages, this.idleCredit);
			}
		}

		long phaseBytes() { return this.phaseBytes; }

		long chargeBase() { return chargeBase(this.phaseBytes); }
		private long chargeBase(long phase) { return Math.max(phase, this.rollbackFloor); }
		long optionalGrant() { return this.optionalGrant; }

		/** A join borrowing the deferred transaction bank must not also
		 * report that bank as idle to the coordinator's pressure check. */
		void joinUse(long bytes) {
			var credit = this.idleCredit;
			if (credit != null) credit.joinUse = Math.min(credit.bytes, bytes);
		}

		/** Atomic transfer of the already allocated product. Do not reopen the
		 * solve's retired scratch or keep the survey's old page payload credit. */
		void producer(long retained, long sampled, long transferred) {
			synchronized (HeapReservations.this) {
				checkOpen();
				long held = Math.min(retained - sampled, Math.min(this.partLive, transferred));
				retireSolve();
				resize(retained, sampled, held);
			}
		}

		private void retireSolve() {
			this.partsChanged = this.partLive != 0;
			this.partBytes = this.partLive = this.kept = 0;
			this.keeps = false;
			this.room = null;
		}

		/** A peer may still have a snapshot from sampling. The store owns none of those input columns. */
		void endSampling() {
			synchronized (HeapReservations.this) {
				checkOpen();
				this.samplesReleased = true;
				resize(this.phaseBytes, 0L, this.publicationCompleted, this.publicationPages, null);
			}
		}

		/** A covered commit only returns capacity. Growth gets one ordinary check against the heap and peers. */
		boolean tryCommit(long product, long scratch, LongSupplier freeHeap) {
			long required = Math.addExact(product, scratch);
			Snapshot baseline = snapshot;
			long available = required > bytes() ? Math.max(0L, freeHeap.getAsLong()) : 0L;
			synchronized (HeapReservations.this) {
				checkOpen();
				var revoked = revoked();
				if (revoked != null) throw revoked;
				if (required > this.bytes) {
					// Extending a reduced phase must stay inside both peaks already reached.
					if (required > this.peak || required - this.bytes > peakTotal - total) return false;
					try {
						// Only a live reading already excludes the product. A fixed budget must cover both.
						checkRoom(measuresHeap() ? scratch : required, 0L, available, baseline);
						checkProjection(required, 1L, product, 0L, false);
					} catch (Shortage denied) {
						return false;
					}
				}
				retireSolve();
				this.protectedPeak = this.rollbackFloor = this.optionalGrant = 0L;
				// The product is a capacity bound. Peers cannot credit it as a measured allocation.
				resize(required, 0L, product);
				return true;
			}
		}

		void completedIsland(long metadata, boolean next) {
			synchronized (HeapReservations.this) {
				checkOpen();
				if (next) this.protectedPeak = 0;
				this.partsChanged = this.partLive != 0;
				this.partBytes = this.partLive = this.kept = this.mostRoom = 0;
				this.keeps = false;
				this.room = null;
				resize(metadata, 0);
			}
		}

		long guaranteedBytes() { return this.protectedPeak; }
		long rank() { return this.rank; }

		/**
		 * The owner now needs {@code workspace} bytes, {@code required} with its headroom, against the {@code available} free heap
		 * it read when {@code baseline} was the account's snapshot; the reservation becomes {@code workspace}. Shrinking always
		 * succeeds. Throws {@link Shortage}, keeping the old size, when the growth does not fit or the reservation was revoked.
		 */
		public void admit(long required, long workspace, long available, Snapshot baseline) {
			admitFlood(required, workspace, Math.max(0L, required - workspace), available, baseline);
		}

		/** A flood's fresh heap projection includes its own workspace and the supplied allowance for other allocations. */
		public void admitFlood(long required, long workspace, long allowance, long available, Snapshot baseline) {
			// Under the floor a workspace is none: the requirement's headroom covers it.
			if (workspace < FLOOR_BYTES) workspace = 0;
			synchronized (HeapReservations.this) {
				checkOpen();
				long allocated = workspace == this.bytes ? workspace : Math.min(this.bytes, workspace);
				if (workspace <= this.bytes) {
					this.solve = false;
					resize(workspace, allocated);
					return;
				}
				var beside = checkRoom(required, allocated, available, baseline);
				checkProjection(workspace, allowance, allocated, allocated, false);
				this.solve = false;
				resize(workspace, allocated);
				// The next steps of this reservation would not fit beside its juniors: they give way now, before it needs the heap.
				long room = Math.max(beside.alone - beside.seniors - beside.juniors, roomAfterCollection(allocated, 0L));
				if (required > room - 2 * workspace) {
					for (var other : beside.junior) {
						if (other.protectedPeak == 0 && other.revokedBy == null) other.revokedBy = this;
					}
				}
			}
		}

		/**
		 * An exact solve budgets its estimated peak workspace and reports only the part known to be already allocated. The
		 * estimate is kept until the next preflight or close. {@code required} also covers the original free-heap preflight.
		 */
		void admitSolve(long required, long workspace, long allocated, long allowance, long available, Snapshot baseline) {
			admitSolve(required, workspace, allocated, allowance, available, baseline, 0L, 0L);
		}

		void admitSolve(long required, long workspace, long allocated, long allowance, long available, Snapshot baseline,
			long coveredAtThisCheck, long completed) {
			admitSolve(required, workspace, allocated, allowance, available, baseline, coveredAtThisCheck, completed, false, 0L);
		}

		void admitSolve(long required, long workspace, long allocated, long allowance, long available, Snapshot baseline,
			long coveredAtThisCheck, long completed, boolean staged, long liveLimit) {
			admitSolve(required, workspace, allocated, allowance, available, baseline, coveredAtThisCheck, completed, staged,
				liveLimit, AdaptiveDrainage.IndexCost.NONE);
		}

		void admitSolve(long required, long workspace, long allocated, long allowance, long available, Snapshot baseline,
			long coveredAtThisCheck, long completed, boolean staged, long liveLimit, AdaptiveDrainage.IndexCost index) {
			if (workspace < FLOOR_BYTES) workspace = 0L;
			allocated = Math.min(allocated, workspace);
			synchronized (HeapReservations.this) {
				checkOpen();
				this.coordinator = Thread.currentThread();
				long fixed = Math.addExact(required, this.partBytes);
				long projected = Math.addExact(workspace + allowance, this.partBytes);
				if (fixed > this.protectedPeak || projected > this.protectedPeak) {
					if (this.protectedPeak > 0) throw overflow(Math.max(fixed, projected));
					long certain = allocated + this.partLive;
					checkRoom(fixed, certain, available, baseline);
					checkProjection(workspace + this.partBytes, allowance, Math.min(workspace, allocated + coveredAtThisCheck) + this.partLive,
						certain, true);
				}
				// The owner sees just the outstanding portion of this admitted window until the
				// next successful admission. Peers and publication still see the full reservation.
				long shared = Math.min(completed, workspace - allocated);
				// The fixed tail offsets this projection only. After admission the owner
				// reports actual columns against the matching workspace, never both.
				long excluded = staged ? Math.min(coveredAtThisCheck - index.residentTail(), workspace - allocated) - shared : 0L;
				long pending = workspace - allocated - shared - excluded;
				long corridor = Math.min(index.reserved(), pending);
				long coarse = Math.min(liveLimit, pending - corridor);
				var credit = excluded > 0 || coarse > 0 || corridor > 0 ? new IdleCredit(excluded, coarse, corridor) : null;
				this.solve = true;
				resize(workspace, allocated, shared, 0L, credit);
			}
		}

		/** Selection, extraction and packing cannot run again before a fresh solve grant.
		 * The reader pays its own named parts. Neither the fixed floor nor peer snapshots
		 * change. The next successful phase handoff replaces this credit. */
		void finishNetwork(long retired) {
			synchronized (HeapReservations.this) {
				checkOpen();
				var prior = this.idleCredit;
				if (prior != null && (prior.afterNetwork || prior.coarseLimit != 0 || prior.indexLimit != 0)) {
					throw new IllegalStateException("Missing final network window");
				}
				// Without a credit the whole window was still to come.
				var credit = new IdleCredit(Math.addExact(prior == null ? 0L : prior.bytes, retired), 0, 0);
				credit.afterNetwork = true;
				if (this.room != null) this.room = new Room(Math.addExact(this.room.available, retired), this.room.baseline);
				resize(this.phaseBytes, this.settled, this.publicationCompleted, this.publicationPages, credit);
			}
		}

		void liveWorkspace(int @Nullable [] workspace, Object... columns) {
			liveWorkspace(false, workspace, columns);
		}

		void liveWorkspace(boolean index, int @Nullable [] workspace, Object... columns) {
			var current = this.idleCredit;
			if (current != null && current.coordinator == Thread.currentThread()) {
				// The dedicated index cannot be rebuilt without a new handoff. Retire the
				// reservation for this owner only, even while its old arrays await collection.
				if (index) current.indexRetired = workspace == null;
				current.workspace = workspace == null ? null : new LiveArrays(workspace, columns, index);
			}
		}

		/**
		 * Grow the existing solve only if both its original allowance and the current projection fit.
		 * Completed payload is no longer pending until the next successful admission or close.
		 * It never increases the fixed budget or the settled bytes visible to other reservations.
		 */
		boolean reservePublication(long additionalBytes, long geometry, long allowance, long available, Snapshot baseline) {
			return reservePublication(additionalBytes, geometry, allowance, available, baseline, ignored -> {});
		}

		boolean reservePublication(long additionalBytes, long geometry, long allowance, long available, Snapshot baseline,
			java.util.function.Consumer<Shortage> denied) {
			return reservePublication(additionalBytes, geometry, allowance, available, baseline, true, denied);
		}

		boolean reservePublication(long additionalBytes, long geometry, long allowance, long available, Snapshot baseline,
			boolean required, java.util.function.Consumer<Shortage> denied) {
			synchronized (HeapReservations.this) {
				checkOpen();
				var revoked = revoked();
				if (revoked != null) throw revoked;
				if (additionalBytes < 0) throw new IllegalArgumentException("Negative publication workspace");
				if (additionalBytes == 0) return true;
				// Idle work yields at equality. Even a zero-margin request must leave room for its next checkpoint.
				long margin = Math.max(1L, allowance);
				if (this.phaseBytes == 0 || additionalBytes > Long.MAX_VALUE - this.phaseBytes - margin - geometry - this.partBytes) {
					denied.accept(new Shortage(this.rank, Long.MAX_VALUE, available, 0, List.of(), undisturbed()));
					return false;
				}
				long workspace = this.phaseBytes + additionalBytes;
				long total = Math.addExact(workspace, this.partBytes);
				if (total + margin + geometry <= this.protectedPeak) {
					if (!required) this.optionalGrant += additionalBytes;
					resize(workspace, this.settled, this.publicationCompleted, this.publicationPages);
					return true;
				}
				var beside = new Beside(this, this.rank, available, baseline);
				long fixed = total + allowance + geometry;
				var shortage = beside.refusal(fixed);
				if (shortage != null && fixed <= roomAfterCollection(Long.MAX_VALUE, 0L)) shortage = null;
				if (shortage == null) shortage = projectionShortage(total, margin, creditedBytes(), Long.MAX_VALUE, false);
				if (shortage != null) {
					denied.accept(shortage);
					return false;
				}
				if (!required) this.optionalGrant += additionalBytes;
				resize(workspace, this.settled, this.publicationCompleted, this.publicationPages);
				return true;
			}
		}

		/** Change the pending projection atomically. Failure leaves even the owner's prior
		 * credit intact until it can unwind or retry outside this monitor. */
		void handoffPublication(long original, long payload, long geometry, long allowance, long available, Snapshot baseline) {
			handoffPublication(original, payload, geometry, allowance, available, baseline, -1L, this.settled);
		}

		/** @param sampled the allocated bytes that peers count from now on, at most {@code original}. The graph is no longer among them. */
		void handoffPublication(long original, long payload, long geometry, long allowance, long available, Snapshot baseline,
				long retainedAtPublication, long sampled) {
			synchronized (HeapReservations.this) {
				checkOpen();
				long workspace = original < FLOOR_BYTES ? 0 : original;
				long retained = retainedAtPublication < 0 ? this.publicationCompleted : retainedAtPublication;
				long completed = Math.min(retained, workspace - sampled);
				long held = Math.min(payload, workspace - sampled - completed);
				if (original + geometry + allowance + this.partBytes > this.protectedPeak) {
					if (this.protectedPeak > 0) throw overflow(original + geometry + allowance + this.partBytes);
					long certain = sampled + held + this.partLive;
					checkRoom(original + geometry + allowance + this.partBytes, certain, available, baseline);
					checkProjection(workspace + this.partBytes, allowance, certain + completed, certain, true);
				}
				this.optionalGrant = 0;
				resize(workspace, sampled, completed, held);
			}
		}

		void retainedPages(long payload) {
			synchronized (HeapReservations.this) {
				checkOpen();
				// A drained dry batch can leave garbage until the next collection. Retire only
				// the reduction for this owner. Reusing the grant consumes that credit before
				// any more bytes become live. Neither peers nor a new grant see this credit.
				long returned = this.idleCredit != null && this.idleCredit.returnedPages ? this.idleCredit.bytes : 0;
				long delta = returned + this.publicationPages - payload;
				var credit = delta > 0 ? new IdleCredit(Thread.currentThread(), delta, 0, 0, true) : null;
				resize(this.phaseBytes, this.settled, this.publicationCompleted, payload, credit);
			}
		}

		/** Returning optional scratch cannot refuse or collect, even when heap pressure has risen. */
		void releasePublication(long originalWorkspace) {
			synchronized (HeapReservations.this) {
				checkOpen();
				long workspace = originalWorkspace < FLOOR_BYTES ? 0L : originalWorkspace;
				if (workspace > this.bytes || workspace < this.settled) throw new IllegalStateException("Invalid solve workspace");
				// Returning scratch cannot make retired graph data pending again at the next idle checkpoint.
				var prior = this.idleCredit != null && this.idleCredit.returnedPages ? null : this.idleCredit;
				this.optionalGrant = 0;
				resize(workspace, this.settled, Math.min(this.publicationCompleted, workspace - this.settled), 0L, prior);
			}
		}

		private void checkOpen() {
			if (this.closed) throw new IllegalStateException("The heap reservation is closed");
		}

		/** @param certain what of the workspace the owner holds until it asks again, in bytes */
		private Beside checkRoom(long required, long certain, long available, Snapshot baseline) {
			var beside = new Beside(this, this.rank, available, baseline);
			var revoked = revoked();
			if (revoked != null) throw revoked;
			Shortage shortage = beside.refusal(required);
			if (shortage != null && required > roomAfterCollection(certain, 0L)) throw shortage;
			return beside;
		}

		private void checkProjection(long workspace, long allowance, long allocated, long certain, boolean whole) {
			Shortage shortage = projectionShortage(workspace, allowance, allocated, certain, whole);
			if (shortage == null) return;
			// Refused or not, the next collection finds what the owner has allocated by now.
			if (whole) game.holds(this, certain);
			throw shortage;
		}

		/**
		 * @param workspace the whole of it with its parts, in bytes
		 * @param allowance for small allocations beside it
		 * @param allocated what of the workspace the owner holds now
		 * @param certain what of that it holds until it asks again; more than {@code allocated} when it has let go of nothing since it last told
		 * @param whole whether {@code allocated} is everything that the owner holds and not only what the account knows
		 */
		private @Nullable Shortage projectionShortage(long workspace, long allowance, long allocated, long certain, boolean whole) {
			if (measuredFreeHeap == null) return null;
			long required = Math.addExact(workspace, allowance);
			long available = measuredFreeHeap.getAsLong() - headroom;
			var now = snapshot;
			var beside = new Beside(this, this.rank, available, now);
			var shortage = beside.refusal(required - allocated);
			if (shortage == null || required <= roomAfterCollection(certain, workspace > this.bytes ? this.headroom : withinReserve(this.headroom))) {
				var found = new Room(available + allocated, now);
				long collected = roomAfterCollection(certain, this.headroom);
				if (collected > roomIn(found)) found = new Room(collected + HeapReservations.this.total - this.bytes, Snapshot.EMPTY);
				if (whole) this.mostRoom = Math.max(this.mostRoom, roomAlone(found));
				if (whole || this.room != null && roomIn(found) > roomIn(this.room)) this.room = found;
				return null;
			}
			if (this.withinRoom && this.room != null && required <= roomIn(this.room)) return null;
			var projection = new Forecast(required - allocated, beside.alone - beside.seniors - beside.juniors,
				maxHeap, maxHeap - headroom - available, false);
			long lost = lost(required, new Room(available + allocated, now), certain, whole);
			return new Shortage(shortage.seniority, shortage.required, shortage.available, shortage.heldByOthers,
				shortage.blockers, projection, null, new MemoryNeed(required, true, shortage.need.alone(), null, false, lost));
		}

		/** As {@link HeapReservations#refusal}, for the owner of this reservation, which is not in its own way. */
		public Shortage refusal(long required, long available, Snapshot baseline) { return HeapReservations.this.refusal(this, this.rank, required, available, baseline); }

		private void resize(long workspace, long allocated) {
			resize(workspace, allocated, 0L);
		}

		private void resize(long workspace, long allocated, long completed) {
			resize(workspace, allocated, completed, 0L);
		}

		private void resize(long workspace, long allocated, long completed, long pages) {
			resize(workspace, allocated, completed, pages, null);
		}

		private void resize(long workspace, long allocated, long completed, long pages, @Nullable IdleCredit credit) {
			this.phaseBytes = workspace;
			long held = Math.addExact(chargeBase(), this.partBytes);
			if (this.keeps) held = this.kept = Math.max(this.kept, held);
			// A smaller synchronous graph has no use for rollback storage until it
			// unwinds, nor for what is only kept. Do not let other coordinators use this private deferral.
			long idle = held - this.partBytes - workspace;
			if (idle > 0 && credit == null) credit = new IdleCredit(this.coordinator, 0, 0, 0, false);
			if (credit != null) credit.reservedForAbort = idle;
			workspace = Math.max(held, this.protectedPeak);
			if (workspace == this.bytes && this.settled == allocated && this.publicationCompleted == completed
				&& this.publicationPages == pages && !this.partsChanged && Objects.equals(this.idleCredit, credit)) return;
			this.partsChanged = false;
			replaceCredit(credit);
			if (workspace < this.bytes) HeapReservations.this.notifyAll();
			charge(this, workspace);
			this.settled = allocated;
			this.publicationCompleted = completed;
			this.publicationPages = pages;
			// Completed payload can go before the owner asks again.
			game.holds(this, workspace == 0L ? 0L : allocated + pages + this.partLive);
			this.peak = Math.max(this.peak, workspace);
			peakTotal = Math.max(peakTotal, total);
			// Empty: it has given way.
			if (workspace == 0) this.revokedBy = null;
			publish();
		}

		private void replaceCredit(@Nullable IdleCredit credit) {
			// A peer may keep an old baseline for its entire solve. Do not let that snapshot
			// retain arrays after the owner has advanced to a different allocation window.
			if (this.idleCredit != null && this.idleCredit != credit) this.idleCredit.workspace = null;
			this.idleCredit = credit;
		}

		/**
		 * The shortage to unwind with when a senior reservation needs the heap this one holds, else null. One volatile read: the
		 * owner asks at every cancellation check.
		 */
		public @Nullable Shortage revoked() {
			var revoker = this.revokedBy;
			if (revoker == null) return null;
			synchronized (HeapReservations.this) {
				if (revoker.closed || revoker.bytes == 0 || this.closed || this.bytes == 0) {
					this.revokedBy = null;
					return null;
				}
				return new Shortage(this.rank, this.bytes, this.bytes, revoker.bytes, List.of(revoker), false);
			}
		}

		@Override
		public void close() {
			long released;
			synchronized (HeapReservations.this) {
				if (this.closed) return;
				this.closed = true;
				released = this.peak;
				this.protectedPeak = this.phaseBytes = this.rollbackFloor = this.kept = this.partBytes = this.partLive = this.optionalGrant = 0;
				this.keeps = false;
				this.room = null;
				charge(this, 0L);
				this.settled = 0;
				replaceCredit(null);
				game.holds(this, 0L);
				open.remove(this);
				publish();
				HeapReservations.this.notifyAll();
			}
			HeapReservations.this.collector.noteRelease(released);
		}
	}

	/** A workspace that does not fit; {@link #othersInTheWay()} when it would fit once the reservations it names have ended. */
	public static final class Shortage extends RuntimeException implements SolveControl.MemoryRefusal {
		private static final long serialVersionUID = 1L;
		private final long seniority, required, available, heldByOthers;
		private final transient List<Reservation> blockers;
		final transient @Nullable Forecast projection;
		final transient @Nullable DiscoveryDecision discovery;
		transient @Nullable Forecast binding;
		private final transient MemoryNeed need;

		private Shortage(long seniority, long required, long available, long heldByOthers, List<Reservation> blockers, boolean alone) {
			this(seniority, required, available, heldByOthers, blockers, null, null, new MemoryNeed(required, true, alone));
		}

		private Shortage(long seniority, long required, long available, long heldByOthers, List<Reservation> blockers,
			@Nullable Forecast projection, @Nullable DiscoveryDecision discovery, MemoryNeed need) {
			super(required + " heap bytes needed; " + available + " free, " + heldByOthers + " reserved by other workspaces", null, true, false);
			this.seniority = seniority;
			this.required = required;
			this.available = available;
			this.heldByOthers = heldByOthers;
			this.blockers = List.copyOf(blockers);
			this.projection = projection;
			this.discovery = discovery;
			this.need = need;
		}

		/** The whole need of the refused step; {@link #required} can leave out what the step held already. */
		public MemoryNeed need() { return this.need; }

		private Shortage after(MemoryVerdict.Round round) {
			return new Shortage(this.seniority, this.required, this.available, this.heldByOthers, this.blockers, this.projection, this.discovery,
				this.need.after(round));
		}

		/** Whether the step was refused because the reserve has to stay free beside it. Otherwise it was compared with free heap as it is. */
		public boolean besideReserve() { return this.projection != null; }

		/** Preserve the same typed failure at runtime boundaries outside the solver's own catch. */
		public LandmassPreparation.Refused landmassFailure(int nodeBudget) {
			return new LandmassPreparation.HeapRefusal("Landmass computation", "", new LandmassPreparation.Budget(nodeBudget),
				this.required, Math.max(0L, this.available), true, this).outcome();
		}

		/** The stamp of the owner that was refused, for its retry to keep ({@link HeapReservations#open(long)}); 0 when it had taken none. */
		public long seniority() { return this.seniority; }
		public long required() { return this.required; }
		public long available() { return this.available; }
		public long heldByOthers() { return this.heldByOthers; }
		public boolean othersInTheWay() { return !this.blockers.isEmpty(); }
	}
}
