package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.PreparedInput;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.PreparedInputAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.SubgridStats;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationLattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;

/** Sampled input payload for ArtifactStreams' bounded, checked envelope. */
public final class PreparedInputsArtifact implements ArtifactSerializer<PreparedInputsArtifact.Data> {
	public static final int SEMANTIC_VERSION = 1;
	private static final int MAGIC = 0x52545049;
	private static final int MAXIMUM_CONTINENTS = LandmassEntry.MAXIMUM_RIVER_CONTINENTS;
	private static final int MAXIMUM_GEOMETRY_REFERENCES = 4096;
	private static final int HEADER_BYTES = 16 * Integer.BYTES + 2 * Byte.BYTES + 2 * Short.BYTES;
	private static final int NODE_BYTES = 3 * Float.BYTES + 2 * Byte.BYTES;
	private static final int KEY_BYTES = Byte.BYTES + Integer.BYTES + ArtifactFingerprint.BYTE_LENGTH;
	private static final int BATCH_NODES = 4096;
	// Includes the stream's encoded and decoded buffers, the node batch and the inflater.
	private static final long RESTORE_STREAM_BYTES = 2L << 20;

	private final int maximumNodes;
	private final int maximumPayloadBytes;
	private final PreparedInputAdmission admission;

	public PreparedInputsArtifact(int maximumNodes, PreparedInputAdmission admission) {
		if (maximumNodes < 1) throw new IllegalArgumentException("Prepared-input node budget must be positive");
		this.maximumNodes = maximumNodes;
		this.maximumPayloadBytes = (int) Math.min(ArtifactLimits.PREVIEW.maximumUncompressedBytes(),
			payloadBytes(maximumNodes, MAXIMUM_CONTINENTS, MAXIMUM_GEOMETRY_REFERENCES));
		this.admission = Objects.requireNonNull(admission);
	}

	/**
	 * Captures sampled arrays for synchronous writing or owns the arrays of a decoded artifact.
	 * The geometry artifacts are resolved separately through their exact keys.
	 */
	public static final class Data {
		private final PreparationLattice lattice;
		private final List<ArtifactKey> geometryKeys;
		private final boolean decoded;
		private PreparedInput input;

		private Data(PreparedInput input, List<ArtifactKey> geometryKeys, boolean decoded) {
			this.lattice = input.lattice();
			this.geometryKeys = List.copyOf(geometryKeys);
			this.decoded = decoded;
			this.input = input;
		}

		/** Borrows the arrays through the end of the sampling callback, while the caller writes the artifact. */
		public static Data capture(PreparedInput input) throws IOException {
			if (input.geometryArtifacts().size() > MAXIMUM_GEOMETRY_REFERENCES) {
				throw new ArtifactRejectedException("Prepared-input geometry reference count exceeds its bound");
			}
			var keys = new ArrayList<ArtifactKey>(input.geometryArtifacts().size());
			var unique = new HashSet<ArtifactKey>();
			for (GeodesicOwnership geometry : input.geometryArtifacts()) addKey(keys, unique, geometry.key());
			return new Data(withGeometry(input, List.of()), keys, false);
		}

		public PreparationLattice lattice() { return this.lattice; }
		public List<ArtifactKey> geometryKeys() { return this.geometryKeys; }

		/** Transfers the freshly decoded arrays once, after the caller has verified each geometry envelope. */
		public synchronized PreparedInput toPreparedInput(List<GeodesicOwnership> geometry) throws IOException {
			if (!this.decoded || this.input == null) throw new IOException("Prepared input has no decoded arrays to transfer");
			geometry = List.copyOf(geometry);
			if (geometry.size() != this.geometryKeys.size()) throw new IOException("Prepared-input geometry references are incomplete");
			for (int index = 0; index < geometry.size(); index++) {
				if (!geometry.get(index).key().equals(this.geometryKeys.get(index))) {
					throw new IOException("Prepared-input geometry differs from its referenced key");
				}
			}
			PreparedInput restored = withGeometry(this.input, geometry);
			this.input = null;
			return restored;
		}

		private synchronized PreparedInput forWriting() throws IOException {
			if (this.input == null) throw new IOException("Prepared input arrays have been transferred");
			return this.input;
		}

		private static PreparedInput withGeometry(PreparedInput input, List<GeodesicOwnership> geometry) {
			return new PreparedInput(input.lattice(), input.elevation(), input.kind(), input.owned(), input.erodibility(), input.rain(),
				input.riverContinents(), input.landNodes(), input.seaLevel(), input.unitsPerNormalized(), input.boundaryMode(), input.growthSteps(),
				input.attempts(), geometry, input.subgridStats());
		}
	}

	@Override
	public int maximumPayloadBytes() {
		return this.maximumPayloadBytes;
	}

	@Override
	public byte[] serialize(Data value) throws IOException {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		this.writeTo(value, output);
		return output.toByteArray();
	}

	@Override
	public Data deserialize(byte[] payload) throws IOException {
		return this.readFrom(new ByteArrayInputStream(payload), payload.length);
	}

	@Override
	public void writeTo(Data value, OutputStream stream) throws IOException {
		PreparedInput sample = value.forWriting();
		var header = new Header(sample.lattice(), sample.landNodes(), sample.unitsPerNormalized(), sample.seaLevel(), sample.boundaryMode(),
			sample.growthSteps(), sample.attempts(), sample.subgridStats(), sample.riverContinents().length, value.geometryKeys().size());
		this.requireHeader(header, header.payloadBytes());
		DataOutputStream output = new DataOutputStream(stream);
		header.write(output);
		long prior = 0;
		for (int index = 0; index < sample.riverContinents().length; index++) {
			long continent = sample.riverContinents()[index];
			requireContinent(index, prior, continent);
			output.writeLong(continent);
			prior = continent;
		}
		for (ArtifactKey key : value.geometryKeys()) {
			output.writeByte(key.kind().id());
			output.writeInt(key.semanticVersion());
			output.write(key.fingerprint().bytes());
		}
		writeNodes(output, sample);
	}

	@Override
	public Data readFrom(InputStream stream, int payloadLength) throws IOException {
		if (payloadLength < HEADER_BYTES || payloadLength > this.maximumPayloadBytes) {
			throw new ArtifactRejectedException("Prepared-input payload length exceeds its bound");
		}
		ArtifactStreams.BoundedInput frame = new ArtifactStreams.BoundedInput(stream, payloadLength);
		DataInputStream input = new DataInputStream(frame);
		Header header = Header.read(input);
		this.requireHeader(header, payloadLength);
		this.admission.admit(header.lattice(), RESTORE_STREAM_BYTES + (long) header.continents() * Long.BYTES + 192L * header.geometryKeys());
		try {
			long[] continents = new long[header.continents()];
			for (int index = 0; index < continents.length; index++) {
				continents[index] = input.readLong();
				requireContinent(index, index == 0 ? 0L : continents[index - 1], continents[index]);
			}
			var keys = new ArrayList<ArtifactKey>(header.geometryKeys());
			var unique = new HashSet<ArtifactKey>();
			for (int index = 0; index < header.geometryKeys(); index++) {
				int kind = input.readUnsignedByte();
				int version = input.readInt();
				if (kind != ArtifactKind.DOMAIN.id() || version != GeodesicOwnershipCodec.SEMANTIC_VERSION) {
					throw new ArtifactRejectedException("Prepared-input geometry reference is not a current DOMAIN key");
				}
				addKey(keys, unique, new ArtifactKey(ArtifactKind.DOMAIN, version, RasterContainer.readFingerprint(input)));
			}
			PreparedInput sample = readNodes(input, header, continents);
			if (frame.remaining() != 0) throw new ArtifactRejectedException("Prepared-input payload contains trailing data");
			return new Data(sample, keys, true);
		} catch (EOFException truncated) {
			throw new ArtifactRejectedException("Prepared-input payload is truncated", truncated);
		}
	}

	private void requireHeader(Header header, long payloadLength) throws ArtifactRejectedException {
		int nodes = header.lattice().nodes();
		SubgridStats stats = header.stats();
		if (nodes > this.maximumNodes || header.landNodes() < 0 || header.landNodes() > nodes || header.units() < 1
			|| !Float.isFinite(header.seaLevel()) || header.growth() < 0 || header.attempts() < 1
			|| stats.reattachedPoints() < 0 || stats.maximumSteps() < 0 || stats.unrepresentedMisses() < 0 || stats.connectedBeyondLimit() < 0
			|| stats.connectedBeyondLimit() > stats.unrepresentedMisses()
			|| header.continents() > MAXIMUM_CONTINENTS || header.continents() > header.landNodes()
			|| header.geometryKeys() > MAXIMUM_GEOMETRY_REFERENCES || payloadLength > this.maximumPayloadBytes
			|| payloadLength != header.payloadBytes()) {
			throw new ArtifactRejectedException("Prepared-input lattice, metadata counts or payload length is invalid");
		}
	}

	private record Header(PreparationLattice lattice, int landNodes, int units, float seaLevel, BoundaryMode boundary,
		int growth, int attempts, SubgridStats stats, int continents, int geometryKeys) {
		long payloadBytes() {
			return PreparedInputsArtifact.payloadBytes(this.lattice.nodes(), this.continents, this.geometryKeys);
		}

		void write(DataOutputStream output) throws IOException {
			output.writeInt(MAGIC);
			output.writeInt(SEMANTIC_VERSION);
			output.writeInt(this.lattice.originX());
			output.writeInt(this.lattice.originZ());
			output.writeInt(this.lattice.spacing());
			output.writeInt(this.lattice.width());
			output.writeInt(this.lattice.height());
			output.writeBoolean(this.lattice.enclosed());
			output.writeInt(this.landNodes);
			output.writeInt(this.units);
			output.writeInt(Float.floatToRawIntBits(this.seaLevel));
			output.writeByte(switch (this.boundary) {
				case LEGACY_CUT -> 1;
				case OWNED_DIVIDE -> 2;
			});
			output.writeInt(this.growth);
			output.writeInt(this.attempts);
			output.writeInt(this.stats.reattachedPoints());
			output.writeInt(this.stats.maximumSteps());
			output.writeInt(this.stats.unrepresentedMisses());
			output.writeInt(this.stats.connectedBeyondLimit());
			output.writeShort(this.continents);
			output.writeShort(this.geometryKeys);
		}

		static Header read(DataInputStream input) throws IOException {
			try {
				if (input.readInt() != MAGIC) throw new ArtifactRejectedException("Prepared-input payload magic is invalid");
				int version = input.readInt();
				if (version != SEMANTIC_VERSION) throw new UnsupportedArtifactVersionException("Prepared input", "payload", version, SEMANTIC_VERSION);
				int x = input.readInt(), z = input.readInt(), spacing = input.readInt(), width = input.readInt(), height = input.readInt();
				int enclosed = input.readUnsignedByte();
				if (enclosed > 1) throw new ArtifactRejectedException("Prepared-input enclosure flag is invalid");
				var lattice = new PreparationLattice(x, z, spacing, width, height, enclosed == 1);
				int land = input.readInt(), units = input.readInt();
				float sea = Float.intBitsToFloat(input.readInt());
				BoundaryMode boundary = switch (input.readUnsignedByte()) {
					case 1 -> BoundaryMode.LEGACY_CUT;
					case 2 -> BoundaryMode.OWNED_DIVIDE;
					default -> throw new ArtifactRejectedException("Prepared-input boundary mode is invalid");
				};
				int growth = input.readInt(), attempts = input.readInt();
				var stats = new SubgridStats(input.readInt(), input.readInt(), input.readInt(), input.readInt());
				return new Header(lattice, land, units, sea, boundary, growth, attempts, stats, input.readUnsignedShort(), input.readUnsignedShort());
			} catch (EOFException truncated) {
				throw new ArtifactRejectedException("Prepared-input header is truncated", truncated);
			} catch (IllegalArgumentException invalid) {
				throw new ArtifactRejectedException("Prepared-input lattice is invalid", invalid);
			}
		}
	}

	private static PreparedInput readNodes(DataInputStream input, Header header, long[] continents) throws IOException {
		int nodes = header.lattice().nodes();
		float[] elevation = new float[nodes], rock = new float[nodes], rain = new float[nodes];
		byte[] kind = new byte[nodes], owned = new byte[nodes];
		ByteBuffer batch = nodeBuffer(nodes);
		int land = 0;
		for (int start = 0; start < nodes;) {
			int end = Math.min(nodes, start + BATCH_NODES);
			input.readFully(batch.array(), 0, (end - start) * NODE_BYTES);
			batch.clear();
			for (int index = start; index < end; index++) {
				elevation[index] = Float.intBitsToFloat(batch.getInt());
				kind[index] = batch.get();
				owned[index] = batch.get();
				rock[index] = Float.intBitsToFloat(batch.getInt());
				rain[index] = Float.intBitsToFloat(batch.getInt());
				requireNode(elevation[index], kind[index], owned[index], rock[index], rain[index], header.boundary());
				if (kind[index] == HydrologyInput.LAND) land++;
			}
			start = end;
		}
		requireLandCount(land, header.landNodes());
		return new PreparedInput(header.lattice(), elevation, kind, owned, rock, rain, continents, land, header.seaLevel(), header.units(),
			header.boundary(), header.growth(), header.attempts(), List.of(), header.stats());
	}

	private static void writeNodes(DataOutputStream output, PreparedInput sample) throws IOException {
		int nodes = sample.lattice().nodes();
		ByteBuffer batch = nodeBuffer(nodes);
		int land = 0;
		for (int start = 0; start < nodes;) {
			int end = Math.min(nodes, start + BATCH_NODES);
			batch.clear();
			for (int index = start; index < end; index++) {
				float elevation = sample.elevation()[index], rock = sample.erodibility()[index], rain = sample.rain()[index];
				byte kind = sample.kind()[index], owned = sample.owned()[index];
				requireNode(elevation, kind, owned, rock, rain, sample.boundaryMode());
				batch.putInt(Float.floatToRawIntBits(elevation)).put(kind).put(owned)
					.putInt(Float.floatToRawIntBits(rock)).putInt(Float.floatToRawIntBits(rain));
				if (kind == HydrologyInput.LAND) land++;
			}
			output.write(batch.array(), 0, batch.position());
			start = end;
		}
		requireLandCount(land, sample.landNodes());
	}

	private static ByteBuffer nodeBuffer(int nodes) {
		return ByteBuffer.allocate(Math.min(nodes, BATCH_NODES) * NODE_BYTES);
	}

	private static long payloadBytes(int nodes, int continents, int geometryKeys) {
		return HEADER_BYTES + (long) nodes * NODE_BYTES + (long) continents * Long.BYTES + (long) geometryKeys * KEY_BYTES;
	}

	private static void addKey(List<ArtifactKey> keys, Set<ArtifactKey> unique, ArtifactKey key) throws ArtifactRejectedException {
		if (key.kind() != ArtifactKind.DOMAIN || key.semanticVersion() != GeodesicOwnershipCodec.SEMANTIC_VERSION || !unique.add(key)) {
			throw new ArtifactRejectedException("Prepared-input geometry keys must be unique current DOMAIN references");
		}
		keys.add(key);
	}

	private static void requireContinent(int index, long prior, long continent) throws ArtifactRejectedException {
		if (index > 0 && continent <= prior) throw new ArtifactRejectedException("Prepared-input river continents must be strictly ascending");
	}

	private static void requireLandCount(int found, int expected) throws ArtifactRejectedException {
		if (found != expected) throw new ArtifactRejectedException("Prepared-input land count differs from its node kinds");
	}

	private static void requireNode(float elevation, byte kind, byte owned, float rock, float rain, BoundaryMode boundary)
		throws ArtifactRejectedException {
		if (!Float.isFinite(elevation) || !Float.isFinite(rock) || rock <= 0f || !Float.isFinite(rain) || rain <= 0f
			|| kind < HydrologyInput.OCEAN || kind > HydrologyInput.UNOWNED_LAND || owned < 0 || owned > 1
			|| (kind != HydrologyInput.OCEAN && kind != HydrologyInput.LAND && owned != 0)
			|| (kind == HydrologyInput.OUTSIDE && boundary == BoundaryMode.OWNED_DIVIDE)
			|| (kind == HydrologyInput.UNOWNED_LAND && boundary == BoundaryMode.LEGACY_CUT)) {
			throw new ArtifactRejectedException("Prepared-input node values or ownership are invalid");
		}
	}
}
