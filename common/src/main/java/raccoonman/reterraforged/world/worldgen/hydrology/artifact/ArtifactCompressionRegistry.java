package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;

public final class ArtifactCompressionRegistry {
	private final Map<CompressionCodec, ArtifactCompression> codecs;

	public ArtifactCompressionRegistry(Iterable<ArtifactCompression> codecs) {
		Map<CompressionCodec, ArtifactCompression> values = new EnumMap<>(CompressionCodec.class);
		values.put(CompressionCodec.NONE, new NoneArtifactCompression());
		for (ArtifactCompression codec : codecs) {
			ArtifactCompression previous = values.put(codec.codec(), codec);
			if (previous != null && codec.codec() != CompressionCodec.NONE) {
				throw new IllegalArgumentException("Duplicate artifact codec: " + codec.codec());
			}
		}
		this.codecs = Map.copyOf(values);
	}

	public static ArtifactCompressionRegistry noneOnly() {
		return new ArtifactCompressionRegistry(java.util.List.of());
	}

	public ArtifactCompression preferred(CompressionCodec preferred) {
		ArtifactCompression codec = this.codecs.get(preferred);
		if (codec != null && codec.available()) return codec;
		return this.codecs.get(CompressionCodec.NONE);
	}

	public ArtifactCompression require(CompressionCodec codec) throws IOException {
		ArtifactCompression implementation = this.codecs.get(codec);
		if (implementation == null || !implementation.available()) {
			throw new ArtifactCodecUnavailableException("Artifact codec is unavailable: " + codec);
		}
		return implementation;
	}
}