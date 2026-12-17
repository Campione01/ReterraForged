package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendDecision;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendType;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkippedCandidate;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandReport;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.GeodesicCost;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationLattice;

class PreviewRequestIndexArtifactTest {
	private static final long SEED = 42;
	private static final Path STORE = Path.of("preview", "artifacts");
	private static final ArtifactFingerprint INPUT = ArtifactFingerprint.hashUtf8("preview request input");
	private static final ArtifactFingerprint SHAPING = ArtifactFingerprint.hashUtf8("preview shaping");
	private static final IslandDomainFingerprint DOMAIN_PRESET = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("domain preset").value());
	private static final PreviewRequestIndexArtifact CODEC = codec(STORE);
	private static final int MANIFEST_LENGTH_OFFSET = 3 * Integer.BYTES + Byte.BYTES + ArtifactFingerprint.BYTE_LENGTH;
	private static final int REPORT_TEXT_OFFSET = RasterContainer.DOMAIN_ID_LENGTH + 9 * Integer.BYTES + Double.BYTES + 4 * Byte.BYTES;
	private static final int REPORT_AFTER_TEXT_BYTES = 2 * ArtifactFingerprint.BYTE_LENGTH + 10 * Long.BYTES + Integer.BYTES;
	private static final int COST_BYTES = RasterContainer.DOMAIN_ID_LENGTH + 4 * Long.BYTES;

	@Test
	void restoresAllResultFieldsThroughABoundedStreamAndUsesTheCurrentStore() throws IOException {
		var expected = result(2);
		byte[] payload = CODEC.serialize(expected);
		byte[] withSentinel = Arrays.copyOf(payload, payload.length + 1);
		withSentinel[payload.length] = 42;
		var input = new FilterInputStream(new ByteArrayInputStream(withSentinel)) {
			@Override public int available() { return 0; }
			@Override public int read(byte[] bytes, int offset, int length) throws IOException {
				return super.read(bytes, offset, Math.min(length, 7));
			}
		};
		Path otherStore = Path.of("moved-preview", "artifacts");
		var movedCodec = codec(otherStore);
		var restored = movedCodec.readFrom(input, payload.length);
		assertEquals(42, input.read(), "reading the index must stop at the frame boundary");
		assertEquals(otherStore, restored.storeDirectory());
		assertEquals(expected.manifestKey(), restored.manifestKey());
		assertEquals(expected.manifest().contentHash(), restored.manifest().contentHash());
		assertArrayEquals(expected.manifest().islands(), restored.manifest().islands());
		assertEquals(expected.islands(), restored.islands());
		assertEquals(expected.elapsedMillis(), restored.elapsedMillis());
		assertEquals(expected.skippedCandidates(), restored.skippedCandidates());
		assertEquals(expected.resolutionGeodesicCosts(), restored.resolutionGeodesicCosts());
		assertEquals(expected.canonicalLandmasses().keySet(), restored.canonicalLandmasses().keySet());
		for (var entry : expected.canonicalLandmasses().entrySet()) {
			var before = entry.getValue();
			var after = restored.canonicalLandmasses().get(entry.getKey());
			assertEquals(before.nodeBudget(), after.nodeBudget());
			assertEquals(before.geometryKeys(), after.geometryKeys());
			var descriptorCodec = new DomainArtifactSerializer();
			assertArrayEquals(descriptorCodec.serialize(before.descriptor()), descriptorCodec.serialize(after.descriptor()));
		}
		assertArrayEquals(payload, movedCodec.serialize(restored), "the request index must round-trip byte for byte across stores");
	}

	@Test
	void supportsOneMemberWithoutDiscoveryDiagnostics() throws IOException {
		var expected = result(1);
		var restored = CODEC.deserialize(CODEC.serialize(expected));
		assertEquals(expected.manifestKey(), restored.manifestKey());
		assertEquals(expected.islands(), restored.islands());
		assertEquals(List.of(), restored.skippedCandidates());
		assertEquals(Map.of(), restored.resolutionGeodesicCosts());
	}

	@Test
	void sharedProfileKeepsTheV3TailAndChargesEveryFrameAndGeometryKey() throws IOException {
		var result = result(2);
		byte[] expected = CanonicalLandmassFile.serialize(result.manifest(), result.canonicalLandmasses());
		var fast = new LinkedHashMap<String, CanonicalLandmassFile.Prepared>();
		result.canonicalLandmasses().forEach((id, member) -> fast.put(id, new CanonicalLandmassFile.Prepared(
			member.descriptor(), member.nodeBudget(), member.geometryKeys(), ComputationProfile.FAST)));
		assertThrows(IllegalArgumentException.class, () -> CanonicalLandmassFile.serialize(result.manifest(), fast));
		var tail = new ByteArrayOutputStream();
		assertTrue(CanonicalLandmassFile.tryWriteV3(tail, result.manifest(), fast, ComputationProfile.FAST, expected.length));
		assertArrayEquals(expected, tail.toByteArray());
		assertFalse(CanonicalLandmassFile.tryWriteV3(OutputStream.nullOutputStream(), result.manifest(), fast,
			ComputationProfile.FAST, expected.length - 1));
	}

	@Test
	void refusesTheFirstOversizedDescriptorBeforeStreamingItsArrays() throws IOException {
		var codec = new PreviewRequestIndexArtifact(STORE, SEED, INPUT, SHAPING, false, ComputationProfile.FAST);
		int oneNode = codec.serialize(fastResult(1)).length;
		// Each additional sample adds one long to each of the three arrays, with no change in the receipt prefix.
		int nodes = 2 + (codec.maximumPayloadBytes() - oneNode) / (3 * Long.BYTES);
		var excessive = fastResult(nodes);
		var written = new ByteArrayOutputStream();
		var failure = assertThrows(ArtifactRejectedException.class, () -> codec.writeTo(excessive, written));
		assertEquals("Preview request index exceeds its payload limit", failure.getMessage());
		assertTrue(written.size() < oneNode, "the oversized descriptor must be refused before emitting its masks");
	}

	@Test
	void streamingAProfiledMemberDoesNotCopyAnyDescriptorArray() throws IOException {
		var threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
		assumeTrue(threads != null && threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled(),
			"requires per-thread allocation counts");
		var codec = new PreviewRequestIndexArtifact(STORE, SEED, INPUT, SHAPING, false, ComputationProfile.FAST);
		var sink = OutputStream.nullOutputStream();
		codec.writeTo(fastResult(1), sink);
		var large = fastResult(1 << 18);
		long before = threads.getCurrentThreadAllocatedBytes();
		codec.writeTo(large, sink);
		long allocated = threads.getCurrentThreadAllocatedBytes() - before;
		assertTrue(allocated >= 0 && allocated < (1L << 20), () -> "allocated " + allocated + " bytes for three 2 MiB masks");
	}

	@Test
	void descriptorCursorsCannotMutateOrConsumeTheStoredArrays() {
		var descriptor = descriptor(256, LandmassKind.COARSE);
		for (var view : List.of(descriptor.coarseLandMaskView(), descriptor.coastlineView(), descriptor.outletBoundaryView())) {
			assertThrows(ReadOnlyBufferException.class, () -> view.put(0, -1L));
			assertFalse(view.hasArray());
			assertEquals(HydrologyDomainDescriptor.pack(1, 0), view.get());
		}
		assertEquals(1, descriptor.coarseLandMaskView().remaining());
		assertEquals(1, descriptor.coastlineView().remaining());
		assertEquals(1, descriptor.outletBoundaryView().remaining());
	}

	@Test
	void rejectsAnIndexForAnotherRequestIdentityOrManifestKey() throws IOException {
		byte[] payload = CODEC.serialize(result(1));
		for (var incompatible : List.of(new PreviewRequestIndexArtifact(STORE, SEED + 1, INPUT, SHAPING),
			new PreviewRequestIndexArtifact(STORE, SEED, SHAPING, SHAPING), new PreviewRequestIndexArtifact(STORE, SEED, INPUT, INPUT))) {
			assertThrows(IOException.class, () -> incompatible.deserialize(payload));
		}
		int keyDigest = MANIFEST_LENGTH_OFFSET - ArtifactFingerprint.BYTE_LENGTH;
		payload[keyDigest] ^= 1;
		assertEquals("World fluvial manifest v3 key is not canonical", assertThrows(IOException.class, () -> CODEC.deserialize(payload)).getMessage());
	}

	@Test
	void rejectsReportCountOrderLatticeAndStoredDigestDisagreementsOnRead() throws IOException {
		var result = result(2);
		byte[] payload = CODEC.serialize(result);
		int reports = reportStart(payload);
		byte[] missing = payload.clone();
		missing[reports - Byte.BYTES] = 1;
		assertRejected("Preview request index report count differs from the manifest", missing);

		byte[] unordered = payload.clone();
		byte[] secondId = result.islands().get(1).domainId().getBytes(StandardCharsets.US_ASCII);
		System.arraycopy(secondId, 0, unordered, reports, secondId.length);
		assertRejected("Preview request index report names another manifest island", unordered);

		byte[] shifted = payload.clone();
		ByteBuffer.wrap(shifted).putInt(reports + RasterContainer.DOMAIN_ID_LENGTH, result.islands().getFirst().lattice().originX() + 1);
		assertRejected("Preview request index report lattice differs from its manifest island", shifted);

		byte[] otherDigest = payload.clone();
		otherDigest[reportTextEnd(payload, reports) + ArtifactFingerprint.BYTE_LENGTH] ^= 1;
		assertRejected("Preview request index report digests are missing or differ from the manifest", otherDigest);
	}

	@Test
	void rejectsOversizedFramesAndEmbeddedManifestBeforeReadingThem() throws IOException {
		InputStream unexpected = new InputStream() {
			@Override public int read() { throw new AssertionError("an oversized request index must not be read"); }
		};
		var excessiveFrame = assertThrows(ArtifactRejectedException.class, () -> CODEC.readFrom(unexpected, CODEC.maximumPayloadBytes() + 1));
		assertEquals("Preview request index payload length is invalid", excessiveFrame.getMessage());

		byte[] payload = CODEC.serialize(result(1));
		int length = WorldFluvialManifestSerializer.V3.MAXIMUM_PAYLOAD_BYTES + 1;
		ByteBuffer.wrap(payload).putInt(MANIFEST_LENGTH_OFFSET, length);
		int prefixLength = MANIFEST_LENGTH_OFFSET + Integer.BYTES;
		var oversizedManifest = new ByteArrayInputStream(payload, 0, prefixLength) {
			@Override public synchronized int read(byte[] bytes, int offset, int count) {
				if (available() == 0) throw new AssertionError("an oversized embedded manifest must not be read");
				return super.read(bytes, offset, count);
			}
		};
		var excessiveManifest = assertThrows(ArtifactRejectedException.class, () -> CODEC.readFrom(oversizedManifest, prefixLength + length));
		assertEquals("Preview request index embedded manifest length is invalid", excessiveManifest.getMessage());
	}

	@Test
	void rejectsOversizedTextAndDiagnosticCountsAndRepeatedCostIds() throws IOException {
		var result = result(2);
		byte[] payload = CODEC.serialize(result);
		int report = reportStart(payload);
		byte[] oversizedText = payload.clone();
		ByteBuffer.wrap(oversizedText).putShort(report + REPORT_TEXT_OFFSET, (short) 4097);
		assertRejected("Preview request index text length is invalid", oversizedText);

		int secondReport = reportTextEnd(payload, report) + REPORT_AFTER_TEXT_BYTES;
		int skipCount = reportTextEnd(payload, secondReport) + REPORT_AFTER_TEXT_BYTES;
		byte[] tooManySkips = payload.clone();
		ByteBuffer.wrap(tooManySkips).putShort(skipCount, (short) 257);
		assertRejected("Preview request index skip count is invalid", tooManySkips);

		int metadata = payload.length - CanonicalLandmassFile.serialize(result.manifest(), result.canonicalLandmasses()).length;
		int firstCost = metadata - result.resolutionGeodesicCosts().size() * COST_BYTES;
		byte[] tooManyCosts = payload.clone();
		ByteBuffer.wrap(tooManyCosts).putShort(firstCost - Short.BYTES, (short) 4097);
		assertRejected("Preview request index geodesic cost count is invalid", tooManyCosts);
		byte[] repeatedCost = payload.clone();
		System.arraycopy(payload, firstCost, repeatedCost, firstCost + COST_BYTES, RasterContainer.DOMAIN_ID_LENGTH);
		assertRejected("Preview request index geodesic cost IDs must be unique and ordered", repeatedCost);
	}

	@Test
	void rejectsMissingMetadataAndDescriptorOnlyGeometryOnWriteAndRead() throws IOException {
		var result = result(1);
		byte[] payload = CODEC.serialize(result);
		var missing = withMetadata(result, Map.of());
		assertEquals("Preview request index canonical metadata does not cover every manifest island",
			assertThrows(ArtifactRejectedException.class, () -> CODEC.serialize(missing)).getMessage());

		var original = result.canonicalLandmasses().values().iterator().next();
		var descriptorOnly = Map.of(original.descriptor().id().value(), new CanonicalLandmassFile.Prepared(original.descriptor(), original.nodeBudget()));
		var incomplete = withMetadata(result, descriptorOnly);
		assertEquals("Preview request index canonical metadata lacks island geometry",
			assertThrows(ArtifactRejectedException.class, () -> CODEC.serialize(incomplete)).getMessage());

		byte[] legacyTail = CanonicalLandmassFile.serialize(result.manifest(), descriptorOnly);
		int metadataStart = payload.length - CanonicalLandmassFile.serialize(result.manifest(), result.canonicalLandmasses()).length;
		byte[] missingGeometry = Arrays.copyOf(payload, metadataStart + legacyTail.length);
		System.arraycopy(legacyTail, 0, missingGeometry, metadataStart, legacyTail.length);
		assertRejected("Preview request index canonical metadata lacks island geometry", missingGeometry);
	}

	@Test
	void rejectsWrongGeometryVersionEvenWithACorrectMetadataChecksum() throws IOException {
		var result = result(1);
		byte[] payload = CODEC.serialize(result);
		int lastGeometryVersion = payload.length - 2 * ArtifactFingerprint.BYTE_LENGTH - Integer.BYTES;
		ByteBuffer.wrap(payload).putInt(lastGeometryVersion, GeodesicOwnershipCodec.SEMANTIC_VERSION + 1);
		int metadataStart = payload.length - CanonicalLandmassFile.serialize(result.manifest(), result.canonicalLandmasses()).length;
		int checksumStart = payload.length - ArtifactFingerprint.BYTE_LENGTH;
		var digest = ArtifactFingerprint.sha256();
		digest.update(payload, metadataStart, checksumStart - metadataStart);
		System.arraycopy(digest.digest(), 0, payload, checksumStart, ArtifactFingerprint.BYTE_LENGTH);
		assertEquals("Canonical geometry reference uses an invalid semantic version",
			assertThrows(IOException.class, () -> CODEC.deserialize(payload)).getMessage());
	}

	@Test
	void rejectsATruncatedOrCorruptTailAndExtraPayloadBytes() throws IOException {
		byte[] payload = CODEC.serialize(result(1));
		assertThrows(IOException.class, () -> CODEC.deserialize(Arrays.copyOf(payload, payload.length - 1)));
		assertThrows(IOException.class, () -> CODEC.deserialize(Arrays.copyOf(payload, payload.length + 1)));
		byte[] corrupt = payload.clone();
		corrupt[corrupt.length - 1] ^= 1;
		assertThrows(IOException.class, () -> CODEC.deserialize(corrupt));
	}

	private static PreviewRequestIndexArtifact codec(Path path) {
		return new PreviewRequestIndexArtifact(path, SEED, INPUT, SHAPING);
	}

	private static void assertRejected(String message, byte[] payload) {
		assertEquals(message, assertThrows(ArtifactRejectedException.class, () -> CODEC.deserialize(payload)).getMessage());
	}

	private static int reportStart(byte[] payload) {
		int manifestBytes = ByteBuffer.wrap(payload).getInt(MANIFEST_LENGTH_OFFSET);
		return MANIFEST_LENGTH_OFFSET + Integer.BYTES + manifestBytes + Long.BYTES + Byte.BYTES;
	}

	private static int reportTextEnd(byte[] payload, int report) {
		int text = report + REPORT_TEXT_OFFSET;
		return text + Short.BYTES + Short.toUnsignedInt(ByteBuffer.wrap(payload).getShort(text));
	}

	private static FluvialPreparationResult withMetadata(FluvialPreparationResult result, Map<String, CanonicalLandmassFile.Prepared> metadata) {
		return new FluvialPreparationResult(result.storeDirectory(), result.manifest(), result.islands(), result.elapsedMillis(),
			result.skippedCandidates(), metadata, result.resolutionGeodesicCosts());
	}

	private static FluvialPreparationResult result(int islands) {
		var entries = new WorldFluvialManifest.IslandEntryV3[islands];
		var reports = new ArrayList<IslandReport>();
		var metadata = new LinkedHashMap<String, CanonicalLandmassFile.Prepared>();
		for (int index = 0; index < islands; index++) {
			var descriptor = descriptor(256 * (index + 1), index == 0 ? LandmassKind.COARSE : LandmassKind.FINE_ONLY);
			String id = descriptor.id().value();
			var lattice = new PreparationLattice(descriptor.canonicalAnchorX() - 16, -16, 16, 5 + index, 7, true);
			var storedForm = ArtifactFingerprint.hashUtf8("stored form " + id);
			var raster = HydrologyArtifactFingerprints.raster(SEED, INPUT, SHAPING, id, StoredFormFiles.PROD_ALGORITHM_VERSION,
				StoredFormFiles.STORED_FORM_VERSION, lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(), lattice.height(), storedForm);
			var vectors = HydrologyArtifactFingerprints.vectors(raster, storedForm);
			entries[index] = new WorldFluvialManifest.IslandEntryV3(index, id, raster, vectors, storedForm, lattice.originX(), lattice.originZ(),
				lattice.width(), lattice.height(), lattice.spacing(), lattice.originX(), lattice.originZ(), lattice.maxX(), lattice.maxZ(),
				lattice.enclosed(), new long[] { -2 + index, 3 + index });
			var backend = new HydrologyBackendDecision(HydrologyBackendType.GPU_BACKEND, HydrologyBackendType.CPU_PARALLEL, true, "GPU unavailable • 海岸");
			reports.add(new IslandReport(id, lattice, 17 + index, 0, 25 + index, 256, 61.875, backend,
				ArtifactFingerprint.hashUtf8("provenance " + id), storedForm, 11, 12, 13, 14, 1100, 784, 2, 15, 16, 17, 18));
			metadata.put(id, new CanonicalLandmassFile.Prepared(descriptor, 100, List.of(geometry("base " + id), geometry("islet " + id))));
		}
		var manifest = WorldFluvialManifest.V3.create(SEED, INPUT, SHAPING, entries);
		if (islands == 1) return new FluvialPreparationResult(STORE, manifest, reports, 0, List.of(), metadata);
		String skippedDomain = domainId(768, LandmassKind.COARSE).value();
		String alternateSpawn = domainId(1024, LandmassKind.FINE_ONLY).value();
		var skips = List.of(new SkippedCandidate(768, 0, skippedDomain, SkipReason.REQUEST_LIMIT, "Too many islands"),
			new SkippedCandidate(-32, 64, null, SkipReason.NO_LAND_NEAR_CENTER, "Water 🌊"));
		var costs = Map.of(entries[0].domainId(), new GeodesicCost(1, 2, 17_000_000, 1), skippedDomain, new GeodesicCost(3, 4, 5, 6),
			alternateSpawn, new GeodesicCost(7, 8, 9, 10));
		return new FluvialPreparationResult(STORE, manifest, reports, 789, skips, metadata, costs);
	}

	private static ArtifactKey geometry(String label) {
		return new ArtifactKey(ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION, ArtifactFingerprint.hashUtf8(label));
	}

	private static HydrologyDomainId domainId(int anchor, LandmassKind kind) {
		return HydrologyDomainId.create(SEED, DOMAIN_PRESET, anchor, 0, kind.identityVersion());
	}

	private static HydrologyDomainDescriptor descriptor(int anchor, LandmassKind kind) {
		return descriptor(anchor, kind, new long[] { HydrologyDomainDescriptor.pack(anchor / kind.spacing(), 0) });
	}

	private static FluvialPreparationResult fastResult(int nodes) {
		var original = result(1);
		long[] mask = new long[nodes];
		Arrays.setAll(mask, index -> HydrologyDomainDescriptor.pack(1, index));
		var descriptor = descriptor(256, LandmassKind.COARSE, mask);
		String id = descriptor.id().value();
		var member = original.canonicalLandmasses().get(id);
		return withMetadata(original, Map.of(id, new CanonicalLandmassFile.Prepared(descriptor, member.nodeBudget(),
			member.geometryKeys(), ComputationProfile.FAST)));
	}

	private static HydrologyDomainDescriptor descriptor(int anchor, LandmassKind kind, long[] mask) {
		var land = new HydrologyBounds(anchor, 0, anchor, 0);
		var sampled = land.expand(192);
		long hash = HydrologyDomainIntegrity.hash(SEED, DOMAIN_PRESET.value(), kind.identityVersion(), anchor, 0,
			land, sampled, kind.spacing(), 16, 2, mask, mask, mask);
		return new HydrologyDomainDescriptor(domainId(anchor, kind), SEED, DOMAIN_PRESET, kind.identityVersion(), anchor, 0,
			land, sampled, kind.spacing(), 16, 2, mask, mask, mask, hash);
	}
}
