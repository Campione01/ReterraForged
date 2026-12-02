package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

public record FluvialPreparationProgress(
	int islandIndex,
	int islandCount,
	Stage stage,
	double stageProgress,
	double totalProgress,
	long elapsedMillis,
	long estimatedRemainingMillis
) {
	public static final long ETA_ESTIMATING = -1L;

	public FluvialPreparationProgress {
		if (islandIndex < 0 || islandCount < 0 || islandIndex > islandCount || stage == null
			|| !Double.isFinite(stageProgress) || !Double.isFinite(totalProgress)
			|| stageProgress < 0.0D || stageProgress > 1.0D || totalProgress < 0.0D || totalProgress > 1.0D
			|| elapsedMillis < 0L || estimatedRemainingMillis < ETA_ESTIMATING) {
			throw new IllegalArgumentException("Invalid fluvial preparation progress");
		}
	}

	public enum Stage {
		ANCHOR,
		DOMAIN,
		LATTICE,
		SAMPLING,
		EXCLUSION,
		CONDITIONING,
		EVOLUTION,
		NETWORK,
		STORED_FORM,
		SERIALIZING,
		VERIFYING,
		MANIFEST,
		READY
	}
}
