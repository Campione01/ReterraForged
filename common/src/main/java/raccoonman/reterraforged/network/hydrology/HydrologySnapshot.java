package raccoonman.reterraforged.network.hydrology;

import java.util.List;
import java.util.Objects;

/** A page of the latest committed and live status. Guests receive only activity and the coverage flag. */
public record HydrologySnapshot(Activity activity, Settings settings, List<Landmass> entries, String nextAfter,
	boolean indexComplete, List<Pending> pending, List<HydrologyMapTile.States> tileStates,
	boolean neighborDiscoveryComplete, List<PreparationNeighbor> preparationNeighbors, boolean fixedSet) implements HydrologyUpdate.Body {
	public HydrologySnapshot(Activity activity, Settings settings, List<Landmass> entries, String nextAfter,
		boolean indexComplete, List<Pending> pending, List<HydrologyMapTile.States> tileStates,
		boolean neighborDiscoveryComplete, List<PreparationNeighbor> preparationNeighbors) {
		this(activity, settings, entries, nextAfter, indexComplete, pending, tileStates, neighborDiscoveryComplete, preparationNeighbors, false);
	}

	public HydrologySnapshot(Activity activity, Settings settings, List<Landmass> entries, String nextAfter,
		boolean indexComplete, List<Pending> pending, List<HydrologyMapTile.States> tileStates, boolean neighborDiscoveryComplete) {
		this(activity, settings, entries, nextAfter, indexComplete, pending, tileStates, neighborDiscoveryComplete, List.of());
	}

	public HydrologySnapshot(Activity activity, Settings settings, List<Landmass> entries, String nextAfter,
		boolean indexComplete, List<Pending> pending, List<HydrologyMapTile.States> tileStates) {
		this(activity, settings, entries, nextAfter, indexComplete, pending, tileStates, true);
	}

	public HydrologySnapshot {
		Objects.requireNonNull(activity, "activity");
		entries = List.copyOf(entries);
		pending = List.copyOf(pending);
		tileStates = List.copyOf(tileStates);
		preparationNeighbors = List.copyOf(preparationNeighbors);
		if (entries.size() > HydrologyLimits.MAX_STATUS_ROWS || pending.size() > HydrologyLimits.MAX_PENDING_ROWS
			|| tileStates.size() > HydrologyLimits.MAX_TILES || preparationNeighbors.size() > HydrologyLimits.MAX_PREPARATION_NEIGHBORS) {
			throw new IllegalArgumentException("Hydrology status page is too large");
		}
		if (nextAfter != null) {
			HydrologyLimits.requireLandmassId(nextAfter);
		}
		if (fixedSet && settings != null) throw new IllegalArgumentException("Fixed-set worlds have no exploration settings");
		if (settings == null && (!entries.isEmpty() || nextAfter != null || !pending.isEmpty() || !tileStates.isEmpty())) {
			throw new IllegalArgumentException("Detailed status requires operator access");
		}
	}

	@Override
	public HydrologyUpdate.Kind kind() {
		return HydrologyUpdate.Kind.SNAPSHOT;
	}

	/**
	 * Refused counts real refusals only. Islets are the landmasses refused because no drainage basin of theirs reaches the coast
	 * at the solve lattice's scale: too small for a river system of their own, they keep RTF's rivers by design. Unavailable
	 * counts the landmasses whose state cannot be known for now: a saved result this build cannot read, or a failed lookup.
	 */
	public record Activity(boolean paused, boolean idle, int running, int queued, int suspended, int waitingForMemory,
		int locating, int manualPending, int known, int ready, int refused, int damaged, int islets, int unavailable) {
		public Activity(boolean paused, boolean idle, int running, int queued, int suspended, int waitingForMemory,
			int locating, int manualPending, int known, int ready, int refused, int damaged) {
			this(paused, idle, running, queued, suspended, waitingForMemory, locating, manualPending, known, ready, refused, damaged, 0);
		}

		public Activity(boolean paused, boolean idle, int running, int queued, int suspended, int waitingForMemory,
			int locating, int manualPending, int known, int ready, int refused, int damaged, int islets) {
			this(paused, idle, running, queued, suspended, waitingForMemory, locating, manualPending, known, ready, refused, damaged, islets, 0);
		}

		public Activity {
			if (running < 0 || queued < 0 || suspended < 0 || waitingForMemory < 0 || locating < 0 || manualPending < 0
				|| known < 0 || ready < 0 || refused < 0 || damaged < 0 || islets < 0 || unavailable < 0) {
				throw new IllegalArgumentException("Invalid hydrology activity counts");
			}
		}
	}

	public record Settings(int startAheadBlocks, int busyWorkers, int idleWorkers, int effectiveBusyWorkers,
		int effectiveIdleWorkers, int blockingWorkers, int concurrency, Quality qualityMode, Quality effectiveQuality, int nodeBudget,
		FastMode fastMode, FastMode effectiveFastMode, FastMode pendingFastMode) {
		public Settings(int startAheadBlocks, int busyWorkers, int idleWorkers, int effectiveBusyWorkers, int effectiveIdleWorkers,
			int blockingWorkers, int concurrency, Quality qualityMode, Quality effectiveQuality, int nodeBudget) {
			this(startAheadBlocks, busyWorkers, idleWorkers, effectiveBusyWorkers, effectiveIdleWorkers, blockingWorkers,
				concurrency, qualityMode, effectiveQuality, nodeBudget, FastMode.PRESET, FastMode.STANDARD, null);
		}

		public Settings {
			Objects.requireNonNull(qualityMode, "qualityMode");
			Objects.requireNonNull(effectiveQuality, "effectiveQuality");
			Objects.requireNonNull(fastMode, "fastMode");
			Objects.requireNonNull(effectiveFastMode, "effectiveFastMode");
			if (effectiveFastMode == FastMode.PRESET || pendingFastMode != null && pendingFastMode != effectiveFastMode) {
				throw new IllegalArgumentException("Invalid effective FAST mode");
			}
		}
	}

	/** fastMode is the persisted selector. pendingFastMode names the effective target while older flights finish. */
	public enum FastMode { PRESET, STANDARD, FAST }

	public enum NeighborState { DEFERRED, REFUSED }

	public enum NeighborReason { EXPLORATION, TIME_BUDGET, NODE_BUDGET, ADAPTIVE_SUPPORT_UNCERTIFIED }

	public record PreparationNeighbor(String id, Point anchor, NeighborState state, NeighborReason reason) {
		public PreparationNeighbor {
			HydrologyLimits.requireLandmassId(id);
			Objects.requireNonNull(anchor, "anchor");
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(reason, "reason");
			if (!HydrologyLimits.isBlockCoordinate(anchor.x()) || !HydrologyLimits.isBlockCoordinate(anchor.z())
				|| (state == NeighborState.DEFERRED) != (reason == NeighborReason.EXPLORATION)) {
				throw new IllegalArgumentException("Invalid preparation neighbor");
			}
		}
	}

	public enum Quality { PRESET, DRAFT, FAST, BALANCED, DETAILED }

	/**
	 * QUICK_HYDROLOGY is the map's distinct color for a ready FAST island, and RTF_RIVERS its neutral one for an islet refused with
	 * NO_COASTAL_BASIN, which keeps RTF's rivers.
	 */
	public enum State { UNCOMPUTED, QUEUED, COMPUTING, READY, REFUSED, DAMAGED, TEMPORARILY_UNAVAILABLE, QUICK_HYDROLOGY, RTF_RIVERS }

	public enum QueueState { NONE, LOOKUP, WAITING_FOR_SLOT, SUSPENDING, SUSPENDED, WAITING_FOR_MEMORY }

	public enum Priority { BLOCKING, ARRIVAL, START_AHEAD, FAR_VIEW, PREGENERATION }

	public enum Stage {
		ANCHOR, DOMAIN, LATTICE, SAMPLING, EXCLUSION, CONDITIONING, EVOLUTION, NETWORK, STORED_FORM,
		SERIALIZING, VERIFYING, MANIFEST, COMMITTING, READY, CENSUS, RECALCULATING
	}

	/** On a READY landmass, QUICK_HYDROLOGY marks quick mode and a more specific reason says why it replaced full mode. */
	public enum Reason {
		NONE, WORLD_REFUSAL, OVER_NODE_BUDGET, OPEN_DOMAIN, DAMAGED_ENTRY, STALE_ENTRY, NOT_ENOUGH_MEMORY,
		IO_ERROR, NOT_AVAILABLE, NO_OWNED_LAND, OUTSIDE_BORDER, CAPACITY, ADAPTIVE_SUPPORT_UNCERTIFIED, FULL_MODE_TOO_LARGE,
		QUICK_HYDROLOGY, FULL_MODE_MEMORY, NO_COASTAL_BASIN
	}

	public enum Origin { LIVE, COMMITTED_METADATA }

	public enum RequestState { QUEUED, DISCOVERING, ACTIVE, RETRY_PENDING }

	public record Point(int x, int z) {
	}

	/** Inclusive bounds in world blocks. They bound known land samples. */
	public record Bounds(int minX, int minZ, int maxX, int maxZ) {
		public Bounds {
			if (minX > maxX || minZ > maxZ) {
				throw new IllegalArgumentException("Inverted landmass bounds");
			}
		}
	}

	/** A null field or a negative time/progress means unknown. Node budget zero means no budget has been captured. */
	public record Landmass(String id, Point anchor, Bounds bounds, State state, QueueState queueState, Priority priority,
		Stage stage, int progressPermille, int workers, Quality appliedQuality, int nodeBudget,
		long startedAtMillis, long finishedAtMillis, long elapsedMillis, Reason reason, Origin origin,
		int stageProgressPermille, long estimatedRemainingMillis) {
		public Landmass(String id, Point anchor, Bounds bounds, State state, QueueState queueState, Priority priority,
			Stage stage, int progressPermille, int workers, Quality appliedQuality, int nodeBudget,
			long startedAtMillis, long finishedAtMillis, long elapsedMillis, Reason reason, Origin origin) {
			this(id, anchor, bounds, state, queueState, priority, stage, progressPermille, workers, appliedQuality, nodeBudget,
				startedAtMillis, finishedAtMillis, elapsedMillis, reason, origin, -1, -1);
		}

		/** Ready rows carry the FAST marker or the cause of the switch, and an islet's refusal its cause. Tiles have room only for the state. */
		public State mapState() {
			if (this.state == State.REFUSED && this.reason == Reason.NO_COASTAL_BASIN) return State.RTF_RIVERS;
			return this.state == State.READY && this.reason != Reason.NONE ? State.QUICK_HYDROLOGY : this.state;
		}

		public Landmass {
			HydrologyLimits.requireLandmassId(id);
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(queueState, "queueState");
			Objects.requireNonNull(reason, "reason");
			Objects.requireNonNull(origin, "origin");
			if (progressPermille < -1 || progressPermille > 1000 || workers < 0 || nodeBudget < 0
				|| stageProgressPermille < -1 || stageProgressPermille > 1000 || estimatedRemainingMillis < -1
				|| startedAtMillis < -1 || finishedAtMillis < -1 || elapsedMillis < -1 || appliedQuality == Quality.PRESET) {
				throw new IllegalArgumentException("Invalid landmass status");
			}
		}
	}

	public record Pending(HydrologyControlRequest.RequestKey key, RequestState state, Reason reason, int matched, int settled, FastMode mode) {
		public Pending(HydrologyControlRequest.RequestKey key, RequestState state, Reason reason, int matched, int settled) {
			this(key, state, reason, matched, settled, FastMode.PRESET);
		}

		public Pending {
			Objects.requireNonNull(mode, "mode");
			Objects.requireNonNull(key, "key");
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(reason, "reason");
			if (matched < 0 || settled < 0 || settled > matched) {
				throw new IllegalArgumentException("Invalid pregeneration status");
			}
		}
	}
}
