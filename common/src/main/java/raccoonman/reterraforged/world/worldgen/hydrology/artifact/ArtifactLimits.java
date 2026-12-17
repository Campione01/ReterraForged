package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

public record ArtifactLimits(long maximumEncodedBytes, int maximumUncompressedBytes, int maximumInflatedVectorBytes) {
	public static final ArtifactLimits PREVIEW = new ArtifactLimits(384L * 1024L * 1024L, 768 * 1024 * 1024, 1 << 30);
	public static final ArtifactLimits TEST = new ArtifactLimits(16L * 1024L * 1024L, 32 * 1024 * 1024);

	/** A caller-supplied decoded limit bounds every kind, including compressed vectors. */
	public ArtifactLimits(long maximumEncodedBytes, int maximumUncompressedBytes) {
		this(maximumEncodedBytes, maximumUncompressedBytes, maximumUncompressedBytes);
	}

	public ArtifactLimits {
		if (maximumEncodedBytes <= 0L || maximumUncompressedBytes <= 0 || maximumInflatedVectorBytes <= 0) {
			throw new IllegalArgumentException("Artifact limits must be positive");
		}
	}

	/** Exact block facts can make a DEFLATE vectors payload large even when the encoded frame fits. */
	public ArtifactLimits forArtifact(ArtifactKey key, CompressionCodec codec) {
		if (this.maximumInflatedVectorBytes == this.maximumUncompressedBytes) return this;
		boolean vectors = key.kind() == ArtifactKind.VECTORS && key.semanticVersion() == VectorsArtifactSerializer.SEMANTIC_VERSION
			&& codec == CompressionCodec.DEFLATE;
		return new ArtifactLimits(this.maximumEncodedBytes, vectors ? this.maximumInflatedVectorBytes : this.maximumUncompressedBytes);
	}
}
