package raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest;

import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity.readHash;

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
import java.util.Objects;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;

/** A portable, ordered set of committed READY landmasses. */
public final class WorldFluvialManifestV4 {
	public static final int VERSION = 4;
	public static final int MAXIMUM_ISLANDS = 64;
	private static final int MAGIC = 0x464C564D;
	private static final int HEADER_BYTES = 3 * Integer.BYTES + FluvialTransportIdentity.MAXIMUM_BYTES
		+ 3 * Byte.BYTES + ArtifactFingerprint.BYTE_LENGTH;
	private static final int MAXIMUM_ISLAND_BYTES = LandmassEntry.DOMAIN_ID_LENGTH + 10 * Integer.BYTES + Byte.BYTES
		+ Short.BYTES + LandmassEntry.MAXIMUM_RIVER_CONTINENTS * Long.BYTES + ArtifactFingerprint.BYTE_LENGTH
		+ 2 * EnvelopeRef.WIRE_BYTES;
	public static final int MAXIMUM_PAYLOAD_BYTES = HEADER_BYTES + MAXIMUM_ISLANDS * (MAXIMUM_ISLAND_BYTES + EnvelopeRef.WIRE_BYTES) + Long.BYTES;

	public enum Source {
		EDITOR(1),
		WORLD_SNAPSHOT(2);

		private final int id;

		Source(int id) {
			this.id = id;
		}

		private static Source read(DataInputStream input) throws IOException {
			int id = input.readUnsignedByte();
			return switch (id) {
				case 1 -> EDITOR;
				case 2 -> WORLD_SNAPSHOT;
				default -> throw new RequiredArtifactException("World fluvial manifest source is unknown");
			};
		}
	}

	/** The identity and decoded payload proof of a verified envelope. Lengths exclude the envelope header. */
	public record EnvelopeRef(ArtifactKey key, CompressionCodec codec, int encodedBytes, int decodedBytes, ArtifactFingerprint payloadHash) {
		public static final int WIRE_BYTES = 2 * Byte.BYTES + 3 * Integer.BYTES + 2 * ArtifactFingerprint.BYTE_LENGTH;

		public EnvelopeRef {
			if (key == null || codec == null || payloadHash == null
				|| encodedBytes < 1 || encodedBytes > ArtifactLimits.PREVIEW.maximumEncodedBytes()
				|| decodedBytes < 1 || decodedBytes > ArtifactLimits.PREVIEW.forArtifact(key, codec).maximumUncompressedBytes()
				|| (codec == CompressionCodec.NONE && encodedBytes != decodedBytes)) {
				throw new IllegalArgumentException("World fluvial envelope reference is invalid");
			}
		}

		public static EnvelopeRef of(ArtifactStreams.Header header) {
			return new EnvelopeRef(header.key(), header.codec(), header.encodedLength(), header.uncompressedLength(), header.payloadHash());
		}

		public void write(DataOutputStream output) throws IOException {
			output.writeByte(this.key.kind().id());
			output.writeInt(this.key.semanticVersion());
			output.write(this.key.fingerprint().bytes());
			output.writeByte(this.codec.id());
			output.writeInt(this.encodedBytes);
			output.writeInt(this.decodedBytes);
			output.write(this.payloadHash.bytes());
		}

		public static EnvelopeRef read(DataInputStream input, ArtifactKind kind, int semanticVersion) throws IOException {
			try {
				ArtifactKind found = ArtifactKind.fromId(input.readUnsignedByte());
				if (found != kind) throw new RequiredArtifactException("World fluvial envelope reference names another artifact kind");
				int version = input.readInt();
				if (version != semanticVersion) {
					throw new UnsupportedArtifactVersionException("World fluvial " + kind.extension() + " reference", "semantic", version, semanticVersion);
				}
				ArtifactKey key = new ArtifactKey(found, version, readHash(input));
				return new EnvelopeRef(key, CompressionCodec.fromId(input.readUnsignedByte()), input.readInt(), input.readInt(), readHash(input));
			} catch (IllegalArgumentException invalid) {
				throw new RequiredArtifactException("World fluvial envelope reference is invalid", invalid);
			}
		}
	}

	public record Island(String domainId, LandmassEntry.Lattice lattice, LandmassEntry.OwnedBox ownedBox, boolean enclosed,
		List<Long> riverContinents, int nodeBudget, ArtifactFingerprint storedFormHash, EnvelopeRef raster, EnvelopeRef vectors, @Nullable EnvelopeRef rills) {
		public Island(String domainId, LandmassEntry.Lattice lattice, LandmassEntry.OwnedBox ownedBox, boolean enclosed,
			List<Long> riverContinents, int nodeBudget, ArtifactFingerprint storedFormHash, EnvelopeRef raster, EnvelopeRef vectors) {
			this(domainId, lattice, ownedBox, enclosed, riverContinents, nodeBudget, storedFormHash, raster, vectors, null);
		}

		public Island {
			if (!LandmassEntry.isDomainId(domainId) || lattice == null || ownedBox == null || nodeBudget < 1
				|| (long) lattice.width() * lattice.height() > nodeBudget || storedFormHash == null
				|| !isEnvelope(raster, ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, CompressionCodec.NONE)
				|| !isEnvelope(vectors, ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, CompressionCodec.DEFLATE)
				|| riverContinents == null || riverContinents.size() > LandmassEntry.MAXIMUM_RIVER_CONTINENTS
				|| rills != null && (!isEnvelope(rills, ArtifactKind.RILLS, RillPlanArtifact.SEMANTIC_VERSION, CompressionCodec.NONE)
					|| !rills.key().fingerprint().equals(rills.payloadHash()) || rills.decodedBytes() != rills.encodedBytes()
					|| rills.decodedBytes() > RillPlanArtifact.MAXIMUM_PAYLOAD_BYTES)) {
				throw new IllegalArgumentException("World fluvial manifest island is invalid");
			}
			riverContinents = List.copyOf(riverContinents);
			for (int index = 1; index < riverContinents.size(); index++) {
				if (riverContinents.get(index - 1) >= riverContinents.get(index)) {
					throw new IllegalArgumentException("World fluvial manifest river continents must be strictly ascending");
				}
			}
		}

		private static boolean isEnvelope(EnvelopeRef envelope, ArtifactKind kind, int semanticVersion, CompressionCodec codec) {
			return envelope != null && envelope.key().kind() == kind && envelope.key().semanticVersion() == semanticVersion
				&& envelope.codec() == codec;
		}

		private void write(DataOutputStream output) throws IOException {
			output.write(this.domainId.getBytes(StandardCharsets.US_ASCII));
			output.writeInt(this.lattice.originX());
			output.writeInt(this.lattice.originZ());
			output.writeInt(this.lattice.width());
			output.writeInt(this.lattice.height());
			output.writeInt(this.lattice.spacing());
			output.writeInt(this.ownedBox.minX());
			output.writeInt(this.ownedBox.minZ());
			output.writeInt(this.ownedBox.maxX());
			output.writeInt(this.ownedBox.maxZ());
			output.writeBoolean(this.enclosed);
			output.writeShort(this.riverContinents.size());
			for (long continent : this.riverContinents) output.writeLong(continent);
			output.writeInt(this.nodeBudget);
			output.write(this.storedFormHash.bytes());
			this.raster.write(output);
			this.vectors.write(output);
		}

		private static Island read(DataInputStream input) throws IOException {
			byte[] id = new byte[LandmassEntry.DOMAIN_ID_LENGTH];
			input.readFully(id);
			LandmassEntry.Lattice lattice = new LandmassEntry.Lattice(input.readInt(), input.readInt(), input.readInt(), input.readInt(), input.readInt());
			LandmassEntry.OwnedBox ownedBox = new LandmassEntry.OwnedBox(input.readInt(), input.readInt(), input.readInt(), input.readInt());
			int enclosed = input.readUnsignedByte();
			int count = input.readUnsignedShort();
			if (enclosed > 1 || count > LandmassEntry.MAXIMUM_RIVER_CONTINENTS) {
				throw new RequiredArtifactException("World fluvial manifest enclosure flag or river continent count is invalid");
			}
			List<Long> continents = new ArrayList<>(count);
			for (int index = 0; index < count; index++) continents.add(input.readLong());
			return new Island(new String(id, StandardCharsets.US_ASCII), lattice, ownedBox, enclosed == 1, continents,
				input.readInt(), readHash(input), EnvelopeRef.read(input, ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION),
				EnvelopeRef.read(input, ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION));
		}

		private Island withRills(EnvelopeRef rills) {
			return new Island(this.domainId, this.lattice, this.ownedBox, this.enclosed, this.riverContinents, this.nodeBudget,
				this.storedFormHash, this.raster, this.vectors, rills);
		}
	}

	private final FluvialTransportIdentity identity;
	private final Source source;
	private final int baseCount;
	private final ArtifactFingerprint canonicalMetadataHash;
	private final List<Island> islands;
	private final byte[] encoded;
	private final ArtifactKey key;

	public WorldFluvialManifestV4(FluvialTransportIdentity identity, Source source, int baseCount,
		ArtifactFingerprint canonicalMetadataHash, List<Island> islands) {
		this.identity = Objects.requireNonNull(identity);
		this.source = Objects.requireNonNull(source);
		this.canonicalMetadataHash = Objects.requireNonNull(canonicalMetadataHash);
		this.islands = List.copyOf(islands);
		int count = this.islands.size();
		requireCounts(source, baseCount, count);
		this.baseCount = baseCount;
		Set<String> domains = new HashSet<>();
		Set<ArtifactKey> artifacts = new HashSet<>();
		String previousExplored = null;
		for (int index = 0; index < count; index++) {
			Island island = this.islands.get(index);
			if (!domains.add(island.domainId()) || !artifacts.add(island.raster().key()) || !artifacts.add(island.vectors().key())
				|| island.rills() != null && !artifacts.add(island.rills().key())) {
				throw new IllegalArgumentException("World fluvial manifest islands and artifact keys must be unique");
			}
			if (index >= baseCount) {
				if (previousExplored != null && previousExplored.compareTo(island.domainId()) >= 0) {
					throw new IllegalArgumentException("World fluvial manifest explored islands must be in domain order");
				}
				previousExplored = island.domainId();
			}
		}
		this.encoded = this.encode();
		this.key = new ArtifactKey(ArtifactKind.MANIFEST, VERSION, ArtifactFingerprint.hash(this.encoded));
	}

	public FluvialTransportIdentity identity() { return this.identity; }
	public Source source() { return this.source; }
	public int baseCount() { return this.baseCount; }
	public ArtifactFingerprint canonicalMetadataHash() { return this.canonicalMetadataHash; }
	public List<Island> islands() { return this.islands; }
	public String spawnDomainId() { return this.islands.get(0).domainId(); }
	public ArtifactKey key() { return this.key; }

	private static void requireCounts(Source source, int baseCount, int count) {
		if (baseCount < 1 || baseCount > count || count > MAXIMUM_ISLANDS
			|| (source == Source.EDITOR && (baseCount != count || count > WorldFluvialManifest.V3.MAXIMUM_ISLANDS))) {
			throw new IllegalArgumentException("World fluvial manifest base or island count is invalid");
		}
	}

	private byte[] encode() {
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(buffer)) {
			output.writeInt(MAGIC);
			output.writeInt(VERSION);
			output.writeInt(GeodesicOwnership.RULE_VERSION);
			this.identity.write(output);
			output.writeByte(this.source.id);
			output.writeByte(this.baseCount);
			output.writeByte(this.islands.size());
			output.write(this.canonicalMetadataHash.bytes());
			for (Island island : this.islands) island.write(output);
			// The optional trailer keeps all parts of a companion-free manifest byte-identical.
			long rills = 0;
			for (int index = 0; index < this.islands.size(); index++) {
				if (this.islands.get(index).rills() != null) rills |= 1L << index;
			}
			if (rills != 0) {
				output.writeLong(rills);
				for (Island island : this.islands) if (island.rills() != null) island.rills().write(output);
			}
		} catch (IOException impossible) {
			throw new IllegalStateException(impossible);
		}
		return buffer.toByteArray();
	}

	public static ArtifactSerializer<WorldFluvialManifestV4> serializer(ArtifactKey expected) {
		if (expected == null || expected.kind() != ArtifactKind.MANIFEST || expected.semanticVersion() != VERSION) {
			throw new IllegalArgumentException("World fluvial manifest v4 key is required");
		}
		return new ArtifactSerializer<>() {
			@Override
			public byte[] serialize(WorldFluvialManifestV4 manifest) throws IOException {
				if (!expected.equals(manifest.key())) throw wrongKey();
				return manifest.encoded.clone();
			}

			@Override
			public WorldFluvialManifestV4 deserialize(byte[] payload) throws IOException {
				if (payload == null || payload.length > MAXIMUM_PAYLOAD_BYTES) throw wrongLength();
				try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
					if (input.readInt() != MAGIC) throw new RequiredArtifactException("World fluvial manifest magic is invalid");
					requireVersion("payload", input.readInt(), VERSION);
					requireVersion("ownership rule", input.readInt(), GeodesicOwnership.RULE_VERSION);
					FluvialTransportIdentity identity = FluvialTransportIdentity.read(input);
					Source source = Source.read(input);
					int baseCount = input.readUnsignedByte();
					int count = input.readUnsignedByte();
					requireCounts(source, baseCount, count);
					ArtifactFingerprint metadata = readHash(input);
					List<Island> islands = new ArrayList<>(count);
					for (int index = 0; index < count; index++) islands.add(Island.read(input));
					if (input.available() != 0) {
						long rills = input.readLong();
						if (rills == 0 || count < Long.SIZE && (rills >>> count) != 0) {
							throw new RequiredArtifactException("World fluvial manifest rill references are invalid");
						}
						for (int index = 0; index < count; index++) {
							if ((rills & (1L << index)) != 0) {
								islands.set(index, islands.get(index).withRills(EnvelopeRef.read(input, ArtifactKind.RILLS, RillPlanArtifact.SEMANTIC_VERSION)));
							}
						}
					}
					WorldFluvialManifestV4 manifest = new WorldFluvialManifestV4(identity, source, baseCount, metadata, islands);
					if (!Arrays.equals(manifest.encoded, payload)) {
						throw new RequiredArtifactException("World fluvial manifest payload is not canonical");
					}
					if (!expected.equals(manifest.key())) throw wrongKey();
					return manifest;
				} catch (EOFException truncated) {
					throw new RequiredArtifactException("World fluvial manifest payload is truncated", truncated);
				} catch (IllegalArgumentException invalid) {
					throw new RequiredArtifactException("World fluvial manifest payload is invalid", invalid);
				}
			}

			@Override
			public WorldFluvialManifestV4 readFrom(InputStream source, int payloadLength) throws IOException {
				if (payloadLength < 0 || payloadLength > MAXIMUM_PAYLOAD_BYTES) throw wrongLength();
				return ArtifactSerializer.super.readFrom(source, payloadLength);
			}

			@Override
			public int maximumPayloadBytes() { return MAXIMUM_PAYLOAD_BYTES; }
		};
	}

	private static void requireVersion(String layer, int found, int supported) throws UnsupportedArtifactVersionException {
		if (found != supported) throw new UnsupportedArtifactVersionException("World fluvial manifest", layer, found, supported);
	}

	private static RequiredArtifactException wrongKey() {
		return new RequiredArtifactException("World fluvial manifest payload does not match its key");
	}

	private static RequiredArtifactException wrongLength() {
		return new RequiredArtifactException("World fluvial manifest payload length is invalid");
	}
}
