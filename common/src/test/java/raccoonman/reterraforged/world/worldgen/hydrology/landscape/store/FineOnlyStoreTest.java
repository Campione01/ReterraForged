package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;

@ExtendWith(TestDeadlines.class)
@Timeout(120 * TestDeadlines.WATCHDOG_MULTIPLIER)
public class FineOnlyStoreTest {
	@TempDir Path root;
	static PreparedLandmass solved;

	@BeforeAll
	static void solve() { solved = StoreLandmasses.solve(0, 0); }

	@AfterAll
	static void release() { solved = null; }

	@Test
	void actualSpacingAndCompleteDescriptorSurviveCommitReopenAndExplored() throws Exception {
		StoreLandmasses.createEmptyStore(this.root);
		LandmassStore store = open(this.root);
		HydrologyDomainDescriptor coarse = descriptor(LandmassKind.COARSE, new long[] { node(-2, 0), node(-2, -1), node(-1, 0) });
		HydrologyDomainDescriptor fine = descriptor(LandmassKind.FINE_ONLY, new long[] { node(-32, 0), node(-32, -1), node(-31, 0) });
		assertNotEquals(coarse.id(), fine.id());
		PreparedLandmass ordinary = prepared(coarse), fineOnly = prepared(fine);
		LandmassEntry ordinaryEntry = store.commit(ordinary).entry(), fineEntry = store.commit(fineOnly).entry();
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, fineEntry.storedForm().prodAlgorithmVersion());
		assertEquals(StoredFormFiles.STORED_FORM_VERSION, fineEntry.storedForm().storedFormVersion());
		assertEquals(256, ordinaryEntry.coarseLand().spacing());
		assertEquals(16, fineEntry.coarseLand().spacing());
		assertFalse(store.commit(fineOnly).entryWritten());
		LandmassStore reopened = open(this.root);
		for (PreparedLandmass expected : List.of(ordinary, fineOnly)) {
			LandmassEntry restored = reopened.lookup(expected.details().domainId()).entry();
			assertDescriptor(expected.details().descriptor(), restored.descriptor());
			assertEquals(expected.details().coarseLand(), restored.coarseLand());
			try (LandmassStore.Opened opened = reopened.open(restored, 1)) {
				assertEquals(restored.domainId(), opened.entry().domainId());
			}
		}
		assertEquals(2, reopened.explored().size());
		assertTrue(reopened.explored().stream().allMatch(entry -> entry.entry().descriptor() != null));
	}

	@Test
	void adoptionAndRefusalPreserveIdentityWhileOldConstructorsRemainUsable() throws Exception {
		StoreLandmasses.createEmptyStore(this.root);
		HydrologyDomainDescriptor identity = descriptor(LandmassKind.FINE_ONLY, new long[] { node(1, 1), node(2, 1) });
		PreparedLandmass prepared = prepared(identity);
		LandmassStore store = open(this.root);
		LandmassEntry committed = store.commit(prepared).entry();
		Files.delete(store.directory().resolve(committed.fileName()));
		LandmassStore reopened = open(this.root);
		assertEquals(LandmassStore.State.ORPHANED, reopened.lookup(committed.domainId()).state());
		assertDescriptor(identity, reopened.adopt(prepared.details()).descriptor());
		HydrologyDomainDescriptor refused = descriptor(LandmassKind.FINE_ONLY, new long[] { node(11, 1), node(12, 1) });
		reopened.commitRefusal(refused.id().value(), 1000, CoarseLand.of(16, refused.coarseLandMask()),
			new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "test refusal"), refused);
		assertDescriptor(refused, open(this.root).lookup(refused.id().value()).entry().descriptor());
		assertNull(new PreparedLandmass.Details("0".repeat(32), 1, true, new long[0], CoarseLand.of(256, new long[] { 0 })).descriptor());
		assertThrows(IllegalArgumentException.class, () -> new PreparedLandmass.Details(identity.id().value(), 1, true, new long[0],
			CoarseLand.of(256, identity.coarseLandMask()), identity));
		PreparedLandmass withoutIdentity = new PreparedLandmass(new PreparedLandmass.Details(prepared.details().domainId(), prepared.details().nodeBudget(),
			true, prepared.details().riverContinents(), prepared.details().coarseLand()), prepared.stored(), prepared.storedFormHash(), prepared.inputContentHash());
		assertEquals(StoredLandmassException.Reason.CONFLICT,
			assertThrows(StoredLandmassException.class, () -> reopened.commit(withoutIdentity)).reason());
	}

	@Test
	void aDamagedFineOnlyEntryCanBeRecomputedAndReopenedWithItsIdentity() throws Exception {
		StoreLandmasses.createEmptyStore(this.root);
		HydrologyDomainDescriptor identity = descriptor(LandmassKind.FINE_ONLY, new long[] { node(41, -1), node(41, 0), node(42, 0) });
		PreparedLandmass computed = prepared(identity);
		LandmassStore initial = open(this.root);
		LandmassEntry entry = initial.commit(computed).entry();
		byte[] damaged = entry.serialize();
		damaged[damaged.length - 1] ^= 1;
		Files.write(initial.directory().resolve(entry.fileName()), damaged);
		LandmassStore repair = open(this.root);
		LandmassStore.Lookup failed = repair.lookup(entry.domainId());
		assertEquals(LandmassStore.State.DAMAGED, failed.state());
		assertEquals(LandmassStore.State.ABSENT, repair.prepareRecompute(entry.domainId(), failed.failure()).state());
		repair.commit(computed);
		LandmassStore reopened = open(this.root);
		LandmassEntry restored = reopened.lookup(entry.domainId()).entry();
		assertDescriptor(identity, restored.descriptor());
		assertEquals(entry, restored);
		assertEquals(1, reopened.explored().size());
		try (LandmassStore.Opened opened = reopened.open(restored, 1)) {
			LandmassStoreTest.assertReadsAs(computed, opened.island());
		}
		assertTrue(reopened.inventory().leftovers().isEmpty());
		assertTrue(reopened.inventory().unreferencedArtifacts().isEmpty());
	}

	@Test
	void largeSparseFineComponentIsLosslessAndOrdinaryBundleEncodingDoesNotChange() throws Exception {
		long[] frame = new long[4 * 10032];
		int count = 0;
		for (int coordinate = 1; coordinate <= 10033; coordinate++) {
			frame[count++] = node(coordinate, 1);
			frame[count++] = node(coordinate, 10033);
			if (coordinate > 1 && coordinate < 10033) {
				frame[count++] = node(1, coordinate);
				frame[count++] = node(10033, coordinate);
			}
		}
		assertEquals(frame.length, count);
		CoarseLand sparse = CoarseLand.of(16, frame);
		assertTrue((long) sparse.width() * sparse.height() > CoarseLand.MAXIMUM_NODES);
		assertTrue(sparse.containsBlock(16, 16));
		assertFalse(sparse.contains(5000, 5000));
		assertEquals(sparse, readMask(writeMask(sparse)));
		assertTrue(writeMask(sparse).length < 1_000_000);
		assertThrows(IOException.class, () -> sparse.write(new DataOutputStream(new ByteArrayOutputStream())));
		CoarseLand dense = CoarseLand.of(256, new long[] { node(-1, 2), node(0, 3) });
		ByteArrayOutputStream actual = new ByteArrayOutputStream(), expected = new ByteArrayOutputStream();
		dense.write(new DataOutputStream(actual));
		try (DataOutputStream output = new DataOutputStream(expected)) {
			for (int value : new int[] { 256, -1, 2, 2, 2 }) output.writeInt(value);
			output.writeByte(9);
		}
		assertArrayEquals(expected.toByteArray(), actual.toByteArray());
		assertEquals(dense, CoarseLand.read(new DataInputStream(new ByteArrayInputStream(actual.toByteArray()))));
	}

	@Test
	void fourMillionSparseNodesAndTheirDescriptorRoundTripWithinTheTestHeap() throws Exception {
		assertTrue(Runtime.getRuntime().maxMemory() <= 512L * 1024 * 1024, "the full-cap regression must run with at most 512 MiB");
		Path file = this.root.resolve("full-cap.landmass");
		LargeExpected expected = writeLargeEntry(file);
		LandmassEntry restored = LandmassEntry.parse(Files.readAllBytes(file), expected.id());
		assertEquals(4_000_000, restored.coarseLand().count());
		assertEquals(16, restored.coarseLand().spacing());
		assertEquals(LandmassKind.FINE_ONLY, restored.descriptor().canonicalKind().orElseThrow());
		assertEquals(expected.contentHash(), restored.descriptor().contentHash());
		long[] nodes = restored.descriptor().coarseLandMask();
		assertTrue(restored.coarseLand().sameNodes(nodes));
		int at = 0;
		for (int x = 1; x <= 4000; x++) {
			for (int z = 1; z <= 1999; z++) {
				if (x == 1 || (z & 1) != 0 && (x < 4000 || z == 1999)) assertEquals(node(x, z), nodes[at++]);
			}
		}
		assertEquals(4_000_000, at);
		assertTrue(Files.size(file) > 60_000_000L);
	}

	private record LargeExpected(String id, long contentHash) { }

	private static LargeExpected writeLargeEntry(Path file) throws Exception {
		long[] nodes = new long[4_000_000];
		int at = 0;
		for (int x = 1; x <= 4000; x++) {
			for (int z = 1; z <= 1999; z++) {
				if (x == 1 || (z & 1) != 0 && (x < 4000 || z == 1999)) nodes[at++] = node(x, z);
			}
		}
		HydrologyDomainDescriptor descriptor = descriptor(LandmassKind.FINE_ONLY, nodes);
		LandmassEntry entry = LandmassEntry.legacyRivers(ArtifactFingerprint.hashUtf8("large mask world"), descriptor.id().value(), 1_000_000,
			CoarseLand.of(16, nodes), "NO_COASTAL_BASIN", "metadata capacity fixture", descriptor);
		Files.write(file, entry.serialize());
		return new LargeExpected(descriptor.id().value(), descriptor.contentHash());
	}

	@Test
	void advertisedMaskAndDescriptorLengthsCannotAllocateBeyondTheirPayload() throws Exception {
		ByteArrayOutputStream corrupt = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(corrupt)) {
			output.writeByte(1);
			output.writeInt(16);
			output.writeInt(CoarseLand.MAXIMUM_SPARSE_NODES);
			output.writeLong(0L);
		}
		assertThrows(IOException.class, () -> readMask(corrupt.toByteArray()));
		HydrologyDomainDescriptor descriptor = descriptor(LandmassKind.FINE_ONLY, new long[] { node(1, 1) });
		byte[] encoded = LandmassEntry.legacyRivers(ArtifactFingerprint.hashUtf8("world"), descriptor.id().value(), 1,
			CoarseLand.of(16, descriptor.coarseLandMask()), "NO_COASTAL_BASIN", "test", descriptor).serialize();
		int descriptorLength;
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded))) {
			input.skipNBytes(8 + 32 + 32 + 1 + 1 + 4);
			assertEquals(1, input.readUnsignedByte());
			CoarseLand.readStore(input);
			descriptorLength = encoded.length - input.available();
		}
		byte[] tooLong = encoded.clone();
		ByteBuffer.wrap(tooLong).putInt(descriptorLength, LandmassEntry.MAXIMUM_BYTES);
		rehash(tooLong);
		assertThrows(StoredLandmassException.class, () -> LandmassEntry.parse(tooLong, descriptor.id().value()));
		byte[] fakeArray = encoded.clone();
		int payload = descriptorLength + Integer.BYTES;
		byte[] futurePayload = encoded.clone();
		ByteBuffer.wrap(futurePayload).putInt(payload + Integer.BYTES, 2);
		rehash(futurePayload);
		StoredLandmassException future = assertThrows(StoredLandmassException.class, () -> LandmassEntry.parse(futurePayload, descriptor.id().value()));
		assertEquals(StoredLandmassException.Reason.UNSUPPORTED_VERSION, future.reason());
		assertEquals(VersionDirection.NEWER, future.versionDirection());
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(fakeArray, payload, fakeArray.length - payload))) {
			input.skipNBytes(8);
			input.readUTF(); input.readLong(); input.readUTF(); input.skipNBytes(14L * Integer.BYTES);
			ByteBuffer.wrap(fakeArray).putInt(fakeArray.length - input.available(), 16_000_000);
		}
		rehash(fakeArray);
		assertThrows(StoredLandmassException.class, () -> LandmassEntry.parse(fakeArray, descriptor.id().value()));
	}

	@Test
	void entryOneAndLayoutTwoAreExplicitlyOlder() throws Exception {
		StoreLandmasses.createEmptyStore(this.root);
		LandmassStore store = open(this.root);
		LandmassEntry entry = store.commit(solved).entry();
		byte[] old = entry.serialize();
		ByteBuffer.wrap(old).putInt(4, 1);
		rehash(old);
		assertEquals(VersionDirection.OLDER, assertThrows(StoredLandmassException.class, () -> LandmassEntry.parse(old, entry.domainId())).versionDirection());
		Files.move(store.directory(), this.root.resolve("v2"));
		assertEquals(VersionDirection.OLDER, assertThrows(FluvialOverlayUnavailableException.class, () -> open(this.root)).versionDirection());
	}

	static HydrologyDomainDescriptor descriptor(LandmassKind kind, long[] supplied) {
		long[] nodes = supplied.clone();
		Arrays.sort(nodes);
		long first = nodes[0];
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long node : nodes) {
			if (NearestCoarseLand.compareSigned(node, first) < 0) first = node;
			int x = Math.multiplyExact((int) (node >> 32), kind.spacing()), z = Math.multiplyExact((int) node, kind.spacing());
			minX = Math.min(minX, x); minZ = Math.min(minZ, z); maxX = Math.max(maxX, x); maxZ = Math.max(maxZ, z);
		}
		int anchorX = Math.multiplyExact((int) (first >> 32), kind.spacing()), anchorZ = Math.multiplyExact((int) first, kind.spacing());
		IslandDomainFingerprint fingerprint = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("fine store domain preset").value());
		HydrologyBounds land = new HydrologyBounds(minX, minZ, maxX, maxZ), sampling = land.expand(192);
		long[] coastline = { first }, outlets = { nodes[nodes.length - 1] };
		long hash = HydrologyDomainIntegrity.hash(StoreLandmasses.SEED, fingerprint.value(), kind.identityVersion(), anchorX, anchorZ,
			land, sampling, kind.spacing(), 16, 2, nodes, coastline, outlets);
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(StoreLandmasses.SEED, fingerprint, anchorX, anchorZ, kind.identityVersion()),
			StoreLandmasses.SEED, fingerprint, kind.identityVersion(), anchorX, anchorZ, land, sampling, kind.spacing(), 16, 2, nodes, coastline, outlets, hash);
	}

	/** Hash-valid wire fixtures whose identity version/spacing may deliberately be unsupported. */
	static HydrologyDomainDescriptor reidentify(HydrologyDomainDescriptor source, int version, int spacing) {
		long hash = HydrologyDomainIntegrity.hash(source.seed(), source.presetFingerprint().value(), version, source.canonicalAnchorX(), source.canonicalAnchorZ(),
			source.landBounds(), source.samplingBounds(), spacing, source.refinementSpacing(), source.oceanGuardCells(), source.coarseLandMask(), source.coastline(), source.outletBoundary());
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(source.seed(), source.presetFingerprint(), source.canonicalAnchorX(), source.canonicalAnchorZ(), version),
			source.seed(), source.presetFingerprint(), version, source.canonicalAnchorX(), source.canonicalAnchorZ(), source.landBounds(), source.samplingBounds(),
			spacing, source.refinementSpacing(), source.oceanGuardCells(), source.coarseLandMask(), source.coastline(), source.outletBoundary(), hash);
	}

	static PreparedLandmass prepared(HydrologyDomainDescriptor descriptor) {
		return new PreparedLandmass(new PreparedLandmass.Details(descriptor.id().value(), StoreLandmasses.NODE_BUDGET, true,
			solved.details().riverContinents(), CoarseLand.of(descriptor.coarseSpacing(), descriptor.coarseLandMask()), descriptor),
			solved.stored(), solved.storedFormHash(), solved.inputContentHash());
	}

	// An entry read is admitted against the free heap of the moment, garbage included, and this class's four-million-node test
	// leaves the 512 MiB test heap nearly full of garbage: what the heap happens to hold is not what these tests read entries for.
	static LandmassStore open(Path root) throws Exception {
		LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), ignored -> { });
		store.entryReadHeap(() -> Long.MAX_VALUE);
		return store;
	}
	static long node(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	static void assertDescriptor(HydrologyDomainDescriptor expected, HydrologyDomainDescriptor actual) throws IOException {
		assertArrayEquals(new DomainArtifactSerializer().serialize(expected), new DomainArtifactSerializer().serialize(actual));
	}
	static void rehash(byte[] encoded) throws Exception {
		MessageDigest digest = MessageDigest.getInstance("SHA-256");
		digest.update(encoded, 0, encoded.length - ArtifactFingerprint.BYTE_LENGTH);
		System.arraycopy(digest.digest(), 0, encoded, encoded.length - ArtifactFingerprint.BYTE_LENGTH, ArtifactFingerprint.BYTE_LENGTH);
	}
	private static byte[] writeMask(CoarseLand land) throws IOException {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		land.writeStore(new DataOutputStream(output));
		return output.toByteArray();
	}
	private static CoarseLand readMask(byte[] bytes) throws IOException {
		return CoarseLand.readStore(new DataInputStream(new ByteArrayInputStream(bytes)));
	}
}
