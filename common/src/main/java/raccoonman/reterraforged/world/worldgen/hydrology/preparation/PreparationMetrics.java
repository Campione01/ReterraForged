package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;

/** One exclusive RTF_EPOCH_COST row from EvolutionMetrics, attributed to its
 * owner and attempt. The coordinator switches at barriers. Switches count
 * completed intervals for this phase, including re-entry. Report the separate
 * coverage trace and inclusive service time outside this breakdown.
 *
 * Materialize only when consuming an enabled trace. This adds one record per
 * row, with no extra clock reads, worker scans or global registration. Use -1
 * for unavailable CPU counters, including an unsupported clock reported as
 * zero by the source. Worker CPU is the team's sum across those intervals. */
public record PreparationMetrics(String ownerKey, long attemptId, String phase, long wallNanos,
	long coordinatorCpuNanos, long workerCpuNanos, long switches, int workers) {
	public PreparationMetrics {
		if (ownerKey == null || ownerKey.isBlank() || attemptId < 0 || phase == null || phase.isBlank()) {
			throw new IllegalArgumentException("Invalid preparation phase identity");
		}
		if (wallNanos < 0 || coordinatorCpuNanos < -1 || workerCpuNanos < -1 || switches < 1
			|| workers < 0 || (workers == 0 && workerCpuNanos > 0)) {
			throw new IllegalArgumentException("Invalid preparation phase timing");
		}
	}

	/** Slot-local interval. Missing time or count is -1 in all cost records.
	 * Process CPU includes worker CPU. Probe CPU is reported separately. */
	public record Timing(long startThreadId, long endThreadId, long wallNanos, long processCpuNanos,
		long threadCpuNanos, long probeNanos) {
		public Timing {
			if (startThreadId <= 0 || startThreadId != endThreadId || wallNanos < -1 || processCpuNanos < -1
				|| threadCpuNanos < -1 || probeNanos < -1) throw new IllegalArgumentException("Invalid slot timing");
		}
	}

	/** Join by work key, sample and generation. Source names the entry point or
	 * page source. Slot zero can denote the coordinator. Cancellation is a
	 * diagnostic outcome and never authorizes publication of a partial result. */
	public record WorkSample(WorkKey key, String sampleId, long generation, String phase, String source, int slot,
		Timing timing, boolean cancelled, @Nullable String firstDifference) {
		public WorkSample {
			Objects.requireNonNull(key);
			Objects.requireNonNull(timing);
			if (sampleId == null || sampleId.isBlank() || generation < 0 || phase == null || phase.isBlank()
				|| source == null || source.isBlank() || slot < 0) throw new IllegalArgumentException("Invalid work sample");
		}
	}

	/** Emit only to an enabled, caller-owned consumer. Share the sample with
	 * outer stages for attribution, never add their inclusive time to the core. */
	public sealed interface WorkCost {
		WorkSample sample();
	}

	public enum DomainEvent { START, DRAINED, FAILED }

	/** Rejections and discards refer to speculative sampling. Keep geodesic
	 * accounting independent of timing-sensitive grid prefetch. */
	public record DomainCost(WorkSample sample, DomainEvent event, int actualSlots, long rejected, long rejectedNanos,
		long discarded, long discardedNanos, long drains, long drainNanos, long geodesicSamples,
		long gridTerrainSamples) implements WorkCost {
		public DomainCost {
			Objects.requireNonNull(sample);
			Objects.requireNonNull(event);
			if (actualSlots < 0 || rejected < -1 || rejectedNanos < -1 || discarded < -1 || discardedNanos < -1
				|| drains < -1 || drainNanos < -1 || geodesicSamples < -1 || gridTerrainSamples < -1) {
				throw new IllegalArgumentException("Invalid domain counters");
			}
		}
	}

	/** One bin of the valid-column histogram for a terrain evaluation entry. */
	public record BatchCost(WorkSample sample, int validColumns, long batches, long duplicateEvaluations,
		long rowCacheHits, long cseHits, long scalarFallbacks, long liveBytes) implements WorkCost {
		public BatchCost {
			Objects.requireNonNull(sample);
			if (validColumns < 0 || batches < -1 || duplicateEvaluations < -1 || rowCacheHits < -1
				|| cseHits < -1 || scalarFallbacks < -1 || liveBytes < -1) throw new IllegalArgumentException("Invalid batch counters");
		}
	}

	/** Unique events within the sample. Requests are per column, generation offers
	 * are per valid filtered column, exact lookup misses are per tile request,
	 * and evictions are per retained page generation. */
	public record PageVolumes(WorkSample sample, long rawRequests, long filteredRequests, long filteredOffers,
		long compositionRequests, long exactTileRequests, long retiredPages, long historyBytes) implements WorkCost {
		public PageVolumes {
			Objects.requireNonNull(sample);
			if (rawRequests < -1 || filteredRequests < -1 || filteredOffers < -1 || compositionRequests < -1
				|| exactTileRequests < -1 || retiredPages < -1 || historyBytes < -1)
				throw new IllegalArgumentException("Invalid height request counts");
		}
	}

	/** Pair with PageVolumes by sample. Lost history leaves the first-evaluation split unknown. */
	public record PageCost(WorkSample sample, long rawAlreadyPresent, long rawNewlyEvaluated, long rawRecomputed,
		long filteredAlreadyPresent, long filteredRetainedAtGeneration, long filteredRebuilt, long composeOnly,
		long exactTileMiss, long evictedBeforeUse) implements WorkCost {
		public PageCost {
			Objects.requireNonNull(sample);
			if (rawAlreadyPresent < -1 || rawNewlyEvaluated < -1 || rawRecomputed < -1 || filteredAlreadyPresent < -1
				|| filteredRetainedAtGeneration < -1 || filteredRebuilt < -1 || composeOnly < -1
				|| exactTileMiss < -1 || evictedBeforeUse < -1) throw new IllegalArgumentException("Invalid page counters");
		}
	}

	/** One physical tile generation. Drop CPU includes first brush construction. */
	public record FilterCost(WorkSample sample, long drops, boolean skipped, boolean rebuilt,
		boolean cacheHit) implements WorkCost {
		public FilterCost {
			Objects.requireNonNull(sample);
			if (drops < -1) throw new IllegalArgumentException("Invalid drop count");
		}
	}

	/** Distinct occupied coordinates are the denominator, including shore
	 * exceptions. Report read and write phases separately from compression. */
	public record ColumnCost(WorkSample sample, long occupiedColumns, long exceptionColumns, long encodedBytes,
		long pages, long repairedColumns, long largestPageBytes, long blockCrossings, long readBytes,
		long writtenBytes) implements WorkCost {
		public ColumnCost {
			Objects.requireNonNull(sample);
			if (occupiedColumns < -1 || exceptionColumns < -1 || (occupiedColumns >= 0 && exceptionColumns > occupiedColumns)
				|| encodedBytes < -1 || pages < -1 || repairedColumns < -1 || largestPageBytes < -1
				|| blockCrossings < -1 || readBytes < -1 || writtenBytes < -1) throw new IllegalArgumentException("Invalid column counters");
		}
	}
}
