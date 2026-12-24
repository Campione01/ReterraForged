package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactCompressionRegistry;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLandFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

public final class WorldFluvialBundleVerifier {
	private static final String ZIP_PREFIX = WorldFluvialBinding.BUNDLE_DIRECTORY + "/";
	public static final long MAXIMUM_BUNDLE_BYTES = 4L << 30;
	public static final long MAXIMUM_DECODED_BYTES = 8L << 30;
	private static final int MAXIMUM_FILES = 2 + 1 + 3 * WorldFluvialManifestV4.MAXIMUM_ISLANDS
		+ CanonicalLandmassFile.MAXIMUM_V4_GEOMETRY_REFERENCES;

	private WorldFluvialBundleVerifier() {
	}

	public static WorldFluvialBinding requireZip(Path zip, long expectedSeed, String expectedDimensionId,
		ArtifactFingerprint expectedInputFingerprint, ArtifactFingerprint expectedSettingsFingerprint) throws IOException {
		return requireZip(zip, expectedSeed, expectedDimensionId, expectedInputFingerprint, expectedSettingsFingerprint,
			HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW);
	}

	public static WorldFluvialBinding requireZip(Path zip, long expectedSeed, String expectedDimensionId,
		ArtifactFingerprint expectedInputFingerprint, ArtifactFingerprint expectedSettingsFingerprint,
		ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		if (Files.isRegularFile(zip) && Files.size(zip) > MAXIMUM_BUNDLE_BYTES) throw new IOException("Datapack ZIP exceeds 4 GiB");
		try (ZipFile file = open(zip)) {
			Map<String, ZipEntry> entries = bundleEntries(file);
			ZipEntry entry = entries.get(WorldFluvialBinding.FILE_NAME);
			if (entry == null) throw new IOException("REALISTIC datapack is missing its world fluvial binding");
			WorldFluvialBinding binding;
			try (InputStream input = new ZipEntryInput(file, entry)) {
				binding = WorldFluvialBinding.read(input);
			}
			binding.requireIdentity(expectedSeed, expectedDimensionId, expectedInputFingerprint, expectedSettingsFingerprint);
			verifyBundle(entries.keySet(), binding, name -> {
				ZipEntry artifact = entries.get(name);
				if (artifact == null) throw new IOException("World fluvial ZIP bundle is missing " + name);
				return new ZipEntryInput(file, artifact);
			}, codecs, limits);
			return binding;
		}
	}

	public static void requireAbsent(Path zip) throws IOException {
		try (ZipFile file = open(zip)) {
			for (var entries = file.entries(); entries.hasMoreElements();) {
				String name = entries.nextElement().getName();
				if (isBundlePath(name)) throw new IOException("Non-REALISTIC datapack contains a stale fluvial bundle");
			}
		}
	}

	private static Map<String, ZipEntry> bundleEntries(ZipFile file) throws IOException {
		Map<String, ZipEntry> found = new HashMap<>();
		boolean explicitDirectory = false;
		for (var entries = file.entries(); entries.hasMoreElements();) {
			ZipEntry entry = entries.nextElement();
			String name = entry.getName();
			if (!isBundlePath(name)) continue;
			if (ZIP_PREFIX.equals(name) && !explicitDirectory && entry.getSize() == 0) {
				explicitDirectory = true;
				continue;
			}
			if (!name.startsWith(ZIP_PREFIX) || entry.isDirectory() || name.indexOf('/', ZIP_PREFIX.length()) >= 0
				|| found.size() >= MAXIMUM_FILES + 1 || found.putIfAbsent(name.substring(ZIP_PREFIX.length()), entry) != null) {
				throw new IOException("World fluvial ZIP bundle contains a duplicate or unexpected entry: " + name);
			}
		}
		return found;
	}

	private static boolean isBundlePath(String name) {
		return name.equals(WorldFluvialBinding.BUNDLE_DIRECTORY) || name.startsWith(ZIP_PREFIX);
	}

	private static ZipFile open(Path zip) throws IOException {
		if (!Files.isRegularFile(zip)) throw new IOException("Datapack ZIP does not exist: " + zip);
		return new ZipFile(zip.toFile());
	}

	// The binding, its artifacts, and at most one identity file with the geometry it names.
	private static void requireMinimalBundle(Set<String> actual, WorldFluvialBinding binding, WorldFluvialManifest.V3 manifest, Set<ArtifactKey> geometry)
		throws IOException {
		Set<String> expected = new HashSet<>();
		expected.add(WorldFluvialBinding.FILE_NAME);
		for (ArtifactKey key : binding.artifactKeys()) expected.add(key.fileName());
		for (var island : manifest.islands()) if (island.rills() != null) expected.add(island.rills().fileName());
		if (actual.contains(CanonicalLandmassFile.FILE_NAME)) {
			if (actual.contains(CoarseLandFile.FILE_NAME)) throw new IOException("World fluvial bundle has two identity metadata files");
			expected.add(CanonicalLandmassFile.FILE_NAME);
			for (ArtifactKey key : geometry) expected.add(key.fileName());
		} else if (actual.contains(CoarseLandFile.FILE_NAME)) {
			expected.add(CoarseLandFile.FILE_NAME);
		}
		if (!actual.equals(expected)) throw new IOException("World fluvial bundle is not the minimal referenced artifact set");
	}

	private static void verifyCoarseLand(InputStream input, WorldFluvialManifest.V3 manifest) throws IOException {
		byte[] encoded = input.readNBytes(CoarseLandFile.MAXIMUM_BYTES + 1);
		if (input.read() != -1) throw new IOException("World fluvial coarse land file is too long");
		CoarseLandFile.parse(encoded, manifest);
	}

	static void verifyBundle(Set<String> actual, WorldFluvialBinding binding, ArtifactSource source, ArtifactCompressionRegistry codecs, ArtifactLimits limits)
		throws IOException {
		if (binding.transportIdentity() != null) {
			VerifiedV4 verified = readV4(actual, binding, source, codecs, limits);
			var geometry = new GeometryReferences(verified.canonical().prepared());
			for (var ref : verified.canonical().geometry().values()) {
				geometry.verify(readGeometry(source, ref.key(), binding.worldSeed(), geometry.preset, codecs, bound(ref, limits), ref));
			}
			geometry.requireAnchors();
			for (var island : verified.manifest().islands()) {
				verifyV4Headers(verified.manifest(), island, verified.canonical().prepared().get(island.domainId()).profile(),
					source, codecs, limits);
			}
			return;
		}
		WorldFluvialManifest.V3 manifest = verifyManifest(binding, source, codecs, limits);
		if (!actual.contains(CanonicalLandmassFile.FILE_NAME)) requireMinimalBundle(actual, binding, manifest, Set.of());
		if (actual.contains(CanonicalLandmassFile.FILE_NAME)) {
			GeometryReferences geometry;
			try (InputStream input = source.open(CanonicalLandmassFile.FILE_NAME)) {
				geometry = new GeometryReferences(CanonicalLandmassFile.read(input, manifest));
			}
			requireMinimalBundle(actual, binding, manifest, geometry.keys());
			for (ArtifactKey key : geometry.keys()) {
				geometry.verify(readGeometry(source, key, manifest.worldSeed(), geometry.preset, codecs, limits));
			}
			geometry.requireAnchors();
		} else if (actual.contains(CoarseLandFile.FILE_NAME)) {
			try (InputStream input = source.open(CoarseLandFile.FILE_NAME)) {
				verifyCoarseLand(input, manifest);
			}
		}
		verifyStoredArtifacts(manifest, source, codecs, limits);
	}

	record VerifiedV4(WorldFluvialManifestV4 manifest, CanonicalLandmassFile.V4 canonical,
		@Nullable PreparationDispatchFile.Checked dispatch) {}

	/** Bind the exact resource set and sum its declared lengths before opening any island payload. */
	static VerifiedV4 readV4(Set<String> actual, WorldFluvialBinding binding, ArtifactSource source, ArtifactCompressionRegistry codecs,
		ArtifactLimits limits) throws IOException {
		var serializer = WorldFluvialManifestV4.serializer(binding.manifestKey());
		int manifestMaximum = Math.min(limits.maximumUncompressedBytes(), serializer.maximumPayloadBytes());
		var payload = new PayloadPrefix(manifestMaximum);
		var manifestHeader = verifyArtifact(source, binding.manifestKey(), codecs, new ArtifactLimits(limits.maximumEncodedBytes(), manifestMaximum), payload);
		var manifest = serializer.deserialize(payload.bytes());
		binding.requireManifest(manifest);
		CanonicalLandmassFile.V4 canonical;
		long metadataBytes;
		try (var input = new CountingSource(source.open(CanonicalLandmassFile.FILE_NAME))) {
			canonical = CanonicalLandmassFile.readV4(input, manifest);
			metadataBytes = input.bytes;
		}
		Set<String> expected = new HashSet<>();
		expected.add(WorldFluvialBinding.FILE_NAME);
		expected.add(CanonicalLandmassFile.FILE_NAME);
		for (var key : binding.artifactKeys()) expected.add(key.fileName());
		for (var island : manifest.islands()) if (island.rills() != null) expected.add(island.rills().key().fileName());
		for (var key : canonical.geometry().keySet()) expected.add(key.fileName());
		if (expected.size() > MAXIMUM_FILES) throw new IOException("World fluvial bundle has too many referenced resources");
		boolean hasDispatch = actual != null && actual.contains(PreparationDispatchFile.FILE_NAME);
		if (hasDispatch) expected.add(PreparationDispatchFile.FILE_NAME);
		if (actual != null && !expected.equals(actual)) {
			throw new IOException("World fluvial bundle differs from its referenced resource set");
		}

		PreparationDispatchFile.Checked dispatch = null;
		int dispatchBytes = 0;
		if (hasDispatch) {
			try (var input = source.open(PreparationDispatchFile.FILE_NAME)) {
				dispatch = PreparationDispatchFile.read(input, PreparationDispatchFile.identity(binding, manifest, canonical.prepared()));
				dispatchBytes = dispatch.bytes().length;
			}
		}
		long bindingBytes = binding.serialize().length;
		long manifestBytes = ArtifactStreams.HEADER_BYTES + (long) manifestHeader.encodedLength();
		long transportBytes = bindingBytes + metadataBytes + manifestBytes + dispatchBytes;
		long decodedBytes = bindingBytes + metadataBytes + manifestHeader.uncompressedLength() + dispatchBytes;
		var refs = new ArrayList<>(canonical.geometry().values());
		for (var island : manifest.islands()) {
			refs.add(island.raster());
			refs.add(island.vectors());
			if (island.rills() != null) refs.add(island.rills());
		}
		for (var ref : refs) {
			bound(ref, limits);
			transportBytes += ArtifactStreams.HEADER_BYTES + (long) ref.encodedBytes();
			decodedBytes += ref.decodedBytes();
		}
		if (transportBytes > MAXIMUM_BUNDLE_BYTES) {
			throw new HydrologyDatapackExport.Refusal(ExportResult.Limit.BUNDLE_BYTES, transportBytes, MAXIMUM_BUNDLE_BYTES);
		}
		if (decodedBytes > MAXIMUM_DECODED_BYTES) {
			throw new HydrologyDatapackExport.Refusal(ExportResult.Limit.DECODED_BYTES, decodedBytes, MAXIMUM_DECODED_BYTES);
		}
		return new VerifiedV4(manifest, canonical, dispatch);
	}

	static ArtifactLimits bound(WorldFluvialManifestV4.EnvelopeRef ref, ArtifactLimits limits) throws IOException {
		if (ref.encodedBytes() > limits.maximumEncodedBytes()
			|| ref.decodedBytes() > limits.forArtifact(ref.key(), ref.codec()).maximumUncompressedBytes()) {
			throw new IOException("World fluvial artifact exceeds its size limit: " + ref.key().fileName());
		}
		return new ArtifactLimits(Math.max(1, ref.encodedBytes()), Math.max(1, ref.decodedBytes()));
	}

	static void requireEnvelope(WorldFluvialManifestV4.EnvelopeRef ref, ArtifactStreams.Header actual) throws IOException {
		if (!ref.equals(WorldFluvialManifestV4.EnvelopeRef.of(actual))) {
			throw new IOException("World fluvial envelope differs from its manifest proof: " + ref.key().fileName());
		}
	}

	private static void verifyV4Headers(WorldFluvialManifestV4 manifest, WorldFluvialManifestV4.Island island, ComputationProfile profile,
		ArtifactSource source, ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		var rasterPayload = new PayloadPrefix(RasterContainer.MAXIMUM_HEADER_BYTES);
		requireEnvelope(island.raster(), verifyArtifact(source, island.raster().key(), codecs, bound(island.raster(), limits), rasterPayload));
		var raster = RasterContainer.readHeader(rasterPayload.input());
		raster.profile().requireSupported("World fluvial raster of island " + island.domainId());
		var lattice = island.lattice();
		StoredFormFiles.requireReadableProducer("World fluvial raster of island " + island.domainId(),
			raster.storedFormVersion(), raster.prodAlgorithmVersion());
		if (!raster.domainId().equals(island.domainId()) || !raster.storedFormHash().equals(island.storedFormHash())
			|| raster.originX() != lattice.originX() || raster.originZ() != lattice.originZ() || raster.width() != lattice.width()
			|| raster.height() != lattice.height() || raster.spacing() != lattice.spacing()
			|| raster.unitsPerNormalized() != manifest.identity().unitsPerNormalized() || raster.seaLevel() != manifest.identity().seaLevel()) {
			throw new IOException("World fluvial raster differs from the advertised coverage: " + island.domainId());
		}
		if (!profile.equals(raster.profile())) {
			throw new IOException("World fluvial raster differs from the advertised computation profile: " + island.domainId());
		}
		var identity = manifest.identity();
		var rasterFingerprint = StoredFormFiles.rasterFingerprint(identity.seed(), identity.terrain(), identity.shaping(), raster);
		if (!rasterFingerprint.equals(island.raster().key().fingerprint())) {
			throw new IOException("World fluvial raster key differs from its computation profile or stored form: " + island.domainId());
		}
		var vectorsPayload = new PayloadPrefix(VectorsArtifactSerializer.MAXIMUM_HEADER_BYTES);
		requireEnvelope(island.vectors(), verifyArtifact(source, island.vectors().key(), codecs, bound(island.vectors(), limits), vectorsPayload));
		var vectors = VectorsArtifactSerializer.readHeader(vectorsPayload.input());
		if (!vectors.domainId().equals(island.domainId()) || !vectors.rasterFingerprint().equals(rasterFingerprint)
			|| !island.vectors().key().fingerprint().equals(HydrologyArtifactFingerprints.vectors(rasterFingerprint, island.storedFormHash()))) {
			throw new IOException("World fluvial vectors differ from their advertised raster: " + island.domainId());
		}
		readRills(source, island, codecs, limits);
	}

	static RillPlan readRills(ArtifactSource source, WorldFluvialManifestV4.Island island, ArtifactCompressionRegistry codecs, ArtifactLimits limits)
		throws IOException {
		var ref = island.rills();
		if (ref == null) return RillPlan.EMPTY;
		try (var input = source.open(ref.key().fileName())) {
			return ArtifactStreams.readVerified(input, ref.key(), codecs, bound(ref, limits),
				new RillPlanArtifact(ref.key(), island.domainId(), island.storedFormHash()), header -> requireEnvelope(ref, header));
		}
	}

	private static final class CountingSource extends FilterInputStream {
		private long bytes;

		private CountingSource(InputStream source) {
			super(source);
		}

		@Override
		public int read() throws IOException {
			int value = super.read();
			if (value >= 0) this.bytes++;
			return value;
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			int read = super.read(bytes, offset, length);
			if (read > 0) this.bytes += read;
			return read;
		}
	}

	private static WorldFluvialManifest.V3 verifyManifest(WorldFluvialBinding binding, ArtifactSource source, ArtifactCompressionRegistry codecs,
		ArtifactLimits limits) throws IOException {
		int manifestLimit = WorldFluvialManifestSerializer.V3.MAXIMUM_PAYLOAD_BYTES;
		ArtifactLimits manifestLimits = new ArtifactLimits(limits.maximumEncodedBytes(), Math.min(limits.maximumUncompressedBytes(), manifestLimit));
		PayloadPrefix manifestPayload = new PayloadPrefix(manifestLimits.maximumUncompressedBytes());
		verifyArtifact(source, binding.manifestKey(), codecs, manifestLimits, manifestPayload);
		WorldFluvialManifest.V3 manifest = new WorldFluvialManifestSerializer.V3(binding.manifestKey(), binding.worldSeed(), binding.inputFingerprint(),
			binding.settingsFingerprint()).deserialize(manifestPayload.bytes());
		binding.requireManifest(manifest);
		return manifest;
	}

	private static void verifyStoredArtifacts(WorldFluvialManifest.V3 manifest, ArtifactSource source, ArtifactCompressionRegistry codecs, ArtifactLimits limits)
		throws IOException {
		RasterContainer.Header firstHeader = null;
		for (WorldFluvialManifest.IslandEntryV3 island : manifest.islands()) {
			PayloadPrefix rasterPayload = new PayloadPrefix(RasterContainer.MAXIMUM_HEADER_BYTES);
			ArtifactStreams.Header rasterEnvelope = verifyArtifact(source, island.rasterKey(), codecs, limits, rasterPayload);
			if (rasterEnvelope.codec() != CompressionCodec.NONE) throw new IOException("World fluvial raster envelope must use NONE");
			RasterContainer.Header raster = RasterContainer.readHeader(rasterPayload.input());
			requireRaster(manifest, island, raster);
			if (firstHeader == null) {
				firstHeader = raster;
			} else if (firstHeader.unitsPerNormalized() != raster.unitsPerNormalized() || firstHeader.seaLevel() != raster.seaLevel()) {
				throw new IOException("World fluvial raster world scale or sea level differs between islands");
			}

			PayloadPrefix vectorsPayload = new PayloadPrefix(VectorsArtifactSerializer.MAXIMUM_HEADER_BYTES);
			ArtifactStreams.Header vectorsEnvelope = verifyArtifact(source, island.vectorsKey(), codecs, limits, vectorsPayload);
			if (vectorsEnvelope.codec() != CompressionCodec.DEFLATE) throw new IOException("World fluvial vectors envelope must use DEFLATE");
			VectorsArtifactSerializer.Header vectors = VectorsArtifactSerializer.readHeader(vectorsPayload.input());
			ArtifactFingerprint expectedVectors = HydrologyArtifactFingerprints.vectors(island.rasterFingerprint(), island.storedFormHash());
			if (!vectors.domainId().equals(island.domainId()) || !vectors.rasterFingerprint().equals(island.rasterFingerprint())
				|| !island.vectorsFingerprint().equals(expectedVectors)) {
				throw new IOException("World fluvial vectors do not match the raster for island " + island.domainId());
			}
			ArtifactKey rills = island.rills();
			if (rills != null) {
				try (var input = source.open(rills.fileName())) {
					ArtifactStreams.readVerified(input, rills, codecs, limits, new RillPlanArtifact(rills, island.domainId(), island.storedFormHash()),
						header -> {
							if (header.codec() != CompressionCodec.NONE) throw new IOException("World fluvial rill envelope must use NONE");
						});
				}
			}
		}
	}

	/** Checks the complete geometry payload after its envelope, without retaining every region at once. */
	static GeodesicOwnership readGeometry(ArtifactSource source, ArtifactKey key, long seed, IslandDomainFingerprint preset,
		ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		return readGeometry(source, key, seed, preset, codecs, limits, null);
	}

	static GeodesicOwnership readGeometry(ArtifactSource source, ArtifactKey key, long seed, IslandDomainFingerprint preset,
		ArtifactCompressionRegistry codecs, ArtifactLimits limits, WorldFluvialManifestV4.EnvelopeRef expected) throws IOException {
		ArtifactLimits bounded = new ArtifactLimits(limits.maximumEncodedBytes(), Math.min(limits.maximumUncompressedBytes(), GeodesicOwnershipCodec.MAXIMUM_BYTES));
		try (InputStream input = source.open(key.fileName())) {
			return ArtifactStreams.readVerified(input, key, codecs, bounded, new GeodesicOwnershipCodec(key, seed, preset), header -> {
				if (expected != null) requireEnvelope(expected, header);
			});
		}
	}

	static final class GeometryReferences {
		private final Map<ArtifactKey, List<HydrologyDomainDescriptor>> owners = new LinkedHashMap<>();
		private final Set<HydrologyDomainId> missingAnchors = new HashSet<>();
		private final IslandDomainFingerprint preset;

		GeometryReferences(Map<String, CanonicalLandmassFile.Prepared> prepared) throws IOException {
			this.preset = prepared.values().iterator().next().descriptor().presetFingerprint();
			for (var island : prepared.values()) {
				var descriptor = island.descriptor();
				if (!this.preset.equals(descriptor.presetFingerprint()) || island.geometryKeys().isEmpty()) {
					throw new IOException("Canonical bundle geometry is missing or belongs to another preset for " + descriptor.id().value());
				}
				this.missingAnchors.add(descriptor.id());
				for (ArtifactKey key : island.geometryKeys()) this.owners.computeIfAbsent(key, ignored -> new ArrayList<>()).add(descriptor);
			}
		}

		Set<ArtifactKey> keys() { return this.owners.keySet(); }

		void verify(GeodesicOwnership geometry) throws IOException {
			for (var descriptor : this.owners.get(geometry.key())) {
				if (geometry.owners().stream().noneMatch(owner -> sameOwner(owner, descriptor))) {
					throw new IOException("Canonical geometry " + geometry.key().fileName() + " does not own land for " + descriptor.id().value());
				}
				int step = GeodesicLandRegion.FINE_SPACING;
				var owner = geometry.ownerAtFine(descriptor.canonicalAnchorX() / step, descriptor.canonicalAnchorZ() / step);
				if (owner != null && sameOwner(owner, descriptor)) this.missingAnchors.remove(descriptor.id());
			}
		}

		void requireAnchors() throws IOException {
			if (!this.missingAnchors.isEmpty()) throw new IOException("Canonical bundle is missing base ownership for " + this.missingAnchors);
		}

		private static boolean sameOwner(HydrologyDomainDescriptor actual, HydrologyDomainDescriptor expected) {
			return actual.id().equals(expected.id()) && actual.contentHash() == expected.contentHash();
		}
	}

	private static void requireRaster(WorldFluvialManifest.V3 manifest, WorldFluvialManifest.IslandEntryV3 island,
		RasterContainer.Header raster) throws IOException {
		String format = "World fluvial raster of island " + island.domainId();
		raster.profile().requireSupported(format);
		StoredFormFiles.requireReadableProducer(format, raster.storedFormVersion(), raster.prodAlgorithmVersion());
		ArtifactFingerprint expectedRaster = HydrologyArtifactFingerprints.raster(manifest.worldSeed(), manifest.inputFingerprint(),
			manifest.settingsFingerprint(), raster.domainId(), raster.prodAlgorithmVersion(), raster.storedFormVersion(), raster.originX(),
			raster.originZ(), raster.spacing(), raster.width(), raster.height(), raster.storedFormHash());
		if (!raster.domainId().equals(island.domainId()) || !raster.storedFormHash().equals(island.storedFormHash())
			|| raster.originX() != island.originX() || raster.originZ() != island.originZ() || raster.spacing() != island.spacing()
			|| raster.width() != island.width() || raster.height() != island.height() || !raster.profile().equals(ComputationProfile.STANDARD)
			|| !island.rasterFingerprint().equals(expectedRaster)) {
			throw new IOException("World fluvial raster does not match the manifest for island " + island.domainId());
		}
	}

	private static ArtifactStreams.Header verifyArtifact(ArtifactSource source, ArtifactKey key, ArtifactCompressionRegistry codecs,
		ArtifactLimits limits, PayloadPrefix prefix) throws IOException {
		try (InputStream input = source.open(key.fileName())) {
			return ArtifactStreams.verify(input, key, codecs, limits, prefix);
		}
	}

	@FunctionalInterface
	interface ArtifactSource {
		InputStream open(String name) throws IOException;
	}

	/** Keep just the bytes needed to interpret a verified artifact's identity. */
	private static final class PayloadPrefix extends OutputStream {
		private final byte[] buffer;
		private int length;

		PayloadPrefix(int limit) {
			this.buffer = new byte[limit];
		}

		@Override
		public void write(int value) {
			if (this.length < this.buffer.length) this.buffer[this.length++] = (byte) value;
		}

		@Override
		public void write(byte[] value, int offset, int length) {
			int retained = Math.min(length, this.buffer.length - this.length);
			System.arraycopy(value, offset, this.buffer, this.length, retained);
			this.length += retained;
		}

		ByteArrayInputStream input() { return new ByteArrayInputStream(this.buffer, 0, this.length); }
		byte[] bytes() { return Arrays.copyOf(this.buffer, this.length); }
	}

	/** ZipFile streams do not verify entry size and CRC at EOF. */
	private static final class ZipEntryInput extends InputStream {
		private final ZipEntry entry;
		private final CheckedInputStream input;
		private long bytes;

		ZipEntryInput(ZipFile file, ZipEntry entry) throws IOException {
			this.entry = entry;
			this.input = new CheckedInputStream(file.getInputStream(entry), new CRC32());
		}

		@Override
		public int read() throws IOException {
			int value = this.input.read();
			if (value == -1) this.requireEnd(); else this.bytes++;
			return value;
		}

		@Override
		public int read(byte[] value, int offset, int length) throws IOException {
			int count = this.input.read(value, offset, length);
			if (count == -1) this.requireEnd(); else this.bytes += count;
			return count;
		}

		private void requireEnd() throws IOException {
			if (this.bytes != this.entry.getSize() || this.input.getChecksum().getValue() != this.entry.getCrc()) {
				throw new IOException("World fluvial ZIP entry size or checksum does not match: " + this.entry.getName());
			}
		}

		@Override
		public void close() throws IOException {
			this.input.close();
		}
	}
}
