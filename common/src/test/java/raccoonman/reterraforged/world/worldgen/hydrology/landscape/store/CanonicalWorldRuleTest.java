package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;

class CanonicalWorldRuleTest {
	@TempDir Path root;

	@Test
	void theWorldRuleIsInsideTheIdentityPrefixButBudgetAndSeededEntriesAreNot() throws Exception {
		WorldRecord empty = current(1_000_000, List.of());
		WorldRecord seeded = current(12_000_000, List.of(new WorldRecord.Seeded("0".repeat(32), ArtifactFingerprint.hashUtf8("seeded entry"))));
		assertEquals(4, WorldRecord.FLAT_VERSION);
		assertEquals(5, LandmassStore.LAYOUT_VERSION);
		assertEquals(2, LandmassEntry.VERSION);
		assertEquals(3, CanonicalLandmassFile.VERSION);
		assertEquals(GeodesicOwnership.RULE_VERSION, GeodesicOwnershipCodec.SEMANTIC_VERSION);
		assertEquals(WorldRecord.CANONICAL_WORLD_RULE_VERSION, empty.canonicalWorldRuleVersion());
		assertEquals(empty.identityKey(), seeded.identityKey());
		assertNotEquals(ArtifactFingerprint.hash(empty.serialize()), ArtifactFingerprint.hash(seeded.serialize()));
		byte[] encoded = empty.serialize();
		int marker = markerOffset(encoded);
		int identityEnd = unsealedIdentityEnd(marker);
		assertEquals(WorldRecord.CANONICAL_WORLD_RULE_VERSION, ByteBuffer.wrap(encoded).getInt(marker));
		assertEquals(empty.initialNodeBudget(), ByteBuffer.wrap(encoded).getInt(identityEnd));
		assertEquals(empty.identityKey(), ArtifactFingerprint.hash(Arrays.copyOf(encoded, identityEnd)));
		ByteBuffer.wrap(encoded).putInt(marker, 7);
		assertNotEquals(empty.identityKey(), ArtifactFingerprint.hash(Arrays.copyOf(encoded, identityEnd)));
		assertEquals(WorldRecord.CANONICAL_WORLD_RULE_VERSION, WorldRecord.parse(empty.serialize(), "current").canonicalWorldRuleVersion());
	}

	@Test
	void realVersionOneWireWithoutAMarkerIsOlderForEmptyAndExploredOnlyWorlds() throws Exception {
		OldWire old = oldWire();
		assertEquals(1, ByteBuffer.wrap(old.bytes()).getInt(4));
		assertEquals(3, ByteBuffer.wrap(old.bytes()).getInt(8));
		assertEquals(current(1_000_000, List.of()).serialize().length - unsealedIdentityEnd(0), old.bytes().length);
		assertOlder(assertThrows(FluvialOverlayUnavailableException.class, () -> WorldRecord.parse(old.bytes(), "original v1 wire")));
		for (boolean explored : new boolean[] { false, true }) {
			for (String layout : List.of("v3", "v" + LandmassStore.LAYOUT_VERSION)) {
				Path world = this.root.resolve((explored ? "explored-" : "empty-") + layout);
				Path directory = Files.createDirectories(world.resolve(layout));
				Path record = directory.resolve(WorldRecord.FILE_NAME);
				Files.write(record, old.bytes());
				Path entryPath = directory.resolve("old-entry-not-used.landmass");
				byte[] entry = null;
				if (explored) {
					var descriptor = FineOnlyStoreTest.reidentify(FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { 0L }), 3, 256);
					String id = descriptor.id().value();
					entryPath = directory.resolve(LandmassEntry.fileName(id));
					entry = entryWire(descriptor, old.identityKey());
					Files.write(entryPath, entry);
					assertArrayEquals(old.identityKey().bytes(), Arrays.copyOfRange(entry, 8, 8 + ArtifactFingerprint.BYTE_LENGTH));
				}
				assertOlder(assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.open(world, StoreLandmasses.identity(), ignored -> { })));
				assertOlder(assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.openCanonical(world, StoreLandmasses.identity(),
					new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("domain").value()), ignored -> { })));
				assertArrayEquals(old.bytes(), Files.readAllBytes(record));
				if (entry != null) assertArrayEquals(entry, Files.readAllBytes(entryPath));
			}
		}
	}

	@Test
	void decisionElevenRuleSixIsTypedOlderForEmptyAndExploredOnlyWorlds() throws Exception {
		// The current wire refuses the old rule even with a current producer and layout.
		byte[] encoded = current(1_000_000, List.of()).serialize();
		int marker = markerOffset(encoded);
		ByteBuffer.wrap(encoded).putInt(marker, 6);
		ArtifactFingerprint oldIdentity = ArtifactFingerprint.hash(Arrays.copyOf(encoded, unsealedIdentityEnd(marker)));
		FineOnlyStoreTest.rehash(encoded);
		assertOlder(assertThrows(FluvialOverlayUnavailableException.class, () -> WorldRecord.parse(encoded, "D11 rule 6")));
		for (boolean explored : new boolean[] { false, true }) {
			Path world = this.root.resolve(explored ? "d11-explored" : "d11-empty");
			Path directory = Files.createDirectories(LandmassStore.directory(world));
			Path record = directory.resolve(WorldRecord.FILE_NAME);
			Files.write(record, encoded);
			var descriptor = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { 0L });
			assertEquals(6, descriptor.algorithmVersion());
			byte[] entry = entryWire(descriptor, oldIdentity);
			Path entryPath = directory.resolve(LandmassEntry.fileName(descriptor.id().value()));
			if (explored) Files.write(entryPath, entry);
			var failure = assertThrows(FluvialOverlayUnavailableException.class,
				() -> LandmassStore.open(world, StoreLandmasses.identity(), ignored -> { }));
			assertOlder(failure);
			assertTrue(failure.getMessage().contains("canonical world rule version 6 (this build reads " + WorldRecord.CANONICAL_WORLD_RULE_VERSION + ")"), failure::getMessage);
			assertOlder(assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.openCanonical(world, StoreLandmasses.identity(),
				descriptor.presetFingerprint(), ignored -> { })));
			assertArrayEquals(encoded, Files.readAllBytes(record));
			if (explored) assertArrayEquals(entry, Files.readAllBytes(entryPath));
		}
	}

	@Test
	void oldAndFutureMarkersStopBeforeAnEntryIsRead() throws Exception {
		WorldRecord world = current(1_000_000, List.of(new WorldRecord.Seeded("0".repeat(32), ArtifactFingerprint.hashUtf8("missing seeded entry"))));
		int currentVersion = WorldRecord.CANONICAL_WORLD_RULE_VERSION;
		for (int version = 3; version <= currentVersion + 1; version++) {
			Path directory = Files.createDirectories(LandmassStore.directory(this.root.resolve("marker-" + version)));
			byte[] encoded = world.serialize();
			ByteBuffer.wrap(encoded).putInt(markerOffset(encoded), version);
			FineOnlyStoreTest.rehash(encoded);
			Files.write(directory.resolve(WorldRecord.FILE_NAME), encoded);
			FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class,
				() -> LandmassStore.open(directory.getParent(), StoreLandmasses.identity(), ignored -> { }));
			if (version == currentVersion) {
				assertEquals(Reason.CORRUPT, failure.reason(), "only the current marker may reach the deliberately missing entry");
			} else {
				assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason());
				assertEquals(version < currentVersion ? VersionDirection.OLDER : VersionDirection.NEWER, failure.versionDirection());
				assertTrue(failure.getMessage().contains("canonical world rule"));
			}
			assertArrayEquals(encoded, Files.readAllBytes(directory.resolve(WorldRecord.FILE_NAME)));
		}
	}

	@Test
	void currentMarkerAllowsAnExploredOnlyWorldWithoutScanningItsEntries() throws Exception {
		StoreLandmasses.createEmptyStore(this.root);
		Path corruptEntry = LandmassStore.directory(this.root).resolve(LandmassEntry.fileName("0".repeat(32)));
		Files.write(corruptEntry, new byte[] { 1, 2, 3 });
		LandmassStore store = LandmassStore.open(this.root, StoreLandmasses.identity(), ignored -> { });
		assertEquals(WorldRecord.CANONICAL_WORLD_RULE_VERSION, store.world().canonicalWorldRuleVersion());
		assertEquals(LandmassStore.State.DAMAGED, store.lookup("0".repeat(32)).state());
		assertArrayEquals(new byte[] { 1, 2, 3 }, Files.readAllBytes(corruptEntry));
	}

	@Test
	void entryReadsExactCurrentIdentityPairsAndClassifiesRetiredWrongSpacingAndFuture() throws Exception {
		var coarse = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, new long[] { 0L });
		var fine = FineOnlyStoreTest.descriptor(LandmassKind.FINE_ONLY, new long[] { 0L });
		assertEquals(6, coarse.algorithmVersion());
		assertEquals(LandmassKind.FINE_ONLY.identityVersion(), fine.algorithmVersion());
		assertEquals(1, ByteBuffer.wrap(new DomainArtifactSerializer().serialize(coarse)).getInt(Integer.BYTES));
		for (var descriptor : List.of(coarse, fine)) {
			LandmassEntry read = LandmassEntry.parse(entryWire(descriptor), descriptor.id().value());
			FineOnlyStoreTest.assertDescriptor(descriptor, read.descriptor());
		}
		for (int[] pair : new int[][] { { 3, 256 }, { 4, 16 }, { 4, 256 }, { 5, 256 }, { 8, 256 }, { 7, 256 }, { 6, 16 } }) {
			var descriptor = FineOnlyStoreTest.reidentify(coarse, pair[0], pair[1]);
			StoredLandmassException failure = assertThrows(StoredLandmassException.class, () -> LandmassEntry.parse(entryWire(descriptor), descriptor.id().value()));
			if (pair[0] < 6 || pair[0] > 7) {
				assertEquals(StoredLandmassException.Reason.UNSUPPORTED_VERSION, failure.reason());
				assertEquals(pair[0] < 6 ? VersionDirection.OLDER : VersionDirection.NEWER, failure.versionDirection());
			} else {
				assertEquals(StoredLandmassException.Reason.CORRUPT, failure.reason());
			}
		}
	}

	private static WorldRecord current(int budget, List<WorldRecord.Seeded> seeded) {
		var identity = StoreLandmasses.identity();
		return new WorldRecord(identity.seed(), WorldFluvialBinding.DIMENSION_ID, identity.inputFingerprint(), identity.settingsFingerprint(),
			ExplorationRules.CURRENT, budget, seeded);
	}

	private record OldWire(byte[] bytes, ArtifactFingerprint identityKey) { }

	private static OldWire oldWire() throws Exception {
		var identity = StoreLandmasses.identity();
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		ArtifactFingerprint key;
		try (DataOutputStream output = new DataOutputStream(bytes)) {
			output.writeInt(0x52544657); output.writeInt(1); output.writeInt(3); output.writeInt(WorldFluvialBinding.EXPRESSION_VERSION);
			output.writeLong(identity.seed()); output.writeUTF(WorldFluvialBinding.DIMENSION_ID);
			output.write(identity.inputFingerprint().bytes()); output.write(identity.settingsFingerprint().bytes());
			output.writeByte(1); output.writeInt(ExplorationRules.BUDGET_RULE_VERSION); output.writeInt(ExplorationRules.RING_RULE_VERSION);
			key = ArtifactFingerprint.hash(bytes.toByteArray());
			output.writeInt(1_000_000); output.writeShort(0);
			output.write(ArtifactFingerprint.hash(bytes.toByteArray()).bytes());
		}
		return new OldWire(bytes.toByteArray(), key);
	}

	private static int markerOffset(byte[] encoded) throws Exception {
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded))) {
			input.skipNBytes(4L * Integer.BYTES + Long.BYTES);
			input.readUTF(); input.skipNBytes(2L * ArtifactFingerprint.BYTE_LENGTH + 1 + 2L * Integer.BYTES);
			return encoded.length - input.available();
		}
	}

	private static int unsealedIdentityEnd(int markerOffset) {
		return markerOffset + 3 * Integer.BYTES + Byte.BYTES;
	}

	private static byte[] entryWire(HydrologyDomainDescriptor descriptor) throws Exception {
		return entryWire(descriptor, current(1_000_000, List.of()).identityKey());
	}

	private static byte[] entryWire(HydrologyDomainDescriptor descriptor, ArtifactFingerprint worldKey) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(bytes)) {
			output.writeInt(0x5254464C); output.writeInt(2); output.write(worldKey.bytes());
			output.write(descriptor.id().value().getBytes(StandardCharsets.US_ASCII)); output.writeByte(2); output.writeByte(255); output.writeInt(1_000_000);
			output.writeBoolean(true); CoarseLand.of(descriptor.coarseSpacing(), descriptor.coarseLandMask()).writeStore(output);
			byte[] payload = new DomainArtifactSerializer().serialize(descriptor);
			output.writeInt(payload.length); output.write(payload); output.writeByte(2); output.writeUTF("NO_COASTAL_BASIN"); output.writeUTF("version fixture");
			output.write(ArtifactFingerprint.hash(bytes.toByteArray()).bytes());
		}
		return bytes.toByteArray();
	}

	private static void assertOlder(FluvialOverlayUnavailableException failure) {
		assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason());
		assertEquals(VersionDirection.OLDER, failure.versionDirection());
	}
}
