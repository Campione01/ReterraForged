package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;

public final class WorldFluvialBinding {
	public static final String FILE_NAME = "binding.bin";
	public static final String BUNDLE_DIRECTORY = "data/reterraforged/fluvial_bundle";
	public static final String DIMENSION_ID = "minecraft:overworld";
	public static final int VERSION = 4;
	private static final int PREVIEW_VERSION = 3;
	/** Version of the world-facing interpretation of stored terrain and water. */
	public static final int EXPRESSION_VERSION = 1;
	public static final int MAXIMUM_BYTES = 64 * 1024;
	private static final int MAGIC = 0x46574244;
	private static final int INPUT_HEX_LENGTH = 2 * ArtifactFingerprint.BYTE_LENGTH;
	private static final int DOMAIN_HEX_LENGTH = 32;

	private final long worldSeed;
	private final int prodAlgorithmVersion;
	private final int expressionVersion;
	private final String dimensionId;
	private final ArtifactFingerprint inputFingerprint;
	private final ArtifactFingerprint settingsFingerprint;
	private final ArtifactKey manifestKey;
	private final long manifestContentHash;
	private final IslandArtifact[] islands;
	private final FluvialTransportIdentity transportIdentity;
	private final ArtifactFingerprint canonicalMetadataHash;

	private WorldFluvialBinding(long worldSeed, String dimensionId, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint,
		ArtifactKey manifestKey, long manifestContentHash, IslandArtifact[] islands, int prodAlgorithmVersion, int expressionVersion) {
		this(worldSeed, dimensionId, inputFingerprint, settingsFingerprint, manifestKey, manifestContentHash, islands, prodAlgorithmVersion,
			expressionVersion, null, null);
	}

	private WorldFluvialBinding(long worldSeed, String dimensionId, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint,
		ArtifactKey manifestKey, long manifestContentHash, IslandArtifact[] islands, int prodAlgorithmVersion, int expressionVersion,
		FluvialTransportIdentity transportIdentity,
		ArtifactFingerprint canonicalMetadataHash) {
		int semantic = transportIdentity == null ? WorldFluvialManifest.V3.SEMANTIC_VERSION : WorldFluvialManifestV4.VERSION;
		int maximum = transportIdentity == null ? WorldFluvialManifest.V3.MAXIMUM_ISLANDS : WorldFluvialManifestV4.MAXIMUM_ISLANDS;
		if (!DIMENSION_ID.equals(dimensionId) || inputFingerprint == null || settingsFingerprint == null
			|| !hasKeyType(manifestKey, ArtifactKind.MANIFEST, semantic) || islands == null
			|| islands.length < 1 || islands.length > maximum || (transportIdentity == null) != (canonicalMetadataHash == null)) {
			throw new IllegalArgumentException("World fluvial binding identity is invalid");
		}
		this.worldSeed = worldSeed;
		this.prodAlgorithmVersion = prodAlgorithmVersion;
		this.expressionVersion = expressionVersion;
		this.dimensionId = dimensionId;
		this.inputFingerprint = inputFingerprint;
		this.settingsFingerprint = settingsFingerprint;
		this.manifestKey = manifestKey;
		this.manifestContentHash = manifestContentHash;
		this.islands = islands.clone();
		this.transportIdentity = transportIdentity;
		this.canonicalMetadataHash = canonicalMetadataHash;
		Set<String> domains = new HashSet<>();
		Set<ArtifactKey> artifacts = new HashSet<>();
		for (int index = 0; index < this.islands.length; index++) {
			IslandArtifact island = this.islands[index];
			if (island == null || island.selectionOrdinal() != index || !domains.add(island.domainId())
				|| !artifacts.add(island.rasterKey()) || !artifacts.add(island.vectorsKey())) {
				throw new IllegalArgumentException("World fluvial binding islands must be ordered and unique");
			}
		}
	}

	public static WorldFluvialBinding from(WorldFluvialManifest.V3 manifest) {
		if (manifest == null) throw new IllegalArgumentException("World fluvial manifest v3 is required");
		IslandArtifact[] islands = new IslandArtifact[manifest.islandCount()];
		for (int index = 0; index < islands.length; index++) islands[index] = IslandArtifact.from(manifest.island(index));
		return new WorldFluvialBinding(manifest.worldSeed(), DIMENSION_ID, manifest.inputFingerprint(), manifest.settingsFingerprint(),
			manifest.key(), manifest.contentHash(), islands, StoredFormFiles.PROD_ALGORITHM_VERSION, EXPRESSION_VERSION);
	}

	public static WorldFluvialBinding from(WorldFluvialManifestV4 manifest) {
		var identity = manifest.identity();
		var entries = manifest.islands();
		var islands = new IslandArtifact[entries.size()];
		for (int index = 0; index < islands.length; index++) {
			islands[index] = IslandArtifact.from(index, entries.get(index));
		}
		return new WorldFluvialBinding(identity.seed(), identity.dimension(), identity.terrain(), identity.shaping(), manifest.key(),
			0L, islands, StoredFormFiles.PROD_ALGORITHM_VERSION, EXPRESSION_VERSION, identity, manifest.canonicalMetadataHash());
	}

	public byte[] serialize() throws IOException {
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(buffer)) {
			output.writeInt(MAGIC);
			output.writeInt(this.transportIdentity == null ? PREVIEW_VERSION : VERSION);
			output.writeInt(HydrologyArtifactStore.STORE_VERSION);
			output.writeInt(this.manifestKey.semanticVersion());
			output.writeInt(RasterContainer.SEMANTIC_VERSION);
			output.writeInt(VectorsArtifactSerializer.SEMANTIC_VERSION);
			output.writeInt(StoredFormFiles.STORED_FORM_VERSION);
			output.writeInt(this.prodAlgorithmVersion);
			output.writeInt(this.expressionVersion);
			if (this.transportIdentity == null) {
				output.writeLong(this.worldSeed);
				output.writeUTF(this.dimensionId);
				output.writeUTF(this.inputFingerprint.value());
				output.write(this.settingsFingerprint.bytes());
				writeKey(output, this.manifestKey);
				output.writeLong(this.manifestContentHash);
			} else {
				this.transportIdentity.write(output);
				writeKey(output, this.manifestKey);
				output.write(this.canonicalMetadataHash.bytes());
			}
			output.writeByte(this.islands.length);
			for (IslandArtifact island : this.islands) {
				output.writeByte(island.selectionOrdinal());
				output.writeUTF(island.domainId());
				writeKey(output, island.rasterKey());
				writeKey(output, island.vectorsKey());
				output.write(island.storedFormHash().bytes());
			}
			output.write(ArtifactFingerprint.hash(buffer.toByteArray()).bytes());
		}
		return buffer.toByteArray();
	}

	/** Reads one complete binding without closing the caller's stream. */
	public static WorldFluvialBinding read(InputStream input) throws IOException {
		return deserialize(input.readNBytes(MAXIMUM_BYTES + 1));
	}

	public static WorldFluvialBinding deserialize(byte[] encoded) throws IOException {
		return deserialize(encoded, false, StoredFormFiles.PROD_ALGORITHM_VERSION);
	}

	/** Production world intake requires the complete v4 transport identity and this build's producer. */
	public static WorldFluvialBinding deserializeCurrent(byte[] encoded) throws IOException {
		return deserialize(encoded, true, StoredFormFiles.PROD_ALGORITHM_VERSION);
	}

	/** The binding a committed world was initialized from; {@code producer} is the one its world record names. */
	static WorldFluvialBinding deserializeCommitted(byte[] encoded, int producer) throws IOException {
		return deserialize(encoded, true, producer);
	}

	private static WorldFluvialBinding deserialize(byte[] encoded, boolean currentOnly, int producer) throws IOException {
		if (encoded == null || encoded.length <= ArtifactFingerprint.BYTE_LENGTH || encoded.length > MAXIMUM_BYTES) {
			throw new IOException("World fluvial binding length is invalid");
		}
		int bodyLength = encoded.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] body = Arrays.copyOf(encoded, bodyLength);
		if (!Arrays.equals(encoded, bodyLength, encoded.length, ArtifactFingerprint.hash(body).bytes(), 0, ArtifactFingerprint.BYTE_LENGTH)) {
			throw new IOException("World fluvial binding checksum does not match");
		}
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(body))) {
			if (input.readInt() != MAGIC) throw new IOException("World fluvial binding magic is invalid");
			int version = input.readInt();
			if (version != VERSION && (currentOnly || version != PREVIEW_VERSION)) {
				throw new UnsupportedArtifactVersionException("World fluvial binding", "binding", version, VERSION);
			}
			requireVersion(input, "store", HydrologyArtifactStore.STORE_VERSION);
			requireVersion(input, "manifest", version == VERSION ? WorldFluvialManifestV4.VERSION : WorldFluvialManifest.V3.SEMANTIC_VERSION);
			requireVersion(input, "raster", RasterContainer.SEMANTIC_VERSION);
			requireVersion(input, "vectors", VectorsArtifactSerializer.SEMANTIC_VERSION);
			requireVersion(input, "stored form", StoredFormFiles.STORED_FORM_VERSION);
			requireVersion(input, "algorithm", producer);
			int expressionVersion = requireVersion(input, "expression", EXPRESSION_VERSION);
			if (version == VERSION) {
				var identity = FluvialTransportIdentity.read(input);
				ArtifactKey manifest = readKey(input);
				ArtifactFingerprint canonical = readFingerprint(input);
				var islands = readIslands(input, WorldFluvialManifestV4.MAXIMUM_ISLANDS);
				return new WorldFluvialBinding(identity.seed(), identity.dimension(), identity.terrain(), identity.shaping(),
					manifest, 0L, islands, producer, expressionVersion, identity, canonical);
			}
			long seed = input.readLong();
			String dimension = readAscii(input, DIMENSION_ID.length());
			String inputHex = readAscii(input, INPUT_HEX_LENGTH);
			ArtifactFingerprint inputFingerprint = ArtifactFingerprint.parse(inputHex);
			if (!inputFingerprint.value().equals(inputHex)) throw new IOException("World fluvial binding input fingerprint is not canonical");
			ArtifactFingerprint settings = readFingerprint(input);
			ArtifactKey manifest = readKey(input);
			long contentHash = input.readLong();
			var islands = readIslands(input, WorldFluvialManifest.V3.MAXIMUM_ISLANDS);
			return new WorldFluvialBinding(seed, dimension, inputFingerprint, settings, manifest, contentHash, islands, producer, expressionVersion);
		} catch (EOFException exception) {
			throw new IOException("World fluvial binding is truncated", exception);
		} catch (IllegalArgumentException exception) {
			throw new IOException("World fluvial binding is invalid", exception);
		}
	}

	private static IslandArtifact[] readIslands(DataInputStream input, int maximum) throws IOException {
		int count = input.readUnsignedByte();
		if (count < 1 || count > maximum) throw new IOException("World fluvial binding island count is invalid");
		IslandArtifact[] islands = new IslandArtifact[count];
		for (int index = 0; index < count; index++) {
			islands[index] = new IslandArtifact(input.readUnsignedByte(), readAscii(input, DOMAIN_HEX_LENGTH), readKey(input), readKey(input),
				readFingerprint(input));
		}
		if (input.read() != -1) throw new IOException("World fluvial binding contains trailing data");
		return islands;
	}

	public void requireIdentity(long expectedSeed, String expectedDimensionId, ArtifactFingerprint expectedInputFingerprint,
		ArtifactFingerprint expectedSettingsFingerprint) throws IOException {
		if (this.worldSeed != expectedSeed || !this.dimensionId.equals(expectedDimensionId)
			|| !this.inputFingerprint.equals(expectedInputFingerprint) || !this.settingsFingerprint.equals(expectedSettingsFingerprint)) {
			throw new IOException("World fluvial binding does not match the current world identity");
		}
	}

	public void requireManifest(WorldFluvialManifest.V3 manifest) throws IOException {
		this.requireIdentity(manifest.worldSeed(), DIMENSION_ID, manifest.inputFingerprint(), manifest.settingsFingerprint());
		if (!manifest.key().equals(this.manifestKey) || manifest.contentHash() != this.manifestContentHash || manifest.islandCount() != this.islands.length) {
			throw new IOException("World fluvial manifest does not match its binding");
		}
		for (int index = 0; index < this.islands.length; index++) {
			if (!this.islands[index].equals(IslandArtifact.from(manifest.island(index)))) {
				throw new IOException("World fluvial manifest island does not match its binding: " + this.islands[index].domainId());
			}
		}
	}

	public void requireManifest(WorldFluvialManifestV4 manifest) throws IOException {
		if (this.transportIdentity == null || !this.transportIdentity.equals(manifest.identity())
			|| !this.manifestKey.equals(manifest.key()) || !this.canonicalMetadataHash.equals(manifest.canonicalMetadataHash())
			|| this.islands.length != manifest.islands().size()) {
			throw new IOException("World fluvial manifest does not match its binding");
		}
		for (int index = 0; index < this.islands.length; index++) {
			if (!this.islands[index].equals(IslandArtifact.from(index, manifest.islands().get(index)))) {
				throw new IOException("World fluvial manifest island does not match its binding: " + this.islands[index].domainId());
			}
		}
	}

	public long worldSeed() { return this.worldSeed; }
	public int expressionVersion() { return this.expressionVersion; }
	public String dimensionId() { return this.dimensionId; }
	public ArtifactFingerprint inputFingerprint() { return this.inputFingerprint; }
	public ArtifactFingerprint settingsFingerprint() { return this.settingsFingerprint; }
	public ArtifactKey manifestKey() { return this.manifestKey; }
	public long manifestContentHash() { return this.manifestContentHash; }
	public IslandArtifact[] islands() { return this.islands.clone(); }
	public FluvialTransportIdentity transportIdentity() { return this.transportIdentity; }

	public List<ArtifactKey> artifactKeys() {
		List<ArtifactKey> keys = new ArrayList<>(1 + 2 * this.islands.length);
		keys.add(this.manifestKey);
		for (IslandArtifact island : this.islands) {
			keys.add(island.rasterKey());
			keys.add(island.vectorsKey());
		}
		return List.copyOf(keys);
	}

	private static int requireVersion(DataInputStream input, String field, int supported) throws IOException {
		int version = input.readInt();
		if (version != supported) {
			throw new UnsupportedArtifactVersionException("World fluvial binding", field, version, supported);
		}
		return version;
	}

	private static String readAscii(DataInputStream input, int length) throws IOException {
		if (input.readUnsignedShort() != length) throw new IOException("World fluvial binding identity field length is invalid");
		byte[] value = new byte[length];
		input.readFully(value);
		return new String(value, StandardCharsets.US_ASCII);
	}

	private static ArtifactFingerprint readFingerprint(DataInputStream input) throws IOException {
		byte[] value = new byte[ArtifactFingerprint.BYTE_LENGTH];
		input.readFully(value);
		return ArtifactFingerprint.ofBytes(value);
	}

	private static void writeKey(DataOutputStream output, ArtifactKey key) throws IOException {
		output.writeByte(key.kind().id());
		output.writeInt(key.semanticVersion());
		output.write(key.fingerprint().bytes());
	}

	private static ArtifactKey readKey(DataInputStream input) throws IOException {
		return new ArtifactKey(ArtifactKind.fromId(input.readUnsignedByte()), input.readInt(), readFingerprint(input));
	}

	private static boolean hasKeyType(ArtifactKey key, ArtifactKind kind, int version) {
		return key != null && key.kind() == kind && key.semanticVersion() == version;
	}

	public record IslandArtifact(int selectionOrdinal, String domainId, ArtifactKey rasterKey, ArtifactKey vectorsKey,
		ArtifactFingerprint storedFormHash) {
		public IslandArtifact {
			if (selectionOrdinal < 0 || selectionOrdinal >= WorldFluvialManifestV4.MAXIMUM_ISLANDS
				|| !WorldFluvialManifest.V3.isDomainId(domainId) || storedFormHash == null
				|| !hasKeyType(rasterKey, ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION)
				|| !hasKeyType(vectorsKey, ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION)) {
				throw new IllegalArgumentException("World fluvial binding island artifact is invalid");
			}
		}

		private static IslandArtifact from(WorldFluvialManifest.IslandEntryV3 island) {
			return new IslandArtifact(island.selectionOrdinal(), island.domainId(), island.rasterKey(), island.vectorsKey(), island.storedFormHash());
		}

		private static IslandArtifact from(int ordinal, WorldFluvialManifestV4.Island island) {
			return new IslandArtifact(ordinal, island.domainId(), island.raster().key(), island.vectors().key(), island.storedFormHash());
		}
	}
}
