package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

public record ArtifactLimits(long maximumEncodedBytes, int maximumUncompressedBytes) {
	public static final ArtifactLimits PREVIEW = new ArtifactLimits(384L * 1024L * 1024L, 768 * 1024 * 1024);
	public static final ArtifactLimits TEST = new ArtifactLimits(16L * 1024L * 1024L, 32 * 1024 * 1024);

	public ArtifactLimits {
		if (maximumEncodedBytes <= 0L || maximumUncompressedBytes <= 0) {
			throw new IllegalArgumentException("Artifact limits must be positive");
		}
	}
}