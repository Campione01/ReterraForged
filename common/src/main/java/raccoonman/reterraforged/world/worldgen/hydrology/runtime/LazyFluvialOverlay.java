package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.channels.ClosedByInterruptException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.DeltaShore;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialTile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialScratch;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CommitGrant;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialIslandSelector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryNeed;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryVerdict.Ground;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryWaiter;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TileWork;

/**
 * A REALISTIC overlay that waits for all landmasses affecting a cell before generating its terrain.
 * <p>
 * Legacy sources use the world's {@link CoarseLandBitmap} and the trigger from {@link LocalSeaRules}. Canonical sources
 * instead discover the complete dependencies and explicit whole-component owners of each source-sized cell, including land that
 * the coarse bitmap cannot see. A resolved cell is read without terrain sampling or a lock.
 * <p>
 * <b>Getting a landmass.</b> The {@link LandmassKeeper} is asked first: a landmass it already keeps is opened and never computed
 * again. Otherwise the landmass is computed, handed to the keeper, and published only when the keeper has it; so is a refusal of
 * the world, which leaves the landmass to RTF's own rivers for good. Reproducible solver refusals always try FAST first.
 * Background requests never commit a downgrade after a transient failure. Nor does anyone after a shortage of memory that is not
 * certain for the landmass on this machine: it stays open, and a player's request waits for the memory ({@link FlightMemory}).
 * Each landmass is got once however many threads ask (single flight).
 * <p>
 * <b>Who waits.</b> {@link #intersects} resolves every cell of its rectangle on the calling thread, which for a tile is the
 * thread that asked for it, before the tile's batches reach RTF's pools; the batches then find every cell resolved. A point query
 * ({@link #owns} and the others, without an intersects before it) resolves its own cell on its thread. The askers wait on a plain
 * latch. Nothing else waits: {@link #ready} only answers, and {@link #request} and {@link StartAhead} only ask.
 * <p>
 * <b>Which computation runs.</b> One at a time unless told otherwise, the most urgent first ({@link LandmassPriority}): a landmass
 * a thread waits for goes before everything asked for ahead. Sources with live checkpoints suspend in place for a higher
 * priority or a pause; other sources stop and restart background work. BLOCKING work is never paused.
 * <p>
 * Unlike a fixed overlay, the first query of a cell allocates and may block; a resolved cell is read without either.
 */
public final class LazyFluvialOverlay implements FluvialOverlay, FluvialOverlay.Lazy, FluvialTile.Source, AutoCloseable {
	/** {@link #ownerStart} for a block no landmass owns. */
	public static final long NO_OWNER = Long.MIN_VALUE;
	// An intersects wider than this many cells resolves nothing up front: its cells are resolved as they are read.
	static final int MAX_RESOLVED_SPAN = 64;
	private static final int MAX_ARRIVAL_CELLS = 4_096;
	private static final int ARRIVAL_LOOKAHEAD = 2;
	// A second solver is only useful for small, independent sampling windows.
	private static final long SMALL_ARRIVAL_BLOCKS = 1024L * 1024L;
	// After a failure of the machine a landmass is left alone by requests nobody waits for this long.
	static final long BACKGROUND_RETRY_NANOS = 30_000_000_000L;
	// After one of memory, this long at first once another workspace has given some back.
	private static final long RELEASE_RETRY_NANOS = 5_000_000_000L;
	// The timed retries come less and less often until this many have failed.
	private static final int RETRY_STEPS = 3;
	// What a landmass needs that has exhausted the heap.
	private static final MemoryNeed MORE_THAN_THERE_IS = new MemoryNeed(Long.MAX_VALUE, true, false);
	// How long a lookup that a chunk, an arrival or a tick cannot go on without waits for memory in all, and the least time between two tries.
	private static final long DISCOVERY_WAIT_NANOS = CanonicalLandmassSource.FLOOD_ROOM_WAIT_NANOS;
	private static final long DISCOVERY_PAUSE_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
	static final int MAX_PENDING_REQUESTS = 4096;
	private static final String SEARCH_REQUEST = "SEARCH";
	private static final String DISCOVERY_REQUEST = "DISCOVERY";
	/** A request that opens what is kept and starts no computation. */
	static final String KEPT_REQUEST = "KEPT";
	private static final int MAX_PENDING_SEARCH_REQUESTS = 16;
	private static final int RESIDENT_PAGES = 64;
	private static final int RESIDENT_LANDMASSES = 256;
	private static final long CLOSE_WAIT_MILLIS = 60_000L;
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private static final int PAGE_SHIFT = 6;
	private static final int PAGE = 1 << PAGE_SHIFT;
	private static final Ready[] NO_READY = new Ready[0];
	private static final CellView EMPTY_CELL = new CellView(NO_READY, null, null, null, null);
	static final int REGULAR = -1, UNOWNED = -2;
	private static final int OVERRIDE_SIDE = LandmassSource.CellDiscovery.OVERRIDE_SIDE;
	private static final int OVERRIDE_SPACING = LandmassSource.CellDiscovery.OVERRIDE_SPACING;
	private static final AtomicInteger OVERLAY_IDS = new AtomicInteger();
	private static final Comparator<Landmass> CANONICAL_ORDER = Comparator.comparingInt((Landmass landmass) -> landmass.plan.startBlockX())
		.thenComparingInt(landmass -> landmass.plan.startBlockZ())
		.thenComparing(landmass -> landmass.plan.identityKind(), Comparator.nullsFirst(Comparator.naturalOrder()))
		.thenComparing(Landmass::id);

	/** A landmass this overlay has located: its plan, and what became of it once something needed it. */
	public static final class Landmass {
		private final LandmassSource.Plan plan;
		// null: unrequested; Flight: pending or running; Failed: retryable; Ready or Rivers: settled.
		private final AtomicReference<Object> state = new AtomicReference<>();
		private volatile long computeNanos;
		private volatile LandmassSource.Timing timing;
		private volatile @Nullable Attempt completedAttempt;
		/** A chunk step of a stopping server has gone on without it ({@link ServerStop}). The others then do the same at once. */
		private volatile boolean leftOut;

		private Landmass(LandmassSource.Plan plan) {
			this.plan = plan;
		}

		public String id() {
			return this.plan.id();
		}

		/** The canonical start: the rank where two landmasses are equally near. */
		public long start() {
			return this.plan.start();
		}

		public LandmassSource.Plan plan() {
			return this.plan;
		}

		@Nullable Ready ready() {
			return this.state.get() instanceof Ready ready ? ready : null;
		}

		public CoarseMask coarseLand() {
			return this.plan.coarseLand();
		}

		/** What the keeper holds of it, once it is decided: computed, recalled or refused. */
		@Nullable
		public LandmassKeeper.Kept kept() {
			return keptDecision(this.state.get());
		}

		/** Its read layer, or null while it is not there (yet) or keeps RTF's own rivers. */
		@Nullable
		public RealisticFluvialOverlay.Island island() {
			return this.state.get() instanceof Ready ready ? ready.kept.island() : null;
		}

		/** Why it keeps RTF's own rivers: the world's refusal, or what is wrong with its stored files; else null. */
		@Nullable
		public LandmassSource.Refused refusal() {
			return this.state.get() instanceof Rivers rivers ? rivers.kept.refusal() : null;
		}

		/** Whether it is being looked up, is queued or is being computed. */
		public boolean computing() {
			return this.state.get() instanceof Flight;
		}

		/** The preparation's own timing of the computation, when it was computed in this session. */
		@Nullable
		public LandmassSource.Timing timing() {
			return this.timing;
		}
	}

	// ARRIVAL and PREGENERATION priorities also serve speculative requests. Only confirmed demand may
	// permanently change an island after a transient machine failure.
	private enum Demand { PREFETCH, BLOCKING, ARRIVAL, MANUAL }

	private static final class Flight {
		final CountDownLatch done = new CountDownLatch(1);
		final long created = System.nanoTime();
		@Nullable
		final String reason;
		final boolean arrivalLookup;
		volatile Throwable failure;
		volatile LandmassPriority wanted;
		volatile @Nullable Attempt attempt;
		// Under the flight's monitor: set once the computation is queued, and before anyone can see the computation run.
		private LandmassScheduler.Job job;
		private boolean lookupClaimed;
		private @Nullable ArrivalStart queuedLookup;
		private int arrivals;
		private @Nullable LandmassPriority otherPriority;
		private boolean otherFallback;
		private volatile boolean manual;
		private int retries;
		boolean arrivalLookupRejected;
		volatile boolean machineFallback;
		@Nullable ComputationProfile deferredFailure;
		boolean standardRepair;
		volatile @Nullable ComputationSettings computation;
		/** What the running body, or the scheduler while the body is parked, knows about the memory of the landmass. */
		final FlightMemory memory;
		/** Why this flight has given up the full mode for the machine's sake. After it was parked, it tries that again only when {@link #mayStepDown} ends. */
		@Nullable HydrologySnapshot.Reason steppedDown;
		/** Why the shortage behind it was final; null after any other failure. */
		@Nullable Ground steppedDownFor;
		/** Set for the running body once its result is being written: it can be parked only when that is stored. */
		boolean committing;
		/** The last refusal for memory was certain for its mode. */
		boolean outOfReach;
		private int releaseRetries;
		/** The failure that this background flight comes after. */
		private @Nullable Failed before;

		Flight(LandmassPriority wanted, @Nullable String reason, Demand demand, Function<Flight, FlightMemory> memory) {
			this.wanted = wanted;
			this.reason = reason;
			this.arrivalLookup = demand == Demand.ARRIVAL;
			this.addDemand(wanted, demand);
			this.memory = memory.apply(this);
		}

		// A waiter may join after the solver has already deferred to a more urgent request.
		boolean retryFor(Demand demand) {
			if (demand == Demand.BLOCKING) return this.arrivalLookupRejected || this.deferredFailure != null;
			return demand == Demand.ARRIVAL && (ComputationProfile.STANDARD.equals(this.deferredFailure)
				|| this.deferredFailure != null && this.failure instanceof LandmassUnavailableException unavailable && unavailable.memoryRefusal());
		}

		synchronized boolean claimArrivalLookup(@Nullable ArrivalStart start) {
			// A worker may already have dequeued the old start when the flight changes queues.
			if (!this.arrivalLookup || this.lookupClaimed || start != null && this.queuedLookup != start) return false;
			if (start == null && this.queuedLookup != null) this.queuedLookup.executor.remove(this.queuedLookup);
			this.queuedLookup = null;
			this.lookupClaimed = true;
			return true;
		}

		private void addDemand(LandmassPriority priority, Demand demand) {
			if (demand == Demand.ARRIVAL) {
				this.arrivals++;
			} else {
				this.otherPriority = this.otherPriority == null ? priority : this.otherPriority.orMoreUrgent(priority);
				this.manual |= demand == Demand.MANUAL;
				this.otherFallback |= demand != Demand.PREFETCH;
			}
			this.machineFallback = this.otherFallback || this.arrivals > 0;
			this.wanted = this.wanted.orMoreUrgent(priority);
		}

		synchronized void want(LandmassPriority priority, LandmassScheduler scheduler, Demand demand) {
			this.addDemand(priority, demand);
			if (this.queuedLookup != null && this.wanted == LandmassPriority.ARRIVAL) this.queuedLookup.refresh();
			if (this.job != null) {
				scheduler.promote(this.job, this.wanted);
			}
		}

		synchronized void releaseArrival(LandmassScheduler scheduler) {
			if (--this.arrivals != 0 || this.done.getCount() == 0) return;
			// An arrival-only lookup can finish as ordinary background work. Never stop a shared keeper read.
			if (this.otherPriority == null) this.otherPriority = LandmassPriority.PREGENERATION;
			this.machineFallback = this.otherFallback;
			this.wanted = this.otherPriority;
			if (this.queuedLookup != null && !this.wanted.waiting()) this.queuedLookup.refresh();
			if (this.job != null && !this.wanted.waiting()) scheduler.releaseArrival(this.job, this.wanted);
		}

		synchronized boolean cancelManual(LandmassScheduler scheduler) {
			if (!this.manual || this.done.getCount() == 0) return false;
			if (this.otherPriority == LandmassPriority.BLOCKING) return this.job != null && this.job.running();
			this.otherFallback = false;
			this.machineFallback = this.arrivals > 0;
			if (this.job == null) return false;
			return this.arrivals > 0 ? this.job.running() : scheduler.cancelManual(this.job);
		}

		synchronized boolean needsDecision(boolean memory) {
			return this.wanted == LandmassPriority.BLOCKING || memory && this.arrivals > 0;
		}

		private synchronized boolean arrivalWaits() {
			return this.arrivals > 0;
		}

		/** Whether a player has asked for the landmass by hand and has not taken that back. */
		private synchronized boolean requested() {
			return this.manual && this.otherFallback;
		}

		/**
		 * Whether this flight may take the simpler mode for good after a failure of the machine. When a landmass is only asked for by hand,
		 * what collections or time have shown about the memory ends the request and leaves the landmass open.
		 *
		 * @param shortage why a refusal for memory is final; null for any other failure
		 */
		boolean mayStepDown(@Nullable Ground shortage) {
			return shortage == null || shortage == Ground.MAXIMUM_HEAP ? this.machineFallback : this.needsDecision(true);
		}

		synchronized boolean mayRunIdle() {
			return this.otherPriority == null || this.otherPriority == LandmassPriority.IDLE;
		}

		synchronized void queue(LandmassScheduler scheduler, CoarseMask mask, long forecast, boolean resumable, boolean small, LandmassScheduler.Body body,
				Consumer<Throwable> failed) {
			if (this.manual && !this.machineFallback) {
				// A shared keeper lookup finished after the manual request was cancelled.
				failed.accept(new LandmassScheduler.SpeculationEvicted());
				return;
			}
			if (this.arrivalLookup && small && this.wanted == LandmassPriority.ARRIVAL) {
				this.job = scheduler.submitSmallArrival(resumable, body, failed);
			} else if (!this.manual && (this.wanted == LandmassPriority.IDLE || this.wanted == LandmassPriority.START_AHEAD)) {
				var ahead = new AheadBudget(mask, () -> this.manual, now -> this.attempt != null && this.attempt.progress.finishesWithin(10_000, now), forecast);
				this.job = scheduler.submitAhead(this.wanted, resumable, ahead, body, failed);
			} else {
				this.job = resumable ? scheduler.submitResumable(this.wanted, body, failed) : scheduler.submit(this.wanted, body, failed);
			}
		}

		@Nullable
		synchronized LandmassScheduler.Job job() {
			return this.job;
		}
	}

	/**
	 * @param need what has to fit before background work tries it again
	 * @param outOfReach whether it never can in the mode of {@code computation}
	 * @param releases how often memory had been given back ({@link HeapReservations#releases}) by then
	 */
	private record Failed(long atNanos, HydrologySnapshot.Reason reason, @Nullable Attempt attempt, @Nullable LandmassPriority retryPriority,
			int retries, MemoryNeed need, boolean outOfReach, @Nullable ComputationSettings computation, long releases, int releaseRetries) {
		/** Whether background work leaves the landmass to a player's request. A measurement or another mode of the world ends that. */
		boolean givenUp(HeapReservations account, boolean fastMode) {
			return this.outOfReach && (this.computation == null || this.computation.configuredFast() == fastMode) && !account.fits(this.need);
		}

		/** @param nodeBudget of the landmass now */
		boolean due(long now, HeapReservations account, boolean fastMode, int nodeBudget) {
			long pause = this.retryPriority == null ? BACKGROUND_RETRY_NANOS : BACKGROUND_RETRY_NANOS << Math.min(this.retries, RETRY_STEPS);
			if (now - this.atNanos < pause) return false;
			var then = this.computation;
			// Another mode or quality needs another amount.
			if (!this.need.known() || then != null && (then.configuredFast() != fastMode || then.nodeBudget() != nodeBudget)) return true;
			// Where the JVM tells nothing of its collections, garbage can hide the room: the first tries go without asking then.
			return account.fits(this.need) || !this.outOfReach && this.retries < RETRY_STEPS && !account.seesCollections();
		}

		/** Whether another workspace has given memory back and the refused step fits now. It does not use up a timed retry. */
		boolean roomReturned(long now, HeapReservations account) {
			return this.retryPriority != null && this.need.known() && account.releases() != this.releases
				&& now - this.atNanos >= (RELEASE_RETRY_NANOS << Math.min(this.releaseRetries, 6)) && account.fits(this.need);
		}
	}

	private record ComputationSettings(int nodeBudget, ComputationProfile profile, boolean replayLegacyOrphan, boolean configuredFast, boolean explicitMode) {
	}

	private record AttemptProgress(String stage, double fraction, int stagePermille, long remaining, long suffix, long reported) {
		AttemptProgress(String stage, double fraction) {
			this(stage, fraction, -1, -1, 0, 0);
		}

		long remainingAt(long now) {
			if (this.remaining < 0) return -1;
			long age = TimeUnit.NANOSECONDS.toMillis(Math.max(0, now - this.reported));
			long current = this.remaining - this.suffix;
			long left = age <= current / 2 ? current - age : Math.round(0.25 * current * current / age);
			return Math.max(1_000L, this.suffix + left);
		}

		/** By the estimate; without one, whether nine tenths of the work are done. */
		boolean finishesWithin(long millis, long now) {
			long left = remainingAt(now);
			return left < 0 ? this.fraction >= 0.9 : left <= millis;
		}

		AttemptProgress committing(long now) {
			return new AttemptProgress("COMMITTING", this.fraction, -1, remainingAt(now), 0, now);
		}
	}

	private record AttemptEnd(long atMillis, long elapsedMillis) {
	}

	private static final class Attempt {
		final int number;
		final int nodeBudget;
		final long startedNanos;
		final long startedMillis = System.currentTimeMillis();
		volatile AttemptProgress progress = new AttemptProgress("", Double.NaN);
		volatile @Nullable AttemptEnd end;
		HydrologySnapshot.Reason quickReason = HydrologySnapshot.Reason.QUICK_HYDROLOGY;

		Attempt(int number, int nodeBudget, long startedNanos) {
			this.number = number;
			this.nodeBudget = nodeBudget;
			this.startedNanos = startedNanos;
		}

		void finish(long now) {
			this.end = new AttemptEnd(System.currentTimeMillis(), TimeUnit.NANOSECONDS.toMillis(now - this.startedNanos));
		}
	}

	// A landmass that keeps RTF's own rivers for good.
	private record Rivers(LandmassKeeper.Kept kept) {
	}

	// A landmass as composition reads it. Only a legacy plan is clipped to its coarse sites.
	static final class Ready {
		final CellView point;
		final Landmass landmass;
		final LandmassKeeper.Kept kept;
		final RealisticFluvialOverlay single;
		final int minX, minZ, maxX, maxZ;
		final long[] riverContinents;
		final double seaLevel;
		final CoarseMask mask;
		final @Nullable CoarseMask.Field own;
		final CoarseMask.Field suppression;

		Ready(Landmass landmass, LandmassKeeper.Kept kept, LocalSeaRules rules, int unitsPerNormalized) {
			RealisticFluvialOverlay.Island island = kept.island();
			this.landmass = landmass;
			this.kept = kept;
			this.single = new RealisticFluvialOverlay(List.of(island), unitsPerNormalized);
			this.minX = island.minX();
			this.minZ = island.minZ();
			this.maxX = island.maxX();
			this.maxZ = island.maxZ();
			this.riverContinents = island.riverContinents();
			this.seaLevel = island.reader().header().seaLevel;
			this.mask = landmass.coarseLand();
			this.own = landmass.plan.identity() == null ? this.mask.field(rules.ownClip()) : null;
			this.suppression = this.mask.field(rules.suppression());
			this.point = new CellView(new Ready[]{this}, null, null, null, null);
		}

		boolean owns(float x, float z, int blockX, int blockZ) {
			return blockX >= this.minX && blockX <= this.maxX && blockZ >= this.minZ && blockZ <= this.maxZ
				&& (this.own == null || this.own.within(blockX, blockZ))
				&& this.single.owns(x, z);
		}

		boolean suppresses(double height, long continent, float x, float z, int blockX, int blockZ) {
			return height < this.seaLevel && this.hasContinent(continent)
				&& (this.suppression.within(blockX, blockZ) || this.own == null && this.owns(x, z, blockX, blockZ));
		}

		boolean hasContinent(long key) {
			for (long continent : this.riverContinents) {
				if (continent == key) {
					return true;
				}
			}
			return false;
		}
	}

	record ExactSlots(int cellSize, int[] starts, int[] owners, boolean[] regularSeaSuppression, @Nullable BitSet unattachedRuns,
		@Nullable BitSet savedUnattachedRuns) {
		int runAt(int blockIndex) {
			int found = Arrays.binarySearch(this.starts, blockIndex);
			return found >= 0 ? found : -found - 2;
		}

		int at(int blockX, int blockZ) {
			return this.owners[this.runAt(blockX, blockZ)];
		}

		int runAt(int blockX, int blockZ) {
			int mask = this.cellSize - 1;
			return this.runAt((blockZ & mask) * this.cellSize + (blockX & mask));
		}

		boolean coarseSuppressionAt(int blockX, int blockZ) {
			return this.regularSeaSuppression[this.runAt(blockX, blockZ)];
		}

		boolean unattachedAt(int blockX, int blockZ) {
			return this.unattachedRuns != null && this.unattachedRuns.get(this.runAt(blockX, blockZ));
		}
	}

	record DiscoveredCell(Landmass[] plans, @Nullable int[] overrides, @Nullable ExactSlots exact) {
		/** For a chunk step that has to go on without the lookup ({@link ServerStop}). It is never decided, so never published. */
		static final DiscoveredCell LEFT_OUT = new DiscoveredCell(new Landmass[0], null, null);
	}

	/** Sparse override cells address the parallel explicit array; refused slots there are null, never regular fallback. */
	record CellView(Ready[] regular, @Nullable int[] overrides, @Nullable Ready[] explicit, @Nullable ExactSlots exact,
		@Nullable DiscoveredCell invalidArrivalDecisions) {
	}

	// The snapshot's budget and profile, with live worker admission through the scheduler.
	private record Work(Attempt attempt, ComputationProfile profile, LandmassScheduler.Run run, @Nullable Runnable chargeCpu,
		@Nullable HydrologyWorkers.CpuClock clock, Thread coordinator, Flight flight) implements LandmassSource.Work {
		Work fast(HydrologySnapshot.Reason reason) {
			this.attempt.quickReason = reason;
			return new Work(this.attempt, ComputationProfile.FAST, this.run, this.chargeCpu, this.clock, this.coordinator, this.flight);
		}

		@Override
		public MemoryWaiter waiter() {
			return this.flight.memory.waiter();
		}

		@Override public int attemptNumber() { return this.attempt.number; }
		@Override public long parkedNanos() { return this.flight.memory.waitedNanos(); }

		@Override
		public boolean background() {
			return !this.flight.machineFallback;
		}

		@Override
		public int nodeBudget() {
			return this.attempt.nodeBudget;
		}

		@Override
		public int workers() {
			return this.run.workers();
		}

		@Override
		public long activeNanos() {
			return this.run.activeNanos();
		}

		@Override
		public int checkpoint(boolean await) {
			boolean metered = this.chargeCpu != null && Thread.currentThread() == this.coordinator;
			if (metered) this.chargeCpu.run();
			int workers = this.run.checkpoint(await);
			if (metered && await) this.clock.takeNanos();
			return workers;
		}

		@Override
		public int threadPriority() {
			return this.run.threadPriority();
		}

		@Override
		public boolean cancelled() {
			return this.run.cancelled();
		}

		@Override
		public void progress(String stage, double fraction) {
			this.attempt.progress = new AttemptProgress(stage, fraction);
			this.run.progress(stage, fraction);
		}

		@Override
		public void progress(FluvialPreparationProgress event) {
			this.attempt.progress = new AttemptProgress(event.stage().name(), event.totalProgress(),
				(int) Math.round(event.stageProgress() * 1000), event.estimatedRemainingMillis(), event.suffixMillis(), activeNanos());
			this.run.progress(event.stage().name(), event.totalProgress());
		}
	}

	/**
	 * Landmasses asked for without waiting: those with a coarse land node in the box of nodes, and, with a radius of 0 or more,
	 * within that many blocks of the segment from (fromX, fromZ) to (toX, toZ), the nearest to its start first.
	 *
	 * @param nearPlayer the ground around a player or on their way: located before everything else that waits, whatever its priority
	 */
	record Wanted(int minGridX, int minGridZ, int maxGridX, int maxGridZ, int fromX, int fromZ, int toX, int toZ, int radius, LandmassPriority priority,
		@Nullable String reason, int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ, @Nullable String targetId, boolean nearPlayer) {
		Wanted(int minGridX, int minGridZ, int maxGridX, int maxGridZ, int fromX, int fromZ, int toX, int toZ, int radius,
			LandmassPriority priority, @Nullable String reason, int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ) {
			this(minGridX, minGridZ, maxGridX, maxGridZ, fromX, fromZ, toX, toZ, radius, priority, reason, minBlockX, minBlockZ, maxBlockX, maxBlockZ, null, false);
		}

		Wanted(int minGridX, int minGridZ, int maxGridX, int maxGridZ, int fromX, int fromZ, int toX, int toZ, int radius,
			LandmassPriority priority, @Nullable String reason) {
			this(minGridX, minGridZ, maxGridX, maxGridZ, fromX, fromZ, toX, toZ, radius, priority, reason, 0, 0, 0, 0);
		}
	}

	private final CoarseLandBitmap bitmap;
	private final LandmassSource source;
	private final boolean cellDiscovery;
	private final int cellSize, cellShift;
	private final LocalSeaRules rules;
	private final int unitsPerNormalized;
	private final int nodesBelow, nodesAbove;
	private final Exploration exploration;
	private final ManualRequestModes manualModes = new ManualRequestModes();
	private final LandmassKeeper keeper;
	private final LandmassScheduler scheduler;
	private final HeapReservations reservations;
	private final AtomicReference<TileWork.Pool> tilePool = new AtomicReference<>(new TileWork.Pool(ThreadPools.WORLD_GEN.getMaximumPoolSize()));
	private final ServerStop stop;
	private record FrameBudget(ClientFrameTelemetry telemetry, boolean integrated) { }

	private final IdleGenerationGate idleGate = new IdleGenerationGate();
	private final @Nullable IdleGateLog idleGateLog = IdleGateLog.create();
	private volatile @Nullable FrameBudget idleFrames;
	private volatile int idleWorkerCap;
	private volatile long idleTickTargetNanos = 50_000_000L;
	private volatile long idleTickObservedAt;
	private volatile boolean gamePaused;
	private volatile @Nullable FluvialPreparationDispatch preparationDispatch;
	private volatile Map<String, DeferredIsland> deferredProfiles = Map.of();
	private final Set<String> settledDeferred = ConcurrentHashMap.newKeySet();
	// Keep only the reason by island ID so resident landmass eviction does not restart a refused full solve.
	private final Map<String, HydrologySnapshot.Reason> standardRefusals = new ConcurrentHashMap<>();
	// A later flight can find the same unresolved island after its resident state was evicted.
	private final Map<String, Integer> attempts = new ConcurrentHashMap<>();
	// Per discovery cell: immutable resolved candidates and the canonical source's memo of complete discovery.
	private final SparsePages<AtomicReferenceArray<CellView>> cells;
	private final SparsePages<AtomicReferenceArray<DiscoveredCell>> discovered;
	private final int residentLandmassLimit;
	// Per coarse land node: the landmasses whose coarse land holds it; null until located.
	private final SparsePages<AtomicReferenceArray<Landmass[]>> nodes = new SparsePages<>();
	private final Object locateLock = new Object();
	private final Long2ObjectOpenHashMap<Landmass> byStart = new Long2ObjectOpenHashMap<>();
	// A flight, page or manual target can still hold a retired landmass. Keep the same identity for as long as it is in use.
	private final Map<String, KnownLandmass> byId = new HashMap<>();
	private final ReferenceQueue<Landmass> retiredIds = new ReferenceQueue<>();
	// A page, an Island, or a caller holding only the channel vectors may outlive the resident list.
	private final Map<Object, Long> retiredArrays = new WeakHashMap<>();
	private final CopyOnWriteArrayList<Landmass> landmasses = new CopyOnWriteArrayList<>();
	private final FluvialScratch scratch = new FluvialScratch();
	// Arrival discovery has its own worker so a held background sweep cannot delay its first candidate.
	private final ThreadPoolExecutor locator;
	private final ThreadPoolExecutor arrivalLocator;
	private volatile boolean exactArrivalStarts;
	private final Set<Wanted> pending = Collections.synchronizedSet(new HashSet<>());
	private final Set<String> reported = ConcurrentHashMap.newKeySet();
	private final LazyOverlayStats stats = new LazyOverlayStats();
	private volatile LandTemperature landTemperature;
	@Nullable
	private volatile WaitListener waitListener;
	private volatile boolean closed;

	private static final class KnownLandmass extends WeakReference<Landmass> {
		final String id;

		KnownLandmass(Landmass landmass, ReferenceQueue<Landmass> retired) {
			super(landmass, retired);
			this.id = landmass.id();
		}
	}

	/**
	 * An overlay that keeps its landmasses in memory, for this session only.
	 *
	 * @param bitmap the world's coarse land, the same the source locates on
	 * @param unitsPerNormalized blocks per normalised height, the context's {@code Levels.worldHeight}
	 * @param concurrency landmasses computed at one time
	 */
	public LazyFluvialOverlay(CoarseLandBitmap bitmap, LandmassSource source, LocalSeaRules rules, int unitsPerNormalized, int concurrency) {
		this(bitmap, source, rules, unitsPerNormalized, Exploration.inMemory(concurrency));
	}

	/**
	 * @param bitmap the world's coarse land, the same the source locates on
	 * @param unitsPerNormalized blocks per normalised height, the context's {@code Levels.worldHeight}
	 * @param exploration where landmasses are kept, at which quality they are computed, and with how many workers
	 */
	public LazyFluvialOverlay(CoarseLandBitmap bitmap, LandmassSource source, LocalSeaRules rules, int unitsPerNormalized, Exploration exploration) {
		this(bitmap, source, rules, unitsPerNormalized, exploration, RESIDENT_PAGES, RESIDENT_LANDMASSES);
	}

	LazyFluvialOverlay(CoarseLandBitmap bitmap, LandmassSource source, LocalSeaRules rules, int unitsPerNormalized,
			Exploration exploration, int pageLimit, int landmassLimit) {
		this(bitmap, source, rules, unitsPerNormalized, exploration, pageLimit, landmassLimit, System::nanoTime);
	}

	LazyFluvialOverlay(CoarseLandBitmap bitmap, LandmassSource source, LocalSeaRules rules, int unitsPerNormalized,
			Exploration exploration, int pageLimit, int landmassLimit, LongSupplier wallClock) {
		this.bitmap = Objects.requireNonNull(bitmap, "bitmap");
		this.source = Objects.requireNonNull(source, "source");
		this.cellDiscovery = source.supportsCellDiscovery();
		this.cellSize = this.cellDiscovery ? source.discoveryCellSize() : CoarseLandBitmap.SPACING;
		if (this.cellSize != 16 && this.cellSize != CoarseLandBitmap.SPACING) {
			throw new IllegalArgumentException("Discovery cell size must be 16 or 256 blocks");
		}
		this.cellShift = Integer.numberOfTrailingZeros(this.cellSize);
		this.rules = Objects.requireNonNull(rules, "rules");
		this.exploration = Objects.requireNonNull(exploration, "exploration");
		this.keeper = exploration.keeper();
		if (landmassLimit < 1) throw new IllegalArgumentException("At least one landmass must remain resident");
		boolean bounded = this.cellDiscovery && this.keeper.canRecallEvicted();
		this.cells = new SparsePages<>(bounded ? pageLimit : Integer.MAX_VALUE);
		this.discovered = new SparsePages<>(bounded ? pageLimit : Integer.MAX_VALUE);
		this.residentLandmassLimit = bounded ? landmassLimit : Integer.MAX_VALUE;
		this.unitsPerNormalized = unitsPerNormalized;
		this.nodesBelow = rules.nodesBelow();
		this.nodesAbove = rules.nodesAbove();
		int id = OVERLAY_IDS.incrementAndGet();
		this.scheduler = new LandmassScheduler("RTF-Fluvial-Landmass-" + id, exploration.concurrency(), exploration.waitingWorkers(), exploration.busyWorkersNow(),
			exploration.idleWorkersNow(), wallClock);
		this.reservations = source.reservations();
		this.reservations.forgetReadings();
		this.stop = new ServerStop(this.reservations::nanoTime);
		this.scheduler.idleDecisions(this::idleDecision, this.reservations::underPressure);
		this.locator = locator("RTF-Fluvial-Locate-" + id);
		this.arrivalLocator = locator("RTF-Fluvial-Locate-Arrival-" + id);
		this.source.samplingWorkers(exploration.waitingWorkers());
		this.settingsChanged();
	}

	/** Companion mods hook this method by its name and descriptor. */
	private static ThreadPoolExecutor locator(String name) {
		var executor = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, new LocatorQueue(MAX_PENDING_REQUESTS), task -> {
			Thread thread = new Thread(task, name);
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
		executor.allowCoreThreadTimeOut(true);
		return executor;
	}

	public LocalSeaRules rules() {
		return this.rules;
	}

	/** Where this overlay's landmasses and their canonical owners come from. */
	public LandmassSource source() {
		return this.source;
	}

	public CoarseLandBitmap bitmap() {
		return this.bitmap;
	}

	public Exploration exploration() {
		return this.exploration;
	}

	public LazyOverlayStats stats() {
		return this.stats;
	}

	/** Running solves only, sampled without acquiring the scheduler lock from the watchdog. */
	public boolean hasRunningSolves() {
		return this.scheduler.hasRunningSolves();
	}

	/** Every landmass located so far, in the order they were located (not an order any answer depends on). */
	public List<Landmass> landmasses() {
		return List.copyOf(this.landmasses);
	}

	/** Copies at most the requested number of currently resident entries in discovery order. */
	public List<Landmass> screenKnownLandmasses(int offset, int limit) {
		if (offset < 0 || limit < 0) throw new IllegalArgumentException("Invalid discovery window");
		List<Landmass> entries = this.landmasses();
		int count = Math.min(limit, entries.size() - offset);
		if (count <= 0) return List.of();
		return entries.subList(offset, offset + count);
	}

	/** Returns an already discovered landmass without consulting the source or the keeper. */
	public @Nullable Landmass screenKnownLandmass(String id) {
		synchronized (this.locateLock) {
			this.reapRetiredIds();
			return this.knownLandmass(id);
		}
	}

	// Under locateLock.
	private @Nullable Landmass knownLandmass(String id) {
		var known = this.byId.get(id);
		return known == null ? null : known.get();
	}

	private void reapRetiredIds() {
		for (KnownLandmass retired; (retired = (KnownLandmass) this.retiredIds.poll()) != null;) {
			this.byId.remove(retired.id, retired);
		}
	}

	private void trimLandmasses() {
		if (this.landmasses.size() <= this.residentLandmassLimit) return;
		synchronized (this.locateLock) {
			var excess = new ArrayList<Landmass>();
			int count = this.landmasses.size() - this.residentLandmassLimit;
			for (Landmass resident : this.landmasses) {
				if (excess.size() >= count) break;
				if (!(resident.state.get() instanceof Flight)) excess.add(resident);
			}
			for (Landmass retired : excess) {
				if (retired.state.get() instanceof Ready ready) readerArrays(this.retiredArrays, ready.kept.island());
			}
			if (!excess.isEmpty()) this.retireTilePool();
			this.landmasses.removeAll(excess);
			this.reapRetiredIds();
		}
	}

	private void retireTilePool() {
		this.tilePool.getAndSet(new TileWork.Pool(ThreadPools.WORLD_GEN.getMaximumPoolSize())).retire();
	}

	/** Resident bytes include the idle buffers of this world. Raster tile charges span all overlays,
	 * and the publisher may share a payload with the live topology. */
	public record ReaderMemory(long residentBytes, long retiredBytes, long publicationBytes, RasterTileCache.MemoryUsage processTiles) {}

	public ReaderMemory readerMemory() {
		long resident = this.tilePool.get().idleBytes(), retired = 0;
		synchronized (this.locateLock) {
			var current = new IdentityHashMap<Object, Long>();
			for (Landmass landmass : this.landmasses) {
				if (landmass.state.get() instanceof Ready ready) readerArrays(current, ready.kept.island());
			}
			for (long bytes : current.values()) resident = Math.addExact(resident, bytes);
			for (var entry : this.retiredArrays.entrySet()) {
				if (!current.containsKey(entry.getKey())) retired = Math.addExact(retired, entry.getValue());
			}
		}
		long publishing = this.source instanceof CanonicalLandmassSource canonical ? canonical.publicationBytes() : 0;
		return new ReaderMemory(resident, retired, publishing, RasterTileCache.memoryUsage());
	}

	// Charge each physical array once, including allocated slack. Do not use encoded file sizes for heap.
	static void readerArrays(Map<Object, Long> arrays, RealisticFluvialOverlay.Island island) {
		island.reader().accountDerived(arrays);
		var v = island.reader().vectors();
		for (Object array : new Object[] {v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end,
				v.kind, v.parent, v.age, v.shoulder, v.lakeLevel, v.lakeNodes, v.cellStart, v.cellSegment, island.riverContinents()}) {
			if (array != null) arrays.put(array, StoredLandmassKeeper.columnBytes(array));
		}
		if (v.deltas != null) arrays.put(v.deltas, v.deltas.bytes());
		long fans = v.mouthFanBytes();
		if (fans != 0) arrays.put(v.mouthFans(), fans);
		if (v.glaciers != null) arrays.put(v.glaciers.words(), v.glaciers.bytes());
		float[] tapers = v.mouthTapers();
		if (tapers.length != 0) arrays.put(tapers, StoredLandmassKeeper.columnBytes(tapers));
		var table = v.table;
		if (table != null) {
			arrays.put(table.columns(), table.derivedBytes() - StoredLandmassKeeper.columnBytes(table.start));
			for (byte[] column : table.columns()) arrays.put(column, StoredLandmassKeeper.columnBytes(column));
			for (Object array : new Object[] {table.start, table.types.firstRow(), table.types.type(), table.types.strength()}) {
				arrays.put(array, StoredLandmassKeeper.columnBytes(array));
			}
		}
		if (island.tiles() != null) arrays.put(island.tiles(), island.tiles().directoryBytes());
	}

	public LandmassSource screenSource() {
		return this.source;
	}

	public record ScreenActivity(boolean paused, boolean idle, int running, int queued, int suspended, int memoryWaiting, int locating,
		int concurrency, int busyWorkers, int idleWorkers, int blockingWorkers) {
	}

	public ScreenActivity screenActivity() {
		return this.scheduler.screenActivity(this.pendingRequests());
	}

	/**
	 * Takes the pause and the background worker limits from the player's settings again. Whoever changes those settings calls
	 * this. The exploration quality and computation profile are read when a computation starts.
	 */
	public void settingsChanged() {
		this.scheduler.limits(this.exploration.settings().get().paused(), this.exploration.busyWorkersNow(), this.exploration.idleWorkersNow());
	}

	/** The preceding completed tick, observed by the server before it runs the next tick. */
	public void completedIdleTick(long tick, long observedAt, long tickNanos, long targetTickNanos, int workerCap) {
		this.idleTickTargetNanos = targetTickNanos;
		this.idleWorkerCap = Math.min(workerCap, Math.min(this.exploration.idleWorkersNow(), HydrologyWorkers.capacity()));
		this.idleTickObservedAt = observedAt;
		this.idleGate.completedTick(tick, observedAt, tickNanos);
		if (tick % 20 == 0) this.retryBackground();
		this.scheduler.refreshIdle();
		if (this.idleGateLog != null) {
			IdleGateLog.log(this.idleGateLog, observedAt, () -> {
				var frames = this.idleFrames;
				var observation = frames == null ? ClientFrameTelemetry.FrameDiagnostics.MISSING : frames.telemetry().frameDiagnostics(observedAt);
				return new IdleGateLog.Sample(observation, this.scheduler.admittedIdleWorkers(), this.idleWorkerCap,
					this.idleDecision(observedAt).reason());
			});
		}
	}

	// Only the locator may consult storage. A retry cannot replace a newer request or join a manual flight.
	private void retryBackground() {
		if (this.closed || this.scheduler.paused() || this.reservations.underPressure()) return;
		for (var landmass : this.landmasses) {
			if (!(landmass.state.get() instanceof Failed failed) || failed.retryPriority == null) continue;
			if (this.nextFlight(landmass, failed, failed.retryPriority, null) == null) continue;
			if (failed.retryPriority == LandmassPriority.IDLE && !this.idleLookupDecision().eligible()) continue;
			try {
				this.locator.execute(LocatorQueue.Task.of(false, () -> {
					if (this.closed || this.scheduler.paused() || this.reservations.underPressure()) return;
					var flight = this.nextFlight(landmass, failed, failed.retryPriority, null);
					if (flight != null && landmass.state.compareAndSet(failed, flight)) this.begin(landmass, flight);
				}));
			} catch (RejectedExecutionException busy) {
				// Still Failed, so the next tick can offer it again.
			}
			return;
		}
	}

	/** The background flight that tries a failed landmass again; null while it is not time for one. */
	private @Nullable Flight nextFlight(Landmass landmass, Failed failed, LandmassPriority priority, @Nullable String reason) {
		long now = this.scheduler.wallNanos();
		var settings = this.exploration.settings().get();
		boolean due = failed.due(now, this.reservations, this.requestedFast(landmass, settings), this.nodeBudget(landmass.plan, settings));
		if (!due && !failed.roomReturned(now, this.reservations)) return null;
		var flight = this.newFlight(landmass, priority, reason, Demand.PREFETCH);
		flight.before = failed;
		if (failed.retryPriority != null) {
			flight.retries = due ? failed.retries + 1 : failed.retries;
			flight.releaseRetries = due ? failed.releaseRetries : failed.releaseRetries + 1;
		}
		return flight;
	}

	public void idleGamePaused(boolean paused) {
		this.gamePaused = paused;
		this.scheduler.refreshIdle();
	}

	/** Installs the session's frame reports before it starts admitting idle workers. */
	public void bindIdleFrameTelemetry(ClientFrameTelemetry telemetry, boolean integrated) {
		this.idleFrames = new FrameBudget(Objects.requireNonNull(telemetry), integrated);
	}

	/** Accepts a play report against the work the next idle checkpoint will observe. */
	public void idleFrameTiming(Object connection, boolean authorized, FrameTimingV2 timing, long nowNanos) {
		var frames = this.idleFrames;
		if (frames != null && frames.telemetry().accept(connection, authorized, timing, nowNanos,
				LandmassScheduler.idleWorkRunning() || LandmassScheduler.foregroundPending(), this.idleGate.totalChargedCpuNanos())) {
			this.scheduler.refreshIdle();
		}
	}

	/** The scheduler, diagnostics and live status all assess the current idle owner. */
	public IdleGenerationGate.Decision idleDecision() {
		return this.idleDecision(System.nanoTime());
	}

	IdleGenerationGate.Decision idleDecision(long nowNanos) {
		return this.idleDecision(nowNanos, this.scheduler.idleCoordinator());
	}

	/** New requests and their terrain lookups cannot borrow the running solve's allowance. */
	IdleGenerationGate.Decision idleLookupDecision() {
		return this.idleDecision(System.nanoTime(), null);
	}

	int aheadLimit() {
		return AheadBudget.PROCESSORS <= 4 ? 0 : Math.min(this.idleWorkerCap,
			AheadBudget.workers(AheadBudget.PROCESSORS, this.exploration.busyWorkersNow()));
	}

	void approach(Collection<StartAhead.Player> players) {
		this.scheduler.approach(players);
	}

	private IdleGenerationGate.Decision idleDecision(long nowNanos, @Nullable Thread coordinator) {
		var frames = this.idleFrames;
		var headroom = frames == null ? ClientFrameTelemetry.Headroom.UNOBSERVED : frames.telemetry().headroom(nowNanos);
		int cap = this.closed ? 0 : this.idleWorkerCap;
		if (frames != null && frames.integrated() && headroom == ClientFrameTelemetry.Headroom.UNOBSERVED) cap = Math.min(cap, 1);
		if (headroom.hold == null) cap = Math.min(cap, headroom.workers);
		return this.idleGate.evaluate(nowNanos, this.exploration.settings().get(), this.gamePaused,
			this.reservations.underPressureFor(coordinator), LandmassScheduler.foregroundPending(), cap, this.idleTickTargetNanos, headroom.hold);
	}

	/** Installs verified creation-time profiles before this overlay is exposed to the world. */
	public void installPreparationDispatch(FluvialPreparationDispatch dispatch) {
		var profiles = new HashMap<String, DeferredIsland>();
		for (var target : dispatch.deferredIslands()) profiles.put(target.domainId(), target);
		this.deferredProfiles = Map.copyOf(profiles);
		this.preparationDispatch = dispatch;
	}

	public @Nullable FluvialPreparationDispatch preparationDispatch() {
		return this.preparationDispatch;
	}

	/** Requests only the exact IDs from the creation receipt, in the original selection order. */
	public void requestDeferredLandmasses() {
		var dispatch = this.preparationDispatch;
		if (dispatch == null || !this.cellDiscovery || !this.idleLookupDecision().eligible()) return;
		for (var target : dispatch.deferredIslands()) {
			if (this.settledDeferred.contains(target.domainId())) continue;
			int x = target.anchorX(), z = target.anchorZ();
			int cx = x >> this.cellShift, cz = z >> this.cellShift;
			this.enqueue(new Wanted(cx, cz, cx, cz, x, z, x, z, -1, LandmassPriority.IDLE, "DEFERRED", x, z, x, z, target.domainId(), false));
		}
	}

	private int nodeBudget(LandmassSource.Plan plan, LandmassWorldSettings settings) {
		DeferredIsland deferred = this.deferredProfiles.get(plan.id());
		return deferred == null ? settings.nodeBudget(this.exploration.presetQuality()) : deferred.quality().nodeBudget();
	}

	public long idleSampleAgeNanos() {
		long observed = this.idleTickObservedAt;
		return observed == 0L ? -1L : Math.max(0L, System.nanoTime() - observed);
	}

	/** Tells whether the game is idle (paused, away, unfocused): background computations then get the idle workers. */
	public void idle(boolean idle) {
		this.scheduler.idle(idle);
	}

	/** Sets how many landmasses are computed at one time; running computations are not stopped for it. */
	public void concurrency(int concurrency) {
		this.scheduler.concurrency(concurrency);
	}

	static int block(float coordinate) {
		return (int) Math.floor(coordinate);
	}

	private static int index(int x, int z) {
		return ((z & (PAGE - 1)) << PAGE_SHIFT) | (x & (PAGE - 1));
	}

	@Override
	public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
		return this.retainRange(block(minX), block(minZ), block(maxX), block(maxZ));
	}

	@Override
	public ReadLease retainRange(int minX, int minZ, int maxX, int maxZ) {
		int x0 = minX >> this.cellShift, z0 = minZ >> this.cellShift;
		int x1 = maxX >> this.cellShift, z1 = maxZ >> this.cellShift;
		// Such footprints are deliberately resolved as individual points, not preflighted as a tile.
		if (minX > maxX || minZ > maxZ || this.wideRange(x0, z0, x1, z1)) return ReadLease.NONE;
		return this.retainCells(x0, z0, x1, z1);
	}

	private boolean wideRange(int x0, int z0, int x1, int z1) {
		int maximumCells = MAX_RESOLVED_SPAN * CoarseLandBitmap.SPACING / this.cellSize;
		return (long) x1 - x0 >= maximumCells || (long) z1 - z0 >= maximumCells;
	}

	private ReadLease retainCells(int x0, int z0, int x1, int z1) {
		if (this.residentLandmassLimit == Integer.MAX_VALUE) return ReadLease.NONE;
		var discovery = this.discovered.retain(x0 >> PAGE_SHIFT, z0 >> PAGE_SHIFT, x1 >> PAGE_SHIFT, z1 >> PAGE_SHIFT);
		try {
			var resolved = this.cells.retain(x0 >> PAGE_SHIFT, z0 >> PAGE_SHIFT, x1 >> PAGE_SHIFT, z1 >> PAGE_SHIFT);
			return () -> {
				try { resolved.close(); }
				finally { discovery.close(); }
			};
		} catch (RuntimeException | Error failure) {
			discovery.close();
			throw failure;
		}
	}

	/**
	 * On an arrival worker, settles every overlay decision for the inclusive block rectangle and retains it through the
	 * caller's read. The rectangle must be inside the world limit and cover at most 4,096 discovery cells. Interrupting
	 * the caller cancels this wait and releases its pin. Other readers can still use the shared flight.
	 */
	public ReadLease prepareArrival(int minX, int minZ, int maxX, int maxZ) {
		return this.prepareArrival(minX, minZ, maxX, maxZ, progress -> { });
	}

	boolean hasCellDiscovery() {
		return this.cellDiscovery;
	}

	public record ArrivalProgress(int landmassesReady, int landmassesNeeded, long etaMillis) {
		public static final ArrivalProgress UNKNOWN = new ArrivalProgress(-1, -1, -1L);
	}

	private record ArrivalCell(int x, int z) { }

	/** Lets the server revoke a request's priority even while the preparer is still unwinding. */
	public interface ArrivalCoordinator {
		ReadLease onArrivalCancellation(Runnable withdraw);
	}

	// One registration per live flight, including the lookahead that has not reached await yet.
	// Only joining and withdrawing take this monitor. Discovery, storage, callbacks and waits run outside it.
	private final class ArrivalDemand implements AutoCloseable {
		private final Set<Flight> flights = new HashSet<>();
		private final ReadLease registration;
		private boolean cancelled;

		ArrivalDemand() {
			this.registration = Thread.currentThread() instanceof ArrivalCoordinator coordinator
				? coordinator.onArrivalCancellation(this::withdraw) : ReadLease.NONE;
		}

		private synchronized void withdraw() {
			this.cancelled = true;
			for (Flight flight : this.flights) flight.releaseArrival(scheduler);
			this.flights.clear();
		}

		@Override
		public void close() {
			this.withdraw();
			this.registration.close();
		}

		@Nullable Flight lookAhead(Landmass landmass) {
			for (;;) {
				Object state = landmass.state.get();
				if (state instanceof Ready || state instanceof Rivers) return null;
				var joined = this.join(landmass, state, "ARRIVAL_LEASE");
				if (joined != null) return joined;
			}
		}

		@Nullable Flight join(Landmass landmass, @Nullable Object state, @Nullable String reason) {
			Flight flight;
			synchronized (this) {
				FluvialQueryOrigin.checkInterrupted();
				if (this.cancelled) throw new CancellationException("Arrival cancelled");
				this.flights.removeIf(previous -> previous.done.getCount() == 0);
				if (state instanceof Flight current) {
					if (current.done.getCount() != 0 && this.flights.add(current)) {
						current.want(LandmassPriority.ARRIVAL, scheduler, Demand.ARRIVAL);
					}
					return current;
				}
				flight = newFlight(landmass, LandmassPriority.ARRIVAL, reason, Demand.ARRIVAL);
				if (!landmass.state.compareAndSet(state, flight)) return null;
				this.flights.add(flight);
			}
			queueArrivalLookup(landmass, flight);
			return flight;
		}
	}

	public ReadLease prepareArrival(int minX, int minZ, int maxX, int maxZ, Consumer<ArrivalProgress> progress) {
		int limit = HydrologyLimits.WORLD_LIMIT;
		if (minX > maxX || minZ > maxZ || minX < -limit || minZ < -limit || maxX > limit || maxZ > limit) {
			throw new IllegalArgumentException("Invalid hydrology arrival footprint");
		}
		int x0 = minX >> this.cellShift, z0 = minZ >> this.cellShift;
		int x1 = maxX >> this.cellShift, z1 = maxZ >> this.cellShift;
		if ((x1 - x0 + 1L) * (z1 - z0 + 1L) > MAX_ARRIVAL_CELLS) {
			throw new IllegalArgumentException("The hydrology arrival footprint covers too many cells");
		}
		ReadLease lease = this.retainCells(x0, z0, x1, z1);
		try (var origin = FluvialQueryOrigin.arrival()) {
			var footprint = new ArrayList<ArrivalCell>();
			for (int cz = z0; cz <= z1; cz++) {
				for (int cx = x0; cx <= x1; cx++) footprint.add(new ArrivalCell(cx, cz));
			}
			int centreX = x0 + (x1 - x0) / 2, centreZ = z0 + (z1 - z0) / 2;
			footprint.sort(Comparator.comparingInt(cell -> Math.abs(cell.x() - centreX) + Math.abs(cell.z() - centreZ)));
			if (this.cellDiscovery) {
				try (var demand = new ArrivalDemand()) {
					this.warmArrival(footprint, minX, minZ, maxX, maxZ, progress, demand);
				}
			}
			for (ArrivalCell cell : footprint) {
				this.checkArrival();
				this.resolveRectangleCell(cell.x(), cell.z(), minX, minZ, maxX, maxZ);
			}
			this.checkArrival();
			return lease;
		} catch (RuntimeException | Error failure) {
			lease.close();
			throw failure;
		}
	}

	private void warmArrival(List<ArrivalCell> footprint, int minX, int minZ, int maxX, int maxZ,
			Consumer<ArrivalProgress> progress, ArrivalDemand demand) {
		var work = new ArrivalWork(progress, demand);
		for (ArrivalCell cell : footprint) {
			this.checkArrival();
			if (this.published(cell.x(), cell.z()) == null) {
				DiscoveredCell found = this.discover(cell.x(), cell.z());
				BitSet selected = rectanglePlans(found, cell.x(), cell.z(), minX, minZ, maxX, maxZ);
				for (int i = 0; i < found.plans.length; i++) {
					if (selected == null || selected.get(i)) work.include(found.plans[i]);
				}
			}
			work.advance();
		}
		work.locating = false;
		work.advance();
		while (work.ready < work.needed.size()) {
			var next = work.needed.get(work.ready);
			this.await(next, false, onTilePool(), work.flights.remove(next), demand);
			work.advance();
		}
	}

	private static boolean smallArrival(Landmass landmass) {
		var identity = landmass.plan.identity();
		if (identity == null) return false;
		var bounds = identity.samplingBounds();
		return (long) bounds.width() * bounds.height() <= SMALL_ARRIVAL_BLOCKS;
	}

	/** Keep discovery moving while at most two unresolved flights run for this lease. */
	private final class ArrivalWork {
		private final Consumer<ArrivalProgress> progress;
		private final ArrivalDemand demand;
		private final Set<String> ids = new HashSet<>();
		private final List<Landmass> needed = new ArrayList<>();
		private final Map<Landmass, Flight> flights = new HashMap<>();
		private boolean locating = true;
		private int ready;
		private int requested;
		private int smallRemaining;
		private int timed;
		private double totalNanos;
		private ArrivalProgress last = ArrivalProgress.UNKNOWN;

		ArrivalWork(Consumer<ArrivalProgress> progress, ArrivalDemand demand) {
			this.progress = progress;
			this.demand = demand;
		}

		void include(Landmass landmass) {
			if (landmass.kept() == null && this.ids.add(landmass.id())) {
				this.needed.add(landmass);
				if (smallArrival(landmass)) this.smallRemaining++;
			}
		}

		void advance() {
			while (this.ready < this.needed.size()) {
				Landmass landmass = this.needed.get(this.ready);
				var kept = landmass.kept();
				if (kept == null) break;
				// A later request may have settled the island after our own flight failed.
				var joined = this.flights.get(landmass);
				if (joined != null && joined.failure != null) break;
				this.flights.remove(landmass);
				requireArrivalDecision(landmass, kept);
				if (smallArrival(landmass)) {
					this.smallRemaining--;
					if (!kept.recalled() && kept.island() != null && landmass.computeNanos > 0L) {
						this.totalNanos += landmass.computeNanos;
						this.timed++;
					}
				}
				this.ready++;
			}
			this.requested = Math.max(this.ready, this.requested);
			while (this.requested < this.needed.size() && this.requested < this.ready + ARRIVAL_LOOKAHEAD) {
				var target = this.needed.get(this.requested++);
				var joined = this.demand.lookAhead(target);
				if (joined != null) this.flights.put(target, joined);
			}
			int remaining = this.needed.size() - this.ready;
			// Use observed small solves only, after discovery establishes the remaining workload. Treat them as serial.
			long eta = this.locating ? -1L : remaining == 0 ? 0L
				: remaining == this.smallRemaining && this.timed >= 2 ? (long) Math.ceil(this.totalNanos / this.timed * remaining / 1_000_000.0) : -1L;
			var next = new ArrivalProgress(this.ready, this.needed.size(), eta);
			if (!next.equals(this.last)) {
				this.last = next;
				this.progress.accept(next);
			}
		}
	}

	private void checkArrival() {
		FluvialQueryOrigin.checkInterrupted();
		if (this.closed) throw new LandmassUnavailableException("The REALISTIC overlay is closed");
	}

	@Override
	public boolean mayWetRiver(int minX, int minZ, int maxX, int maxZ) {
		return ResidentRivers.mayWet(this, this.cellShift, minX, minZ, maxX, maxZ);
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
		return intersects(minX, minZ, maxX, maxZ, null);
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ, @Nullable PendingTile tile) {
		int bx0 = block(minX), bz0 = block(minZ), bx1 = block(maxX), bz1 = block(maxZ);
		int x0 = bx0 >> this.cellShift, z0 = bz0 >> this.cellShift, x1 = bx1 >> this.cellShift, z1 = bz1 >> this.cellShift;
		if (this.wideRange(x0, z0, x1, z1)) {
			return true;
		}
		// Every cell is resolved, also after the first hit: the tile's batches must find nothing left to wait for.
		boolean any = false;
		for (int cz = z0; cz <= z1; cz++) {
			for (int cx = x0; cx <= x1; cx++) {
				any |= this.resolveRectangleCell(cx, cz, bx0, bz0, bx1, bz1, tile);
			}
		}
		return any;
	}

	/**
	 * Gets every landmass the blocks of the rectangle (inclusive) need, on the calling thread's time, whatever its size.
	 * Afterwards no query inside the rectangle waits.
	 */
	public void resolve(int minX, int minZ, int maxX, int maxZ) {
		for (int cz = minZ >> this.cellShift; cz <= maxZ >> this.cellShift; cz++) {
			for (int cx = minX >> this.cellShift; cx <= maxX >> this.cellShift; cx++) {
				this.resolveRectangleCell(cx, cz, minX, minZ, maxX, maxZ);
			}
		}
	}

	@Override
	public RangeStatus classifyRange(int minX, int minZ, int maxX, int maxZ) {
		int x0 = minX >> this.cellShift, z0 = minZ >> this.cellShift;
		int x1 = maxX >> this.cellShift, z1 = maxZ >> this.cellShift;
		if (this.closed || minX > maxX || minZ > maxZ || this.wideRange(x0, z0, x1, z1)) {
			return RangeStatus.NEEDS_PREPARATION;
		}
		RangeStatus range = RangeStatus.NO_EFFECT;
		for (int cz = z0; cz <= z1; cz++) {
			for (int cx = x0; cx <= x1; cx++) {
				RangeStatus cell = this.classifyCell(cx, cz, minX, minZ, maxX, maxZ);
				if (cell == RangeStatus.NEEDS_PREPARATION) return cell;
				if (cell == RangeStatus.DECISIONS_READY) range = cell;
			}
		}
		return range;
	}

	private RangeStatus classifyCell(int cx, int cz, int minX, int minZ, int maxX, int maxZ) {
		CellView view = this.published(cx, cz);
		if (!this.cellDiscovery) {
			if (view == null) view = this.settledLegacyView(cx, cz);
			return view == null || view.invalidArrivalDecisions != null ? RangeStatus.NEEDS_PREPARATION : RangeStatus.DECISIONS_READY;
		}
		DiscoveredCell found = this.peekDiscovery(cx, cz);
		if (found == null && view != null) found = view.invalidArrivalDecisions;
		if (found == null) return view == null ? RangeStatus.NEEDS_PREPARATION : RangeStatus.DECISIONS_READY;
		BitSet selected = rectanglePlans(found, cx, cz, minX, minZ, maxX, maxZ);
		if (selected != null && selected.isEmpty()) return RangeStatus.NO_EFFECT;
		for (int i = 0; i < found.plans.length; i++) {
			if ((selected == null || selected.get(i)) && !usableArrivalDecision(found.plans[i].kept())) {
				return RangeStatus.NEEDS_PREPARATION;
			}
		}
		return RangeStatus.DECISIONS_READY;
	}

	/** All candidate decision IDs in the range, or null until its complete discovery is resident. */
	public @Nullable Set<String> discoveredLandmassIds(int minX, int minZ, int maxX, int maxZ) {
		int x0 = minX >> this.cellShift, z0 = minZ >> this.cellShift;
		int x1 = maxX >> this.cellShift, z1 = maxZ >> this.cellShift;
		if (this.closed || !this.cellDiscovery || minX > maxX || minZ > maxZ || this.wideRange(x0, z0, x1, z1)) return null;
		var ids = new HashSet<String>();
		for (int cz = z0; cz <= z1; cz++) {
			for (int cx = x0; cx <= x1; cx++) {
				DiscoveredCell found = this.peekDiscovery(cx, cz);
				if (found == null) return null;
				BitSet selected = rectanglePlans(found, cx, cz, minX, minZ, maxX, maxZ);
				for (int i = 0; i < found.plans.length; i++) {
					if (selected == null || selected.get(i)) ids.add(found.plans[i].id());
				}
			}
		}
		return Set.copyOf(ids);
	}

	/**
	 * Whether no query inside the rectangle of blocks (inclusive) would wait: everything that can affect it is decided. Answers
	 * from memory alone; it never waits, computes, locates, reads a file or samples the terrain, so it is false for anything not
	 * asked for before. Ask with {@link #request}.
	 */
	@Override
	public boolean ready(int minX, int minZ, int maxX, int maxZ) {
		for (int cz = minZ >> this.cellShift; cz <= maxZ >> this.cellShift; cz++) {
			for (int cx = minX >> this.cellShift; cx <= maxX >> this.cellShift; cx++) {
				if (this.published(cx, cz) != null) continue;
				if (this.cellDiscovery) {
					DiscoveredCell found = this.peekDiscovery(cx, cz);
					if (found == null || !decided(found, rectanglePlans(found, cx, cz, minX, minZ, maxX, maxZ))) return false;
				} else if (!this.settleLegacy(cx, cz)) {
					return false;
				}
			}
		}
		return true;
	}

	@Override
	public Outlook outlook(int minX, int minZ, int maxX, int maxZ) {
		var settings = this.exploration.settings().get();
		boolean givenUp = false;
		for (int cz = minZ >> this.cellShift; cz <= maxZ >> this.cellShift; cz++) {
			for (int cx = minX >> this.cellShift; cx <= maxX >> this.cellShift; cx++) {
				if (this.published(cx, cz) != null) continue;
				DiscoveredCell found = this.cellDiscovery ? this.peekDiscovery(cx, cz) : null;
				List<Landmass> needed = this.cellDiscovery ? found == null ? null : Arrays.asList(found.plans) : this.locatedLegacy(cx, cz);
				if (needed == null) return Outlook.OPEN;
				BitSet selected = found == null ? null : rectanglePlans(found, cx, cz, minX, minZ, maxX, maxZ);
				for (int i = 0; i < needed.size(); i++) {
					Landmass landmass = needed.get(i);
					if (selected != null && !selected.get(i) || decided(landmass)) continue;
					if (!(landmass.state.get() instanceof Failed failed) || !failed.givenUp(this.reservations, this.requestedFast(landmass, settings))) return Outlook.OPEN;
					givenUp = true;
				}
			}
		}
		return givenUp ? Outlook.GIVEN_UP : Outlook.DECIDED;
	}

	/**
	 * What memory holds about the landmass whose hydrology the block column reads: null when there is none, or when nobody has asked for
	 * the place yet. World block coordinates, any thread. It never waits, computes, locates, reads a file or samples terrain.
	 */
	public HydrologySnapshot.@Nullable Landmass residentStatusAt(int blockX, int blockZ) {
		DiscoveredCell found = this.cellDiscovery ? this.peekDiscovery(blockX >> this.cellShift, blockZ >> this.cellShift) : null;
		int slot = found == null ? UNOWNED : this.requestedSlotAt(found, blockX, blockZ);
		return slot < 0 ? null : this.screenStatus(found.plans[slot]);
	}

	/**
	 * Asks for everything that can affect the rectangle of blocks (inclusive), without waiting for any of it: the landmasses are
	 * located, looked up and where needed queued for computation at this priority, on the overlay's own threads. Asking again
	 * for what is already asked for costs next to nothing, and raises the priority where this one is more urgent.
	 *
	 * @param priority any but {@link LandmassPriority#BLOCKING}: a thread that waits asks by {@link #intersects} or a query
	 */
	public void request(int minX, int minZ, int maxX, int maxZ, LandmassPriority priority) {
		if (this.cellDiscovery) {
			this.requestDiscoveredRange(minX, minZ, maxX, maxZ, priority, null);
		} else {
			this.enqueue(new Wanted((minX >> 8) - this.nodesBelow, (minZ >> 8) - this.nodesBelow, (maxX >> 8) + this.nodesAbove,
				(maxZ >> 8) + this.nodesAbove, 0, 0, 0, 0, -1, priority, null));
		}
	}

	/** Asks the existing locator for canonical coverage without recalling or solving any of its landmasses. */
	public void requestDiscovery(int minX, int minZ, int maxX, int maxZ) {
		if (!this.cellDiscovery || minX > maxX || minZ > maxZ
				|| this.wideRange(minX >> this.cellShift, minZ >> this.cellShift, maxX >> this.cellShift, maxZ >> this.cellShift)) return;
		this.requestDiscoveredRange(minX, minZ, maxX, maxZ, LandmassPriority.PREGENERATION, DISCOVERY_REQUEST);
	}

	private void requestDiscoveredRange(int minX, int minZ, int maxX, int maxZ, LandmassPriority priority, @Nullable String reason) {
		this.enqueue(new Wanted(minX >> this.cellShift, minZ >> this.cellShift, maxX >> this.cellShift, maxZ >> this.cellShift,
			0, 0, 0, 0, -1, priority, reason, minX, minZ, maxX, maxZ));
	}

	/** {@link #request(int, int, int, int, LandmassPriority)} at the priority of the same name, for callers outside this package. */
	@Override
	public void request(int minX, int minZ, int maxX, int maxZ, FluvialOverlay.Priority priority) {
		this.request(minX, minZ, maxX, maxZ, switch (priority) {
			case ARRIVAL -> LandmassPriority.ARRIVAL;
			case START_AHEAD -> LandmassPriority.START_AHEAD;
			case FAR_VIEW -> LandmassPriority.FAR_VIEW;
			case PREGENERATION -> LandmassPriority.PREGENERATION;
			case IDLE -> LandmassPriority.IDLE;
		});
	}

	@Override
	public boolean looksAhead() {
		return this.exploration.settings().get().idleGenerationEnabled();
	}

	/** Told of every wait for a landmass, on the thread that waited, once the wait is over. */
	@FunctionalInterface
	public interface WaitListener {
		/**
		 * @param nanos from the moment the thread found the landmass undecided, its lookup in the keeper included
		 * @param point whether the wait began in a point query rather than in intersects
		 * @param failure why the landmass could not be had, or null when it is decided now
		 */
		void waited(Landmass landmass, long nanos, boolean point, @Nullable Throwable failure);

		/**
		 * The thread found the landmass undecided at {@code found} (System.nanoTime) and now waits for it; exactly one {@link #waited}
		 * follows on the same thread.
		 */
		default void waiting(Landmass landmass, long found, boolean point) {
		}

		/** The thread located the landmasses of a coarse land node (block x, z) before it could know which to wait for. */
		default void located(int blockX, int blockZ, long nanos, int landmasses) {
		}

		/**
		 * From {@code begun} (System.nanoTime) the thread asks the source about a cell nobody has discovered yet: the first touch of
		 * a landmass runs in that call, for seconds when its region is large. Exactly one {@link #locateEnded} follows on the
		 * same thread, holding no lock of the overlay's.
		 */
		default void locating(long begun) {
		}

		/** @param failure why the source could not answer, or null when it did */
		default void locateEnded(long nanos, @Nullable Throwable failure) {
		}

		/** @param retryAvailable whether another discovery attempt can follow a memory refusal */
		default void locateEnded(long nanos, @Nullable Throwable failure, boolean retryAvailable) {
			this.locateEnded(nanos, failure);
		}

		/**
		 * The thread's lookup was refused for the heap that other region floods hold, and from {@code begun} (System.nanoTime) it
		 * waits for them to end; exactly one {@link #waitedForMemory} follows on the same thread.
		 */
		default void waitingForMemory(long begun) {
		}

		/** @param admitted whether the lookup is tried once more now; otherwise its refusal stands */
		default void waitedForMemory(long nanos, boolean admitted) {
		}
	}

	/** Sets the one listener of waits, or none; it must be quick, and what it throws is dropped. */
	public void onWait(@Nullable WaitListener listener) {
		this.waitListener = listener;
	}

	void enqueue(Wanted wanted) {
		if (wanted.priority() == LandmassPriority.BLOCKING) {
			throw new IllegalArgumentException("Nothing waits for a request; a thread that waits asks by a query");
		}
		if (this.locatorHeld(wanted)) return;
		boolean arrival = wanted.priority() == LandmassPriority.ARRIVAL;
		boolean idle = wanted.priority() == LandmassPriority.IDLE;
		// Reserve one place for arrivals inside the shared cap. The bound and deduplication are one admission decision.
		int limit = arrival ? MAX_PENDING_REQUESTS : MAX_PENDING_REQUESTS - 1;
		synchronized (this.pending) {
			if (this.closed || this.pending.size() >= limit
				|| idle && this.pending.stream().filter(candidate -> candidate.priority() == LandmassPriority.IDLE).count() >= 64
				|| SEARCH_REQUEST.equals(wanted.reason()) && this.pending.stream().filter(candidate -> SEARCH_REQUEST.equals(candidate.reason()))
					.limit(MAX_PENDING_SEARCH_REQUESTS).count() >= MAX_PENDING_SEARCH_REQUESTS
				|| !this.pending.add(wanted)) return;
		}
		if (arrival) this.scheduler.foregroundLocation(true);
		ThreadPoolExecutor executor = arrival ? this.arrivalLocator : this.locator;
		try {
			executor.execute(LocatorQueue.Task.of(wanted.nearPlayer(), () -> {
				try {
					this.engage(wanted);
				} catch (RuntimeException failure) {
					// The request is dropped; whoever comes to wait for the same land gets the failure itself.
					// A shortage of memory passes: the same land is asked for again.
					if (this.closed && lookupCancelled(failure) || failure instanceof LandmassUnavailableException refused && refused.memoryRefusal()) {
						LOGGER.debug("A REALISTIC landmass could not be asked for ahead of its use: {}", failure.getMessage());
					} else if (!(failure instanceof CancellationException)
						&& this.reported.size() < 64 && this.reported.add(String.valueOf(failure.getMessage()))) {
						LOGGER.warn("A REALISTIC landmass could not be asked for ahead of its use: {}", failure.getMessage());
					}
				} finally {
					this.pending.remove(wanted);
					if (arrival) this.scheduler.foregroundLocation(false);
				}
			}));
		} catch (RejectedExecutionException closing) {
			this.pending.remove(wanted);
			if (arrival) this.scheduler.foregroundLocation(false);
		}
	}

	private static boolean lookupCancelled(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof CancellationException || cause instanceof ClosedByInterruptException || cause instanceof InterruptedException) return true;
		}
		return false;
	}

	private boolean locatorHeld(Wanted wanted) {
		// Canonical discovery can flood well beyond the requested cell. One-shot arrival hints and legacy locators retain their admission.
		return this.closed || wanted.priority() == LandmassPriority.IDLE && !this.idleLookupDecision().eligible()
			|| !wanted.priority().waiting() && this.source instanceof CanonicalLandmassSource && this.scheduler.paused();
	}

	/** Requests queued or active across both locator threads. */
	public int pendingRequests() {
		return this.pending.size();
	}

	@Override
	public boolean owns(float x, float z) {
		return this.ownerAt(x, z) != null;
	}

	/** The start of the landmass that owns the block, or {@link #NO_OWNER}. */
	public long ownerStart(int blockX, int blockZ) {
		Ready owner = this.ownerAt(blockX, blockZ);
		return owner == null ? NO_OWNER : owner.landmass.start();
	}

	// The computed landmass that owns the block: the only one, or the one with the nearest coarse land; candidates are in
	// ascending start order, so of two equally near the smaller start keeps the block.
	@Override
	public FluvialTile forTile(int chunks) {
		return new LazyFluvialTile(this, chunks, this.tilePool.get().tile(chunks));
	}

	@Nullable
	Ready ownerAt(float x, float z) {
		int blockX = block(x), blockZ = block(z);
		int cx = blockX >> this.cellShift, cz = blockZ >> this.cellShift;
		CellView view = HydrologySearch.activeResident(this)
			? this.searchView(cx, cz, blockX, blockZ, blockX, blockZ) : this.published(cx, cz);
		if (view == null) {
			if (!this.cellDiscovery) {
				view = this.resolveLegacy(cx, cz, true);
			} else {
				DiscoveredCell found = this.discover(cx, cz);
				int override = this.requestedSlotAt(found, blockX, blockZ);
				if (override == UNOWNED) return null;
				if (override >= 0) {
					return owning(this.awaitExplicit(cx, cz, found, override), found.exact, x, z, blockX, blockZ);
				}
				view = this.resolveDiscovered(cx, cz, found, true);
			}
		}
		int override = overrideAt(view.overrides, view.exact, blockX, blockZ);
		if (override == UNOWNED) return null;
		if (override >= 0) return owning(view.explicit[override], view.exact, x, z, blockX, blockZ);
		return this.regularOwner(view.regular, x, z, blockX, blockZ);
	}

	private static @Nullable Ready owning(@Nullable Ready candidate, @Nullable ExactSlots exact, float x, float z, int blockX, int blockZ) {
		return confirmed(candidate, exact, blockX, blockZ) && candidate.owns(x, z, blockX, blockZ) ? candidate : null;
	}

	/** Only the completed product decides a distant witness, including after the player switches computation profiles. */
	static boolean confirmed(@Nullable Ready candidate, @Nullable ExactSlots exact, int blockX, int blockZ) {
		return candidate != null && (exact == null || !exact.unattachedAt(blockX, blockZ)
			|| candidate.kept.island().reader().unattachedAt(blockX, blockZ));
	}

	@Nullable Ready regularOwner(Ready[] candidates, float x, float z, int blockX, int blockZ) {
		Ready best = null;
		long bestNearby = -1L;
		double bestFar = -1.0;
		for (Ready ready : candidates) {
			if (!ready.owns(x, z, blockX, blockZ)) {
				continue;
			}
			if (best == null) {
				best = ready;
				continue;
			}
			if (bestNearby < 0L) bestNearby = best.mask.nearestSq(blockX, blockZ, this.rules.ownClip());
			long nearby = ready.mask.nearestSq(blockX, blockZ, this.rules.ownClip());
			this.stats.contested();
			if (nearby < bestNearby) {
				best = ready;
				bestNearby = nearby;
			} else if (nearby == Long.MAX_VALUE && bestNearby == Long.MAX_VALUE) {
				// Canonical coverage can extend beyond the clip. Do the full comparison only on a far-vs-far contest.
				if (bestFar < 0.0) bestFar = best.mask.nearestSq(blockX, blockZ);
				double distance = ready.mask.nearestSq(blockX, blockZ);
				if (distance < bestFar || distance == bestFar && nearerCanonicalSite(ready, best, blockX, blockZ)) {
					best = ready;
					bestFar = distance;
				}
			} else if (nearby == bestNearby && nearerCanonicalSite(ready, best, blockX, blockZ)) {
				best = ready;
			}
		}
		return best;
	}

	private static boolean nearerCanonicalSite(Ready candidate, Ready incumbent, int x, int z) {
		if (candidate.landmass.plan.identity() == null || incumbent.landmass.plan.identity() == null) return false;
		long a = candidate.mask.nearestSite(x, z), b = incumbent.mask.nearestSite(x, z);
		int compared = Long.compare((long) CoarseMask.unpackX(a) * candidate.mask.spacing(),
			(long) CoarseMask.unpackX(b) * incumbent.mask.spacing());
		return compared < 0 || compared == 0 && (long) CoarseMask.unpackZ(a) * candidate.mask.spacing()
			< (long) CoarseMask.unpackZ(b) * incumbent.mask.spacing();
	}

	@Override
	public boolean suppressesLegacyRivers(Cell cell, float x, float z) {
		int blockX = block(x), blockZ = block(z);
		int cx = blockX >> this.cellShift, cz = blockZ >> this.cellShift;
		CellView view = HydrologySearch.activeResident(this)
			? this.searchView(cx, cz, blockX, blockZ, blockX, blockZ) : this.published(cx, cz);
		if (view == null) {
			if (!this.cellDiscovery) {
				view = this.resolveLegacy(cx, cz, true);
			} else {
				DiscoveredCell found = this.discover(cx, cz);
				if (found.exact != null && found.exact.coarseSuppressionAt(blockX, blockZ)) {
					boolean suppressed = false, tilePool = onTilePool();
					for (Landmass plan : found.plans) {
						if (coarseSuppressionCandidate(plan)) {
							suppressed |= this.suppresses(this.await(plan, true, tilePool), null, cell, x, z, blockX, blockZ);
						}
					}
					this.publishIfDecided(cx, cz, found, true, tilePool);
					return suppressed;
				}
				int override = this.requestedSlotAt(found, blockX, blockZ);
				if (override == UNOWNED) return false;
				if (override >= 0) {
					return this.suppresses(this.awaitExplicit(cx, cz, found, override), found.exact, cell, x, z, blockX, blockZ);
				}
				view = this.resolveDiscovered(cx, cz, found, true);
			}
		}
		boolean coarseSuppression = view.exact != null && view.exact.coarseSuppressionAt(blockX, blockZ);
		int override = overrideAt(view.overrides, view.exact, blockX, blockZ);
		if (!coarseSuppression) {
			if (override == UNOWNED) return false;
			if (override >= 0) return this.suppresses(view.explicit[override], view.exact, cell, x, z, blockX, blockZ);
		}
		if (view.regular.length == 0) return false;
		double height = cell.height * (double) this.unitsPerNormalized;
		long continent = RealisticFluvialOverlay.continentKey(cell.continentX, cell.continentZ);
		for (Ready ready : view.regular) {
			if (coarseSuppression && !coarseSuppressionCandidate(ready.landmass)) continue;
			if (ready.suppresses(height, continent, x, z, blockX, blockZ)) {
				return true;
			}
		}
		return false;
	}

	private static boolean coarseSuppressionCandidate(Landmass landmass) {
		return landmass.plan.identityKind() != LandmassKind.FINE_ONLY;
	}

	private boolean suppresses(@Nullable Ready ready, @Nullable ExactSlots exact, Cell cell, float x, float z, int blockX, int blockZ) {
		return confirmed(ready, exact, blockX, blockZ) && ready.suppresses(cell.height * (double) this.unitsPerNormalized,
			RealisticFluvialOverlay.continentKey(cell.continentX, cell.continentZ), x, z, blockX, blockZ);
	}

	@Override
	public Object newScratch() {
		return new BlockSample();
	}

	@Override
	public void mark(Cell cell, float x, float z) {
		this.mark(cell, x, z, this.scratch.get(this));
	}

	@Override
	public void mark(Cell cell, float x, float z, Object scratch) {
		Ready owner = this.ownerAt(x, z);
		if (owner != null) {
			owner.single.mark(cell, x, z, scratch);
		}
	}

	@Override
	public boolean wetsFootprint(Cell cell, int x, int z, Object scratch, @Nullable CellPopulator incoming) {
		Ready owner = this.ownerAt(x, z);
		return owner != null && owner.single.wetsFootprint(cell, x, z, scratch, incoming);
	}

	@Override
	public boolean compose(Cell cell, float x, float z) {
		return this.compose(cell, x, z, this.scratch.get(this));
	}

	@Override
	public boolean compose(Cell cell, float x, float z, Object scratch) {
		Ready owner = this.ownerAt(x, z);
		return owner != null && owner.single.compose(cell, x, z, scratch);
	}

	@Override
	public boolean composeWithShores(Cell cell, float x, float z, Object scratch) {
		Ready owner = this.ownerAt(x, z);
		return owner != null && owner.single.composeWithShores(cell, x, z, scratch);
	}

	@Override
	@Nullable
	public IntPredicate hardFaceLayers(int x, int z, boolean gorge) {
		Ready owner = this.ownerAt(x, z);
		return owner == null ? null : owner.single.hardFaceLayers(x, z, gorge);
	}

	@Override
	@Nullable
	public DeltaShore deltaShore(float x, float z) {
		Ready owner = this.ownerAt(x, z);
		return owner == null ? null : owner.single.deltaShore(x, z);
	}

	@Override
	public boolean biomeRiverBeds(int x, int z) {
		Ready owner = this.ownerAt(x, z);
		return owner != null && owner.single.biomeRiverBeds(x, z);
	}

	@Override
	public boolean riverSurface(int x, int z) {
		Ready owner = this.ownerAt(x, z);
		return owner != null && owner.single.riverSurface(x, z);
	}

	@Override
	public boolean nearMouth(int x, int z) {
		Ready owner = this.ownerAt(x, z);
		return owner != null && owner.single.nearMouth(x, z);
	}

	@Override
	public byte riverFlow(int x, int z, Object scratch) {
		Ready owner = this.ownerAt(x, z);
		return owner == null ? 0 : owner.single.riverFlow(x, z, scratch);
	}

	@Override
	public byte plannedRiverFlow(int x, int z, int waterY, int place, Object scratch) {
		Ready owner = this.ownerAt(x, z);
		return owner == null ? 0 : owner.single.plannedRiverFlow(x, z, waterY, place, scratch);
	}

	@Override
	public long glacier(int x, int z) {
		Ready owner = this.ownerAt(x, z);
		return owner == null ? 0 : owner.single.glacier(x, z);
	}

	@Override
	public boolean iceLake(int x, int z, Heightmap map) {
		Ready owner = this.ownerAt(x, z);
		return owner != null && owner.single.iceLake(x, z, map);
	}

	@Override
	public boolean keepsSurface(int x, int z, Object scratch) {
		Ready owner = this.ownerAt(x, z);
		return owner != null && owner.single.keepsSurface(x, z, scratch);
	}

	@Override
	public LandTemperature landTemperature() {
		return this.landTemperature;
	}

	@Override
	public void bindLandTemperature(LandTemperature land) {
		this.landTemperature = land;
	}

	/** Lets the landmasses drop the caches they can rebuild; every answer stays as it was. */
	@Override
	public void release() {
		this.retireTilePool();
		Set<Landmass> live;
		synchronized (this.locateLock) {
			this.reapRetiredIds();
			live = new HashSet<>(this.landmasses);
			for (KnownLandmass known : this.byId.values()) {
				Landmass landmass = known.get();
				if (landmass != null) live.add(landmass);
			}
		}
		for (Landmass landmass : live) {
			if (landmass.state.get() instanceof Ready ready) {
				ready.single.release();
			}
		}
	}

	/** Yields the geometry publisher before Minecraft saves its chunks. */
	public void stopBackgroundPublication() {
		this.source.stopBackgroundPublication();
	}

	/**
	 * The server stops. Every computation ends but those that are being stored or will be finished within about ten seconds, and so does every
	 * lookup and every wait for memory: the last chunk steps go on without the landmasses, which stay undecided and are computed anew next
	 * time. Any thread; only the first call counts.
	 */
	public void serverStopping() {
		if (!this.stop.begin()) return;
		this.stopBackgroundPublication();
		var work = this.scheduler.endWork(this.jobsDoneWithin(TimeUnit.NANOSECONDS.toMillis(ServerStop.LANDMASS_WAIT_NANOS))::contains);
		if (work.ended() > 0 || work.goingOn() > 0) {
			LOGGER.info("The server stops. It ends the work on {} REALISTIC landmasses, which are computed from the start when they are needed "
				+ "again, and finishes {} that are nearly done or being stored. Chunks that need the others are not stored but generated again "
				+ "next time", work.ended(), work.goingOn());
		}
	}

	private Set<LandmassScheduler.Job> jobsDoneWithin(long millis) {
		var jobs = new HashSet<LandmassScheduler.Job>();
		for (Landmass landmass : this.landmasses) {
			if (!(landmass.state.get() instanceof Flight flight)) continue;
			var job = flight.job();
			var attempt = flight.attempt;
			if (job != null && attempt != null && attempt.end == null && attempt.progress.finishesWithin(millis, job.activeNanos())) jobs.add(job);
		}
		return jobs;
	}

	/**
	 * After each pass of the loop in which a stopping server waits for its last chunk steps, on the server thread. After about ten seconds it
	 * also ends the computations that were nearly done, unless their landmass is being stored.
	 */
	public void serverStopPass() {
		this.serverStopping();
		if (!this.stop.pass()) return;
		var work = this.scheduler.endWork(job -> false);
		if (work.ended() > 0 || work.goingOn() > 0) {
			LOGGER.warn("The stopping server has waited {} s for its last chunks. It ends the work on {} more REALISTIC landmasses and finishes "
				+ "the {} it is storing", TimeUnit.NANOSECONDS.toSeconds(ServerStop.LANDMASS_WAIT_NANOS), work.ended(), work.goingOn());
		}
	}

	/**
	 * Whether any chunk step has gone on without a landmass because the server stops. A chunk that may have been made of such an answer must
	 * not be stored. Any thread; it stays true.
	 */
	public boolean leftLandmassesOut() {
		return this.stop.wentWithout();
	}

	/**
	 * Ends the overlay's work: running computations are told to stop through their cancel signal and waited for, queued ones and
	 * everyone waiting for them fail with {@link LandmassUnavailableException}, then the source and the keeper are closed. A
	 * landmass that is being handed to the keeper at that moment is still kept. Cells already resolved keep answering.
	 */
	@Override
	public void close() {
		synchronized (this) {
			if (this.closed) return;
			this.closed = true;
			this.retireTilePool();
		}
		this.stop.close();
		this.scheduler.close();
		this.source.cancelPending();
		for (var executor : List.of(this.locator, this.arrivalLocator)) {
			for (Runnable task : executor.shutdownNow()) {
				if (task instanceof ArrivalStart start) start.reject("The REALISTIC overlay is closed");
			}
		}
		this.pending.clear();
		while (!this.scheduler.awaitQuiet(CLOSE_WAIT_MILLIS)) {
			LOGGER.warn("Still waiting for a REALISTIC landmass computation to stop before closing its store");
		}
		while ((this.cellDiscovery || this.exactArrivalStarts) && (!awaitLocator(this.arrivalLocator) || !awaitLocator(this.locator))) {
			LOGGER.warn("Still waiting for REALISTIC cell discovery to stop before closing its source");
		}
		this.standardRefusals.clear();
		this.source.close();
		this.keeper.close();
		this.reservations.forgetReadings();
	}

	private static boolean awaitLocator(ThreadPoolExecutor locator) {
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLOSE_WAIT_MILLIS);
		boolean interrupted = false;
		try {
			while (!locator.isTerminated()) {
				long remaining = deadline - System.nanoTime();
				if (remaining <= 0L) return false;
				try {
					return locator.awaitTermination(remaining, TimeUnit.NANOSECONDS);
				} catch (InterruptedException interruption) {
					interrupted = true;
				}
			}
			return true;
		} finally {
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	public boolean effectiveFastMode(LandmassWorldSettings settings) {
		return settings.effectiveFastMode(this.source.presetFastMode());
	}

	private boolean requestedFast(Landmass landmass, LandmassWorldSettings settings) {
		return this.requestedFast(this.manualModes.mode(landmass, this, false), settings);
	}

	private boolean requestedFast(FastMode mode, LandmassWorldSettings settings) {
		return mode == FastMode.PRESET ? this.effectiveFastMode(settings) : mode == FastMode.FAST;
	}

	/** Queued work without a captured computation follows the new setting at start. */
	public boolean hasEarlierFastModeInFlight(boolean configuredFast) {
		for (Landmass landmass : this.landmasses) {
			if (landmass.state.get() instanceof Flight flight) {
				var captured = flight.computation;
				if (captured != null && !captured.explicitMode() && captured.configuredFast() != configuredFast) return true;
			}
		}
		return false;
	}

	/** What the overlay knows and is doing now; see {@link ExplorationStatus}. */
	public ExplorationStatus status() {
		long now = this.scheduler.wallNanos();
		List<ExplorationStatus.Entry> entries = new ArrayList<>();
		for (Landmass landmass : this.landmasses) {
			Object state = landmass.state.get();
			LandmassScheduler.Job job = state instanceof Flight flight ? flight.job() : null;
			entries.add(statusEntry(landmass, state, job, job == null ? null : job.state(), now));
		}
		int budget = this.exploration.nodeBudget();
		return new ExplorationStatus(List.copyOf(entries), this.scheduler.paused(), this.scheduler.idle(), this.scheduler.concurrency(), this.scheduler.running(),
			this.scheduler.queued(), budget, ExplorationStatus.quality(budget));
	}

	private static ExplorationStatus.Entry statusEntry(Landmass landmass, @Nullable Object state, LandmassScheduler.@Nullable Job job,
		LandmassScheduler.@Nullable State jobState, long now) {
		LandmassSource.Plan plan = landmass.plan;
		ExplorationStatus.State shown = ExplorationStatus.State.TO_COME;
		LandmassPriority priority = null;
		String reason = null, stage = "", refusalKind = null, refusalDetail = null;
		double progress = 0.0;
		int workers = 0, starts = 0, budget = 0;
		long millis = -1L, bytes = -1L;
		boolean recalled = false;
		if (state instanceof Flight flight) {
			shown = ExplorationStatus.State.QUEUED;
			priority = flight.wanted;
			reason = flight.reason;
			if (job != null) {
				starts = job.runs();
				if (jobState == LandmassScheduler.State.RUNNING || jobState == LandmassScheduler.State.SUSPENDING || jobState == LandmassScheduler.State.SUSPENDED) {
					stage = job.stage();
					progress = job.fraction();
					millis = (now - job.runningSince()) / 1_000_000L;
					if (jobState != LandmassScheduler.State.SUSPENDED) {
						shown = ExplorationStatus.State.COMPUTING;
						workers = job.workers();
					}
				}
			}
		} else if (state instanceof Ready || state instanceof Rivers) {
			LandmassKeeper.Kept kept = state instanceof Ready ready ? ready.kept : ((Rivers) state).kept;
			shown = kept.island() != null ? ExplorationStatus.State.READY : kept.damaged() ? ExplorationStatus.State.DAMAGED : ExplorationStatus.State.LEGACY_RIVERS;
			progress = 1.0;
			budget = kept.nodeBudget();
			bytes = kept.bytes();
			recalled = kept.recalled();
			if (kept.profile().isFast()) reason = HydrologySnapshot.Reason.QUICK_HYDROLOGY.name();
			if (kept.refusal() != null) {
				refusalKind = kept.refusal().kind();
				refusalDetail = kept.refusal().detail();
			}
			if (landmass.computeNanos > 0L) {
				millis = landmass.computeNanos / 1_000_000L;
			}
		}
		return new ExplorationStatus.Entry(plan.id(), plan.startBlockX(), plan.startBlockZ(), plan.coarseLand().size(), shown, priority, reason, stage,
			progress, workers, starts, budget, ExplorationStatus.quality(budget), millis, bytes, recalled, refusalKind, refusalDetail, plan.identityKind(),
			plan.coarseLand().spacing());
	}

	/** Status from observed runtime state only. The keeper is consulted when a flight is requested. */
	public HydrologySnapshot.Landmass screenStatus(Landmass landmass) {
		Object state = landmass.state.get();
		LandmassScheduler.Job job = state instanceof Flight flight ? flight.job() : null;
		LandmassScheduler.State jobState = job == null ? null : job.state();
		long now = this.scheduler.wallNanos();
		ExplorationStatus.Entry existing = statusEntry(landmass, state, job, jobState, now);
		HydrologySnapshot.State shown = switch (existing.state()) {
			case TO_COME -> state instanceof Failed ? HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE : HydrologySnapshot.State.UNCOMPUTED;
			case QUEUED -> HydrologySnapshot.State.QUEUED;
			case COMPUTING -> HydrologySnapshot.State.COMPUTING;
			case READY -> HydrologySnapshot.State.READY;
			case LEGACY_RIVERS -> HydrologySnapshot.State.REFUSED;
			case DAMAGED -> HydrologySnapshot.State.DAMAGED;
		};
		HydrologySnapshot.QueueState queue = HydrologySnapshot.QueueState.NONE;
		HydrologySnapshot.Reason reason = HydrologySnapshot.Reason.NONE;
		Attempt attempt = landmass.completedAttempt;
		if (state instanceof Flight flight) {
			queue = switch (jobState) {
				case null -> HydrologySnapshot.QueueState.LOOKUP;
				case QUEUED, DONE -> HydrologySnapshot.QueueState.WAITING_FOR_SLOT;
				case RUNNING -> HydrologySnapshot.QueueState.NONE;
				case SUSPENDING -> HydrologySnapshot.QueueState.SUSPENDING;
				case SUSPENDED -> HydrologySnapshot.QueueState.SUSPENDED;
				case WAITING_FOR_GC -> HydrologySnapshot.QueueState.WAITING_FOR_MEMORY;
			};
			attempt = flight.attempt;
			if (job == null || jobState == LandmassScheduler.State.QUEUED || attempt != null && attempt.startedNanos - job.runningSince() < 0L) {
				attempt = null;
			}
			if (jobState == LandmassScheduler.State.WAITING_FOR_GC) reason = HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY;
		} else if (state instanceof Failed failed) {
			attempt = failed.attempt;
			reason = failed.reason;
		} else if (state instanceof Ready ready && ready.kept.profile().isFast()) {
			reason = attempt == null || ready.kept.recalled() ? HydrologySnapshot.Reason.QUICK_HYDROLOGY : attempt.quickReason;
		} else if (shown == HydrologySnapshot.State.REFUSED) {
			reason = refusalReason(existing.refusalKind());
		} else if (shown == HydrologySnapshot.State.DAMAGED) {
			reason = HydrologySnapshot.Reason.DAMAGED_ENTRY;
		}
		int budget = existing.nodeBudget();
		if (budget == 0 && attempt != null) budget = attempt.nodeBudget;
		FluvialQuality quality = ExplorationStatus.quality(budget);
		HydrologySnapshot.Priority priority = existing.priority() == LandmassPriority.IDLE ? HydrologySnapshot.Priority.PREGENERATION
			: existing.priority() == null ? null : HydrologySnapshot.Priority.valueOf(existing.priority().name());
		AttemptProgress progress = attempt == null ? null : attempt.progress;
		AttemptEnd end = attempt == null ? null : attempt.end;
		HydrologySnapshot.Stage stage = progress == null ? null : screenStage(progress.stage);
		int permille = progress == null || !Double.isFinite(progress.fraction) ? -1 : (int) Math.round(Math.clamp(progress.fraction, 0.0, 1.0) * 1000.0);
		if (shown == HydrologySnapshot.State.READY) {
			stage = HydrologySnapshot.Stage.READY;
			permille = 1000;
		}
		int workers = jobState == LandmassScheduler.State.RUNNING ? existing.workers() : 0;
		long elapsed = end != null ? end.elapsedMillis : attempt == null ? -1L : TimeUnit.NANOSECONDS.toMillis(Math.max(0L, now - attempt.startedNanos));
		LandmassSource.Plan plan = landmass.plan;
		boolean hasAnchor = !(this.source instanceof CanonicalLandmassSource canonical && plan.id().equals(canonical.refusedPlan().id()));
		HydrologySnapshot.Point anchor = hasAnchor ? new HydrologySnapshot.Point(existing.startBlockX(), existing.startBlockZ()) : null;
		boolean running = shown == HydrologySnapshot.State.COMPUTING && progress != null;
		return new HydrologySnapshot.Landmass(existing.id(), anchor, hasAnchor ? screenBounds(plan) : null, shown, queue, priority, stage, permille,
			workers, quality == null ? null : HydrologySnapshot.Quality.valueOf(quality.name()), budget, attempt == null ? -1L : attempt.startedMillis,
			end == null ? -1L : end.atMillis, elapsed, reason, HydrologySnapshot.Origin.LIVE,
			running ? progress.stagePermille : -1, running ? progress.remainingAt(job.activeNanos()) : -1);
	}

	private static HydrologySnapshot.Bounds screenBounds(LandmassSource.Plan plan) {
		var identity = plan.identity();
		if (identity != null) {
			var bounds = identity.landBounds();
			return new HydrologySnapshot.Bounds(bounds.minX(), bounds.minZ(), bounds.maxX(), bounds.maxZ());
		}
		CoarseMask mask = plan.coarseLand();
		int spacing = mask.spacing();
		return new HydrologySnapshot.Bounds(mask.minX() * spacing, mask.minZ() * spacing, mask.maxX() * spacing, mask.maxZ() * spacing);
	}

	private static @Nullable HydrologySnapshot.Stage screenStage(String stage) {
		if (stage == null || stage.isEmpty()) return null;
		try {
			return HydrologySnapshot.Stage.valueOf(stage);
		} catch (IllegalArgumentException unknown) {
			return null;
		}
	}

	private static HydrologySnapshot.Reason refusalReason(@Nullable String refusal) {
		return switch (refusal) {
			case "ADAPTIVE_SUPPORT_UNCERTIFIED" -> HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED;
			case "NO_COASTAL_BASIN" -> HydrologySnapshot.Reason.NO_COASTAL_BASIN;
			case "FULL_MODE_TOO_LARGE" -> HydrologySnapshot.Reason.FULL_MODE_TOO_LARGE;
			case "TOO_LARGE_FOR_BUDGET" -> HydrologySnapshot.Reason.OVER_NODE_BUDGET;
			case "NOT_ENOUGH_MEMORY" -> HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY;
			case "IO_ERROR" -> HydrologySnapshot.Reason.IO_ERROR;
			case "OCEAN_GUARD_BAND_UNPROVED", "ISLAND_NOT_ENCLOSED", "DOMAIN_UNRESOLVED" -> HydrologySnapshot.Reason.OPEN_DOMAIN;
			case null, default -> HydrologySnapshot.Reason.WORLD_REFUSAL;
		};
	}

	@Nullable
	CellView published(int cellX, int cellZ) {
		AtomicReferenceArray<CellView> page = this.cells.get(cellX >> PAGE_SHIFT, cellZ >> PAGE_SHIFT);
		return page == null ? null : page.get(index(cellX, cellZ));
	}

	private static int overrideCoordinate(int block) {
		return ((block & (CoarseLandBitmap.SPACING - 1)) + OVERRIDE_SPACING / 2) / OVERRIDE_SPACING;
	}

	static int overrideAt(@Nullable int[] overrides, @Nullable ExactSlots exact, int blockX, int blockZ) {
		if (exact != null) return exact.at(blockX, blockZ);
		return overrides == null ? REGULAR : overrides[overrideCoordinate(blockZ) * OVERRIDE_SIDE + overrideCoordinate(blockX)];
	}

	private int requestedSlotAt(DiscoveredCell cell, int x, int z) {
		return cell.exact == null ? overrideAt(cell.overrides, null, x, z) : this.requestedSlot(cell, cell.exact.runAt(x, z));
	}

	private int requestedSlot(DiscoveredCell cell, int run) {
		var exact = cell.exact;
		int slot = exact.owners[run];
		if (exact.unattachedRuns == null || !exact.unattachedRuns.get(run) || exact.savedUnattachedRuns != null && exact.savedUnattachedRuns.get(run)
			|| !this.effectiveFastMode(this.exploration.settings().get())) return slot;
		Object state = cell.plans[slot].state.get();
		return state instanceof Flight || state instanceof Ready ? slot : UNOWNED;
	}

	// Null means the complete regular fallback is needed. Explicit-only rectangles need just their named owners.
	private @Nullable BitSet rectanglePlans(DiscoveredCell cell, int cx, int cz, int minX, int minZ, int maxX, int maxZ) {
		if (cell.exact != null) {
			int size = cell.exact.cellSize, x0 = cx * size, z0 = cz * size;
			int left = Math.max(minX, x0) - x0, right = Math.min(maxX, x0 + size - 1) - x0;
			int top = Math.max(minZ, z0) - z0, bottom = Math.min(maxZ, z0 + size - 1) - z0;
			BitSet selected = new BitSet(cell.plans.length);
			boolean coarseSuppression = false;
			for (int row = top; row <= bottom; row++) {
				int from = row * size + left, through = row * size + right;
				for (int run = cell.exact.runAt(from); run < cell.exact.starts.length && cell.exact.starts[run] <= through; run++) {
					int owner = this.requestedSlot(cell, run);
					if (owner == REGULAR) return null;
					if (owner >= 0) selected.set(owner);
					if (!coarseSuppression && cell.exact.regularSeaSuppression[run]) {
						for (int i = 0; i < cell.plans.length; i++) if (coarseSuppressionCandidate(cell.plans[i])) selected.set(i);
						coarseSuppression = true;
					}
				}
			}
			return selected;
		}
		if (cell.overrides == null) return null;
		int x0 = cx << 8, z0 = cz << 8;
		int i0 = overrideCoordinate(Math.max(minX, x0)), j0 = overrideCoordinate(Math.max(minZ, z0));
		int i1 = overrideCoordinate(Math.min(maxX, x0 + 255)), j1 = overrideCoordinate(Math.min(maxZ, z0 + 255));
		BitSet selected = new BitSet(cell.plans.length);
		for (int j = j0; j <= j1; j++) {
			for (int i = i0; i <= i1; i++) {
				int owner = cell.overrides[j * OVERRIDE_SIDE + i];
				if (owner == REGULAR) return null;
				if (owner >= 0) selected.set(owner);
			}
		}
		return selected;
	}

	private static boolean decided(DiscoveredCell cell, @Nullable BitSet selected) {
		if (cell == DiscoveredCell.LEFT_OUT) return false;
		if (selected == null) {
			for (Landmass landmass : cell.plans) if (!decided(landmass)) return false;
		} else {
			for (int i = selected.nextSetBit(0); i >= 0; i = selected.nextSetBit(i + 1)) if (!decided(cell.plans[i])) return false;
		}
		return true;
	}

	private static boolean decided(Landmass landmass) {
		Object state = landmass.state.get();
		return state instanceof Ready || state instanceof Rivers;
	}

	private static @Nullable LandmassKeeper.Kept keptDecision(@Nullable Object state) {
		return state instanceof Ready ready ? ready.kept : state instanceof Rivers rivers ? rivers.kept : null;
	}

	private static boolean usableArrivalDecision(@Nullable LandmassKeeper.Kept kept) {
		return kept != null && !kept.damaged() && !kept.orphaned();
	}

	@Override
	public void requireSearchReady(int x, int z) {
		if (HydrologySearch.activeResident(this)) this.searchView(x >> this.cellShift, z >> this.cellShift, x, z, x, z);
	}

	/** A search uses a decided snapshot directly. It may request a cold cell, but never enters a locate or a flight. */
	private CellView searchView(int cx, int cz, int minX, int minZ, int maxX, int maxZ) {
		HydrologySearch.checkTime();
		CellView view = this.published(cx, cz);
		if (view != null && view.invalidArrivalDecisions == null) return view;
		if (minX == maxX && minZ == maxZ) {
			CellView owned = ResidentRivers.point(this, this.landmasses,
				view == null ? this.peekDiscovery(cx, cz) : view.invalidArrivalDecisions, minX, minZ);
			if (owned != null) return owned;
		}
		if (!this.cellDiscovery) {
			if (view == null) view = this.settledLegacyView(cx, cz);
			if (view != null && view.invalidArrivalDecisions == null) return view;
			if (view == null) this.requestSearchCell(cx, cz);
		} else {
			DiscoveredCell found = view == null ? this.peekDiscovery(cx, cz) : view.invalidArrivalDecisions;
			if (found == null) {
				this.requestSearchCell(cx, cz);
			} else {
				BitSet selected = rectanglePlans(found, cx, cz, minX, minZ, maxX, maxZ);
				boolean ready = true;
				boolean unrequested = false;
				for (int i = 0; i < found.plans.length; i++) {
					if (selected != null && !selected.get(i)) continue;
					Object state = found.plans[i].state.get();
					if (!usableArrivalDecision(keptDecision(state))) ready = false;
					if (state == null || state instanceof Failed) unrequested = true;
				}
				if (ready) return view == null ? viewOf(found) : view;
				if (unrequested) this.requestSearchCell(cx, cz);
			}
		}
		throw HydrologySearch.unavailable();
	}

	private void requestSearchCell(int cx, int cz) {
		if (!HydrologySearch.request(this, cx, cz)) return;
		var priority = LandmassPriority.PREGENERATION;
		Wanted wanted;
		if (this.cellDiscovery) {
			int x = cx << this.cellShift, z = cz << this.cellShift;
			wanted = new Wanted(cx, cz, cx, cz, 0, 0, 0, 0, -1, priority, SEARCH_REQUEST,
				x, z, x + this.cellSize - 1, z + this.cellSize - 1);
		} else {
			wanted = new Wanted(cx - this.nodesBelow, cz - this.nodesBelow, cx + this.nodesAbove,
				cz + this.nodesAbove, 0, 0, 0, 0, -1, priority, SEARCH_REQUEST);
		}
		HydrologySearch.submitColdRequest(() -> this.enqueue(wanted));
	}

	private static void requireArrivalDecision(Landmass landmass, @Nullable LandmassKeeper.Kept kept) {
		if (!usableArrivalDecision(kept)) {
			throw new LandmassUnavailableException("No valid hydrology arrival decision for landmass " + landmass.id());
		}
	}

	private boolean resolveRectangleCell(int cx, int cz, int minX, int minZ, int maxX, int maxZ) {
		return resolveRectangleCell(cx, cz, minX, minZ, maxX, maxZ, null);
	}

	private boolean resolveRectangleCell(int cx, int cz, int minX, int minZ, int maxX, int maxZ, @Nullable PendingTile tile) {
		if (HydrologySearch.activeResident(this)) return this.searchView(cx, cz, minX, minZ, maxX, maxZ).regular.length != 0;
		CellView view = this.published(cx, cz);
		if (view != null) {
			DiscoveredCell invalid = view.invalidArrivalDecisions;
			if (invalid != null && FluvialQueryOrigin.isArrival()) {
				BitSet selected = rectanglePlans(invalid, cx, cz, minX, minZ, maxX, maxZ);
				for (int i = 0; i < invalid.plans.length; i++) {
					if (selected == null || selected.get(i)) requireArrivalDecision(invalid.plans[i], invalid.plans[i].kept());
				}
			}
			return view.regular.length != 0;
		}
		if (!this.cellDiscovery) return this.resolveLegacy(cx, cz, false, tile).regular.length != 0;
		DiscoveredCell found = this.discover(cx, cz);
		BitSet selected = rectanglePlans(found, cx, cz, minX, minZ, maxX, maxZ);
		if (selected == null) return this.resolveDiscovered(cx, cz, found, false, tile).regular.length != 0;
		boolean any = false, tilePool = onTilePool();
		for (int i = selected.nextSetBit(0); i >= 0; i = selected.nextSetBit(i + 1)) {
			any |= this.await(found.plans[i], false, tilePool, tile) != null;
		}
		this.publishIfDecided(cx, cz, found, false, tilePool);
		return any;
	}

	private static boolean onTilePool() {
		return Thread.currentThread().getThreadGroup() == ThreadPools.RTF_GROUP;
	}

	@Nullable DiscoveredCell peekDiscovery(int cellX, int cellZ) {
		var page = this.discovered.get(cellX >> PAGE_SHIFT, cellZ >> PAGE_SHIFT);
		return page == null ? null : page.get(index(cellX, cellZ));
	}

	private DiscoveredCell discover(int cellX, int cellZ) {
		DiscoveredCell known = this.peekDiscovery(cellX, cellZ);
		if (known != null) return known;
		boolean foreground = !FluvialQueryOrigin.isFarView();
		if (foreground) this.scheduler.foregroundLocation(true);
		try {
			return this.discover(cellX, cellZ, null);
		} catch (LandmassUnavailableException refused) {
			if (!foreground || FluvialQueryOrigin.isArrival() || !this.goesWithout(refused)) throw refused;
			return DiscoveredCell.LEFT_OUT;
		} catch (CancellationException ended) {
			// The lookup asks the stop itself (discoverAtSource).
			if (!foreground || FluvialQueryOrigin.isArrival() || !this.stop.goWithout()) throw ended;
			return DiscoveredCell.LEFT_OUT;
		} finally {
			if (foreground) this.scheduler.foregroundLocation(false);
		}
	}

	private @Nullable DiscoveredCell discover(int cellX, int cellZ, @Nullable Wanted ahead) {
		if (ahead != null && ahead.priority() == LandmassPriority.IDLE) {
			DiscoveredCell known = this.peekDiscovery(cellX, cellZ);
			if (known != null) return known;
			var scan = new IdleScan();
			if (!LandmassScheduler.admitIdleLookup(scan)) return null;
			try (var observation = HydrologyWorkers.observeCpu(this::chargeIdleCpu)) {
				return this.discoverOnce(cellX, cellZ, false, scan);
			} finally {
				scan.charge();
				this.scheduler.endIdleLookup(scan);
			}
		}
		try {
			return this.discoverOnce(cellX, cellZ, true);
		} catch (LandmassUnavailableException refused) {
			// The source's memory refusal is retried once, after the shared collection, only once the locate lock is released.
			if (ahead != null && this.locatorHeld(ahead)) {
				// The locator still reports failures from requests that were in progress when the overlay closed.
				if (this.closed) throw refused;
				return null;
			}
			if (ahead == null && !FluvialQueryOrigin.isFarView() && this.source.waitsUntilRoom(refused)) {
				return this.discoverWhenRoom(cellX, cellZ, refused);
			}
			if (!this.admitAgain(refused)) throw refused;
			if (ahead != null && this.locatorHeld(ahead)) {
				if (this.closed) throw refused;
				return null;
			}
			return this.source.retry(refused, () -> this.discoverOnce(cellX, cellZ, false));
		}
	}

	// A refusal here would fail the chunk, the arrival or the tick that asks. Only a lookup that can never fit may do that.
	private DiscoveredCell discoverWhenRoom(int cellX, int cellZ, LandmassUnavailableException refused) {
		long begun = this.reservations.nanoTime();
		boolean arrival = FluvialQueryOrigin.isArrival();
		Supplier<MemoryWaiter> waiter = () -> this.stop.begun() ? MemoryWaiter.STOPPED : this.memoryWaiter(!arrival, arrival);
		for (;;) {
			var denied = refused;
			long left = DISCOVERY_WAIT_NANOS - (this.reservations.nanoTime() - begun);
			if (left <= 0L || !this.waitForMemory(() -> this.source.awaitRoom(denied, waiter, left))) throw denied;
			try {
				return this.source.retry(denied, () -> this.discoverOnce(cellX, cellZ, true));
			} catch (LandmassUnavailableException again) {
				if (!this.source.waitsUntilRoom(again)) throw again;
				refused = again;
				this.reservations.pause(DISCOVERY_PAUSE_NANOS);
			}
		}
	}

	private boolean admitAgain(LandmassUnavailableException refused) {
		BooleanSupplier admission = () -> this.source.admitAgain(refused);
		return this.source.waitsForOtherFloods(refused) ? this.waitForMemory(admission) : admission.getAsBoolean();
	}

	// A refused lookup waits here, holding nothing: a wait for land like the wait for a landmass, so the listener is told (the
	// dedicated server's watchdog leaves it out of the tick).
	private boolean waitForMemory(BooleanSupplier admission) {
		WaitListener listener = this.waitListener;
		if (listener == null) return admission.getAsBoolean();
		long begun = System.nanoTime();
		try {
			listener.waitingForMemory(begun);
		} catch (RuntimeException ignored) {
			// A listener only watches.
		}
		boolean admitted = false;
		try {
			admitted = admission.getAsBoolean();
			return admitted;
		} finally {
			try {
				listener.waitedForMemory(System.nanoTime() - begun, admitted);
			} catch (RuntimeException ignored) {
				// As above.
			}
		}
	}

	private DiscoveredCell discoverOnce(int cellX, int cellZ, boolean retryAvailable) {
		return this.discoverOnce(cellX, cellZ, retryAvailable, null);
	}

	private DiscoveredCell discoverOnce(int cellX, int cellZ, boolean retryAvailable, @Nullable IdleScan scan) {
		DiscoveredCell found = this.peekDiscovery(cellX, cellZ);
		if (found != null) return found;
		if (this.closed) throw new LandmassUnavailableException("The REALISTIC overlay is closed");
		// The source discovers outside the locate lock, region floods included; the lock is taken only to merge and publish, and
		// the first writer wins: a thread that discovered the same cell meanwhile returns what was published.
		long begun = System.nanoTime();
		LandmassSource.CellDiscovery result = this.discoverAtSource(cellX, cellZ, begun, retryAvailable, scan);
		LandmassSource.ExactOwnership blockOwners = result.exactOwnership();
		String[] exactOwners = blockOwners == null ? null : blockOwners.owners();
		BitSet unattached = blockOwners == null ? null : blockOwners.unattachedRuns();
		BitSet saved = null;
		if (unattached != null) {
			// Keep the READY profile hint with discovery, outside the locate lock. Area readiness stays a memory-only check.
			var profiles = new HashMap<String, Boolean>();
			for (int run = unattached.nextSetBit(0); run >= 0; run = unattached.nextSetBit(run + 1)) {
				if (profiles.computeIfAbsent(exactOwners[run], this.source::hasStoredStandard)) {
					if (saved == null) saved = new BitSet();
					saved.set(run);
				}
			}
		}
		synchronized (this.locateLock) {
			if (this.closed) throw new LandmassUnavailableException("The REALISTIC overlay is closed");
			found = this.peekDiscovery(cellX, cellZ);
			if (found != null) return found;
			if (blockOwners != null && blockOwners.cellSize() != this.cellSize
				|| this.cellSize != CoarseLandBitmap.SPACING && (blockOwners == null || result.overrides() != null)) {
				throw new IllegalStateException("Cell discovery returned ownership for the wrong cell size");
			}
			ArrayList<Landmass> plans = new ArrayList<>(result.plans().size());
			int sites = 0;
			this.reapRetiredIds();
			for (LandmassSource.Plan plan : result.plans()) {
				Landmass landmass = this.knownLandmass(plan.id());
				if (landmass == null) {
					landmass = new Landmass(plan);
					this.byId.put(plan.id(), new KnownLandmass(landmass, this.retiredIds));
					this.landmasses.add(landmass);
				}
				if (!plans.contains(landmass)) {
					plans.add(landmass);
					sites += landmass.coarseLand().size();
				}
			}
			plans.sort(CANONICAL_ORDER);
			String[] cellOwners = blockOwners == null ? result.overrides() : null;
			int[] overrides = null;
			if (cellOwners != null) {
				overrides = new int[cellOwners.length];
				for (int i = 0; i < cellOwners.length; i++) {
					overrides[i] = this.ownerSlot(cellOwners[i], plans);
				}
			}
			ExactSlots exact = null;
			if (blockOwners != null) {
				int[] slots = new int[exactOwners.length];
				for (int i = 0; i < exactOwners.length; i++) slots[i] = this.ownerSlot(exactOwners[i], plans);
				exact = new ExactSlots(blockOwners.cellSize(), blockOwners.starts(), slots, blockOwners.regularSeaSuppression(), unattached, saved);
			}
			found = new DiscoveredCell(plans.toArray(Landmass[]::new), overrides, exact);
			this.discovered.getOrCreate(cellX >> PAGE_SHIFT, cellZ >> PAGE_SHIFT, (x, z) -> new AtomicReferenceArray<>(PAGE * PAGE))
				.set(index(cellX, cellZ), found);
			this.trimLandmasses();
			this.recordLocated(cellX, cellZ, begun, plans.size(), sites);
			return found;
		}
	}

	// The source's answer for a cell nobody has discovered, the listener told of the call: a first touch is a wait for land too.
	private LandmassSource.CellDiscovery discoverAtSource(int cellX, int cellZ, long begun, boolean retryAvailable, @Nullable IdleScan scan) {
		WaitListener listener = this.waitListener;
		if (listener == null) return this.discoverAtSource(cellX, cellZ, scan);
		try {
			listener.locating(begun);
		} catch (RuntimeException ignored) {
			// A listener only watches.
		}
		Throwable failure = null;
		try {
			return this.discoverAtSource(cellX, cellZ, scan);
		} catch (RuntimeException | Error thrown) {
			failure = thrown;
			throw thrown;
		} finally {
			try {
				listener.locateEnded(System.nanoTime() - begun, failure, retryAvailable);
			} catch (RuntimeException ignored) {
				// As above.
			}
		}
	}

	private LandmassSource.CellDiscovery discoverAtSource(int cellX, int cellZ, @Nullable IdleScan scan) {
		if (scan != null) return this.source.discoverCell(cellX, cellZ, this.rules.trigger(), scan::discarded, scan::beforeTerrainSample);
		if (FluvialQueryOrigin.isArrival()) {
			Thread caller = Thread.currentThread();
			var found = this.source.discoverCell(cellX, cellZ, this.rules.trigger(), () -> this.closed || caller.isInterrupted());
			this.checkArrival();
			return found;
		}
		return this.source.discoverCell(cellX, cellZ, this.rules.trigger(), this.stop::begun);
	}

	// A speculative lookup may discard at any cancellation check. It waits for CPU duty only at the raw terrain seam.
	private final class IdleScan {
		private final Thread coordinator = Thread.currentThread();
		private final HydrologyWorkers.CpuClock clock = new HydrologyWorkers.CpuClock();
		private long observed;
		private boolean lostAdmission;

		private void charge() {
			chargeIdleCpu(this.clock.takeNanos());
		}

		private boolean discarded() {
			if (closed || gamePaused || Thread.currentThread().isInterrupted() || LandmassScheduler.foregroundPending()) return true;
			if (Thread.currentThread() != this.coordinator) return false;
			if (this.lostAdmission) return true;
			long now = System.nanoTime();
			if (now - this.observed < 1_000_000L) return false;
			this.observed = now;
			this.charge();
			var reason = idleLookupDecision().reason();
			this.lostAdmission = reason != IdleGenerationGate.Reason.ELIGIBLE && reason != IdleGenerationGate.Reason.CPU_DUTY;
			return this.lostAdmission;
		}

		private void beforeTerrainSample() {
			if (this.discarded()) throw new CancellationException("The idle landmass lookup lost admission");
			if (Thread.currentThread() != this.coordinator) return;
			if (System.nanoTime() - this.observed < 1_000_000L && idleLookupDecision().eligible()) return;
			this.charge();
			while (idleLookupDecision().reason() == IdleGenerationGate.Reason.CPU_DUTY && !this.discarded()) {
				LockSupport.parkNanos(5_000_000L);
				this.clock.takeNanos();
			}
			if (this.discarded()) throw new CancellationException("The idle landmass lookup lost admission");
		}
	}

	private void chargeIdleCpu(long cpuNanos) {
		this.idleGate.chargeCpu(System.nanoTime(), cpuNanos);
	}

	private int ownerSlot(@Nullable String owner, List<Landmass> plans) {
		if (owner == null) return REGULAR;
		if (owner.equals(LandmassSource.CellDiscovery.UNOWNED)) return UNOWNED;
		int slot = plans.indexOf(this.knownLandmass(owner));
		if (slot < 0) throw new IllegalStateException("Cell discovery did not supply the override owner " + owner);
		return slot;
	}

	private CellView resolveDiscovered(int cellX, int cellZ, DiscoveredCell found, boolean point) {
		return resolveDiscovered(cellX, cellZ, found, point, null);
	}

	private CellView resolveDiscovered(int cellX, int cellZ, DiscoveredCell found, boolean point, @Nullable PendingTile tile) {
		boolean tilePool = onTilePool();
		for (Landmass plan : found.plans) this.await(plan, point, tilePool, tile);
		CellView view = viewOf(found);
		return decided(found, null) ? this.publishCell(cellX, cellZ, view, point, tilePool) : view;
	}

	private @Nullable Ready awaitExplicit(int cellX, int cellZ, DiscoveredCell found, int slot) {
		boolean tilePool = onTilePool();
		Ready ready = this.await(found.plans[slot], true, tilePool);
		this.publishIfDecided(cellX, cellZ, found, true, tilePool);
		return ready;
	}

	private void publishIfDecided(int cellX, int cellZ, DiscoveredCell found, boolean point, boolean tilePool) {
		if (this.published(cellX, cellZ) == null && decided(found, null)) {
			this.publishCell(cellX, cellZ, viewOf(found), point, tilePool);
		}
	}

	private static CellView viewOf(DiscoveredCell found) {
		ArrayList<Ready> regular = new ArrayList<>(found.plans.length);
		Ready[] explicit = found.overrides == null && found.exact == null ? null : new Ready[found.plans.length];
		boolean invalid = false;
		for (int i = 0; i < found.plans.length; i++) {
			Object state = found.plans[i].state.get();
			if (state instanceof Ready ready) {
				regular.add(ready);
				if (explicit != null) explicit[i] = ready;
			}
			invalid |= !usableArrivalDecision(keptDecision(state));
		}
		return found.overrides == null && found.exact == null && regular.isEmpty() && !invalid ? EMPTY_CELL
			: new CellView(regular.isEmpty() ? NO_READY : regular.toArray(Ready[]::new), found.overrides, explicit, found.exact,
				invalid ? found : null);
	}

	// Legacy slow path: find the coarse sites near the cell and await their landmasses.
	private CellView resolveLegacy(int cellX, int cellZ, boolean point) {
		return resolveLegacy(cellX, cellZ, point, null);
	}

	private CellView resolveLegacy(int cellX, int cellZ, boolean point, @Nullable PendingTile tile) {
		if (this.closed) {
			throw new LandmassUnavailableException("The REALISTIC overlay is closed");
		}
		boolean tilePool = onTilePool();
		ArrayList<Landmass> needed = new ArrayList<>();
		for (int gridZ = cellZ - this.nodesBelow; gridZ <= cellZ + this.nodesAbove; gridZ++) {
			for (int gridX = cellX - this.nodesBelow; gridX <= cellX + this.nodesAbove; gridX++) {
				if (!this.bitmap.land(gridX, gridZ)) {
					continue;
				}
				for (Landmass landmass : this.landmassesAt(gridX, gridZ)) {
					if (!needed.contains(landmass)) {
						needed.add(landmass);
					}
				}
			}
		}
		needed.sort(Comparator.comparingLong(Landmass::start));
		ArrayList<Ready> computed = new ArrayList<>(needed.size());
		Landmass invalid = null;
		for (Landmass landmass : needed) {
			Ready ready = this.await(landmass, point, tilePool, tile);
			if (ready != null) {
				computed.add(ready);
			}
			if (invalid == null && !usableArrivalDecision(landmass.kept())) invalid = landmass;
		}
		CellView view = legacyView(computed, invalid);
		return needed.stream().allMatch(LazyFluvialOverlay::decided) ? this.publishCell(cellX, cellZ, view, point, tilePool) : view;
	}

	// The same answer without waiting, when everything the cell needs is already decided; false when anything is not.
	private boolean settleLegacy(int cellX, int cellZ) {
		CellView view = this.settledLegacyView(cellX, cellZ);
		if (view == null) return false;
		this.publishCell(cellX, cellZ, view, false, false);
		return true;
	}

	/** The landmasses a legacy cell needs, by their start; null while memory does not hold them all. */
	private @Nullable List<Landmass> locatedLegacy(int cellX, int cellZ) {
		ArrayList<Landmass> needed = new ArrayList<>();
		for (int gridZ = cellZ - this.nodesBelow; gridZ <= cellZ + this.nodesAbove; gridZ++) {
			for (int gridX = cellX - this.nodesBelow; gridX <= cellX + this.nodesAbove; gridX++) {
				int land = this.bitmap.peek(gridX, gridZ);
				if (land < 0) {
					return null;
				}
				if (land == 0) {
					continue;
				}
				AtomicReferenceArray<Landmass[]> page = this.nodes.get(gridX >> PAGE_SHIFT, gridZ >> PAGE_SHIFT);
				Landmass[] located = page == null ? null : page.get(index(gridX, gridZ));
				if (located == null) {
					return null;
				}
				for (Landmass landmass : located) {
					if (!needed.contains(landmass)) {
						needed.add(landmass);
					}
				}
			}
		}
		needed.sort(Comparator.comparingLong(Landmass::start));
		return needed;
	}

	private @Nullable CellView settledLegacyView(int cellX, int cellZ) {
		List<Landmass> needed = this.locatedLegacy(cellX, cellZ);
		if (needed == null) return null;
		ArrayList<Ready> computed = new ArrayList<>(needed.size());
		Landmass invalid = null;
		for (Landmass landmass : needed) {
			Object state = landmass.state.get();
			if (state instanceof Ready ready) {
				computed.add(ready);
			} else if (!(state instanceof Rivers)) {
				return null;
			}
			if (invalid == null && !usableArrivalDecision(keptDecision(state))) invalid = landmass;
		}
		return legacyView(computed, invalid);
	}

	private static CellView legacyView(List<Ready> computed, @Nullable Landmass invalid) {
		if (computed.isEmpty() && invalid == null) return EMPTY_CELL;
		return new CellView(computed.isEmpty() ? NO_READY : computed.toArray(Ready[]::new), null, null, null,
			invalid == null ? null : new DiscoveredCell(new Landmass[] { invalid }, null, null));
	}

	// A cell's answer is written once; whoever comes second reads the first's, which holds the same landmasses.
	private CellView publishCell(int cellX, int cellZ, CellView resolved, boolean point, boolean tilePool) {
		AtomicReferenceArray<CellView> page = this.cells.getOrCreate(cellX >> PAGE_SHIFT, cellZ >> PAGE_SHIFT, (x, z) -> new AtomicReferenceArray<>(PAGE * PAGE));
		CellView earlier = page.compareAndExchange(index(cellX, cellZ), null, resolved);
		if (earlier != null) {
			return earlier;
		}
		this.stats.cellResolved(point, tilePool);
		return resolved;
	}

	private Landmass[] landmassesAt(int gridX, int gridZ) {
		try {
			return this.landmassesAtOnce(gridX, gridZ);
		} catch (LandmassUnavailableException refused) {
			if (!this.admitAgain(refused)) throw refused;
			return this.source.retry(refused, () -> this.landmassesAtOnce(gridX, gridZ));
		}
	}

	private Landmass[] landmassesAtOnce(int gridX, int gridZ) {
		AtomicReferenceArray<Landmass[]> page = this.nodes.get(gridX >> PAGE_SHIFT, gridZ >> PAGE_SHIFT);
		if (page != null) {
			Landmass[] found = page.get(index(gridX, gridZ));
			if (found != null) {
				return found;
			}
		}
		long begun = System.nanoTime();
		List<LandmassSource.Plan> plans = this.source.locate(gridX, gridZ);
		synchronized (this.locateLock) {
			page = this.nodePage(gridX, gridZ);
			Landmass[] found = page.get(index(gridX, gridZ));
			if (found != null) {
				return found;
			}
			// Each node's list is built whole and published with one write: a reader never sees part of a located group.
			Long2ObjectOpenHashMap<ArrayList<Landmass>> byNode = new Long2ObjectOpenHashMap<>();
			int coarse = 0;
			for (LandmassSource.Plan plan : plans) {
				Landmass landmass = this.byStart.get(plan.start());
				if (landmass == null) {
					landmass = new Landmass(plan);
					this.byStart.put(plan.start(), landmass);
					this.byId.putIfAbsent(plan.id(), new KnownLandmass(landmass, this.retiredIds));
					this.landmasses.add(landmass);
				}
				CoarseMask mask = landmass.coarseLand();
				for (int i = 0; i < mask.size(); i++) {
					byNode.computeIfAbsent(mask.node(i), key -> new ArrayList<>(1)).add(landmass);
				}
				coarse += mask.size();
			}
			for (var entry : byNode.long2ObjectEntrySet()) {
				int x = CoarseMask.unpackX(entry.getLongKey()), z = CoarseMask.unpackZ(entry.getLongKey());
				AtomicReferenceArray<Landmass[]> target = this.nodePage(x, z);
				ArrayList<Landmass> merged = entry.getValue();
				Landmass[] known = target.get(index(x, z));
				if (known != null) {
					for (Landmass landmass : known) {
						if (!merged.contains(landmass)) {
							merged.add(landmass);
						}
					}
				}
				target.set(index(x, z), merged.toArray(Landmass[]::new));
			}
			found = page.get(index(gridX, gridZ));
			if (found == null) {
				throw new IllegalStateException("No landmass was named for the coarse land node " + gridX + ", " + gridZ);
			}
			this.recordLocated(gridX, gridZ, begun, plans.size(), coarse);
			return found;
		}
	}

	private void recordLocated(int x, int z, long begun, int plans, int sites) {
		long nanos = System.nanoTime() - begun;
		this.stats.located(new LazyOverlayStats.Located(x, z, Thread.currentThread().getName(), nanos, plans, sites));
		WaitListener listener = this.waitListener;
		if (listener != null) {
			try {
				listener.located(x << this.cellShift, z << this.cellShift, nanos, plans);
			} catch (RuntimeException ignored) {
				// A listener only watches.
			}
		}
	}

	private AtomicReferenceArray<Landmass[]> nodePage(int gridX, int gridZ) {
		return this.nodes.getOrCreate(gridX >> PAGE_SHIFT, gridZ >> PAGE_SHIFT, (x, z) -> new AtomicReferenceArray<>(PAGE * PAGE));
	}

	// The computed landmass, or null when it keeps RTF's own rivers or a stopping server goes on without it. Waits for a flight,
	// starting one if none is, and makes it as urgent as the origin of the waiting thread.
	@Nullable
	private Ready await(Landmass landmass, boolean point, boolean tilePool) {
		return this.await(landmass, point, tilePool, null);
	}

	@Nullable
	private Ready await(Landmass landmass, boolean point, boolean tilePool, @Nullable PendingTile tile) {
		if (!FluvialQueryOrigin.isArrival()) return this.await(landmass, point, tilePool, null, null, tile);
		try (var demand = new ArrivalDemand()) {
			return this.await(landmass, point, tilePool, null, demand);
		}
	}

	@Nullable
	private Ready await(Landmass landmass, boolean point, boolean tilePool, @Nullable Flight joined, @Nullable ArrivalDemand arrivals) {
		return this.await(landmass, point, tilePool, joined, arrivals, null);
	}

	@Nullable
	private Ready await(Landmass landmass, boolean point, boolean tilePool, @Nullable Flight joined, @Nullable ArrivalDemand arrivals,
			@Nullable PendingTile tile) {
		boolean arrival = arrivals != null;
		LandmassPriority priority = arrival ? LandmassPriority.ARRIVAL
			: FluvialQueryOrigin.isFarView() ? LandmassPriority.FAR_VIEW : LandmassPriority.BLOCKING;
		Demand demand = arrival ? Demand.ARRIVAL : priority == LandmassPriority.BLOCKING ? Demand.BLOCKING : Demand.PREFETCH;
		boolean started = false;
		for (;;) {
			FluvialQueryOrigin.checkInterrupted();
			// Consume the arrival's own flight once, even if it finished before its turn in the queue.
			Object state = joined != null ? joined : landmass.state.get();
			joined = null;
			if (state instanceof Ready ready) {
				if (arrival) requireArrivalDecision(landmass, ready.kept);
				return ready;
			}
			if (state instanceof Rivers rivers) {
				if (arrival) requireArrivalDecision(landmass, rivers.kept);
				return null;
			}
			if (this.closed) throw new LandmassUnavailableException("The REALISTIC overlay is closed");
			if (arrival && this.stop.begun()) throw new LandmassUnavailableException("The server is stopping");
			if (landmass.leftOut && demand == Demand.BLOCKING) return null;
			long found = System.nanoTime();
			Flight flight;
			if (arrivals != null) {
				flight = arrivals.join(landmass, state, null);
				if (flight == null) continue;
				if (flight != state) started = true;
			} else if (state instanceof Flight current) {
				flight = current;
				flight.want(priority, this.scheduler, demand);
				if (priority == LandmassPriority.BLOCKING && flight.arrivalLookup) this.beginArrivalLookup(landmass, flight, null);
			} else {
				flight = this.flightAfter(state, landmass, priority, null, demand);
				if (flight == null) {
					throw new LandmassUnavailableException("REALISTIC hydrology could not get the landmass at " + landmass.plan.startBlockX() + ", "
						+ landmass.plan.startBlockZ() + ". It is tried again once background work has a prospect of finishing it");
				}
				if (!landmass.state.compareAndSet(state, flight)) {
					continue;
				}
				started = true;
				this.begin(landmass, flight);
			}
			this.waiting(landmass, found, point);
			long begun = System.nanoTime();
			this.stats.waitBegins(point);
			Throwable failure = null;
			try {
				if (priority == LandmassPriority.BLOCKING) {
					try (var ignored = RiverWaits.blocking(this, tile, flight.done, landmass.id())) {
						awaitQuietly(flight.done);
					}
				} else awaitCancellable(flight.done);
				failure = flight.failure;
			} catch (CancellationException cancelled) {
				failure = cancelled;
				throw cancelled;
			} finally {
				long ended = System.nanoTime();
				this.stats.waitEnds(new LazyOverlayStats.Wait(landmass.start(), Thread.currentThread().getName(), ended - begun, point, started), tilePool);
				this.waited(landmass, ended - found, point, failure);
			}
			boolean again = failure instanceof LandmassScheduler.SpeculationEvicted || !this.closed && flight.retryFor(demand);
			if (failure != null && demand == Demand.BLOCKING && (!again || this.stop.begun()) && this.goesWithout(failure)) {
				landmass.leftOut = true;
				return null;
			}
			if (again) continue;
			if (failure != null) {
				String message = "REALISTIC hydrology could not get the landmass at " + landmass.plan.startBlockX() + ", "
					+ landmass.plan.startBlockZ() + " now: " + failure.getMessage();
				throw StoredLandmassKeeper.unavailable(message, failure);
			}
		}
	}

	/**
	 * Whether a chunk step goes on without what has just been refused: only while the server stops, and only for want of memory or because the
	 * stop has ended the computation.
	 */
	private boolean goesWithout(Throwable refused) {
		boolean ended = refused instanceof LandmassUnavailableException unavailable && unavailable.endedByServerStop();
		return (ended || failureReason(refused) == HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY) && this.stop.goWithout();
	}

	private void queueArrivalLookup(Landmass landmass, Flight flight) {
		// Storage reads belong to the shared flight. Cancelling the arrival caller cannot interrupt the keeper.
		this.exactArrivalStarts = true;
		synchronized (flight) {
			if (flight.lookupClaimed) return;
			new ArrivalStart(landmass, flight).submit();
		}
	}

	private void beginArrivalLookup(Landmass landmass, Flight flight, @Nullable ArrivalStart start) {
		if (!flight.claimArrivalLookup(start)) return;
		if (this.closed) this.fail(landmass, flight, new LandmassUnavailableException("The REALISTIC overlay is closed"));
		else this.begin(landmass, flight);
	}

	private final class ArrivalStart extends LocatorQueue.Task {
		private final Landmass landmass;
		private final Flight flight;
		private final ThreadPoolExecutor executor;

		private ArrivalStart(Landmass landmass, Flight flight) {
			super(false);
			this.landmass = landmass;
			this.flight = flight;
			this.executor = flight.wanted.waiting() ? arrivalLocator : locator;
		}

		// Under the flight monitor. Only the latest queued start can claim or reject the read.
		private void refresh() {
			if (this.flight.wanted.waiting() == (this.executor == arrivalLocator)) return;
			this.executor.remove(this);
			new ArrivalStart(this.landmass, this.flight).submit();
		}

		private void submit() {
			this.flight.queuedLookup = this;
			try {
				this.executor.execute(this);
			} catch (RejectedExecutionException rejected) {
				this.reject(closed ? "The REALISTIC overlay is closed" : "The hydrology arrival lookup queue is full");
			}
		}

		@Override
		public void run() {
			beginArrivalLookup(this.landmass, this.flight, this);
		}

		private void reject(String message) {
			if (!this.flight.claimArrivalLookup(this)) return;
			this.flight.arrivalLookupRejected = true;
			fail(this.landmass, this.flight, new LandmassUnavailableException(message));
		}
	}

	// On the locate thread: everything a request names is located and, where nothing is known of it yet, started.
	private void engage(Wanted wanted) {
		if (this.locatorHeld(wanted)) return;
		if (this.cellDiscovery) {
			if (StartAhead.courseOrRing(wanted) && this.engageCoarse(wanted)) return;
			if (wanted.targetId() != null) {
				var found = this.discover(wanted.minGridX(), wanted.minGridZ(), wanted);
				if (found == null || this.locatorHeld(wanted)) return;
				for (Landmass candidate : found.plans) {
					if (candidate.id().equals(wanted.targetId())) {
						this.engage(candidate, LandmassPriority.IDLE, "DEFERRED");
						return;
					}
				}
				// A stale or out-of-coverage anchor cannot warm another landmass in place of the checked ID.
				this.settledDeferred.add(wanted.targetId());
			} else if ("NEIGHBOURS".equals(wanted.reason())) this.engageNeighbours(wanted);
			else this.engageDiscovered(wanted);
			return;
		}
		record Near(int gridX, int gridZ, double distance) {
		}
		List<Near> near = new ArrayList<>();
		for (int gridZ = wanted.minGridZ(); gridZ <= wanted.maxGridZ(); gridZ++) {
			for (int gridX = wanted.minGridX(); gridX <= wanted.maxGridX(); gridX++) {
				double distance = 0.0;
				if (wanted.radius() >= 0) {
					double x = (double) gridX * CoarseLandBitmap.SPACING, z = (double) gridZ * CoarseLandBitmap.SPACING;
					if (distanceToSegment(x, z, wanted.fromX(), wanted.fromZ(), wanted.toX(), wanted.toZ()) > wanted.radius()) {
						continue;
					}
					distance = Math.hypot(x - wanted.fromX(), z - wanted.fromZ());
				}
				near.add(new Near(gridX, gridZ, distance));
			}
		}
		if (wanted.radius() >= 0) {
			near.sort(Comparator.comparingDouble(Near::distance));
		}
		for (Near node : near) {
			if (this.closed) {
				return;
			}
			if (!this.bitmap.land(node.gridX(), node.gridZ())) {
				continue;
			}
			for (Landmass landmass : this.landmassesAt(node.gridX(), node.gridZ())) {
				if (this.engage(landmass, wanted.priority(), wanted.reason()) && SEARCH_REQUEST.equals(wanted.reason())) return;
			}
		}
	}

	// Hints share the canonical identity with exact readers but never publish a partial answer to a cell.
	private boolean engageCoarse(Wanted wanted) {
		var hints = this.source.coarseHints();
		if (hints == null) return false;
		var engaged = new HashSet<String>();
		for (var site : StartAhead.sites(wanted, this.rules.trigger())) {
			if (this.locatorHeld(wanted)) break;
			List<LandmassSource.Plan> plans = this.hintPlans(hints, site, wanted);
			if (plans == null || !plans.isEmpty() && this.locatorHeld(wanted)) break;
			for (var plan : plans) {
				if (!engaged.add(plan.id())) continue;
				Landmass landmass;
				synchronized (this.locateLock) {
					if (this.closed) return true;
					this.reapRetiredIds();
					landmass = this.knownLandmass(plan.id());
					if (landmass == null) {
						landmass = new Landmass(plan);
						this.byId.put(plan.id(), new KnownLandmass(landmass, this.retiredIds));
						this.landmasses.add(landmass);
					}
				}
				this.engage(landmass, wanted.priority(), wanted.reason());
			}
		}
		return true;
	}

	private @Nullable List<LandmassSource.Plan> hintPlans(LandmassSource.CoarseHints hints, StartAhead.Site site, Wanted wanted) {
		if (wanted.priority() == LandmassPriority.IDLE) {
			var scan = new IdleScan();
			if (!LandmassScheduler.admitIdleLookup(scan)) return null;
			try (var observation = HydrologyWorkers.observeCpu(this::chargeIdleCpu)) {
				return hints.locate(site.x(), site.z(), scan::discarded, scan::beforeTerrainSample);
			} finally {
				scan.charge();
				this.scheduler.endIdleLookup(scan);
			}
		}
		try {
			return hints.locate(site.x(), site.z(), this.stop::begun, null);
		} catch (LandmassUnavailableException refused) {
			if (this.locatorHeld(wanted) || !this.admitAgain(refused)) throw refused;
			if (this.locatorHeld(wanted)) return null;
			return this.source.retry(refused, () -> hints.locate(site.x(), site.z(), this.stop::begun, null));
		}
	}

	private void engageNeighbours(Wanted wanted) {
		int limit = this.exploration.settings().get().idleNeighbourCount();
		if (limit == 0) return;
		var center = this.discover(wanted.fromX() >> this.cellShift, wanted.fromZ() >> this.cellShift, wanted);
		if (center == null || this.locatorHeld(wanted)) return;
		var candidates = new LinkedHashMap<String, Landmass>();
		for (Landmass plan : center.plans) {
			if (plan.plan.identity() != null) candidates.put(plan.id(), plan);
		}
		Landmass primary = candidates.values().stream().min(Comparator.comparingDouble((Landmass plan) ->
			Math.hypot((double) plan.plan.startBlockX() - wanted.fromX(), (double) plan.plan.startBlockZ() - wanted.fromZ()))
			.thenComparing(Landmass::id)).orElse(null);
		if (primary == null) return;
		// Eight local probes add candidates around the ring without repeating the editor's continent survey.
		for (int z = -1; z <= 1; z++) {
			for (int x = -1; x <= 1; x++) {
				if (x == 0 && z == 0) continue;
				if (this.locatorHeld(wanted)) return;
				int px = blockCell((long) wanted.fromX() + (long) x * wanted.radius());
				int pz = blockCell((long) wanted.fromZ() + (long) z * wanted.radius());
				var found = this.discover(px, pz, wanted);
				if (found == null || this.locatorHeld(wanted)) return;
				for (Landmass plan : found.plans) {
					if (plan.plan.identity() != null) candidates.putIfAbsent(plan.id(), plan);
				}
			}
		}
		var descriptors = candidates.values().stream().map(plan -> plan.plan.identity()).toList();
		var ranked = new FluvialIslandSelector().select(primary.plan.identity(), descriptors, limit + 1, () -> this.locatorHeld(wanted));
		for (int index = 1; index < ranked.size(); index++) {
			if (this.locatorHeld(wanted)) return;
			var neighbour = candidates.get(ranked.get(index).domain().id().value());
			this.engage(neighbour, LandmassPriority.IDLE, wanted.reason());
		}
	}

	private void engageDiscovered(Wanted wanted) {
		var engaged = new HashSet<Landmass>();
		if (wanted.radius() < 0) {
			for (int cz = wanted.minGridZ(); cz <= wanted.maxGridZ(); cz++) {
				for (int cx = wanted.minGridX(); cx <= wanted.maxGridX(); cx++) {
					if (this.locatorHeld(wanted)) return;
					DiscoveredCell found = this.discover(cx, cz, wanted);
					if (found == null || this.locatorHeld(wanted)) return;
					if (DISCOVERY_REQUEST.equals(wanted.reason())) continue;
					BitSet selected = rectanglePlans(found, cx, cz, wanted.minBlockX(), wanted.minBlockZ(), wanted.maxBlockX(), wanted.maxBlockZ());
					for (int i = 0; i < found.plans.length; i++) {
						if ((selected == null || selected.get(i)) && engaged.add(found.plans[i])) {
							if (this.engage(found.plans[i], wanted.priority(), wanted.reason()) && SEARCH_REQUEST.equals(wanted.reason())) return;
						}
					}
				}
			}
			return;
		}

		// Merge nearest-first rows lazily: the request retains a row frontier, never an area-sized array of 16-block cells.
		int x0 = blockCell((long) Math.min(wanted.fromX(), wanted.toX()) - wanted.radius());
		int z0 = blockCell((long) Math.min(wanted.fromZ(), wanted.toZ()) - wanted.radius());
		int x1 = blockCell((long) Math.max(wanted.fromX(), wanted.toX()) + wanted.radius());
		int z1 = blockCell((long) Math.max(wanted.fromZ(), wanted.toZ()) + wanted.radius());
		PriorityQueue<NearbyRow> near = new PriorityQueue<>(Comparator.comparingDouble((NearbyRow row) -> row.distance)
			.thenComparingInt(row -> row.z).thenComparingInt(row -> row.x));
		int lowerZ = Math.clamp(wanted.fromZ() >> this.cellShift, z0, z1), upperZ = lowerZ + 1;
		var testedRegular = new HashSet<Landmass>();
		while (lowerZ >= z0 || upperZ <= z1 || !near.isEmpty()) {
			if (this.locatorHeld(wanted)) return;
			double lower = lowerZ >= z0 ? rowDistance(wanted, x0, x1, lowerZ) : Double.POSITIVE_INFINITY;
			double upper = upperZ <= z1 ? rowDistance(wanted, x0, x1, upperZ) : Double.POSITIVE_INFINITY;
			if ((lowerZ >= z0 || upperZ <= z1) && (near.isEmpty() || Math.min(lower, upper) <= near.peek().distance)) {
				NearbyRow row = new NearbyRow(wanted, x0, x1, lower <= upper ? lowerZ-- : upperZ++);
				if (row.advance()) near.add(row);
				continue;
			}
			NearbyRow row = near.remove();
			int cx = row.x, cz = row.z, x = cx << this.cellShift, z = cz << this.cellShift;
			if (row.advance()) near.add(row);
			if (!wantedTouches(wanted, x, z, x + this.cellSize - 1, z + this.cellSize - 1)) continue;
			DiscoveredCell found = this.discover(cx, cz, wanted);
			if (found == null || this.locatorHeld(wanted)) return;
			boolean regular = found.overrides == null && found.exact == null;
			if (found.exact != null) {
				for (int run = 0; run < found.exact.starts.length; run++) {
					int slot = this.requestedSlot(found, run);
					if (slot == UNOWNED || slot == REGULAR && regular) continue;
					int from = found.exact.starts[run];
					int through = (run + 1 < found.exact.starts.length ? found.exact.starts[run + 1] : this.cellSize * this.cellSize) - 1;
					if (!wantedTouchesRun(wanted, x, z, this.cellSize, from, through)) continue;
					if (found.exact.regularSeaSuppression[run]) {
						for (Landmass plan : found.plans) {
							if (coarseSuppressionCandidate(plan) && engaged.add(plan)) this.engage(plan, wanted.priority(), wanted.reason());
						}
					}
					if (slot == REGULAR) regular = true;
					else if (engaged.add(found.plans[slot])) this.engage(found.plans[slot], wanted.priority(), wanted.reason());
				}
			} else if (found.overrides != null) {
				for (int j = 0; j < OVERRIDE_SIDE; j++) {
					for (int i = 0; i < OVERRIDE_SIDE; i++) {
						int slot = found.overrides[j * OVERRIDE_SIDE + i];
						if (slot == UNOWNED || slot == REGULAR && regular) continue;
						int bx = i * OVERRIDE_SPACING, bz = j * OVERRIDE_SPACING, half = OVERRIDE_SPACING / 2;
						if (!wantedTouches(wanted, x + Math.max(0, bx - half), z + Math.max(0, bz - half),
							x + Math.min(255, bx + half - 1), z + Math.min(255, bz + half - 1))) continue;
						if (slot == REGULAR) regular = true;
						else if (engaged.add(found.plans[slot])) this.engage(found.plans[slot], wanted.priority(), wanted.reason());
					}
				}
			}
			if (regular) {
				for (Landmass landmass : found.plans) {
					if (!engaged.contains(landmass) && testedRegular.add(landmass) && hasSiteWithin(landmass.coarseLand(), wanted)) {
						engaged.add(landmass);
						this.engage(landmass, wanted.priority(), wanted.reason());
					}
				}
			}
		}
	}

	/** Creates a scan for the manual request worker. Each advance processes at most the given number of cells. */
	public ManualScan manualScan(HydrologyControlRequest.RequestKey key) {
		if (key.radius() > HydrologyLimits.MAX_RADIUS) throw new IllegalArgumentException("Pregeneration radius is too large");
		return new ManualScan(key);
	}

	/** Offers an already located target to the normal shared flight, from the manual request worker. */
	public void offerManual(Landmass landmass, HydrologyControlRequest.RequestKey key) {
		this.manualModes.offered(key, landmass);
		this.offerManual(landmass);
	}

	public void installManualRequests(PregenerationRequests requests) {
		this.manualModes.replace(requests);
	}

	boolean intersectsManual(HydrologyControlRequest.RequestKey key, Landmass landmass) {
		if (!this.cellDiscovery) return false;
		var scan = this.manualScan(key);
		return ManualRequestModes.intersects(key, landmass, this.cellShift, scan::touches);
	}

	public void offerManual(Landmass landmass) {
		if (!this.closed && !this.scheduler.paused()) {
			this.engage(landmass, LandmassPriority.PREGENERATION, null, Demand.MANUAL);
		}
	}

	@Deprecated
	public void cancelManual(Landmass landmass) {
		this.withdrawManual(landmass);
	}

	/** Withdraw manual demand and report only a computation that continues. */
	public boolean withdrawManual(Landmass landmass) {
		return landmass.state.get() instanceof Flight flight && flight.cancelManual(this.scheduler);
	}

	public final class ManualScan {
		private final HydrologyControlRequest.RequestKey key;
		private final int minX, minZ, maxX, maxZ, firstCellX, lastCellX, lastCellZ;
		private final long radiusSquared;
		private final Map<Landmass, Long> distances = new HashMap<>();
		private final @Nullable CanonicalLandmassSource canonical;
		private int cellX, cellZ;
		private @Nullable List<Landmass> targets;

		private ManualScan(HydrologyControlRequest.RequestKey key) {
			this.key = key;
			int radius = key.radius();
			this.minX = Math.max(-HydrologyLimits.WORLD_LIMIT, key.x() - radius);
			this.minZ = Math.max(-HydrologyLimits.WORLD_LIMIT, key.z() - radius);
			this.maxX = Math.min(HydrologyLimits.WORLD_LIMIT, key.x() + radius);
			this.maxZ = Math.min(HydrologyLimits.WORLD_LIMIT, key.z() + radius);
			this.firstCellX = this.minX >> cellShift;
			this.lastCellX = this.maxX >> cellShift;
			this.lastCellZ = this.maxZ >> cellShift;
			this.cellX = this.firstCellX;
			this.cellZ = this.minZ >> cellShift;
			this.radiusSquared = (long) radius * radius;
			this.canonical = source instanceof CanonicalLandmassSource current ? current : null;
		}

		/** Pause or cancellation leaves the next cell untouched. A failed discovery also leaves that cell eligible to retry. */
		public boolean advance(int maxCells, BooleanSupplier mayContinue) {
			if (maxCells < 0) throw new IllegalArgumentException("Negative pregeneration slice size");
			for (int visited = 0; visited < maxCells && this.cellZ <= this.lastCellZ; visited++) {
				if (closed || scheduler.paused() || !mayContinue.getAsBoolean()) return false;
				this.scanCell(this.cellX, this.cellZ);
				if (this.cellX == this.lastCellX) {
					this.cellX = this.firstCellX;
					this.cellZ++;
				} else {
					this.cellX++;
				}
			}
			if (this.cellZ <= this.lastCellZ) return false;
			if (this.targets == null) {
				this.targets = this.distances.entrySet().stream()
					.sorted(Map.Entry.<Landmass, Long>comparingByValue().thenComparing(entry -> entry.getKey().id()))
					.limit(this.key.radius() == 0 ? 1L : this.distances.size())
					.map(Map.Entry::getKey).toList();
				this.distances.clear();
				manualModes.resolved(this.key, this.targets);
			}
			return true;
		}

		public List<Landmass> targets() {
			if (this.targets == null) throw new IllegalStateException("Pregeneration scan is still in progress");
			return this.targets;
		}

		private DiscoveredCell discoverManual(int cx, int cz) {
			try {
				return discoverOnce(cx, cz, false);
			} catch (LandmassUnavailableException refused) {
				// Never park the manual control worker waiting on a peer flood.
				if (source.waitsForOtherFloods(refused) || !admitAgain(refused)) throw refused;
				return source.retry(refused, () -> discoverOnce(cx, cz, false));
			}
		}

		private boolean touches(int cx, int cz, Landmass landmass) {
			this.distances.clear();
			this.scanCell(cx, cz);
			return this.distances.containsKey(landmass);
		}

		private void scanCell(int cx, int cz) {
			int x = cx << cellShift, z = cz << cellShift;
			int left = Math.max(x, this.minX), right = Math.min(x + cellSize - 1, this.maxX);
			int top = Math.max(z, this.minZ), bottom = Math.min(z + cellSize - 1, this.maxZ);
			if (this.distanceToBoxSquared(left, top, right, bottom) > this.radiusSquared) return;
			if (!cellDiscovery) {
				if (x >= left && z >= top && this.distanceSquared(x, z) <= this.radiusSquared && bitmap.land(cx, cz)) {
					this.collectRegular(landmassesAtOnce(cx, cz), null, x, z, x, z);
				}
				return;
			}
			if (this.key.radius() == 0 && this.canonical != null && !this.canonical.screenLand(left, top)) return;
			DiscoveredCell found = discoverManual(cx, cz);
			boolean regular = false;
			if (found.exact != null) {
				ExactSlots exact = found.exact;
				boolean full = manualModes.full(this.key);
				for (int blockZ = top; blockZ <= bottom; blockZ++) {
					int row = (blockZ - z) * cellSize;
					int through = row + right - x;
					for (int from = row + left - x, run = exact.runAt(from); from <= through; run++) {
						int next = run + 1 < exact.starts.length ? Math.min(exact.starts[run + 1], through + 1) : through + 1;
						int slot = full ? exact.owners[run] : requestedSlot(found, run);
						if (slot == REGULAR) regular = true;
						else if (slot >= 0 && !exact.regularSeaSuppression[run]) {
							this.collectRun(found.plans[slot], x + from - row, x + next - 1 - row, blockZ);
						}
						from = next;
					}
				}
			} else if (found.overrides != null) {
				for (int j = overrideCoordinate(top); j <= overrideCoordinate(bottom); j++) {
					for (int i = overrideCoordinate(left); i <= overrideCoordinate(right); i++) {
						int slot = found.overrides[j * OVERRIDE_SIDE + i];
						if (slot == REGULAR) regular = true;
						else if (slot >= 0) {
							int half = OVERRIDE_SPACING / 2;
							int bx = x + i * OVERRIDE_SPACING, bz = z + j * OVERRIDE_SPACING;
							this.include(found.plans[slot], this.distanceToBoxSquared(Math.max(left, bx - half), Math.max(top, bz - half),
								Math.min(right, bx + half - 1), Math.min(bottom, bz + half - 1)));
						}
					}
				}
			} else {
				regular = true;
			}
			if (regular) this.collectRegular(found.plans, found, left, top, right, bottom);
		}

		private void collectRegular(Landmass[] plans, @Nullable DiscoveredCell found, int left, int top, int right, int bottom) {
			for (Landmass plan : plans) {
				CoarseMask mask = plan.coarseLand();
				int spacing = mask.spacing();
				for (int gz = Math.ceilDiv(top, spacing); gz <= Math.floorDiv(bottom, spacing); gz++) {
					for (int gx = Math.ceilDiv(left, spacing); gx <= Math.floorDiv(right, spacing); gx++) {
						int x = gx * spacing, z = gz * spacing;
						if (mask.contains(gx, gz) && (found == null || overrideAt(found.overrides, found.exact, x, z) == REGULAR)) {
							this.include(plan, this.distanceSquared(x, z));
						}
					}
				}
			}
		}

		private void collectRun(Landmass owner, int left, int right, int z) {
			int nearest = Math.clamp(this.key.x(), left, right);
			long nearestDistance = this.distanceSquared(nearest, z);
			if (nearestDistance > this.radiusSquared || nearestDistance >= this.distances.getOrDefault(owner, Long.MAX_VALUE)) return;
			if (this.canonical == null || this.key.radius() == 0 || this.canonical.screenLand(nearest, z)) {
				this.include(owner, nearestDistance);
				return;
			}
			// Fine-only SEA can carry the same owner ID and suppression flag as LAND. Confirm the chosen block's terrain.
			long best = this.distances.getOrDefault(owner, this.radiusSquared + 1L);
			for (int x = left; x <= right; x++) {
				long distance = this.distanceSquared(x, z);
				if (x != nearest && distance < best && this.canonical.screenLand(x, z)) best = distance;
			}
			this.include(owner, best);
		}

		private void include(Landmass landmass, long distance) {
			if (distance <= this.radiusSquared) this.distances.merge(landmass, distance, Math::min);
		}

		private long distanceSquared(int x, int z) {
			long dx = (long) x - this.key.x(), dz = (long) z - this.key.z();
			return dx * dx + dz * dz;
		}

		private long distanceToBoxSquared(int left, int top, int right, int bottom) {
			return this.distanceSquared(Math.clamp(this.key.x(), left, right), Math.clamp(this.key.z(), top, bottom));
		}
	}

	private static boolean wantedTouchesRun(Wanted wanted, int x, int z, int size, int from, int through) {
		for (int row = from / size, last = through / size; row <= last; row++) {
			int left = row == from / size ? from % size : 0;
			int right = row == last ? through % size : size - 1;
			if (wantedTouches(wanted, x + left, z + row, x + right, z + row)) return true;
		}
		return false;
	}

	private int blockCell(long block) {
		return Math.clamp(block, Integer.MIN_VALUE, Integer.MAX_VALUE) >> this.cellShift;
	}

	private double rowDistance(Wanted wanted, int minX, int maxX, int z) {
		return pointToBox(wanted.fromX(), wanted.fromZ(), minX << this.cellShift, z << this.cellShift,
			(maxX << this.cellShift) + this.cellSize - 1, (z << this.cellShift) + this.cellSize - 1);
	}

	private final class NearbyRow {
		private final Wanted wanted;
		private final int minX, maxX, z;
		private int left, right, x;
		private double distance;

		NearbyRow(Wanted wanted, int minX, int maxX, int z) {
			this.wanted = wanted;
			this.minX = minX;
			this.maxX = maxX;
			this.z = z;
			this.left = Math.clamp(wanted.fromX() >> cellShift, minX, maxX);
			this.right = this.left + 1;
		}

		boolean advance() {
			if (this.left < this.minX && this.right > this.maxX) return false;
			double west = this.left >= this.minX ? rowDistance(this.wanted, this.left, this.left, this.z) : Double.POSITIVE_INFINITY;
			double east = this.right <= this.maxX ? rowDistance(this.wanted, this.right, this.right, this.z) : Double.POSITIVE_INFINITY;
			this.x = west <= east ? this.left-- : this.right++;
			this.distance = Math.min(west, east);
			return true;
		}
	}

	private static boolean hasSiteWithin(CoarseMask mask, Wanted wanted) {
		for (int i = 0; i < mask.size(); i++) {
			long node = mask.node(i);
			long x = (long) CoarseMask.unpackX(node) * mask.spacing(), z = (long) CoarseMask.unpackZ(node) * mask.spacing();
			if (distanceToSegment(x, z, wanted.fromX(), wanted.fromZ(), wanted.toX(), wanted.toZ()) <= wanted.radius()) return true;
		}
		return false;
	}

	private static boolean wantedTouches(Wanted wanted, int minX, int minZ, int maxX, int maxZ) {
		double x = wanted.fromX(), z = wanted.fromZ(), toX = wanted.toX(), toZ = wanted.toZ();
		int radius = wanted.radius();
		return segmentCrossesBox(x, z, toX, toZ, minX, minZ, maxX, maxZ)
			|| pointToBox(x, z, minX, minZ, maxX, maxZ) <= radius || pointToBox(toX, toZ, minX, minZ, maxX, maxZ) <= radius
			|| distanceToSegment(minX, minZ, x, z, toX, toZ) <= radius || distanceToSegment(minX, maxZ, x, z, toX, toZ) <= radius
			|| distanceToSegment(maxX, minZ, x, z, toX, toZ) <= radius || distanceToSegment(maxX, maxZ, x, z, toX, toZ) <= radius;
	}

	private static double pointToBox(double x, double z, int minX, int minZ, int maxX, int maxZ) {
		return Math.hypot(x - Math.clamp(x, minX, maxX), z - Math.clamp(z, minZ, maxZ));
	}

	private static boolean segmentCrossesBox(double x, double z, double toX, double toZ, int minX, int minZ, int maxX, int maxZ) {
		// Intersect [0,1] with the segment parameters inside each coordinate slab.
		double low = 0.0, high = 1.0;
		if (x == toX) {
			if (x < minX || x > maxX) return false;
		} else {
			double a = (minX - x) / (toX - x), b = (maxX - x) / (toX - x);
			low = Math.max(low, Math.min(a, b));
			high = Math.min(high, Math.max(a, b));
		}
		if (z == toZ) {
			if (z < minZ || z > maxZ) return false;
		} else {
			double a = (minZ - z) / (toZ - z), b = (maxZ - z) / (toZ - z);
			low = Math.max(low, Math.min(a, b));
			high = Math.min(high, Math.max(a, b));
		}
		return low <= high;
	}

	static double distanceToSegment(double x, double z, double fromX, double fromZ, double toX, double toZ) {
		double dx = toX - fromX, dz = toZ - fromZ;
		double length = dx * dx + dz * dz;
		double along = length == 0.0 ? 0.0 : Math.clamp(((x - fromX) * dx + (z - fromZ) * dz) / length, 0.0, 1.0);
		return Math.hypot(x - (fromX + along * dx), z - (fromZ + along * dz));
	}

	private boolean engage(Landmass landmass, LandmassPriority priority, @Nullable String reason) {
		try {
			if (KEPT_REQUEST.equals(reason) && !this.keeper.keeps(landmass.plan)) return false;
		} catch (IOException unreadable) {
			throw new UncheckedIOException("cannot look for the kept landmass " + landmass.id(), unreadable);
		}
		return this.engage(landmass, priority, reason, Demand.PREFETCH) != null;
	}

	private @Nullable Flight engage(Landmass landmass, LandmassPriority priority, @Nullable String reason, Demand demand) {
		for (;;) {
			Object state = landmass.state.get();
			if (state instanceof Ready || state instanceof Rivers) return null;
			if (state instanceof Flight flight) {
				if (SEARCH_REQUEST.equals(reason)) return null;
				flight.want(priority, this.scheduler, demand);
				return flight;
			}
			Flight flight = this.flightAfter(state, landmass, priority, reason, demand);
			if (flight == null) return null;
			if (landmass.state.compareAndSet(state, flight)) {
				this.begin(landmass, flight);
				return flight;
			}
		}
	}

	/** The flight that follows an open state of a landmass; null while background work has to leave the landmass alone. */
	private @Nullable Flight flightAfter(@Nullable Object state, Landmass landmass, LandmassPriority priority, @Nullable String reason, Demand demand) {
		return state instanceof Failed failed && demand == Demand.PREFETCH ? this.nextFlight(landmass, failed, priority, reason)
			: this.newFlight(landmass, priority, reason, demand);
	}

	private Flight newFlight(Landmass landmass, LandmassPriority priority, @Nullable String reason, Demand demand) {
		return new Flight(priority, reason, demand, flight -> new FlightMemory(landmass.id(), this.reservations,
			() -> this.memoryWaiter(flight), this.stop::begun));
	}

	/** Who waits for the memory of this flight now. While hydrology is paused or the server stops, a request by hand is background work. */
	private MemoryWaiter memoryWaiter(Flight flight) {
		var waiter = this.memoryWaiter(flight.needsDecision(false), flight.arrivalWaits());
		return waiter == MemoryWaiter.NOBODY && flight.requested() && !this.stop.begun() && !this.scheduler.paused() ? MemoryWaiter.REQUEST : waiter;
	}

	/** Who waits for memory now, when a chunk ({@code blocking}), or a travel or an arrival, waits for its answer. */
	private MemoryWaiter memoryWaiter(boolean blocking, boolean arrival) {
		if (this.closed || this.stop.waitsOver()) return MemoryWaiter.STOPPED;
		if (this.stop.begun()) return blocking ? MemoryWaiter.STOPPING : MemoryWaiter.NOBODY;
		if (!blocking && !arrival) return MemoryWaiter.NOBODY;
		return this.reservations.serverStands() ? MemoryWaiter.SERVER : arrival ? MemoryWaiter.ARRIVAL : MemoryWaiter.CHUNK;
	}

	// The first step of a flight, on the thread that created it: ask the keeper, and queue the computation only when the keeper
	// has nothing. So a landmass that is already kept never waits behind a computation.
	private void begin(Landmass landmass, Flight flight) {
		if (this.residentLandmassLimit < Integer.MAX_VALUE) {
			synchronized (this.locateLock) {
				this.landmasses.addIfAbsent(landmass);
			}
		}
		LandmassSource.Plan plan = landmass.plan;
		try {
			LandmassKeeper.Recall recall = this.keeper.recallForComputation(plan);
			LandmassKeeper.Kept kept = recall.kept();
			if ((kept == null || kept.orphaned()) && plan.refusal() != null) {
				if (this.closed) throw new CancellationException("The REALISTIC overlay is closing");
				kept = this.keeper.refuse(plan, this.nodeBudget(plan, this.exploration.settings().get()), plan.refusal());
			}
			if (kept != null && !kept.orphaned()) {
				Object state = this.publishedState(landmass, kept);
				this.stats.flightEnds(new LazyOverlayStats.Flight(landmass.start(), 0L, System.nanoTime() - flight.created, result(kept)), false);
				this.publish(landmass, flight, state);
				return;
			}
			flight.standardRepair = recall.standardRepair();
			this.queue(landmass, flight);
		} catch (LandmassUnavailableException failure) {
			// The read of a kept landmass had no memory. The job of a flight a player waits for reads again, and can wait for room.
			if (failure.memoryRefusal() && !this.closed && flight.memory.mayFitLater(failure)) {
				if (flight.needsDecision(true)) {
					this.queue(landmass, flight);
					return;
				}
				flight.deferredFailure = ComputationProfile.STANDARD;
			}
			this.fail(landmass, flight, failure);
		} catch (LandmassKeeper.Conflict conflict) {
			if (LandmassStore.isMemoryFailure(conflict)) this.fail(landmass, flight, conflict);
			else this.publish(landmass, flight, this.publishedState(landmass, conflicting(plan, conflict)));
		} catch (Throwable failure) {
			this.fail(landmass, flight, failure);
		}
	}

	private void queue(Landmass landmass, Flight flight) {
		long forecast = 0;
		var priority = flight.wanted;
		if (!flight.manual && (priority == LandmassPriority.IDLE || priority == LandmassPriority.START_AHEAD)
				&& this.source instanceof CanonicalLandmassSource source) {
			var settings = this.exploration.settings().get();
			boolean fast = !flight.standardRepair && (requestedFast(landmass, settings) || this.standardRefusals.containsKey(landmass.id()));
			int workers = priority == LandmassPriority.IDLE ? this.exploration.idleWorkersNow()
				: AheadBudget.workers(AheadBudget.PROCESSORS, this.exploration.busyWorkersNow());
			forecast = source.aheadBytes(landmass.plan, nodeBudget(landmass.plan, settings), fast, workers);
		}
		flight.queue(this.scheduler, landmass.coarseLand(), forecast, this.source.supportsInPlaceSuspension(), flight.arrivalLookup && smallArrival(landmass),
			run -> this.compute(landmass, flight, run), failure -> this.fail(landmass, flight, failure));
	}

	// On a computation thread. A run that is told to stop ends with a CancellationException, which the scheduler understands. One that
	// was refused for a shortage of the moment is parked if a player waits, and the body runs again; otherwise the flight fails for now.
	// A landmass that was stored and could not be opened is from then on like any stored one: the body, or whoever asks next, reads it.
	private void compute(Landmass landmass, Flight flight, LandmassScheduler.Run run) throws Exception {
		long begun = System.nanoTime();
		this.stats.flightBegins();
		String result = "UNAVAILABLE";
		boolean stored = false;
		Object state;
		Attempt earlier = flight.attempt;
		flight.committing = false;
		flight.outOfReach = false;
		flight.deferredFailure = null;
		try (var computation = this.reservations.compute()) {
			if (this.closed) throw new CancellationException("The REALISTIC overlay is closing");
			LandmassKeeper.Kept kept = this.computeOrRecall(landmass, flight, run);
			if (flight.attempt != earlier) landmass.computeNanos = System.nanoTime() - begun;
			state = this.publishedState(landmass, kept);
			result = result(kept);
		} catch (CancellationException stopped) {
			result = "STOPPED";
			throw stopped;
		} catch (LandmassUnavailableException failure) {
			stored = failure.landmassStored();
			if (stored) {
				landmass.computeNanos = System.nanoTime() - begun;
				flight.computation = null;
				flight.outOfReach = false;
			}
			boolean waits = failure.memoryRefusal() && (stored || !flight.committing) && flight.memory.waiter().waits();
			if (waits && flight.memory.mayFitLater(failure)) {
				result = "WAITING_FOR_MEMORY";
				throw flight.memory.park(failure);
			}
			if (stored) {
				// Whoever waits asks again. That read needs no room beforehand, so it also ends where this one never fits.
				flight.deferredFailure = ComputationProfile.STANDARD;
				if (!waits) LOGGER.info("REALISTIC landmass {} is opened when it is asked for again: {}", landmass.id(), failure.getMessage());
			}
			result = "UNAVAILABLE " + failure;
			throw failure;
		} catch (Throwable failure) {
			result = "UNAVAILABLE " + failure;
			throw failure;
		} finally {
			LandmassLog.end(stored ? "STORED" : result);
			this.stats.flightEnds(new LazyOverlayStats.Flight(landmass.start(), begun - flight.created, System.nanoTime() - begun, result), true);
		}
		this.publish(landmass, flight, state);
	}

	private LandmassKeeper.Kept computeOrRecall(Landmass landmass, Flight flight, LandmassScheduler.Run run) throws IOException {
		LandmassSource.Plan plan = landmass.plan;
		run.checkpoint(true);
		LandmassKeeper.Recall recall = this.keeper.recallForComputation(plan);
		LandmassKeeper.Kept existing = recall.kept();
		if (existing != null && !existing.orphaned()) return existing;

		ComputationSettings settings = flight.computation;
		if (settings == null) {
			// A writer may have committed, recovered or repaired the domain while this flight was queued.
			LandmassWorldSettings current = this.exploration.settings().get();
			boolean legacyOrphan = existing != null;
			FastMode mode = this.manualModes.mode(landmass, this, true);
			boolean configuredFast = this.requestedFast(mode, current);
			boolean fast = !legacyOrphan && !flight.standardRepair && !recall.standardRepair() && configuredFast;
			settings = new ComputationSettings(this.nodeBudget(plan, current), fast ? ComputationProfile.FAST : ComputationProfile.STANDARD,
				legacyOrphan, configuredFast, mode != FastMode.PRESET);
			flight.computation = settings;
		}
		LandmassKeeper.Conflict conflict = null;
		// Pre-transaction orphans were written with STANDARD, using the current budget or another named quality.
		for (int budget : settings.replayLegacyOrphan() ? budgets(settings.nodeBudget()) : new int[] { settings.nodeBudget() }) {
			Attempt attempt = new Attempt(this.attempts.merge(plan.id(), 1, Integer::sum), budget, this.scheduler.wallNanos());
			flight.attempt = attempt;
			try {
				// An arrival can leave an already running solve to IDLE. Charge only while it actually runs as IDLE.
				boolean metered = flight.mayRunIdle();
				HydrologyWorkers.CpuClock clock = metered ? new HydrologyWorkers.CpuClock() : null;
				Runnable charge = metered ? () -> this.chargeIdle(flight, clock.takeNanos()) : null;
				var work = new Work(attempt, settings.profile(), run, charge, clock, Thread.currentThread(), flight);
				boolean replay = settings.replayLegacyOrphan() || flight.standardRepair || recall.standardRepair();
				try (var measurement = metered ? HydrologyWorkers.observeCpu(cpu -> this.chargeIdle(flight, cpu)) : null;
						var solved = this.solve(plan, flight, work, replay)) {
					var outcome = solved.outcome();
					if (charge != null) charge.run();
					if (this.closed) throw new CancellationException("The REALISTIC overlay is closing");
					takeBackShortage(flight);
					int commitWorkers = run.beginCommit();
					flight.committing = true;
					if (clock != null) clock.takeNanos();
					attempt.progress = attempt.progress.committing(run.activeNanos());
					LandmassKeeper.Kept kept;
					if (outcome instanceof LandmassSource.Computed computed) {
						var room = solved.readback();
						kept = this.keeper.keep(plan, budget, computed, commitWorkers, room == null ? LandmassKeeper.OpeningRoom.UNLIMITED : room::atLeast);
						if (!kept.recalled()) landmass.timing = computed.timing();
					} else {
						kept = this.keeper.refuse(plan, budget, (LandmassSource.Refused) outcome);
					}
					if (charge != null) charge.run();
					return kept;
				}
			} catch (LandmassKeeper.Conflict refused) {
				StoredLandmassKeeper.checkMemoryFailure(refused);
				conflict = refused;
			} finally {
				attempt.finish(this.scheduler.wallNanos());
			}
		}
		return conflicting(plan, Objects.requireNonNull(conflict));
	}

	private record Submission(LandmassSource.Outcome outcome, LandmassPreparation.@Nullable Readback readback) implements AutoCloseable {
		@Override public void close() {
			if (this.readback != null) this.readback.close();
		}
	}

	// Admission belongs to the solve-time decision. A failure from the keeper itself is
	// outside that decision and cannot turn an already completed island into a FAST retry.
	private Submission computeOutcome(LandmassSource.Plan plan, Work work) {
		LandmassLog.begin(plan, work.profile().isFast(), work.attempt.number, work.attempt.startedNanos, this.scheduler::wallNanos, this.keeper);
		LandmassSource.Outcome outcome = null;
		try (var grant = new CommitGrant()) {
			outcome = this.source instanceof CanonicalLandmassSource source && this.keeper.canRecallEvicted()
				? source.compute(plan, work, grant)
				: Objects.requireNonNull(this.source.compute(plan, work), "outcome");
			LandmassPreparation.Readback readback = null;
			if (outcome instanceof LandmassSource.Computed computed) {
				if (this.keeper instanceof StoredLandmassKeeper stored) {
					readback = stored.reserveReadback(this.reservations, plan.id(), computed, this::release, work, grant);
				} else if (this.keeper.canRecallEvicted() && this.source instanceof CanonicalLandmassSource canonical) {
					// The world's logging keeper delegates to the attached store.
					readback = canonical.reserveReadback(plan.id(), computed, this::release, work, grant);
				}
			}
			return new Submission(outcome, readback);
		} catch (RuntimeException failure) {
			if (failure instanceof CancellationException) throw failure;
			if (outcome == null && LandmassStore.isMemoryFailure(failure)) this.release();
			if (failure instanceof LandmassUnavailableException unavailable && unavailable.memoryRefusal()) throw failure;
			for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
				if (cause instanceof HeapReservations.Shortage shortage) {
					throw CanonicalLandmassSource.memoryFailure(shortage.landmassFailure(work.nodeBudget()));
				}
			}
			StoredLandmassKeeper.checkMemoryFailure(failure);
			throw failure;
		}
	}

	/** A stopping server starts over instead of keeping what only a shortage of memory has decided: the step down to QUICK, or RTF's rivers. */
	private static void takeBackShortage(Flight flight) {
		var shortage = flight.memory.takeBack();
		if (shortage == null) return;
		flight.steppedDown = null;
		flight.outOfReach = false;
		throw shortage;
	}

	// Keep repair and orphan replay on their original profile. Only a fresh solve can change the island's rivers.
	private Submission solve(LandmassSource.Plan plan, Flight flight, Work work, boolean replay) {
		if (replay) return this.computeOutcome(plan, work);
		takeBackShortage(flight);
		var remembered = this.standardRefusals.get(plan.id());
		if (remembered == null && flight.steppedDown != null) {
			if (flight.mayStepDown(flight.steppedDownFor)) remembered = flight.steppedDown;
			// The full mode gets a new try. An arrival that comes back may only step down for what that one shows.
			else flight.steppedDown = null;
		}
		if (remembered != null) work = work.fast(remembered);
		for (;;) {
			HydrologySnapshot.Reason reason;
			LandmassUnavailableException transientFailure = null;
			Ground shortage = null;
			try {
				var settled = flight.memory.finalRefusal(work.profile());
				if (settled != null) throw settled;
				var submission = this.computeOutcome(plan, work);
				if (work.profile().isFast() || !(submission.outcome() instanceof LandmassSource.Refused refused)) return submission;
				// The canonical source only returns typed refusals after checking reproducibility.
				if (refused.solverFailure() == null) return submission;
				reason = switch (refused.solverFailure()) {
					case ADAPTIVE_SUPPORT_UNCERTIFIED -> HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED;
					case FULL_MODE_TOO_LARGE -> HydrologySnapshot.Reason.FULL_MODE_TOO_LARGE;
					case TOO_LARGE_FOR_BUDGET -> HydrologySnapshot.Reason.OVER_NODE_BUDGET;
					case ISLAND_NOT_ENCLOSED, OCEAN_GUARD_BAND_UNPROVED -> HydrologySnapshot.Reason.OPEN_DOMAIN;
					default -> HydrologySnapshot.Reason.QUICK_HYDROLOGY;
				};
				this.standardRefusals.put(plan.id(), reason);
			} catch (LandmassUnavailableException failure) {
				if (!failure.memoryRefusal() && !failure.arcStorageFailure()) throw failure;
				// The mode and the rivers of a landmass are kept for good, so only a final shortage may change them. Any other is one
				// of the moment and leaves the landmass open.
				if (failure.memoryRefusal()) {
					shortage = flight.memory.judge(work.profile(), failure);
					flight.outOfReach = shortage != null && shortage.certain();
					if (shortage == null) {
						flight.deferredFailure = work.profile();
						throw failure;
					}
				}
				// A confirmed arrival also needs a durable answer when QUICK cannot fit.
				if (work.profile().isFast() && flight.needsDecision(failure.memoryRefusal())) {
					var emergency = new LandmassSource.Refused(failure.memoryRefusal() ? "NOT_ENOUGH_MEMORY" : "IO_ERROR", failure.getMessage());
					return new Submission(emergency, null);
				}
				if (work.profile().isFast() || !flight.mayStepDown(shortage)) {
					flight.deferredFailure = work.profile();
					throw failure;
				}
				transientFailure = failure;
				reason = failure.memoryRefusal() ? HydrologySnapshot.Reason.FULL_MODE_MEMORY : HydrologySnapshot.Reason.IO_ERROR;
			}
			work.checkpoint(true);
			// The last arrival may have left while suspended. Reproducible refusals still require FAST.
			if (transientFailure != null && !flight.mayStepDown(shortage)) {
				flight.deferredFailure = work.profile();
				throw transientFailure;
			}
			if (transientFailure != null) {
				flight.steppedDown = reason;
				flight.steppedDownFor = shortage;
			}
			work = work.fast(reason);
		}
	}

	private void chargeIdle(Flight flight, long cpuNanos) {
		if (flight.wanted == LandmassPriority.IDLE) this.chargeIdleCpu(cpuNanos);
	}

	// The exploration budget of now first, then the budgets of the other qualities, ascending.
	private static int[] budgets(int preferred) {
		FluvialQuality[] qualities = FluvialQuality.values();
		int[] budgets = new int[qualities.length + 1];
		int count = 0;
		budgets[count++] = preferred;
		for (FluvialQuality quality : qualities) {
			if (quality.nodeBudget() != preferred) {
				budgets[count++] = quality.nodeBudget();
			}
		}
		return java.util.Arrays.copyOf(budgets, count);
	}

	private static LandmassKeeper.Kept conflicting(LandmassSource.Plan plan, LandmassKeeper.Conflict conflict) {
		LOGGER.error("The stored REALISTIC landmass {} at {}, {} cannot be completed and keeps RTF's own rivers: {}", plan.id(), plan.startBlockX(),
			plan.startBlockZ(), conflict.getMessage());
		return new LandmassKeeper.Kept(null, new LandmassSource.Refused("STORE_CONFLICT", conflict.getMessage()), true, true, 0, null, -1L);
	}

	private static String result(LandmassKeeper.Kept kept) {
		return kept.island() != null ? kept.recalled() ? "RECALLED" : "READY" : (kept.damaged() ? "DAMAGED " : "REFUSED ") + kept.refusal().kind();
	}

	private Object publishedState(Landmass landmass, LandmassKeeper.Kept kept) {
		return kept.island() != null ? new Ready(landmass, kept, this.rules, this.unitsPerNormalized) : new Rivers(kept);
	}

	// Expose the kept result only after its completion statistics are available.
	private void publish(Landmass landmass, Flight flight, Object result) {
		this.attempts.remove(landmass.id());
		if (this.deferredProfiles.containsKey(landmass.id())) this.settledDeferred.add(landmass.id());
		landmass.completedAttempt = flight.attempt;
		landmass.state.set(result);
		flight.done.countDown();
		this.trimLandmasses();
	}

	// Manual retries belong to the request controller. Only background memory failures re-enter from ticks.
	private void fail(Landmass landmass, Flight flight, Throwable failure) {
		flight.failure = failure;
		var reason = failureReason(failure);
		boolean retry = reason == HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY && !flight.machineFallback
			&& !flight.arrivalLookup && !flight.manual && !SEARCH_REQUEST.equals(flight.reason);
		var need = failure instanceof LandmassUnavailableException unavailable ? unavailable.memoryNeed().again() : MemoryNeed.UNKNOWN;
		var before = flight.before;
		// A try that ends sooner than the one before it says less about the landmass.
		if (before != null && need.known() && !before.need.forecast() && before.need.bytes() > need.bytes()
			&& Objects.equals(before.computation, flight.computation)) need = before.need;
		// Nobody knows what a solve lacked that has exhausted the heap. The whole game was short of memory then, so background work leaves it alone.
		boolean exhausted = exhausted(failure);
		if (exhausted) need = MORE_THAN_THERE_IS;
		// Background work is held to a forecast, so one beyond the heap is out of its reach, although nothing is certain for a player.
		boolean outOfReach = exhausted || need.known() && (flight.outOfReach || need.forecast() && this.reservations.exceedsHeap(need));
		landmass.state.compareAndSet(flight, failure instanceof LandmassScheduler.SpeculationEvicted ? null
			: new Failed(this.scheduler.wallNanos(), reason, flight.attempt, retry ? flight.wanted : null, flight.retries, need,
				outOfReach, flight.computation, this.reservations.releases(), flight.releaseRetries));
		flight.done.countDown();
		this.trimLandmasses();
		if (!(failure instanceof LandmassUnavailableException) && !(failure instanceof LandmassScheduler.SpeculationEvicted)
			&& !(flight.wanted == LandmassPriority.IDLE && failure instanceof CancellationException)) {
			LOGGER.error("REALISTIC hydrology failed to get the landmass at {}, {}", landmass.plan.startBlockX(), landmass.plan.startBlockZ(), failure);
		}
	}

	private static boolean exhausted(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) if (cause instanceof OutOfMemoryError) return true;
		return false;
	}

	private static HydrologySnapshot.Reason failureReason(Throwable failure) {
		FluvialPreparationRefusedException refusal = FluvialPreparationRefusedException.find(failure);
		if (LandmassStore.isMemoryFailure(failure)) return HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY;
		if (refusal != null) {
			return refusal.kind() == FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY ? HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY
				: HydrologySnapshot.Reason.NOT_AVAILABLE;
		}
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof OutOfMemoryError) {
				return HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY;
			}
			if (cause instanceof LandmassUnavailableException unavailable && unavailable.arcStorageFailure()
				|| cause instanceof IOException || cause instanceof UncheckedIOException) return HydrologySnapshot.Reason.IO_ERROR;
		}
		return HydrologySnapshot.Reason.NOT_AVAILABLE;
	}

	private void waited(Landmass landmass, long nanos, boolean point, @Nullable Throwable failure) {
		WaitListener listener = this.waitListener;
		if (listener == null) {
			return;
		}
		try {
			listener.waited(landmass, nanos, point, failure);
		} catch (RuntimeException ignored) {
			// A listener only watches; the query it watched goes on as if it had none.
		}
	}

	private void waiting(Landmass landmass, long found, boolean point) {
		WaitListener listener = this.waitListener;
		if (listener == null) {
			return;
		}
		try {
			listener.waiting(landmass, found, point);
		} catch (RuntimeException ignored) {
			// As in waited.
		}
	}

	private static void awaitCancellable(CountDownLatch latch) {
		try {
			latch.await();
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		}
		FluvialQueryOrigin.checkInterrupted();
	}

	private static void awaitQuietly(CountDownLatch latch) {
		boolean interrupted = false;
		for (;;) {
			try {
				latch.await();
				break;
			} catch (InterruptedException requested) {
				interrupted = true;
			}
		}
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
	}
}
