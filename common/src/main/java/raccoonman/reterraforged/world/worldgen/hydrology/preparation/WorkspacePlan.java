package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet.Identity;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;

/** Read-only snapshot for one island owner and attempt. The preparation planner
 * uses IslandPeak.Phase. A retry or change in remaining work needs a new snapshot.
 * Only the existing lease can grant capacity. */
public interface WorkspacePlan<P extends Enum<P>> {
	WorkKey key();

	default String ownerKey() { return key().ownerKey(); }
	default long attemptId() { return key().attemptId(); }

	/** One coordinator and attempt. Admit before allocation, then report the
	 * absolute surviving pool and forest (including their directories) after
	 * workers drain. Report zero after the last reader, including on discard. */
	interface JoinAdmission {
		void spillWorkspace(SpillWorkspacePlan plan);
		void spillRetained(JoinCarry carry);
	}

	record JoinCarry(long pool, long forest) {
		public JoinCarry {
			if (pool < 0 || forest < 0) throw new IllegalArgumentException("Invalid join carry");
		}

		public long bytes() { return Math.addExact(pool, forest); }
	}

	/** Scope for one work group. The attempt comes from the input identity. Use
	 * the requested island count before any later truncation to the spawn island. */
	record WorkKey(String runId, long requestId, Identity identity, String ownerKey, int islandCount, boolean preflight) {
		public WorkKey {
			Objects.requireNonNull(identity);
			if (runId == null || runId.isBlank() || requestId < 0 || ownerKey == null || ownerKey.isBlank()
				|| islandCount < 1) throw new IllegalArgumentException("Invalid preparation work key");
		}

		public long attemptId() { return identity.attempt(); }
	}

	/** One nonblocking probe of PreparationWork or LiveSolveControl. Allowance
	 * includes the coordinator and can drop to zero. On pause or shrink detach
	 * the topology first, then drain work and discard callbacks. A timed-out
	 * close is still outstanding. Only the coordinator may wait outside locks. */
	record WorkState(WorkKey key, int allowance, int threadPriority, boolean topologyBound, boolean drained) {
		public WorkState {
			Objects.requireNonNull(key);
			if (allowance < 0 || threadPriority < Thread.MIN_PRIORITY || threadPriority > Thread.MAX_PRIORITY) {
				throw new IllegalArgumentException("Invalid preparation work allowance");
			}
		}

		public void requireAwait(boolean coordinator) {
			if (!coordinator || topologyBound || !drained) throw new IllegalStateException("Unsafe preparation wait");
		}

		public void requireRelease(WorkKey owner) {
			if (!key.equals(owner) || topologyBound || !drained) throw new IllegalStateException("Unsafe workspace release");
		}
	}

	/** One physical allocation per owner, name and slot generation. Capacity
	 * includes live bytes. Overlap is the subset of live bytes also needed during
	 * handoff. Count shared or idle allocations once, even across slot changes.
	 * Track Drops, brush construction, topology, tiles and pending work separately. */
	record LivePart(WorkKey key, String name, long generation, int slots, long capacityBytes, long liveBytes,
		long overlapBytes, boolean required, boolean shared, boolean idle) {
		public LivePart {
			Objects.requireNonNull(key);
			if (name == null || name.isBlank() || generation < 0 || slots < 0 || capacityBytes < liveBytes
				|| liveBytes < overlapBytes || overlapBytes < 0) throw new IllegalArgumentException("Invalid workspace part");
		}

		/** Cancellation, failure and retry have the same last-reader barrier. */
		public void requireRetirement(WorkState state, long activeGeneration, int readers) {
			state.requireRelease(key);
			if (activeGeneration != generation || readers != 0) throw new IllegalStateException("Stale or busy workspace part");
		}
	}

	/** Ordered observations of the existing lease. A handoff preserves the
	 * physical owner, even when another phase consumes the part. A logical
	 * disk position of -1 denotes no backing segment. */
	enum LeaseEvent { GRANT, ALLOCATE, HANDOFF, RETIRE, RELEASE }

	record PartEvent(long sequence, String phase, LeaseEvent event, LivePart part, long dataVersion, long diskPosition) {
		public PartEvent {
			Objects.requireNonNull(event);
			Objects.requireNonNull(part);
			if (sequence < 0 || phase == null || phase.isBlank() || dataVersion < 0 || diskPosition < -1) {
				throw new IllegalArgumentException("Invalid workspace event");
			}
		}
	}


	/** Absolute footprint for this phase, including any re-entry with live predecessors. */
	PhaseFootprint at(P phase);

	/** Maximum over remaining work, including retries. Return -1 for an unproved
	 * bound, an uncovered retry or missing required storage. */
	long remainingPeak();

	/** Every possible retry accounts for retained predecessors until retirement. */
	boolean retryCovered();

	/** Required external segments are ready independently of the heap bound. */
	boolean mandatoryStorageReady();

	/** Disjoint heap bytes at one instant. Fixed is headroom only. Held covers
	 * live data, pending covers required additions including output, overlap
	 * covers extra handoff copies and scratch includes required rollback space.
	 * Never pass a Handoff's absolute fixed total as the headroom component. */
	record PhaseFootprint(long fixed, long held, long pending, long overlap, long mandatoryScratch) {
		public PhaseFootprint {
			if (fixed < IslandPeak.UNKNOWN || held < IslandPeak.UNKNOWN || pending < IslandPeak.UNKNOWN
				|| overlap < IslandPeak.UNKNOWN || mandatoryScratch < IslandPeak.UNKNOWN) {
				throw new IllegalArgumentException("Invalid phase footprint");
			}
		}

		/** An unproved component (-1) leaves the whole footprint unproved. */
		public long totalBytes() {
			if (fixed < 0 || held < 0 || pending < 0 || overlap < 0 || mandatoryScratch < 0) {
				return IslandPeak.UNKNOWN;
			}
			long base = Math.addExact(fixed, held);
			long extra = Math.addExact(pending, overlap);
			return Math.addExact(Math.addExact(base, extra), mandatoryScratch);
		}
	}
}
