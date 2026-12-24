package raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;

public final class WorldFluvialManifestSerializer implements ArtifactSerializer<WorldFluvialManifest> {
	private static final int MAGIC = 0x464C564D;
	private static final int VERSION = 2;
	private final long expectedWorldSeed;
	private final String expectedPresetFingerprint;
	private final ArtifactFingerprint expectedSettingsFingerprint;

	public WorldFluvialManifestSerializer(long expectedWorldSeed, String expectedPresetFingerprint, ArtifactFingerprint expectedSettingsFingerprint) {
		if (expectedPresetFingerprint == null || expectedPresetFingerprint.isBlank() || expectedSettingsFingerprint == null) throw new IllegalArgumentException("Manifest expected identity is required");
		this.expectedWorldSeed = expectedWorldSeed;
		this.expectedPresetFingerprint = expectedPresetFingerprint;
		this.expectedSettingsFingerprint = expectedSettingsFingerprint;
	}

	@Override
	public byte[] serialize(WorldFluvialManifest manifest) throws IOException {
		validateIdentity(manifest);
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(buffer)) {
			output.writeInt(MAGIC);
			output.writeInt(VERSION);
			output.writeByte(manifest.policy().ordinal());
			output.writeLong(manifest.worldSeed());
			output.writeUTF(manifest.presetFingerprint());
			output.write(manifest.settingsFingerprint().bytes());
			output.writeByte(manifest.islandCount());
			for (WorldFluvialManifest.IslandEntry island : manifest.islands()) {
				output.writeByte(island.selectionOrdinal());
				output.writeUTF(island.domainId());
				output.write(island.flowFingerprint().bytes());
				output.write(island.evolutionFingerprint().bytes());
				output.write(island.landscapeFingerprint().bytes());
				output.writeLong(island.contentHash());
				output.writeInt(island.originX());
				output.writeInt(island.originZ());
				output.writeInt(island.width());
				output.writeInt(island.height());
				output.writeInt(island.spacing());
			}
			output.writeLong(manifest.contentHash());
		}
		return buffer.toByteArray();
	}

	@Override
	public WorldFluvialManifest deserialize(byte[] payload) throws IOException {
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
			if (input.readInt() != MAGIC) throw new RequiredArtifactException("World fluvial manifest magic is invalid");
			requirePayloadVersion(input, VERSION);
			int policyId = input.readUnsignedByte();
			if (policyId != WorldFluvialManifest.Policy.PRECOMPUTED_SET_ONLY.ordinal()) throw new RequiredArtifactException("World fluvial manifest policy is unsupported");
			long seed = input.readLong();
			String preset = input.readUTF();
			ArtifactFingerprint settings = readFingerprint(input);
			if (seed != this.expectedWorldSeed || !preset.equals(this.expectedPresetFingerprint) || !settings.equals(this.expectedSettingsFingerprint)) {
				throw new RequiredArtifactException("World fluvial manifest identity does not match the world request");
			}
			int islandCount = input.readUnsignedByte();
			if (islandCount < 1 || islandCount > 5) throw new RequiredArtifactException("World fluvial manifest island count is invalid");
			WorldFluvialManifest.IslandEntry[] islands = new WorldFluvialManifest.IslandEntry[islandCount];
			for (int index = 0; index < islandCount; index++) {
				islands[index] = new WorldFluvialManifest.IslandEntry(
					input.readUnsignedByte(), input.readUTF(), readFingerprint(input), readFingerprint(input), readFingerprint(input), input.readLong(),
					input.readInt(), input.readInt(), input.readInt(), input.readInt(), input.readInt()
				);
			}
			long contentHash = input.readLong();
			if (input.read() != -1) throw new RequiredArtifactException("World fluvial manifest payload contains trailing data");
			return WorldFluvialManifest.restore(WorldFluvialManifest.Policy.PRECOMPUTED_SET_ONLY, seed, preset, settings, islands, contentHash);
		} catch (EOFException exception) {
			throw new RequiredArtifactException("World fluvial manifest payload is truncated", exception);
		} catch (IllegalArgumentException exception) {
			throw new RequiredArtifactException("World fluvial manifest payload is invalid", exception);
		}
	}

	private void validateIdentity(WorldFluvialManifest manifest) {
		if (manifest == null || manifest.worldSeed() != this.expectedWorldSeed || !manifest.presetFingerprint().equals(this.expectedPresetFingerprint)
			|| !manifest.settingsFingerprint().equals(this.expectedSettingsFingerprint) || manifest.policy() != WorldFluvialManifest.Policy.PRECOMPUTED_SET_ONLY) {
			throw new IllegalArgumentException("World fluvial manifest does not match serializer identity");
		}
	}

	private static ArtifactFingerprint readFingerprint(DataInputStream input) throws IOException {
		byte[] value = input.readNBytes(ArtifactFingerprint.BYTE_LENGTH);
		if (value.length != ArtifactFingerprint.BYTE_LENGTH) throw new RequiredArtifactException("World fluvial manifest fingerprint is truncated");
		return ArtifactFingerprint.ofBytes(value);
	}

	private static void requirePayloadVersion(DataInputStream input, int supported) throws IOException {
		int version = input.readInt();
		if (version != supported) {
			throw new UnsupportedArtifactVersionException("World fluvial manifest", "payload", version, supported);
		}
	}

	public static final class V3 implements ArtifactSerializer<WorldFluvialManifest.V3> {
		private static final int VERSION = 3;
		private static final int INPUT_HEX_LENGTH = ArtifactFingerprint.BYTE_LENGTH * 2;
		private static final int DOMAIN_HEX_LENGTH = 32;
		private static final int HEADER_BYTES = 2 * Integer.BYTES + 1 + Long.BYTES + Short.BYTES + INPUT_HEX_LENGTH
			+ ArtifactFingerprint.BYTE_LENGTH + 1;
		private static final int MAXIMUM_ISLAND_BYTES = 1 + Short.BYTES + DOMAIN_HEX_LENGTH + 3 * ArtifactFingerprint.BYTE_LENGTH
			+ 9 * Integer.BYTES + 1 + Short.BYTES + IslandEntryV3.MAXIMUM_RIVER_CONTINENTS * Long.BYTES;
		public static final int MAXIMUM_PAYLOAD_BYTES = HEADER_BYTES + WorldFluvialManifest.V3.MAXIMUM_ISLANDS
			* (MAXIMUM_ISLAND_BYTES + ArtifactFingerprint.BYTE_LENGTH) + Long.BYTES + Byte.BYTES;

		private final ArtifactKey expectedKey;
		private final long expectedWorldSeed;
		private final ArtifactFingerprint expectedInputFingerprint;
		private final ArtifactFingerprint expectedSettingsFingerprint;

		public V3(ArtifactKey expectedKey, long expectedWorldSeed, ArtifactFingerprint expectedInputFingerprint,
			ArtifactFingerprint expectedSettingsFingerprint) {
			if (expectedKey == null || expectedKey.kind() != ArtifactKind.MANIFEST
				|| expectedKey.semanticVersion() != WorldFluvialManifest.V3.SEMANTIC_VERSION
				|| expectedInputFingerprint == null || expectedSettingsFingerprint == null) {
				throw new IllegalArgumentException("Manifest v3 expected key and identity are required");
			}
			this.expectedKey = expectedKey;
			this.expectedWorldSeed = expectedWorldSeed;
			this.expectedInputFingerprint = expectedInputFingerprint;
			this.expectedSettingsFingerprint = expectedSettingsFingerprint;
		}

		@Override
		public byte[] serialize(WorldFluvialManifest.V3 manifest) throws IOException {
			this.requireIdentity(manifest.worldSeed(), manifest.inputFingerprint().value(), manifest.settingsFingerprint());
			this.requireCanonicalKey(manifest);
			ByteArrayOutputStream buffer = new ByteArrayOutputStream();
			try (DataOutputStream output = new DataOutputStream(buffer)) {
				output.writeInt(MAGIC);
				output.writeInt(VERSION);
				output.writeByte(manifest.policy().ordinal());
				output.writeLong(manifest.worldSeed());
				output.writeUTF(manifest.inputFingerprint().value());
				output.write(manifest.settingsFingerprint().bytes());
				output.writeByte(manifest.islandCount());
				for (IslandEntryV3 island : manifest.islands()) {
					output.writeByte(island.selectionOrdinal());
					output.writeUTF(island.domainId());
					output.write(island.rasterFingerprint().bytes());
					output.write(island.vectorsFingerprint().bytes());
					output.write(island.storedFormHash().bytes());
					output.writeInt(island.originX());
					output.writeInt(island.originZ());
					output.writeInt(island.width());
					output.writeInt(island.height());
					output.writeInt(island.spacing());
					output.writeInt(island.ownedMinX());
					output.writeInt(island.ownedMinZ());
					output.writeInt(island.ownedMaxX());
					output.writeInt(island.ownedMaxZ());
					output.writeBoolean(island.enclosed());
					long[] continents = island.riverContinents();
					output.writeShort(continents.length);
					for (long continent : continents) output.writeLong(continent);
				}
				output.writeLong(manifest.contentHash());
				// Legacy manifests end at the content hash. A trailer names companions by island ordinal.
				int rills = 0;
				for (IslandEntryV3 island : manifest.islands()) if (island.rills() != null) rills |= 1 << island.selectionOrdinal();
				if (rills != 0) {
					output.writeByte(rills);
					for (IslandEntryV3 island : manifest.islands()) {
						if (island.rills() != null) output.write(island.rills().fingerprint().bytes());
					}
				}
			}
			return buffer.toByteArray();
		}

		@Override
		public WorldFluvialManifest.V3 deserialize(byte[] payload) throws IOException {
			if (payload == null || payload.length > MAXIMUM_PAYLOAD_BYTES) {
				throw new RequiredArtifactException("World fluvial manifest v3 payload length is invalid");
			}
			try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
				if (input.readInt() != MAGIC) throw new RequiredArtifactException("World fluvial manifest v3 magic is invalid");
				requirePayloadVersion(input, VERSION);
				if (input.readUnsignedByte() != WorldFluvialManifest.Policy.PRECOMPUTED_SET_ONLY.ordinal()) {
					throw new RequiredArtifactException("World fluvial manifest v3 policy is unsupported");
				}
				long seed = input.readLong();
				String inputFingerprint = readAscii(input, INPUT_HEX_LENGTH);
				ArtifactFingerprint settings = readFingerprint(input);
				this.requireIdentity(seed, inputFingerprint, settings);
				int count = input.readUnsignedByte();
				if (count < 1 || count > WorldFluvialManifest.V3.MAXIMUM_ISLANDS) {
					throw new RequiredArtifactException("World fluvial manifest v3 island count is invalid");
				}
				IslandEntryV3[] islands = new IslandEntryV3[count];
				for (int index = 0; index < count; index++) islands[index] = readIsland(input);
				long contentHash = input.readLong();
				int rills = input.read();
				if (rills != -1) {
					if (rills == 0 || (rills >>> count) != 0) throw new RequiredArtifactException("World fluvial manifest v3 rill references are invalid");
					for (int index = 0; index < count; index++) {
						if ((rills & (1 << index)) != 0) islands[index] = islands[index].withRills(RillPlanArtifact.key(readFingerprint(input)));
					}
				}
				if (input.read() != -1) throw new RequiredArtifactException("World fluvial manifest v3 payload contains trailing data");
				WorldFluvialManifest.V3 manifest = WorldFluvialManifest.V3.create(seed, this.expectedInputFingerprint, settings, islands);
				if (manifest.contentHash() != contentHash) throw new RequiredArtifactException("World fluvial manifest v3 content hash does not match");
				this.requireCanonicalKey(manifest);
				return manifest;
			} catch (EOFException exception) {
				throw new RequiredArtifactException("World fluvial manifest v3 payload is truncated", exception);
			} catch (IllegalArgumentException exception) {
				throw new RequiredArtifactException("World fluvial manifest v3 payload is invalid", exception);
			}
		}

		private static IslandEntryV3 readIsland(DataInputStream input) throws IOException {
			int ordinal = input.readUnsignedByte();
			String domain = readAscii(input, DOMAIN_HEX_LENGTH);
			ArtifactFingerprint raster = readFingerprint(input);
			ArtifactFingerprint vectors = readFingerprint(input);
			ArtifactFingerprint storedForm = readFingerprint(input);
			int originX = input.readInt(), originZ = input.readInt();
			int width = input.readInt(), height = input.readInt(), spacing = input.readInt();
			int ownedMinX = input.readInt(), ownedMinZ = input.readInt(), ownedMaxX = input.readInt(), ownedMaxZ = input.readInt();
			int enclosed = input.readUnsignedByte();
			if (enclosed > 1) throw new RequiredArtifactException("World fluvial manifest v3 enclosure flag is invalid");
			int count = input.readUnsignedShort();
			if (count > IslandEntryV3.MAXIMUM_RIVER_CONTINENTS) {
				throw new RequiredArtifactException("World fluvial manifest river continent count is invalid");
			}
			long[] continents = new long[count];
			for (int index = 0; index < count; index++) continents[index] = input.readLong();
			return new IslandEntryV3(ordinal, domain, raster, vectors, storedForm, originX, originZ, width, height, spacing,
				ownedMinX, ownedMinZ, ownedMaxX, ownedMaxZ, enclosed == 1, continents);
		}

		private static String readAscii(DataInputStream input, int length) throws IOException {
			if (input.readUnsignedShort() != length) throw new RequiredArtifactException("World fluvial manifest v3 hex field length is invalid");
			byte[] value = new byte[length];
			input.readFully(value);
			return new String(value, StandardCharsets.US_ASCII);
		}

		private void requireIdentity(long seed, String input, ArtifactFingerprint settings) throws RequiredArtifactException {
			if (seed != this.expectedWorldSeed || !input.equals(this.expectedInputFingerprint.value())
				|| !settings.equals(this.expectedSettingsFingerprint)) {
				throw new RequiredArtifactException("World fluvial manifest v3 identity does not match the world request");
			}
		}

		private void requireCanonicalKey(WorldFluvialManifest.V3 manifest) throws RequiredArtifactException {
			if (!this.expectedKey.equals(manifest.key())) {
				throw new RequiredArtifactException("World fluvial manifest v3 key is not canonical");
			}
		}
	}
}
