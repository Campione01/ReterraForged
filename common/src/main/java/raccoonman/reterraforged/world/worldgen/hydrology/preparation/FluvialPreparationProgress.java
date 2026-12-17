package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

public record FluvialPreparationProgress(
	int islandIndex,
	int islandCount,
	Stage stage,
	double stageProgress,
	double totalProgress,
	long elapsedMillis,
	long estimatedRemainingMillis,
	long suffixMillis,
	MemoryDecision memoryDecision
) {
	public static final long ETA_ESTIMATING = -1L;

	public FluvialPreparationProgress(int islandIndex, int islandCount, Stage stage, double stageProgress,
		double totalProgress, long elapsedMillis, long estimatedRemainingMillis) {
		this(islandIndex, islandCount, stage, stageProgress, totalProgress, elapsedMillis, estimatedRemainingMillis, 0L);
	}

	public FluvialPreparationProgress(int islandIndex, int islandCount, Stage stage, double stageProgress,
		double totalProgress, long elapsedMillis, long estimatedRemainingMillis, long suffixMillis) {
		this(islandIndex, islandCount, stage, stageProgress, totalProgress, elapsedMillis, estimatedRemainingMillis,
			suffixMillis, MemoryDecision.UNKNOWN);
	}

	public FluvialPreparationProgress {
		if (islandIndex < 0 || islandCount < 0 || islandIndex > islandCount || stage == null || memoryDecision == null
			|| !Double.isFinite(stageProgress) || !Double.isFinite(totalProgress)
			|| stageProgress < 0.0D || stageProgress > 1.0D || totalProgress < 0.0D || totalProgress > 1.0D
			|| elapsedMillis < 0L || estimatedRemainingMillis < ETA_ESTIMATING
			|| suffixMillis < 0 || suffixMillis > Math.max(0L, estimatedRemainingMillis)) {
			throw new IllegalArgumentException("Invalid fluvial preparation progress");
		}
	}

	public FluvialPreparationProgress withMemoryDecision(MemoryDecision decision) {
		if (this.memoryDecision == decision) return this;
		return new FluvialPreparationProgress(this.islandIndex, this.islandCount, this.stage, this.stageProgress,
			this.totalProgress, this.elapsedMillis, this.estimatedRemainingMillis, this.suffixMillis, decision);
	}

	/** Applies to the current island. A hard refusal ends preparation through the existing refusal path. */
	public enum MemoryDecision {
		UNKNOWN,
		GUARANTEED,
		/** A later required allocation can still stop this solve. */
		ON_DEMAND
	}

	public enum Stage {
		ANCHOR,
		DOMAIN,
		LATTICE,
		SAMPLING,
		CENSUS,
		EXCLUSION,
		CONDITIONING,
		EVOLUTION,
		NETWORK,
		STORED_FORM,
		RECALCULATING,
		SERIALIZING,
		VERIFYING,
		MANIFEST,
		READY
	}
}
