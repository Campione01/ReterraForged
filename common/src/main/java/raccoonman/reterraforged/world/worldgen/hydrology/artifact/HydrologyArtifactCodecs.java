package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.util.List;

public final class HydrologyArtifactCodecs {
	private HydrologyArtifactCodecs() {
	}

	public static ArtifactCompressionRegistry production() {
		return new ArtifactCompressionRegistry(List.of(new DeflateArtifactCompression(DeflateArtifactCompression.DEFAULT_LEVEL)));
	}

	public static ArtifactCompressionRegistry noneOnly() {
		return ArtifactCompressionRegistry.noneOnly();
	}
}
