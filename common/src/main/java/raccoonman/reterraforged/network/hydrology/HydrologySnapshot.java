package raccoonman.reterraforged.network.hydrology;

import java.util.List;
import java.util.Objects;

/** A page of the latest committed and live status. Guests receive only activity and the coverage flag. */
public record HydrologySnapshot(Activity activity, Settings settings, List<Landmass> entries, String nextAfter,
	boolean indexComplete, List<Pending> pending, List<HydrologyMapTile.States> tileStates) implements HydrologyUpdate.Body {
	public HydrologySnapshot {
		Objects.requireNonNull(activity, "activity");
		entries = List.copyOf(entries);
		pending = List.copyOf(pending);
		tileStates = List.copyOf(tileStates);
		if (entries.size() > HydrologyLimits.MAX_STATUS_ROWS || pending.size() > HydrologyLimits.MAX_PENDING_ROWS
			|| tileStates.size() > HydrologyLimits.MAX_TILES) {
			throw new IllegalArgumentException("Hydrology status page is too large");
		}
		if (nextAfter != null) {
			HydrologyLimits.requireLandmassId(nextAfter);
		}
		if (settings == null && (!entries.isEmpty() || nextAfter != null || !pending.isEmpty() || !tileStates.isEmpty())) {
			throw new IllegalArgumentException("Detailed status requires operator access");
		}
	}

	@Override
	public HydrologyUpdate.Kind kind() {
		return HydrologyUpdate.Kind.SNAPSHOT;
	}

	public record Activity(boolean paused, boolean idle, int running, int queued, int suspended, int waitingForMemory,
		int locating, int manualPending, int known, int ready, int refused, int damaged) {
		public Activity {
			if (running < 0 || queued < 0 || suspended < 0 || waitingForMemory < 0 || locating < 0 || manualPending < 0
				|| known < 0 || ready < 0 || refused < 0 || damaged < 0) {
				throw new IllegalArgumentException("Invalid hydrology activity counts");
			}
		}
	}

	public record Settings(int startAheadBlocks, int busyWorkers, int idleWorkers, int effectiveBusyWorkers,
		int effectiveIdleWorkers, int blockingWorkers, int concurrency, Quality qualityMode, Quality effectiveQuality, int nodeBudget) {
		public Settings {
			Objects.requireNonNull(qualityMode, "qualityMode");
			Objects.requireNonNull(effectiveQuality, "effectiveQuality");
		}
	}

	public enum Quality { PRESET, DRAFT, FAST, BALANCED, DETAILED }

	public enum State { UNCOMPUTED, QUEUED, COMPUTING, READY, REFUSED, DAMAGED, TEMPORARILY_UNAVAILABLE }

	public enum QueueState { NONE, LOOKUP, WAITING_FOR_SLOT, SUSPENDING, SUSPENDED, WAITING_FOR_MEMORY }

	public enum Priority { BLOCKING, ARRIVAL, START_AHEAD, FAR_VIEW, PREGENERATION }

	public enum Stage {
		ANCHOR, DOMAIN, LATTICE, SAMPLING, EXCLUSION, CONDITIONING, EVOLUTION, NETWORK, STORED_FORM,
		SERIALIZING, VERIFYING, MANIFEST, COMMITTING, READY
	}

	public enum Reason {
		NONE, WORLD_REFUSAL, OVER_NODE_BUDGET, OPEN_DOMAIN, DAMAGED_ENTRY, STALE_ENTRY, NOT_ENOUGH_MEMORY,
		IO_ERROR, NOT_AVAILABLE, NO_OWNED_LAND, OUTSIDE_BORDER, CAPACITY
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
		long startedAtMillis, long finishedAtMillis, long elapsedMillis, Reason reason, Origin origin) {
		public Landmass {
			HydrologyLimits.requireLandmassId(id);
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(queueState, "queueState");
			Objects.requireNonNull(reason, "reason");
			Objects.requireNonNull(origin, "origin");
			if (progressPermille < -1 || progressPermille > 1000 || workers < 0 || nodeBudget < 0
				|| startedAtMillis < -1 || finishedAtMillis < -1 || elapsedMillis < -1 || appliedQuality == Quality.PRESET) {
				throw new IllegalArgumentException("Invalid landmass status");
			}
		}
	}

	public record Pending(HydrologyControlRequest.RequestKey key, RequestState state, Reason reason, int matched, int settled) {
		public Pending {
			Objects.requireNonNull(key, "key");
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(reason, "reason");
			if (matched < 0 || settled < 0 || settled > matched) {
				throw new IllegalArgumentException("Invalid pregeneration status");
			}
		}
	}
}
