package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.MemoryDecision;

public record FluvialProgressSnapshot(
	int islandIndex,
	int islandCount,
	FluvialPreparationStage stage,
	double stageProgress,
	double totalProgress,
	long elapsedMillis,
	long estimatedRemainingMillis,
	long suffixMillis,
	MemoryDecision memoryDecision
) {
	public static final long ETA_ESTIMATING = -1L;

	public FluvialProgressSnapshot(int islandIndex, int islandCount, FluvialPreparationStage stage, double stageProgress,
		double totalProgress, long elapsedMillis, long estimatedRemainingMillis) {
		this(islandIndex, islandCount, stage, stageProgress, totalProgress, elapsedMillis, estimatedRemainingMillis, 0L);
	}

	public FluvialProgressSnapshot(int islandIndex, int islandCount, FluvialPreparationStage stage, double stageProgress,
		double totalProgress, long elapsedMillis, long estimatedRemainingMillis, long suffixMillis) {
		this(islandIndex, islandCount, stage, stageProgress, totalProgress, elapsedMillis, estimatedRemainingMillis, suffixMillis, MemoryDecision.UNKNOWN);
	}

	public FluvialProgressSnapshot {
		if (islandIndex < 0 || islandCount < 0 || islandIndex > islandCount || stage == null || memoryDecision == null || !Double.isFinite(stageProgress) || !Double.isFinite(totalProgress)
			|| stageProgress < 0.0D || stageProgress > 1.0D || totalProgress < 0.0D || totalProgress > 1.0D || elapsedMillis < 0L || estimatedRemainingMillis < ETA_ESTIMATING
			|| suffixMillis < 0L || suffixMillis > Math.max(0L, estimatedRemainingMillis)) {
			throw new IllegalArgumentException("Invalid fluvial progress snapshot");
		}
	}

	public static FluvialProgressSnapshot idle() {
		return new FluvialProgressSnapshot(0, 0, FluvialPreparationStage.IDLE, 0.0D, 0.0D, 0L, ETA_ESTIMATING);
	}

	public FluvialProgressSnapshot monotonicAfter(FluvialProgressSnapshot previous) {
		if (previous == null || this.totalProgress >= previous.totalProgress) return this;
		return new FluvialProgressSnapshot(this.islandIndex, this.islandCount, this.stage, this.stageProgress, previous.totalProgress,
			this.elapsedMillis, this.estimatedRemainingMillis, this.suffixMillis, this.memoryDecision);
	}
}
