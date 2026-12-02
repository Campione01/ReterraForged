package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;

final class NoneArtifactCompression implements ArtifactCompression {
	@Override
	public CompressionCodec codec() {
		return CompressionCodec.NONE;
	}

	@Override
	public boolean available() {
		return true;
	}

	@Override
	public byte[] compress(byte[] payload, ArtifactLimits limits) throws IOException {
		validate(payload.length, limits);
		return payload.clone();
	}

	@Override
	public byte[] decompress(byte[] payload, int expectedLength, ArtifactLimits limits) throws IOException {
		validate(expectedLength, limits);
		if (payload.length != expectedLength) {
			throw new ArtifactRejectedException("Uncompressed artifact length does not match its envelope");
		}
		return payload.clone();
	}

	private static void validate(int length, ArtifactLimits limits) throws IOException {
		if (length < 0 || length > limits.maximumUncompressedBytes() || length > limits.maximumEncodedBytes()) {
			throw new ArtifactRejectedException("Uncompressed artifact exceeds configured limits");
		}
	}
}