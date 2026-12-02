package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;

public interface ArtifactCompression {
	CompressionCodec codec();

	boolean available();

	byte[] compress(byte[] payload, ArtifactLimits limits) throws IOException;

	byte[] decompress(byte[] payload, int expectedLength, ArtifactLimits limits) throws IOException;
}