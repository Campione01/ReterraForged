package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;

class CanonicalLandmassFileTest {
	@Test
	void manifestOrderKindsDescriptorsBudgetsAndGeometryKeysRoundTrip() throws Exception {
		var coarse = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { node(1, 1), node(2, 1) });
		var fine = FineOnlyStoreTest.descriptor(LandmassKind.FINE_ONLY, new long[] { node(1, 1), node(10033, 10033) });
		var manifest = manifest(coarse, fine);
		ArtifactKey base = geometry("coarse base"), islet = geometry("whole attached islet"), isolated = geometry("fine-only base");
		var coarseKeys = new ArrayList<>(List.of(base, islet));
		Map<String, CanonicalLandmassFile.Prepared> reverse = new LinkedHashMap<>();
		reverse.put(fine.id().value(), new CanonicalLandmassFile.Prepared(fine, FluvialQuality.BALANCED.nodeBudget(), List.of(isolated)));
		reverse.put(coarse.id().value(), new CanonicalLandmassFile.Prepared(coarse, FluvialQuality.DETAILED.nodeBudget(), coarseKeys));
		coarseKeys.clear();
		byte[] encoded = CanonicalLandmassFile.serialize(manifest, reverse);
		assertEquals(3, ByteBuffer.wrap(encoded).getInt(Integer.BYTES));
		var found = CanonicalLandmassFile.read(new FilterInputStream(new ByteArrayInputStream(encoded)) {
			@Override public int available() { return 0; }
			@Override public int read(byte[] bytes, int offset, int length) throws IOException { return super.read(bytes, offset, Math.min(length, 7)); }
		}, manifest);
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), found.get(coarse.id().value()).nodeBudget());
		assertEquals(FluvialQuality.BALANCED.nodeBudget(), found.get(fine.id().value()).nodeBudget());
		assertEquals(List.of(base, islet), found.get(coarse.id().value()).geometryKeys());
		assertEquals(List.of(isolated), found.get(fine.id().value()).geometryKeys());
		assertThrows(UnsupportedOperationException.class, () -> found.get(coarse.id().value()).geometryKeys().clear());
		FineOnlyStoreTest.assertDescriptor(coarse, found.get(coarse.id().value()).descriptor());
		FineOnlyStoreTest.assertDescriptor(fine, found.get(fine.id().value()).descriptor());
		assertEquals(16, found.get(fine.id().value()).descriptor().coarseSpacing());
		assertArrayEquals(encoded, CanonicalLandmassFile.serialize(manifest, found));
		assertThrows(UnsupportedOperationException.class, found::clear);
	}

	@Test
	void geometryReferencesMustBeUniqueCurrentDomainKeys() {
		var descriptor = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { node(1, 1) });
		ArtifactKey key = geometry("region");
		assertThrows(IllegalArgumentException.class, () -> new CanonicalLandmassFile.Prepared(descriptor, 100, List.of(key, key)));
		assertThrows(IllegalArgumentException.class, () -> new CanonicalLandmassFile.Prepared(descriptor, 100,
			List.of(new ArtifactKey(ArtifactKind.DOMAIN, 1, key.fingerprint()))));
		assertThrows(IllegalArgumentException.class, () -> new CanonicalLandmassFile.Prepared(descriptor, 100,
			List.of(new ArtifactKey(ArtifactKind.RASTER, GeodesicOwnershipCodec.SEMANTIC_VERSION, key.fingerprint()))));
	}

	@Test
	void exportRequiresExactlyTheManifestIdsAndTheirActualBudget() {
		var descriptor = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { node(1, 1) });
		var manifest = manifest(descriptor);
		var prepared = new CanonicalLandmassFile.Prepared(descriptor, 100);
		assertThrows(IllegalArgumentException.class, () -> CanonicalLandmassFile.serialize(manifest, Map.of()));
		assertThrows(IllegalArgumentException.class, () -> CanonicalLandmassFile.serialize(manifest, Map.of("0".repeat(32), prepared)));
		assertThrows(IllegalArgumentException.class, () -> CanonicalLandmassFile.serialize(manifest,
			Map.of(descriptor.id().value(), prepared, "0".repeat(32), prepared)));
		assertThrows(IllegalArgumentException.class, () -> CanonicalLandmassFile.serialize(manifest,
			Map.of(descriptor.id().value(), new CanonicalLandmassFile.Prepared(descriptor, 1))));
	}

	@Test
	void checksumTruncationTrailingBytesAndAnotherManifestAreRejected() throws Exception {
		var descriptor = FineOnlyStoreTest.descriptor(LandmassKind.FINE_ONLY, new long[] { node(1, 1), node(2, 1) });
		var manifest = manifest(descriptor);
		byte[] encoded = CanonicalLandmassFile.serialize(manifest, Map.of(descriptor.id().value(), new CanonicalLandmassFile.Prepared(descriptor, 100)));
		byte[] flipped = encoded.clone();
		flipped[flipped.length - 1] ^= 1;
		assertThrows(IOException.class, () -> CanonicalLandmassFile.parse(flipped, manifest));
		assertThrows(IOException.class, () -> CanonicalLandmassFile.parse(Arrays.copyOf(encoded, encoded.length - 1), manifest));
		assertThrows(IOException.class, () -> CanonicalLandmassFile.parse(Arrays.copyOf(encoded, encoded.length + 1), manifest));
		var other = WorldFluvialManifest.V3.create(manifest.worldSeed(), manifest.inputFingerprint(), ArtifactFingerprint.hashUtf8("other settings"), manifest.islands());
		assertThrows(IOException.class, () -> CanonicalLandmassFile.parse(encoded, other));
	}

	@Test
	void legacyIdentityAndOlderAndNewerMetadataFormatsHaveTypedVersions() throws Exception {
		var canonical = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { node(1, 1) });
		long hash = HydrologyDomainIntegrity.hash(canonical.seed(), canonical.presetFingerprint().value(), 2, canonical.canonicalAnchorX(), canonical.canonicalAnchorZ(),
			canonical.landBounds(), canonical.samplingBounds(), canonical.coarseSpacing(), canonical.refinementSpacing(), canonical.oceanGuardCells(),
			canonical.coarseLandMask(), canonical.coastline(), canonical.outletBoundary());
		var legacy = new HydrologyDomainDescriptor(HydrologyDomainId.create(canonical.seed(), canonical.presetFingerprint(), canonical.canonicalAnchorX(),
			canonical.canonicalAnchorZ(), 2), canonical.seed(), canonical.presetFingerprint(), 2, canonical.canonicalAnchorX(), canonical.canonicalAnchorZ(),
			canonical.landBounds(), canonical.samplingBounds(), 256, 16, 2, canonical.coarseLandMask(), canonical.coastline(), canonical.outletBoundary(), hash);
		var oldManifest = manifest(legacy);
		UnsupportedArtifactVersionException old = assertThrows(UnsupportedArtifactVersionException.class,
			() -> CanonicalLandmassFile.parse(raw(oldManifest, legacy), oldManifest));
		assertEquals(2, old.foundVersion());
		assertEquals(GeodesicOwnershipCodec.SEMANTIC_VERSION, old.supportedVersion());
		var current = manifest(canonical);
		UnsupportedArtifactVersionException older = assertThrows(UnsupportedArtifactVersionException.class,
			() -> CanonicalLandmassFile.parse(raw(oldManifest, legacy, 1), oldManifest));
		assertEquals("format", older.layer());
		assertEquals(1, older.foundVersion());
		assertEquals(3, older.supportedVersion());
		byte[] future = CanonicalLandmassFile.serialize(current, Map.of(canonical.id().value(), new CanonicalLandmassFile.Prepared(canonical, 100)));
		ByteBuffer.wrap(future).putInt(4, CanonicalLandmassFile.VERSION + 1);
		rehash(future);
		UnsupportedArtifactVersionException newer = assertThrows(UnsupportedArtifactVersionException.class, () -> CanonicalLandmassFile.parse(future, current));
		assertTrue(newer.foundVersion() > newer.supportedVersion());
	}

	@Test
	void metadataTwoWithCurrentIdentitiesAndGeometryIsTypedOlder() throws Exception {
		var descriptor = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { node(1, 1) });
		assertEquals(6, descriptor.algorithmVersion());
		ArtifactKey geometry = geometry("complete region");
		assertEquals(GeodesicOwnershipCodec.SEMANTIC_VERSION, geometry.semanticVersion());
		var manifest = manifest(descriptor);
		var prepared = new CanonicalLandmassFile.Prepared(descriptor, 100, List.of(geometry));
		byte[] old = CanonicalLandmassFile.serialize(manifest, Map.of(descriptor.id().value(), prepared));
		assertEquals(prepared.geometryKeys(), CanonicalLandmassFile.parse(old, manifest).get(descriptor.id().value()).geometryKeys());
		// Format 2 has the same payload layout, including complete geometry references.
		ByteBuffer.wrap(old).putInt(Integer.BYTES, 2);
		rehash(old);
		var failure = assertThrows(UnsupportedArtifactVersionException.class, () -> CanonicalLandmassFile.parse(old, manifest));
		assertEquals("format", failure.layer());
		assertEquals(2, failure.foundVersion());
		assertEquals(3, failure.supportedVersion());
	}

	@Test
	void currentIdentityPairsAreExplicitAndRetiredCoarseIsOlder() throws Exception {
		var coarse = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { node(1, 1) });
		var fine = FineOnlyStoreTest.descriptor(LandmassKind.FINE_ONLY, new long[] { node(1, 1) });
		assertEquals(6, coarse.algorithmVersion());
		assertEquals(LandmassKind.FINE_ONLY.identityVersion(), fine.algorithmVersion());
		for (var descriptor : new HydrologyDomainDescriptor[] { coarse, fine }) {
			var manifest = manifest(descriptor);
			var decoded = CanonicalLandmassFile.parse(raw(manifest, descriptor), manifest).get(descriptor.id().value());
			FineOnlyStoreTest.assertDescriptor(descriptor, decoded.descriptor());
		}
		int coarseVersion = LandmassKind.COARSE.identityVersion();
		int fineVersion = LandmassKind.FINE_ONLY.identityVersion();
		for (int[] pair : new int[][] { { 3, 256 }, { 5, 256 }, { 4, 16 }, { fineVersion + 1, 256 },
			{ fineVersion, 256 }, { coarseVersion, 16 } }) {
			var descriptor = FineOnlyStoreTest.reidentify(coarse, pair[0], pair[1]);
			var manifest = manifest(descriptor);
			IOException failure = assertThrows(IOException.class, () -> CanonicalLandmassFile.parse(raw(manifest, descriptor), manifest));
			if (pair[0] != coarseVersion && pair[0] != fineVersion) {
				var unsupported = org.junit.jupiter.api.Assertions.assertInstanceOf(UnsupportedArtifactVersionException.class, failure);
				assertEquals(pair[0], unsupported.foundVersion());
				assertEquals(LandmassKind.FINE_ONLY.identityVersion(), unsupported.supportedVersion());
			} else {
				assertFalse(failure instanceof UnsupportedArtifactVersionException, "a current version with the wrong spacing is corrupt, not old");
			}
		}
	}

	@Test
	void truncatedOrUnboundedGeometryReferencesAreRejected() throws Exception {
		var descriptor = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { node(1, 1) });
		var manifest = manifest(descriptor);
		var prepared = new CanonicalLandmassFile.Prepared(descriptor, 100, List.of(geometry("base")));
		byte[] encoded = CanonicalLandmassFile.serialize(manifest, Map.of(descriptor.id().value(), prepared));
		int countOffset = encoded.length - 2 * (ArtifactFingerprint.BYTE_LENGTH + Integer.BYTES);
		for (int count : new int[] { -1, 2, Integer.MAX_VALUE }) {
			byte[] invalid = encoded.clone();
			ByteBuffer.wrap(invalid).putInt(countOffset, count);
			rehash(invalid);
			assertThrows(IOException.class, () -> CanonicalLandmassFile.parse(invalid, manifest));
		}
	}

	private static ArtifactKey geometry(String label) {
		return new ArtifactKey(ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION, ArtifactFingerprint.hashUtf8(label));
	}

	@Test
	void aShortPayloadCannotAllocateItsAdvertisedHugeMask() throws Exception {
		var descriptor = FineOnlyStoreTest.descriptor(LandmassKind.FINE_ONLY, new long[] { node(1, 1) });
		var manifest = manifest(descriptor);
		byte[] encoded = CanonicalLandmassFile.serialize(manifest, Map.of(descriptor.id().value(), new CanonicalLandmassFile.Prepared(descriptor, 100)));
		int payloadStart;
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded))) {
			input.skipNBytes(8 + 32 + 1 + 32 + 1 + 4 + 4);
			payloadStart = encoded.length - input.available();
			input.skipNBytes(8); input.readUTF(); input.readLong(); input.readUTF(); input.skipNBytes(14L * Integer.BYTES);
			ByteBuffer.wrap(encoded).putInt(encoded.length - input.available(), 16_000_000);
		}
		rehash(encoded);
		assertThrows(IOException.class, () -> CanonicalLandmassFile.parse(encoded, manifest));
		ByteBuffer.wrap(encoded).putInt(payloadStart - Integer.BYTES, Integer.MAX_VALUE);
		rehash(encoded);
		assertThrows(IOException.class, () -> CanonicalLandmassFile.parse(encoded, manifest));
	}

	private static long node(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static WorldFluvialManifest.V3 manifest(HydrologyDomainDescriptor... descriptors) {
		var islands = new WorldFluvialManifest.IslandEntryV3[descriptors.length];
		for (int i = 0; i < islands.length; i++) {
			String id = descriptors[i].id().value();
			islands[i] = new WorldFluvialManifest.IslandEntryV3(i, id, ArtifactFingerprint.hashUtf8("raster " + id), ArtifactFingerprint.hashUtf8("vectors " + id),
				ArtifactFingerprint.hashUtf8("stored " + id), 0, 0, 4, 4, 16, 0, 0, 48, 48, true, new long[0]);
		}
		return WorldFluvialManifest.V3.create(StoreLandmasses.SEED, ArtifactFingerprint.hashUtf8("input"), ArtifactFingerprint.hashUtf8("settings"), islands);
	}
	private static byte[] raw(WorldFluvialManifest.V3 manifest, HydrologyDomainDescriptor descriptor) throws IOException {
		return raw(manifest, descriptor, CanonicalLandmassFile.VERSION);
	}
	private static byte[] raw(WorldFluvialManifest.V3 manifest, HydrologyDomainDescriptor descriptor, int format) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(bytes)) {
			output.writeInt(0x46574349); output.writeInt(format); output.write(manifest.key().fingerprint().bytes()); output.writeByte(1);
			output.write(descriptor.id().value().getBytes(StandardCharsets.US_ASCII));
			output.writeByte(descriptor.algorithmVersion() == LandmassKind.FINE_ONLY.identityVersion() ? 2 : 1); output.writeInt(100);
			byte[] payload = new DomainArtifactSerializer().serialize(descriptor);
			output.writeInt(payload.length); output.write(payload);
			if (format >= 2) output.writeInt(0);
			output.write(ArtifactFingerprint.hash(bytes.toByteArray()).bytes());
		}
		return bytes.toByteArray();
	}
	private static void rehash(byte[] encoded) throws Exception {
		MessageDigest digest = MessageDigest.getInstance("SHA-256");
		digest.update(encoded, 0, encoded.length - ArtifactFingerprint.BYTE_LENGTH);
		System.arraycopy(digest.digest(), 0, encoded, encoded.length - ArtifactFingerprint.BYTE_LENGTH, ArtifactFingerprint.BYTE_LENGTH);
	}
}
