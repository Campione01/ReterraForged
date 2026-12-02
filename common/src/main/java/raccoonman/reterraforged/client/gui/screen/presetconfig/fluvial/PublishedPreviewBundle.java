package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

public record PublishedPreviewBundle(
	FrameIdentity twoDimensional,
	FrameIdentity threeDimensional,
	ArtifactIdentity artifact
) {
	public PublishedPreviewBundle {
		if (twoDimensional == null || threeDimensional == null || artifact == null
			|| !twoDimensional.artifactContentHash().equals(artifact.contentHash())
			|| !threeDimensional.artifactContentHash().equals(artifact.contentHash())) {
			throw new IllegalArgumentException("Both preview frames must reference the verified artifact identity");
		}
	}

	public record FrameIdentity(String frameId, String artifactContentHash) {
		public FrameIdentity {
			if (frameId == null || frameId.isBlank() || artifactContentHash == null || artifactContentHash.isBlank()) {
				throw new IllegalArgumentException("Invalid production preview frame identity");
			}
		}
	}

	public record ArtifactIdentity(String domainId, String fingerprint, String contentHash) {
		public ArtifactIdentity {
			if (domainId == null || domainId.isBlank() || fingerprint == null || fingerprint.isBlank() || contentHash == null || contentHash.isBlank()) {
				throw new IllegalArgumentException("Invalid fluvial artifact identity");
			}
		}
	}
}