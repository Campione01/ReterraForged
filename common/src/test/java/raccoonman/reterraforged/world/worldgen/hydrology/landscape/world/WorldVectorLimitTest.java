package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.IOException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.EnvelopeRef;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorldVectorLimitTest {
	@Test
	void manifestAndImporterUseTheSameTypedLimit() throws IOException {
		var preview = ArtifactLimits.PREVIEW;
		var hash = ArtifactFingerprint.hashUtf8("world-vector-limit");
		var key = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, hash);
		var codec = CompressionCodec.DEFLATE;
		int decoded = preview.forArtifact(key, codec).maximumUncompressedBytes();
		int encoded = Math.toIntExact(preview.maximumEncodedBytes());
		var vector = new EnvelopeRef(key, codec, encoded, decoded, hash);
		assertEquals(new ArtifactLimits(encoded, decoded), WorldFluvialBundleVerifier.bound(vector, preview));
		var strict = new ArtifactLimits(encoded, preview.maximumUncompressedBytes());
		assertThrows(IOException.class, () -> WorldFluvialBundleVerifier.bound(vector, strict));
		assertThrows(IllegalArgumentException.class, () -> new EnvelopeRef(key, codec, encoded, decoded + 1, hash));
		assertThrows(IllegalArgumentException.class, () -> new EnvelopeRef(key, codec, encoded + 1, decoded, hash));
		var other = new ArtifactKey(ArtifactKind.DOMAIN, key.semanticVersion(), hash);
		assertThrows(IllegalArgumentException.class, () -> new EnvelopeRef(other, codec, encoded, decoded, hash));
	}
}
