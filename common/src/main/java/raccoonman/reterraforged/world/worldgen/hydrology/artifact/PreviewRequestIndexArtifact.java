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
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendDecision;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendType;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkippedCandidate;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandReport;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.GeodesicCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationLattice;

/** Preview request payload: computation profile, manifest, preparation diagnostics, and the canonical V3 metadata tail. */
public final class PreviewRequestIndexArtifact implements ArtifactSerializer<FluvialPreparationResult> {
	public static final int SEMANTIC_VERSION = 1;
	private static final int DISPATCH_SEMANTIC_VERSION = 3;
	private static final int PROFILED_MEMBER_VERSION = 3;
	private static final int PROFILED_REQUEST_VERSION = 4;
	private static final int MAGIC = 0x52545052;
	private static final int MAXIMUM_BYTES = 16 * 1024 * 1024;
	private static final int MAXIMUM_SKIPS = 256;
	private static final int MAXIMUM_COSTS = 4096;
	private static final int MAXIMUM_TEXT_BYTES = 4096;
	private static final int DOMAIN_ID_BYTES = RasterContainer.DOMAIN_ID_LENGTH;
	private static final int HEADER_BYTES = 4 * Integer.BYTES + Byte.BYTES + ArtifactFingerprint.BYTE_LENGTH;
	private static final int MINIMUM_SKIP_BYTES = 2 * Integer.BYTES + 2 * Byte.BYTES + Short.BYTES;
	private static final int COST_BYTES = DOMAIN_ID_BYTES + 4 * Long.BYTES;
	private static final HydrologyBackendType[] BACKENDS = HydrologyBackendType.values();
	private static final SkipReason[] SKIP_REASONS = SkipReason.values();
	private static final StopReason[] STOP_REASONS = StopReason.values();
	private static final FluvialQuality[] QUALITIES = FluvialQuality.values();

	private final Path storeDirectory;
	private final long worldSeed;
	private final ArtifactFingerprint inputFingerprint;
	private final ArtifactFingerprint shapingFingerprint;
	private final boolean hasDispatch;
	private final ComputationProfile profile;
	private final int version;

	public PreviewRequestIndexArtifact(Path storeDirectory, long worldSeed, ArtifactFingerprint input, ArtifactFingerprint shaping) {
		this(storeDirectory, worldSeed, input, shaping, false, ComputationProfile.STANDARD);
	}

	PreviewRequestIndexArtifact(Path storeDirectory, long worldSeed, ArtifactFingerprint input, ArtifactFingerprint shaping,
		boolean hasDispatch, ComputationProfile profile) {
		this.storeDirectory = Objects.requireNonNull(storeDirectory);
		this.worldSeed = worldSeed;
		this.inputFingerprint = Objects.requireNonNull(input);
		this.shapingFingerprint = Objects.requireNonNull(shaping);
		this.hasDispatch = hasDispatch;
		this.profile = Objects.requireNonNull(profile);
		if (profile.equals(ComputationProfile.STANDARD)) {
			this.version = hasDispatch ? DISPATCH_SEMANTIC_VERSION : SEMANTIC_VERSION;
		} else {
			this.version = hasDispatch ? PROFILED_REQUEST_VERSION : PROFILED_MEMBER_VERSION;
		}
	}

	int version() { return this.version; }

	@Override
	public int maximumPayloadBytes() {
		return MAXIMUM_BYTES;
	}

	@Override
	public byte[] serialize(FluvialPreparationResult value) throws IOException {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		this.writeTo(value, output);
		return output.toByteArray();
	}

	@Override
	public FluvialPreparationResult deserialize(byte[] payload) throws IOException {
		return this.readFrom(new ByteArrayInputStream(payload), payload.length);
	}

	@Override
	public void writeTo(FluvialPreparationResult value, OutputStream stream) throws IOException {
		if (!this.storeDirectory.equals(value.storeDirectory())) {
			throw new ArtifactRejectedException("Preview request index result belongs to another store");
		}
		WorldFluvialManifest.V3 manifest = value.manifest();
		requireReportCount(value.islands().size(), manifest);
		var metadata = value.canonicalLandmasses();
		this.requireCanonicalMetadata(manifest, metadata);
		if (value.elapsedMillis() < 0 || value.skippedCandidates().size() > MAXIMUM_SKIPS
			|| value.resolutionGeodesicCosts().size() > MAXIMUM_COSTS) {
			throw new ArtifactRejectedException("Preview request index diagnostic counts or elapsed time are invalid");
		}

		ArtifactKey key = manifest.key();
		byte[] manifestBytes = this.manifestSerializer(key).serialize(manifest);
		PayloadOutput payload = new PayloadOutput(stream);
		DataOutputStream output = new DataOutputStream(payload);
		output.writeInt(MAGIC);
		output.writeInt(this.version);
		boolean profiled = !this.profile.equals(ComputationProfile.STANDARD);
		if (profiled) this.profile.write(output);
		output.writeByte(key.kind().id());
		output.writeInt(key.semanticVersion());
		output.write(key.fingerprint().bytes());
		output.writeInt(manifestBytes.length);
		output.write(manifestBytes);
		output.writeLong(value.elapsedMillis());
		output.writeByte(value.islands().size());
		for (int index = 0; index < manifest.islandCount(); index++) {
			IslandReport report = value.islands().get(index);
			requireReport(report, manifest.island(index));
			writeReport(output, report);
		}
		output.writeShort(value.skippedCandidates().size());
		for (SkippedCandidate skip : value.skippedCandidates()) writeSkip(output, skip);
		output.writeShort(value.resolutionGeodesicCosts().size());
		for (var entry : new TreeMap<>(value.resolutionGeodesicCosts()).entrySet()) {
			writeDomainId(output, entry.getKey());
			GeodesicCost cost = entry.getValue();
			requireCost(cost);
			output.writeLong(cost.regionsBuilt());
			output.writeLong(cost.landTests());
			output.writeLong(cost.discoveryNanos());
			output.writeLong(cost.multisourceNanos());
		}
		if (this.hasDispatch) {
			var dispatch = value.dispatch();
			if (dispatch == null) throw new ArtifactRejectedException("Preview request is missing its dispatch receipt");
			writeDispatch(output, dispatch);
		}
		try {
			// Every member in this receipt shares the outer profile. The V3 tail carries descriptors and geometry.
			if (!CanonicalLandmassFile.tryWriteV3(output, manifest, metadata, this.profile, payload.remaining)) {
				throw new ArtifactRejectedException("Preview request index exceeds its payload limit");
			}
		} catch (IllegalArgumentException invalid) {
			throw new ArtifactRejectedException("Preview request index canonical metadata is invalid", invalid);
		}
	}

	@Override
	public FluvialPreparationResult readFrom(InputStream source, int payloadLength) throws IOException {
		if (payloadLength < HEADER_BYTES || payloadLength > this.maximumPayloadBytes()) {
			throw new ArtifactRejectedException("Preview request index payload length is invalid");
		}
		var frame = new ArtifactStreams.BoundedInput(source, payloadLength);
		DataInputStream input = new DataInputStream(frame);
		try {
			if (input.readInt() != MAGIC) throw new ArtifactRejectedException("Preview request index magic is invalid");
			int version = input.readInt();
			if (version != this.version) {
				throw new UnsupportedArtifactVersionException("Preview request index", "payload", version, this.version);
			}
			boolean profiled = !this.profile.equals(ComputationProfile.STANDARD);
			if (profiled) {
				var profile = ComputationProfile.read(input);
				profile.requireSupported("Preview request index");
				if (!profile.equals(this.profile)) throw new ArtifactRejectedException("Preview request index has a different computation profile");
			}
			var manifest = this.readManifest(input, frame);
			long elapsedMillis = input.readLong();
			if (elapsedMillis < 0) throw new ArtifactRejectedException("Preview request index elapsed time is invalid");
			int reportCount = input.readUnsignedByte();
			requireReportCount(reportCount, manifest);
			var reports = new ArrayList<IslandReport>(reportCount);
			for (int index = 0; index < reportCount; index++) {
				IslandReport report = readReport(input, frame);
				requireReport(report, manifest.island(index));
				reports.add(report);
			}
			List<SkippedCandidate> skipped = readSkips(input, frame);
			Map<String, GeodesicCost> costs = readCosts(input, frame);
			var dispatch = this.hasDispatch ? readDispatch(input) : null;
			Map<String, CanonicalLandmassFile.Prepared> metadata = CanonicalLandmassFile.read(frame, manifest);
			if (profiled) metadata = withProfile(metadata, this.profile);
			this.requireCanonicalMetadata(manifest, metadata);
			if (frame.remaining() != 0) throw new EOFException();
			return new FluvialPreparationResult(this.storeDirectory, manifest, reports, elapsedMillis, skipped, metadata, costs, dispatch);
		} catch (EOFException truncated) {
			throw new ArtifactRejectedException("Preview request index payload is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new ArtifactRejectedException("Preview request index payload is invalid", invalid);
		}
	}

	private static Map<String, CanonicalLandmassFile.Prepared> withProfile(Map<String, CanonicalLandmassFile.Prepared> metadata,
		ComputationProfile profile) {
		var result = new LinkedHashMap<String, CanonicalLandmassFile.Prepared>();
		metadata.forEach((id, prepared) -> result.put(id,
			new CanonicalLandmassFile.Prepared(prepared.descriptor(), prepared.nodeBudget(), prepared.geometryKeys(), profile)));
		return result;
	}

	private static void writeDispatch(DataOutputStream output, FluvialPreparationDispatch dispatch) throws IOException {
		output.writeByte(dispatch.requestedCount());
		output.writeByte(dispatch.verifiedCount());
		output.writeInt(dispatch.timeBudgetSeconds());
		output.writeByte(dispatch.stopReason().ordinal());
		output.writeBoolean(dispatch.neighborDiscoveryComplete());
		output.writeByte(dispatch.deferredIslands().size());
		for (var island : dispatch.deferredIslands()) {
			writeDomainId(output, island.domainId());
			output.writeInt(island.anchorX());
			output.writeInt(island.anchorZ());
			output.writeByte(island.quality().ordinal());
		}
	}

	private static FluvialPreparationDispatch readDispatch(DataInputStream input) throws IOException {
		int requested = input.readUnsignedByte();
		int verified = input.readUnsignedByte();
		int seconds = input.readInt();
		int reason = input.readUnsignedByte();
		int complete = input.readUnsignedByte();
		int count = input.readUnsignedByte();
		if (complete > 1 || reason >= STOP_REASONS.length || count > FluvialPreparationDispatch.MAXIMUM_DEFERRED_ISLANDS) {
			throw new ArtifactRejectedException("Preview request dispatch stop reason or deferred count is invalid");
		}
		var deferred = new ArrayList<DeferredIsland>(count);
		for (int index = 0; index < count; index++) {
			String id = readDomainId(input);
			int x = input.readInt();
			int z = input.readInt();
			int quality = input.readUnsignedByte();
			if (quality >= QUALITIES.length) throw new ArtifactRejectedException("Preview request deferred quality is invalid");
			deferred.add(new DeferredIsland(id, x, z, QUALITIES[quality]));
		}
		return new FluvialPreparationDispatch(requested, verified, seconds, STOP_REASONS[reason], deferred, complete == 1);
	}

	private WorldFluvialManifestSerializer.V3 manifestSerializer(ArtifactKey key) {
		return new WorldFluvialManifestSerializer.V3(key, this.worldSeed, this.inputFingerprint, this.shapingFingerprint);
	}

	private WorldFluvialManifest.V3 readManifest(DataInputStream input, ArtifactStreams.BoundedInput frame) throws IOException {
		int kind = input.readUnsignedByte();
		int version = input.readInt();
		if (kind != ArtifactKind.MANIFEST.id() || version != WorldFluvialManifest.V3.SEMANTIC_VERSION) {
			throw new ArtifactRejectedException("Preview request index does not reference a V3 manifest key");
		}
		ArtifactKey key = new ArtifactKey(ArtifactKind.MANIFEST, version, RasterContainer.readFingerprint(input));
		int length = input.readInt();
		if (length < 1 || length > WorldFluvialManifestSerializer.V3.MAXIMUM_PAYLOAD_BYTES || length > frame.remaining()) {
			throw new ArtifactRejectedException("Preview request index embedded manifest length is invalid");
		}
		byte[] manifest = new byte[length];
		input.readFully(manifest);
		return this.manifestSerializer(key).deserialize(manifest);
	}

	private static void requireReportCount(int count, WorldFluvialManifest.V3 manifest) throws ArtifactRejectedException {
		if (count != manifest.islandCount()) throw new ArtifactRejectedException("Preview request index report count differs from the manifest");
	}

	private static void requireReport(IslandReport report, IslandEntryV3 island) throws ArtifactRejectedException {
		if (!island.domainId().equals(report.domainId())) {
			throw new ArtifactRejectedException("Preview request index report names another manifest island");
		}
		PreparationLattice lattice = report.lattice();
		if (lattice == null || lattice.originX() != island.originX() || lattice.originZ() != island.originZ()
			|| lattice.spacing() != island.spacing() || lattice.width() != island.width() || lattice.height() != island.height()
			|| lattice.enclosed() != island.enclosed()) {
			throw new ArtifactRejectedException("Preview request index report lattice differs from its manifest island");
		}
		if (!island.storedFormHash().equals(report.storedFormHash()) || report.inputContentHash() == null) {
			throw new ArtifactRejectedException("Preview request index report digests are missing or differ from the manifest");
		}
		int nodes = lattice.nodes();
		if (report.landNodes() < 0 || report.landNodes() > nodes || report.excludedNodes() < 0 || report.excludedNodes() > nodes
			|| report.ownedNodes() < 0 || report.ownedNodes() > nodes || report.unitsPerNormalized() < 1 || !Double.isFinite(report.seaLevel())
			|| report.backend() == null || report.growthSteps() < 0 || report.rasterBytes() < 0 || report.vectorsBytes() < 0
			|| report.sampleMillis() < 0 || report.solveMillis() < 0 || report.writeMillis() < 0 || report.verifyMillis() < 0
			|| report.coverageMillis() < 0 || report.isletDiscoveryMillis() < 0 || report.resolveGeodesicMillis() < 0
			|| report.geodesicMillis() < 0) {
			throw new ArtifactRejectedException("Preview request index report counts or timings are invalid");
		}
	}

	private static void writeReport(DataOutputStream output, IslandReport report) throws IOException {
		writeDomainId(output, report.domainId());
		PreparationLattice lattice = report.lattice();
		output.writeInt(lattice.originX());
		output.writeInt(lattice.originZ());
		output.writeInt(lattice.spacing());
		output.writeInt(lattice.width());
		output.writeInt(lattice.height());
		output.writeBoolean(lattice.enclosed());
		output.writeInt(report.landNodes());
		output.writeInt(report.excludedNodes());
		output.writeInt(report.ownedNodes());
		output.writeInt(report.unitsPerNormalized());
		output.writeDouble(report.seaLevel());
		HydrologyBackendDecision backend = report.backend();
		output.writeByte(backend.requested().ordinal());
		output.writeByte(backend.used().ordinal());
		output.writeBoolean(backend.fallback());
		writeText(output, backend.detail());
		output.write(report.inputContentHash().bytes());
		output.write(report.storedFormHash().bytes());
		output.writeLong(report.sampleMillis());
		output.writeLong(report.solveMillis());
		output.writeLong(report.writeMillis());
		output.writeLong(report.verifyMillis());
		output.writeLong(report.rasterBytes());
		output.writeLong(report.vectorsBytes());
		output.writeInt(report.growthSteps());
		output.writeLong(report.coverageMillis());
		output.writeLong(report.isletDiscoveryMillis());
		output.writeLong(report.resolveGeodesicMillis());
		output.writeLong(report.geodesicMillis());
	}

	private static IslandReport readReport(DataInputStream input, ArtifactStreams.BoundedInput frame) throws IOException {
		String domainId = readDomainId(input);
		var lattice = new PreparationLattice(input.readInt(), input.readInt(), input.readInt(), input.readInt(), input.readInt(), readFlag(input));
		int land = input.readInt(), excluded = input.readInt(), owned = input.readInt(), units = input.readInt();
		double seaLevel = input.readDouble();
		int requested = input.readUnsignedByte(), used = input.readUnsignedByte();
		if (requested >= BACKENDS.length || used >= BACKENDS.length) {
			throw new ArtifactRejectedException("Preview request index backend type is invalid");
		}
		var backend = new HydrologyBackendDecision(BACKENDS[requested], BACKENDS[used], readFlag(input), readText(input, frame));
		ArtifactFingerprint provenance = RasterContainer.readFingerprint(input), storedForm = RasterContainer.readFingerprint(input);
		return new IslandReport(domainId, lattice, land, excluded, owned, units, seaLevel, backend, provenance, storedForm,
			input.readLong(), input.readLong(), input.readLong(), input.readLong(), input.readLong(), input.readLong(),
			input.readInt(), input.readLong(), input.readLong(), input.readLong(), input.readLong());
	}

	private static void writeSkip(DataOutputStream output, SkippedCandidate skip) throws IOException {
		output.writeInt(skip.x());
		output.writeInt(skip.z());
		output.writeBoolean(skip.domainId() != null);
		if (skip.domainId() != null) writeDomainId(output, skip.domainId());
		output.writeByte(skip.reason().ordinal());
		writeText(output, skip.detail());
	}

	private static List<SkippedCandidate> readSkips(DataInputStream input, ArtifactStreams.BoundedInput frame) throws IOException {
		int count = input.readUnsignedShort();
		if (count > MAXIMUM_SKIPS || count > frame.remaining() / MINIMUM_SKIP_BYTES) {
			throw new ArtifactRejectedException("Preview request index skip count is invalid");
		}
		var skipped = new ArrayList<SkippedCandidate>(count);
		for (int index = 0; index < count; index++) {
			int x = input.readInt(), z = input.readInt();
			String domainId = readFlag(input) ? readDomainId(input) : null;
			int reason = input.readUnsignedByte();
			if (reason >= SKIP_REASONS.length) throw new ArtifactRejectedException("Preview request index skip reason is invalid");
			skipped.add(new SkippedCandidate(x, z, domainId, SKIP_REASONS[reason], readText(input, frame)));
		}
		return skipped;
	}

	private static Map<String, GeodesicCost> readCosts(DataInputStream input, ArtifactStreams.BoundedInput frame) throws IOException {
		int count = input.readUnsignedShort();
		if (count > MAXIMUM_COSTS || count > frame.remaining() / COST_BYTES) {
			throw new ArtifactRejectedException("Preview request index geodesic cost count is invalid");
		}
		var costs = new LinkedHashMap<String, GeodesicCost>();
		String previous = null;
		for (int index = 0; index < count; index++) {
			String domain = readDomainId(input);
			if (previous != null && previous.compareTo(domain) >= 0) {
				throw new ArtifactRejectedException("Preview request index geodesic cost IDs must be unique and ordered");
			}
			var cost = new GeodesicCost(input.readLong(), input.readLong(), input.readLong(), input.readLong());
			requireCost(cost);
			costs.put(domain, cost);
			previous = domain;
		}
		return costs;
	}

	private static void requireCost(GeodesicCost cost) throws ArtifactRejectedException {
		if (cost.regionsBuilt() < 0 || cost.landTests() < 0 || cost.discoveryNanos() < 0 || cost.multisourceNanos() < 0) {
			throw new ArtifactRejectedException("Preview request index geodesic cost is invalid");
		}
	}

	private void requireCanonicalMetadata(WorldFluvialManifest.V3 manifest, Map<String, CanonicalLandmassFile.Prepared> metadata)
		throws ArtifactRejectedException {
		if (metadata.size() != manifest.islandCount()) {
			throw new ArtifactRejectedException("Preview request index canonical metadata does not cover every manifest island");
		}
		String preset = null;
		for (IslandEntryV3 island : manifest.islands()) {
			var prepared = metadata.get(island.domainId());
			if (prepared == null || prepared.geometryKeys().isEmpty()) {
				throw new ArtifactRejectedException("Preview request index canonical metadata lacks island geometry");
			}
			if (!prepared.profile().equals(this.profile)) {
				throw new ArtifactRejectedException("Preview request index canonical metadata disagrees with the computation profile");
			}
			String islandPreset = prepared.descriptor().presetFingerprint().value();
			if (!ArtifactFingerprint.parse(islandPreset).value().equals(islandPreset) || (preset != null && !preset.equals(islandPreset))) {
				throw new ArtifactRejectedException("Preview request index canonical metadata has inconsistent domain presets");
			}
			preset = islandPreset;
		}
	}

	private static boolean readFlag(DataInputStream input) throws IOException {
		int value = input.readUnsignedByte();
		if (value > 1) throw new ArtifactRejectedException("Preview request index flag is invalid");
		return value == 1;
	}

	private static void writeDomainId(DataOutputStream output, String domain) throws IOException {
		requireDomainId(domain);
		output.write(domain.getBytes(StandardCharsets.US_ASCII));
	}

	private static String readDomainId(DataInputStream input) throws IOException {
		byte[] bytes = new byte[DOMAIN_ID_BYTES];
		input.readFully(bytes);
		String domain = new String(bytes, StandardCharsets.US_ASCII);
		requireDomainId(domain);
		return domain;
	}

	private static void requireDomainId(String domain) throws ArtifactRejectedException {
		if (!RasterContainer.validDomainId(domain)) throw new ArtifactRejectedException("Preview request index domain ID is invalid");
	}

	private static void writeText(DataOutputStream output, String detail) throws IOException {
		if (detail.length() > MAXIMUM_TEXT_BYTES) throw new ArtifactRejectedException("Preview request index text length is invalid");
		ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(detail));
		int length = bytes.remaining();
		if (length > MAXIMUM_TEXT_BYTES) throw new ArtifactRejectedException("Preview request index text length is invalid");
		byte[] encoded = new byte[length];
		bytes.get(encoded);
		output.writeShort(length);
		output.write(encoded);
	}

	private static String readText(DataInputStream input, ArtifactStreams.BoundedInput frame) throws IOException {
		int length = input.readUnsignedShort();
		if (length > MAXIMUM_TEXT_BYTES || length > frame.remaining()) {
			throw new ArtifactRejectedException("Preview request index text length is invalid");
		}
		byte[] bytes = new byte[length];
		input.readFully(bytes);
		return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
	}

	private static final class PayloadOutput extends OutputStream {
		private final OutputStream stream;
		private int remaining = MAXIMUM_BYTES;

		private PayloadOutput(OutputStream stream) { this.stream = stream; }

		@Override
		public void write(int value) throws IOException {
			this.reserve(1);
			this.stream.write(value);
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			this.reserve(length);
			this.stream.write(bytes, offset, length);
		}

		@Override
		public void flush() throws IOException {
			this.stream.flush();
		}

		private void reserve(int length) throws ArtifactRejectedException {
			if (length > this.remaining) throw new ArtifactRejectedException("Preview request index exceeds its payload limit");
			this.remaining -= length;
		}
	}
}
