package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.EnvelopeRef;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.Island;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.Source;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile.Prepared;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;

class WorldFluvialManifestV4Test {
	private static final String DIMENSION = "minecraft:overworld";
	private static final ArtifactFingerprint METADATA = hash("canonical metadata");
	private static final FluvialTransportIdentity EXPLORATION = identity(StoreLandmasses.SEED, FluvialWorldPolicy.FOLLOWS_EXPLORATION);

	@Test
	void manifestKeyCommitsExactOrderedPayloadAndBothPolicies() throws Exception {
		Island spawn = island(domainId(9), 100), explored = island(domainId(2), 200);
		for (FluvialWorldPolicy policy : FluvialWorldPolicy.values()) {
			FluvialTransportIdentity identity = identity(StoreLandmasses.SEED, policy);
			var manifest = new WorldFluvialManifestV4(identity, Source.WORLD_SNAPSHOT, 1, METADATA, List.of(spawn, explored));
			var serializer = WorldFluvialManifestV4.serializer(manifest.key());
			byte[] encoded = serializer.serialize(manifest);
			assertEquals(manifest.key(), manifestKey(encoded));
			var found = serializer.deserialize(encoded);
			assertEquals(identity, found.identity());
			assertEquals(Source.WORLD_SNAPSHOT, found.source());
			assertEquals(1, found.baseCount());
			assertEquals(METADATA, found.canonicalMetadataHash());
			assertEquals(List.of(spawn, explored), found.islands());
			assertEquals(spawn.domainId(), found.spawnDomainId());
			assertArrayEquals(encoded, serializer.serialize(found));
			assertThrows(UnsupportedOperationException.class, found.islands()::clear);
			assertThrows(UnsupportedOperationException.class, found.islands().get(0).riverContinents()::clear);

			encoded[encoded.length - 1] ^= 1; // Last byte of the second vectors payload SHA.
			assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(encoded));
			var changedProof = WorldFluvialManifestV4.serializer(manifestKey(encoded)).deserialize(encoded);
			assertNotEquals(explored.vectors().payloadHash(), changedProof.islands().get(1).vectors().payloadHash());
			assertNotEquals(manifest.key(), new WorldFluvialManifestV4(identity, Source.WORLD_SNAPSHOT, 1, METADATA,
				List.of(explored, spawn)).key());
		}
		assertEquals(41, explored.vectors().encodedBytes());
		assertEquals(83, explored.vectors().decodedBytes());
	}

	@Test
	void manifestRejectsEditedCountsDuplicatesOrderAndUnsupportedRule() throws Exception {
		List<Island> islands = new ArrayList<>();
		for (int index = 0; index <= WorldFluvialManifestV4.MAXIMUM_ISLANDS; index++) islands.add(island(domainId(index), 100));
		var largest = new WorldFluvialManifestV4(EXPLORATION, Source.WORLD_SNAPSHOT, 1, METADATA, islands.subList(0, 64));
		var serializer = WorldFluvialManifestV4.serializer(largest.key());
		assertEquals(64, serializer.deserialize(serializer.serialize(largest)).islands().size());
		assertThrows(IllegalArgumentException.class, () -> new WorldFluvialManifestV4(EXPLORATION, Source.WORLD_SNAPSHOT, 1, METADATA, islands),
			"a snapshot cannot advertise more than 64 READY islands");
		assertThrows(IllegalArgumentException.class, () -> new WorldFluvialManifestV4(EXPLORATION, Source.EDITOR, 6, METADATA, islands.subList(0, 6)));
		assertThrows(IllegalArgumentException.class, () -> new WorldFluvialManifestV4(EXPLORATION, Source.WORLD_SNAPSHOT, 1, METADATA,
			List.of(islands.get(0), islands.get(0))));
		assertThrows(IllegalArgumentException.class, () -> new WorldFluvialManifestV4(EXPLORATION, Source.WORLD_SNAPSHOT, 1, METADATA,
			List.of(islands.get(0), islands.get(2), islands.get(1))));
		Island second = islands.get(1);
		Island duplicateRaster = new Island(second.domainId(), second.lattice(), second.ownedBox(), second.enclosed(),
			second.riverContinents(), second.nodeBudget(), second.storedFormHash(), islands.get(0).raster(), second.vectors());
		assertThrows(IllegalArgumentException.class, () -> new WorldFluvialManifestV4(EXPLORATION, Source.EDITOR, 2, METADATA,
			List.of(islands.get(0), duplicateRaster)));

		byte[] encoded = serializer.serialize(largest);
		int countOffset;
		try (DataInputStream input = data(encoded)) {
			input.skipNBytes(3 * Integer.BYTES);
			FluvialTransportIdentity.read(input);
			countOffset = encoded.length - input.available() + 2;
		}
		byte[] excessive = encoded.clone();
		excessive[countOffset] = 65;
		assertThrows(RequiredArtifactException.class, () -> WorldFluvialManifestV4.serializer(manifestKey(excessive)).deserialize(excessive));
		byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
		assertThrows(RequiredArtifactException.class, () -> WorldFluvialManifestV4.serializer(manifestKey(trailing)).deserialize(trailing));
		ByteBuffer.wrap(encoded).putInt(2 * Integer.BYTES, GeodesicOwnership.RULE_VERSION + 1);
		var unsupported = assertThrows(UnsupportedArtifactVersionException.class,
			() -> WorldFluvialManifestV4.serializer(manifestKey(encoded)).deserialize(encoded));
		assertEquals("ownership rule", unsupported.layer());
		assertThrows(RequiredArtifactException.class, () -> serializer.readFrom(new InputStream() {
			@Override public int read() { throw new AssertionError("Oversized payload should be refused before any read"); }
		}, WorldFluvialManifestV4.MAXIMUM_PAYLOAD_BYTES + 1));
	}

	@Test
	void transportChecksStablePolicyDimensionAndScaleDuringDecode() throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		EXPLORATION.write(new DataOutputStream(bytes));
		byte[] encoded = bytes.toByteArray();
		assertEquals(EXPLORATION, FluvialTransportIdentity.read(data(encoded)));
		byte[] policy = encoded.clone();
		policy[policy.length - 1] = (byte) 255;
		assertThrows(RequiredArtifactException.class, () -> FluvialTransportIdentity.read(data(policy)));
		byte[] dimension = encoded.clone();
		ByteBuffer.wrap(dimension).putShort(Long.BYTES, (short) 32767);
		assertThrows(RequiredArtifactException.class, () -> FluvialTransportIdentity.read(data(dimension)));
		byte[] scale = encoded.clone();
		ByteBuffer.wrap(scale).putInt(scale.length - Byte.BYTES - Double.BYTES - Integer.BYTES, 0);
		assertThrows(RequiredArtifactException.class, () -> FluvialTransportIdentity.read(data(scale)));
	}

	@Test
	void metadataRoundTripsTheActualBudgetsAndDeduplicatesSharedGeometry() throws Exception {
		var fixture = fixture();
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		ArtifactFingerprint digest = CanonicalLandmassFile.writeV4(output, EXPLORATION, fixture.islands(), fixture.prepared(), fixture.geometry());
		byte[] encoded = output.toByteArray();
		assertEquals(hashOf(encoded), digest);
		assertEquals(CanonicalLandmassFile.VERSION_V4, ByteBuffer.wrap(encoded).getInt(Integer.BYTES));
		var manifest = manifest(fixture.islands(), digest);
		var found = CanonicalLandmassFile.readV4(new FilterInputStream(new ByteArrayInputStream(encoded)) {
			@Override public int available() { return 0; }
			@Override public int read(byte[] bytes, int offset, int length) throws IOException {
				return super.read(bytes, offset, Math.min(length, 7));
			}
		}, manifest);
		assertEquals(FastMode.PRESET, found.fastMode());
		assertEquals(fixture.islands().stream().map(Island::domainId).toList(), new ArrayList<>(found.prepared().keySet()));
		for (Island island : fixture.islands()) {
			Prepared expected = fixture.prepared().get(island.domainId()), actual = found.prepared().get(island.domainId());
			assertEquals(island.nodeBudget(), actual.nodeBudget());
			assertEquals(ComputationProfile.STANDARD, actual.profile());
			assertEquals(expected.geometryKeys(), actual.geometryKeys());
			FineOnlyStoreTest.assertDescriptor(expected.descriptor(), actual.descriptor());
		}
		assertEquals(fixture.geometry(), found.geometry());
		assertEquals(3, found.geometry().size());
		assertThrows(UnsupportedOperationException.class, found.geometry()::clear);
		assertThrows(UnsupportedOperationException.class, found.prepared()::clear);
		assertArrayEquals(encoded, write(fixture.islands(), found.prepared(), found.geometry()));
	}

	@Test
	void profileMetadataReadsTheFutureModeIndependentlyAndRejectsNewerVersions() throws Exception {
		var fixture = fixture();
		var firstId = fixture.islands().getFirst().domainId();
		var secondId = fixture.islands().get(1).domainId();
		var prepared = new LinkedHashMap<>(fixture.prepared());
		var member = prepared.get(firstId);
		prepared.put(firstId, new Prepared(member.descriptor(), member.nodeBudget(), member.geometryKeys(), ComputationProfile.FAST));
		var output = new ByteArrayOutputStream();
		var digest = CanonicalLandmassFile.writeV4(output, EXPLORATION, fixture.islands(), prepared, fixture.geometry(), FastMode.FAST);
		byte[] encoded = output.toByteArray();
		assertEquals(CanonicalLandmassFile.VERSION_V5, ByteBuffer.wrap(encoded).getInt(Integer.BYTES));
		var manifest = manifest(fixture.islands(), digest);
		var found = CanonicalLandmassFile.readV4(data(encoded), manifest);
		assertEquals(FastMode.FAST, found.fastMode());
		assertEquals(ComputationProfile.FAST, found.prepared().get(firstId).profile());
		assertEquals(ComputationProfile.STANDARD, found.prepared().get(secondId).profile());

		int firstProfile;
		try (var input = data(encoded)) {
			input.skipNBytes(2 * Integer.BYTES);
			FluvialTransportIdentity.read(input);
			input.readUnsignedByte(); // Future mode.
			input.readUnsignedByte(); // Island count.
			int proofs = input.readUnsignedShort();
			input.skipNBytes((long) proofs * EnvelopeRef.WIRE_BYTES + LandmassEntry.DOMAIN_ID_LENGTH + Byte.BYTES + Integer.BYTES);
			firstProfile = encoded.length - input.available();
		}
		byte[] futureRevision = encoded.clone();
		ByteBuffer.wrap(futureRevision).putInt(firstProfile + Integer.BYTES, ComputationProfile.FAST.revision() + 1);
		var profileFailure = assertThrows(UnsupportedArtifactVersionException.class, () ->
			CanonicalLandmassFile.readV4(data(futureRevision), manifest(fixture.islands(), hashOf(futureRevision))));
		assertEquals(ComputationProfile.FAST.revision() + 1, profileFailure.foundVersion());
		assertEquals(ComputationProfile.FAST.revision(), profileFailure.supportedVersion());

		byte[] futureVersion = encoded.clone();
		ByteBuffer.wrap(futureVersion).putInt(Integer.BYTES, CanonicalLandmassFile.VERSION_V5 + 1);
		var formatFailure = assertThrows(UnsupportedArtifactVersionException.class, () ->
			CanonicalLandmassFile.readV4(data(futureVersion), manifest(fixture.islands(), hashOf(futureVersion))));
		assertEquals("format", formatFailure.layer());
		assertEquals(CanonicalLandmassFile.VERSION_V5 + 1, formatFailure.foundVersion());
		assertEquals(CanonicalLandmassFile.VERSION_V5, formatFailure.supportedVersion());
	}

	@Test
	void metadataRejectsProofHashTamperingAndRehashedStructuralDamage() throws Exception {
		var fixture = fixture();
		byte[] encoded = write(fixture.islands(), fixture.prepared(), fixture.geometry());
		var manifest = manifest(fixture.islands(), hashOf(encoded));
		int firstProof, firstReference;
		try (DataInputStream input = data(encoded)) {
			input.skipNBytes(2 * Integer.BYTES);
			FluvialTransportIdentity.read(input);
			input.readUnsignedByte();
			int proofs = input.readUnsignedShort();
			firstProof = encoded.length - input.available();
			input.skipNBytes((long) proofs * EnvelopeRef.WIRE_BYTES + LandmassEntry.DOMAIN_ID_LENGTH + Byte.BYTES + Integer.BYTES);
			int descriptorBytes = input.readInt();
			input.skipNBytes(descriptorBytes + Short.BYTES);
			firstReference = encoded.length - input.available();
		}
		byte[] alteredProof = encoded.clone();
		alteredProof[firstProof + EnvelopeRef.WIRE_BYTES - 1] ^= 1;
		assertEquals("Canonical metadata SHA-256 differs from the manifest",
			assertThrows(IOException.class, () -> CanonicalLandmassFile.readV4(data(alteredProof), manifest),
				"tampered canonical metadata must fail its raw digest").getMessage());
		byte[] unknownReference = encoded.clone();
		ByteBuffer.wrap(unknownReference).putShort(firstReference, (short) fixture.geometry().size());
		assertEquals("Canonical geometry reference names an unknown proof", assertThrows(IOException.class, () ->
			CanonicalLandmassFile.readV4(data(unknownReference), manifest(fixture.islands(), hashOf(unknownReference)))).getMessage());
		byte[] duplicateProof = encoded.clone();
		System.arraycopy(duplicateProof, firstProof, duplicateProof, firstProof + EnvelopeRef.WIRE_BYTES, EnvelopeRef.WIRE_BYTES);
		assertEquals("Canonical geometry proofs are repeated, unordered or too large", assertThrows(IOException.class, () ->
			CanonicalLandmassFile.readV4(data(duplicateProof), manifest(fixture.islands(), hashOf(duplicateProof)))).getMessage());
		byte[] trailing = Arrays.copyOf(encoded, encoded.length + 1);
		assertThrows(IOException.class, () -> CanonicalLandmassFile.readV4(data(trailing), manifest(fixture.islands(), hashOf(trailing))));
		assertThrows(IOException.class, () -> CanonicalLandmassFile.readV4(data(Arrays.copyOf(encoded, encoded.length - 1)), manifest));
		ByteBuffer.wrap(encoded).putInt(Integer.BYTES, 3);
		var older = assertThrows(UnsupportedArtifactVersionException.class, () -> CanonicalLandmassFile.readV4(data(encoded), manifest));
		assertEquals(3, older.foundVersion());
		assertEquals(CanonicalLandmassFile.VERSION_V4, older.supportedVersion());
	}

	@Test
	void metadataRequiresExactSeedBudgetConsistentDomainPresetAndProofs() throws Exception {
		var fixture = fixture();
		assertThrows(IllegalArgumentException.class, () -> CanonicalLandmassFile.writeV4(new ByteArrayOutputStream(),
			identity(StoreLandmasses.SEED ^ (1L << 48), EXPLORATION.policy()), fixture.islands(), fixture.prepared(), fixture.geometry()));

		var prepared = new LinkedHashMap<>(fixture.prepared());
		Island second = fixture.islands().get(1);
		Prepared original = prepared.get(second.domainId());
		prepared.put(second.domainId(), new Prepared(original.descriptor(), original.nodeBudget() + 1, original.geometryKeys()));
		assertThrows(IllegalArgumentException.class, () -> write(fixture.islands(), prepared, fixture.geometry()));

		HydrologyDomainDescriptor differentPreset = withDifferentPreset(original.descriptor());
		prepared.remove(second.domainId());
		prepared.put(differentPreset.id().value(), new Prepared(differentPreset, original.nodeBudget(), original.geometryKeys()));
		List<Island> differentIslands = List.of(fixture.islands().get(0), island(differentPreset.id().value(), second.nodeBudget()));
		assertThrows(IllegalArgumentException.class, () -> write(differentIslands, prepared, fixture.geometry()));

		var wrongProofs = new LinkedHashMap<>(fixture.geometry());
		ArtifactKey firstKey = original.geometryKeys().get(0);
		wrongProofs.put(firstKey, geometry("different key"));
		assertThrows(IllegalArgumentException.class, () -> write(fixture.islands(), fixture.prepared(), wrongProofs));
		wrongProofs.remove(firstKey);
		assertThrows(IllegalArgumentException.class, () -> write(fixture.islands(), fixture.prepared(), wrongProofs));
		wrongProofs.put(firstKey, fixture.geometry().get(firstKey));
		EnvelopeRef extra = geometry("unreferenced");
		wrongProofs.put(extra.key(), extra);
		assertThrows(IllegalArgumentException.class, () -> write(fixture.islands(), fixture.prepared(), wrongProofs));
	}

	@Test
	void metadataBoundsAggregateGeometrySlotsOnWriteAndRead() throws Exception {
		var fixture = fixture();
		Map<ArtifactKey, EnvelopeRef> proofs = new LinkedHashMap<>();
		for (int index = 0; index < 2049; index++) {
			EnvelopeRef proof = geometry("region " + index);
			proofs.put(proof.key(), proof);
		}
		List<ArtifactKey> keys = new ArrayList<>(proofs.keySet());
		Island first = fixture.islands().get(0), second = fixture.islands().get(1);
		Prepared base = fixture.prepared().get(first.domainId()), explored = fixture.prepared().get(second.domainId());
		Map<String, Prepared> prepared = new LinkedHashMap<>();
		prepared.put(first.domainId(), new Prepared(base.descriptor(), base.nodeBudget(), keys));
		prepared.put(second.domainId(), new Prepared(explored.descriptor(), explored.nodeBudget(), keys.subList(0, 2047)));
		byte[] encoded = write(fixture.islands(), prepared, proofs);
		assertEquals(2049, CanonicalLandmassFile.readV4(data(encoded), manifest(fixture.islands(), hashOf(encoded))).geometry().size());

		prepared.put(second.domainId(), new Prepared(explored.descriptor(), explored.nodeBudget(), keys.subList(0, 2048)));
		assertThrows(IllegalArgumentException.class, () -> write(fixture.islands(), prepared, proofs));
		byte[] excessive = Arrays.copyOf(encoded, encoded.length + Short.BYTES);
		int lastCount = encoded.length - (1 + 2047) * Short.BYTES;
		int newIndex = keys.stream().sorted(Comparator.comparing(key -> key.fingerprint().value())).toList().indexOf(keys.get(2047));
		ByteBuffer.wrap(excessive).putShort(lastCount, (short) 2048).putShort(encoded.length, (short) newIndex);
		assertEquals("Canonical geometry reference count is invalid", assertThrows(IOException.class, () ->
			CanonicalLandmassFile.readV4(data(excessive), manifest(fixture.islands(), hashOf(excessive))),
			"decoded canonical metadata cannot exceed 4096 references").getMessage());
	}

	private record Fixture(List<Island> islands, Map<String, Prepared> prepared, Map<ArtifactKey, EnvelopeRef> geometry) { }

	private static Fixture fixture() {
		var coarse = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { FineOnlyStoreTest.node(1, 1), FineOnlyStoreTest.node(2, 1) });
		var fine = FineOnlyStoreTest.descriptor(LandmassKind.FINE_ONLY, new long[] { FineOnlyStoreTest.node(-2, 1) });
		Island first = island(coarse.id().value(), 100), second = island(fine.id().value(), 200);
		EnvelopeRef shared = geometry("shared"), base = geometry("coarse"), detached = geometry("fine");
		Map<String, Prepared> prepared = new LinkedHashMap<>();
		prepared.put(second.domainId(), new Prepared(fine, second.nodeBudget(), List.of(detached.key(), shared.key())));
		prepared.put(first.domainId(), new Prepared(coarse, first.nodeBudget(), List.of(shared.key(), base.key())));
		Map<ArtifactKey, EnvelopeRef> geometry = Map.of(shared.key(), shared, base.key(), base, detached.key(), detached);
		return new Fixture(List.of(first, second), prepared, geometry);
	}

	private static HydrologyDomainDescriptor withDifferentPreset(HydrologyDomainDescriptor before) {
		var preset = new IslandDomainFingerprint(hash("other domain preset").value());
		var id = HydrologyDomainId.create(before.seed(), preset, before.canonicalAnchorX(), before.canonicalAnchorZ(), before.algorithmVersion());
		long content = HydrologyDomainIntegrity.hash(before.seed(), preset.value(), before.algorithmVersion(), before.canonicalAnchorX(),
			before.canonicalAnchorZ(), before.landBounds(), before.samplingBounds(), before.coarseSpacing(), before.refinementSpacing(),
			before.oceanGuardCells(), before.coarseLandMask(), before.coastline(), before.outletBoundary());
		return new HydrologyDomainDescriptor(id, before.seed(), preset, before.algorithmVersion(), before.canonicalAnchorX(), before.canonicalAnchorZ(),
			before.landBounds(), before.samplingBounds(), before.coarseSpacing(), before.refinementSpacing(), before.oceanGuardCells(),
			before.coarseLandMask(), before.coastline(), before.outletBoundary(), content);
	}

	private static byte[] write(List<Island> islands, Map<String, Prepared> prepared, Map<ArtifactKey, EnvelopeRef> geometry) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		CanonicalLandmassFile.writeV4(bytes, EXPLORATION, islands, prepared, geometry);
		return bytes.toByteArray();
	}

	private static WorldFluvialManifestV4 manifest(List<Island> islands, ArtifactFingerprint metadata) {
		return new WorldFluvialManifestV4(EXPLORATION, Source.WORLD_SNAPSHOT, 1, metadata, islands);
	}

	private static Island island(String id, int budget) {
		return new Island(id, new LandmassEntry.Lattice(-48, 0, 4, 4, 16), new LandmassEntry.OwnedBox(-46, 1, 0, 47), true,
			List.of(-7L, 1L), budget, hash("stored " + id),
			envelope(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, id, CompressionCodec.NONE),
			envelope(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, id, CompressionCodec.DEFLATE));
	}

	private static EnvelopeRef geometry(String name) {
		return envelope(ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION, name, CompressionCodec.DEFLATE);
	}

	private static EnvelopeRef envelope(ArtifactKind kind, int version, String name, CompressionCodec codec) {
		ArtifactKey key = new ArtifactKey(kind, version, hash(kind.extension() + " key " + name));
		int decoded = 83, encoded = codec == CompressionCodec.NONE ? decoded : 41;
		return EnvelopeRef.of(new ArtifactStreams.Header(key, codec, decoded, encoded, hash(kind.extension() + " payload " + name), 0));
	}

	private static FluvialTransportIdentity identity(long seed, FluvialWorldPolicy policy) {
		return new FluvialTransportIdentity(seed, DIMENSION, hash("preset"), hash("terrain"), hash("shaping"), hash("noise"),
			StoreLandmasses.UNITS, StoreLandmasses.SEA, policy);
	}

	private static ArtifactKey manifestKey(byte[] payload) {
		return new ArtifactKey(ArtifactKind.MANIFEST, WorldFluvialManifestV4.VERSION, hashOf(payload));
	}

	private static String domainId(int index) { return String.format("%032x", index); }
	private static ArtifactFingerprint hash(String label) { return ArtifactFingerprint.hashUtf8(label); }
	private static ArtifactFingerprint hashOf(byte[] bytes) { return ArtifactFingerprint.hash(bytes); }
	private static DataInputStream data(byte[] bytes) { return new DataInputStream(new ByteArrayInputStream(bytes)); }
}
