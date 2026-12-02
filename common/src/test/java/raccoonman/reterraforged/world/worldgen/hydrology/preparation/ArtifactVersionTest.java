package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactCompressionRegistry;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;

class ArtifactVersionTest {
	private static final long SEED = 42;
	private static final String DOMAIN = "0123456789abcdef0123456789abcdef";
	private static final ArtifactFingerprint INPUT = ArtifactFingerprint.hashUtf8("preparation input");
	private static final ArtifactFingerprint SETTINGS = ArtifactFingerprint.hashUtf8("preparation settings");
	private static final ArtifactFingerprint RASTER = ArtifactFingerprint.hashUtf8("raster");
	private static final ArtifactFingerprint VECTORS = ArtifactFingerprint.hashUtf8("vectors");
	private static final ArtifactFingerprint STORED = ArtifactFingerprint.hashUtf8("stored");

	@Test
	void bindingReportsEveryUnsupportedHeaderLayerOnlyAfterChecksumAndMagic() throws IOException {
		byte[] encoded = WorldFluvialBinding.from(manifestV3()).serialize();
		assertEquals(SEED, WorldFluvialBinding.deserialize(encoded).worldSeed());
		String[] layers = {"binding", "store", "manifest", "raster", "vectors", "stored form", "algorithm", "expression"};
		int[] supported = {WorldFluvialBinding.VERSION, HydrologyArtifactStore.STORE_VERSION, WorldFluvialManifest.V3.SEMANTIC_VERSION,
			RasterContainer.SEMANTIC_VERSION, VectorsArtifactSerializer.SEMANTIC_VERSION, StoredFormFiles.STORED_FORM_VERSION,
			StoredFormFiles.PROD_ALGORITHM_VERSION, WorldFluvialBinding.EXPRESSION_VERSION};
		for (int i = 0; i < layers.length; i++) {
			byte[] changed = withInt(encoded, (i + 1) * Integer.BYTES, supported[i] + 10);
			assertThrowsExactly(IOException.class, () -> WorldFluvialBinding.deserialize(changed));
			var mismatch = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> WorldFluvialBinding.deserialize(resign(changed)));
			assertMismatch(mismatch, "World fluvial binding", layers[i], supported[i] + 10, supported[i]);
		}
		assertThrowsExactly(IOException.class,
			() -> WorldFluvialBinding.deserialize(resign(withInt(withInt(encoded, Integer.BYTES, 99), 0, 0))));
	}

	@Test
	void bothManifestSerializersDistinguishUnsupportedPayloadVersionsFromCorruption() throws IOException {
		var legacyIsland = new WorldFluvialManifest.IslandEntry(0, DOMAIN, RASTER, VECTORS, STORED, 0, 0, 0, 1, 1, 16);
		var legacy = WorldFluvialManifest.create(SEED, INPUT.value(), SETTINGS, new WorldFluvialManifest.IslandEntry[] {legacyIsland});
		var current = manifestV3();
		assertManifestVersion(new WorldFluvialManifestSerializer(SEED, INPUT.value(), SETTINGS), legacy, WorldFluvialManifest.SEMANTIC_VERSION);
		assertManifestVersion(new WorldFluvialManifestSerializer.V3(current.key(), SEED, INPUT, SETTINGS), current, WorldFluvialManifest.V3.SEMANTIC_VERSION);
	}

	@Test
	void requiredStoreReadPreservesTheTypedVersionFailure(@TempDir Path directory) throws IOException {
		var manifest = manifestV3();
		var serializer = new WorldFluvialManifestSerializer.V3(manifest.key(), SEED, INPUT, SETTINGS);
		int supported = WorldFluvialManifest.V3.SEMANTIC_VERSION;
		byte[] payload = withInt(serializer.serialize(manifest), Integer.BYTES, supported + 1);
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, ArtifactCompressionRegistry.noneOnly(), CompressionCodec.NONE);
		store.write(manifest.key(), payload, new ArtifactSerializer<byte[]>() {
			@Override
			public byte[] serialize(byte[] bytes) { return bytes; }

			@Override
			public byte[] deserialize(byte[] bytes) { return bytes; }
		});
		var mismatch = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> store.readRequired(manifest.key(), serializer));
		assertMismatch(mismatch, "World fluvial manifest", "payload", supported + 1, supported);
	}

	private static <T> void assertManifestVersion(ArtifactSerializer<T> serializer, T manifest, int supported) throws IOException {
		byte[] payload = serializer.serialize(manifest);
		for (int version : new int[] {supported - 1, supported + 1}) {
			byte[] changed = withInt(payload, Integer.BYTES, version);
			var mismatch = assertThrowsExactly(UnsupportedArtifactVersionException.class, () -> serializer.deserialize(changed));
			assertMismatch(mismatch, "World fluvial manifest", "payload", version, supported);
			assertThrowsExactly(RequiredArtifactException.class, () -> serializer.deserialize(withInt(changed, 0, 0)));
		}
		assertThrowsExactly(RequiredArtifactException.class, () -> serializer.deserialize(Arrays.copyOf(payload, Integer.BYTES + 1)));
		payload[2 * Integer.BYTES] = 99;
		assertThrowsExactly(RequiredArtifactException.class, () -> serializer.deserialize(payload));
	}

	private static WorldFluvialManifest.V3 manifestV3() {
		var island = new WorldFluvialManifest.IslandEntryV3(0, DOMAIN, RASTER, VECTORS, STORED,
			0, 0, 1, 1, 16, 0, 0, 0, 0, true, new long[0]);
		return WorldFluvialManifest.V3.create(SEED, INPUT, SETTINGS, new WorldFluvialManifest.IslandEntryV3[] {island});
	}

	private static byte[] withInt(byte[] bytes, int offset, int value) {
		byte[] changed = bytes.clone();
		ByteBuffer.wrap(changed).putInt(offset, value);
		return changed;
	}

	private static byte[] resign(byte[] bytes) {
		byte[] signed = bytes.clone();
		int bodyLength = bytes.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] checksum = ArtifactFingerprint.hash(Arrays.copyOf(bytes, bodyLength)).bytes();
		System.arraycopy(checksum, 0, signed, bodyLength, checksum.length);
		return signed;
	}

	private static void assertMismatch(UnsupportedArtifactVersionException failure, String format, String layer, int found, int supported) {
		assertEquals(format, failure.format());
		assertEquals(layer, failure.layer());
		assertEquals(found, failure.foundVersion());
		assertEquals(supported, failure.supportedVersion());
	}
}
