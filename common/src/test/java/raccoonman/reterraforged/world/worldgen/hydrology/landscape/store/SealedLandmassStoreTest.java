package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.EnvelopeRef;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.Island;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;

class SealedLandmassStoreTest {
	private static final FluvialRepository.Identity REPOSITORY = StoreLandmasses.identity();
	private static final ArtifactFingerprint BINDING = ArtifactFingerprint.hashUtf8("initial binding");
	private static final IslandDomainFingerprint DOMAIN = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("canonical domain").value());
	@TempDir Path root;

	@Test
	void strictOpenBindsThePolicyPresetRegistryHeightAndBindingDigest() throws Exception {
		FluvialTransportIdentity identity = transport(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY);
		WorldRecord.Seal seal = new WorldRecord.Seal(identity, BINDING);
		WorldRecord record = LandmassStore.createSealed(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET, seal).finish();
		Path recordFile = LandmassStore.directory(this.root).resolve(WorldRecord.FILE_NAME);
		byte[] saved = Files.readAllBytes(recordFile);
		LandmassStore store = LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {});
		assertThrows(IOException.class, () -> LandmassStore.createSealed(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET, seal));
		assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.open(this.root, REPOSITORY, ignored -> {}));
		assertEquals(WorldRecord.Policy.PRECOMPUTED_SET_ONLY, store.world().policy());
		assertEquals(seal, store.world().seal());
		assertArrayEquals(saved, store.world().serialize());
		WorldRecord anotherBinding = LandmassStore.createSealed(this.root.resolve("different-binding"), REPOSITORY, StoreLandmasses.NODE_BUDGET,
			new WorldRecord.Seal(identity, ArtifactFingerprint.hashUtf8("different binding"))).finish();
		assertNotEquals(record.identityKey(), anotherBinding.identityKey());
		for (var wrong : List.of(
			new FluvialTransportIdentity(identity.seed(), identity.dimension(), ArtifactFingerprint.hashUtf8("other preset"), identity.terrain(),
				identity.shaping(), identity.noiseRegistry(), identity.unitsPerNormalized(), identity.seaLevel(), identity.policy()),
			new FluvialTransportIdentity(identity.seed(), identity.dimension(), identity.preset(), identity.terrain(), identity.shaping(),
				ArtifactFingerprint.hashUtf8("other registry"), identity.unitsPerNormalized(), identity.seaLevel(), identity.policy()),
			new FluvialTransportIdentity(identity.seed(), identity.dimension(), identity.preset(), identity.terrain(), identity.shaping(),
				identity.noiseRegistry(), identity.unitsPerNormalized() + 1, identity.seaLevel(), identity.policy()),
			transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION))) {
			var failure = assertThrows(FluvialOverlayUnavailableException.class,
				() -> LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, wrong, ignored -> {}));
			assertEquals(Reason.BOUND_ELSEWHERE, failure.reason());
		}
		assertArrayEquals(saved, Files.readAllBytes(recordFile));
		String id = StoreLandmasses.domainId(0);
		assertThrows(StoredLandmassException.class, () -> store.commitRefusal(id, StoreLandmasses.NODE_BUDGET, CoarseLand.of(256, new long[] { 0 }),
			new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "fixture")));
		assertFalse(Files.exists(store.directory().resolve(LandmassEntry.fileName(id))));
	}

	@Test
	void strictOpenRefusesAnUnsealedFixtureAndUnknownProducerVersions() throws Exception {
		FluvialTransportIdentity identity = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		LandmassStore.create(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET).finish();
		var unsealed = assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {}));
		assertEquals(Reason.CORRUPT, unsealed.reason());
		Path sealedRoot = this.root.resolve("sealed");
		WorldRecord record = LandmassStore.createSealed(sealedRoot, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(identity, BINDING)).finish();
		Path recordFile = LandmassStore.directory(sealedRoot).resolve(WorldRecord.FILE_NAME);
		for (int versionField = 0; versionField < 2; versionField++) {
			byte[] wrongVersion = record.serialize();
			int offset = producerOffset(wrongVersion) + versionField * Integer.BYTES;
			ByteBuffer wire = ByteBuffer.wrap(wrongVersion);
			wire.putInt(offset, wire.getInt(offset) - 1);
			FineOnlyStoreTest.rehash(wrongVersion);
			Files.write(recordFile, wrongVersion);
			var failure = assertThrows(FluvialOverlayUnavailableException.class,
				() -> LandmassStore.openSealed(sealedRoot, REPOSITORY, DOMAIN, identity, ignored -> {}));
			assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason());
			assertEquals(VersionDirection.OLDER, failure.versionDirection());
			assertArrayEquals(wrongVersion, Files.readAllBytes(recordFile));
		}
	}

	@Test
	void anOlderWorldOpensOnlyWithTheSettingsOfItsBuild() throws Exception {
		opensOnlyWithItsSettings(StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION);
		opensOnlyWithItsSettings(StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION);
	}

	private void opensOnlyWithItsSettings(int producer) throws Exception {
		var settings = ArtifactFingerprint.hashUtf8("the settings as that build hashed them");
		var today = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		LandmassStore.OlderWorldSettings older = number -> number == producer ? settings : null;
		Path root = this.root.resolve("older" + producer);
		byte[] newer = LandmassStore.createSealed(root, REPOSITORY.withSettings(settings), StoreLandmasses.NODE_BUDGET,
			new WorldRecord.Seal(today.withShaping(settings), BINDING)).finish().serialize();
		// This build never writes the older settings.
		assertOtherSettings(root, today, older);
		byte[] record = begunBy(producer, newer);
		Path recordFile = Files.write(LandmassStore.directory(root).resolve(WorldRecord.FILE_NAME), record);
		LandmassStore store = LandmassStore.openSealed(root, REPOSITORY, DOMAIN, today, older, ignored -> {});
		assertEquals(producer, store.world().prodAlgorithmVersion());
		assertEquals(REPOSITORY.withSettings(settings), store.identity());
		assertArrayEquals(record, store.world().serialize());
		assertArrayEquals(record, Files.readAllBytes(recordFile));
		assertOtherSettings(root, today, number -> ArtifactFingerprint.hashUtf8("other settings"));

		// A development build with this build's rules, but still with the older number.
		Path interim = this.root.resolve("interim" + producer);
		byte[] current = LandmassStore.createSealed(interim, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(today, BINDING)).finish().serialize();
		Files.write(LandmassStore.directory(interim).resolve(WorldRecord.FILE_NAME), begunBy(producer, current));
		assertOtherSettings(interim, today, older);
	}

	private static void assertOtherSettings(Path root, FluvialTransportIdentity today, LandmassStore.OlderWorldSettings older) {
		var failure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openSealed(root, REPOSITORY, DOMAIN, today, older, ignored -> {}));
		assertEquals(Reason.BOUND_ELSEWHERE, failure.reason(), failure::getMessage);
		assertEquals(BindingMismatch.Field.SETTINGS, failure.bindingMismatch());
	}

	private static byte[] begunBy(int producer, byte[] record) throws Exception {
		byte[] older = record.clone();
		ByteBuffer.wrap(older).putInt(producerOffset(older) + Integer.BYTES, producer);
		FineOnlyStoreTest.rehash(older);
		return older;
	}

	@Test
	void aCommittedEntryCannotBeDroppedOrRecomputedInASealedWorld() throws Exception {
		FluvialTransportIdentity identity = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		WorldRecord record = LandmassStore.createSealed(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(identity, BINDING)).finish();
		String oldId = StoreLandmasses.domainId(1), damagedId = StoreLandmasses.domainId(2);
		Path directory = LandmassStore.directory(this.root);
		var oldEntry = refusal(record, oldId);
		LandmassCommitReceipt.of(oldEntry, List.of()).publish(directory);
		byte[] older = oldEntry.serialize();
		ByteBuffer.wrap(older).putInt(Integer.BYTES, LandmassEntry.VERSION - 1);
		FineOnlyStoreTest.rehash(older);
		Files.write(directory.resolve(LandmassEntry.fileName(oldId)), older);
		var damagedEntry = refusal(record, damagedId);
		LandmassCommitReceipt.of(damagedEntry, List.of()).publish(directory);
		byte[] damaged = damagedEntry.serialize();
		damaged[damaged.length - 1] ^= 1;
		Path damagedPath = Files.write(directory.resolve(LandmassEntry.fileName(damagedId)), damaged);
		LandmassStore store = LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {});
		var stale = store.lookup(oldId);
		assertEquals(LandmassStore.State.DAMAGED, stale.state());
		assertEquals(StoredLandmassException.Reason.UNSUPPORTED_VERSION, stale.failure().reason());
		assertEquals(VersionDirection.OLDER, stale.failure().versionDirection());
		assertArrayEquals(older, Files.readAllBytes(directory.resolve(LandmassEntry.fileName(oldId))));
		var current = store.lookup(damagedId);
		assertEquals(LandmassStore.State.DAMAGED, current.state());
		assertEquals(StoredLandmassException.Reason.CORRUPT, current.failure().reason());
		assertThrows(StoredLandmassException.class, () -> store.prepareRecompute(damagedId, current.failure()));
		assertArrayEquals(damaged, Files.readAllBytes(damagedPath));
	}

	@Test
	void aSeedRequiresTheDeclaredLatticeOwnedBoxAndIntactStoredContent() throws Exception {
		FluvialTransportIdentity identity = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		LandmassStore.Creation creation = LandmassStore.createSealed(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(identity, BINDING));
		PreparedLandmass prepared = StoreLandmasses.solve(0, 0);
		var descriptor = FineOnlyStoreTest.descriptor(LandmassKind.COARSE, prepared.details().coarseLand().packed());
		String id = descriptor.id().value();
		var keys = StoredFormFiles.write(creation.artifacts(), REPOSITORY.seed(), REPOSITORY.inputFingerprint(), REPOSITORY.settingsFingerprint(),
			id, REPOSITORY.unitsPerNormalized(), prepared.inputContentHash(), prepared.stored());
		var codes = HydrologyArtifactCodecs.production();
		var raster = EnvelopeRef.of(ArtifactStreams.verify(creation.directory().resolve(keys.raster().fileName()), keys.raster(), codes, LandmassStore.LIMITS));
		Path vectorFile = creation.directory().resolve(keys.vectors().fileName());
		var vectors = EnvelopeRef.of(ArtifactStreams.verify(vectorFile, keys.vectors(), codes, LandmassStore.LIMITS));
		var header = prepared.stored().header;
		var lattice = new LandmassEntry.Lattice((int) header.originX, (int) header.originZ, header.width, header.height, (int) header.spacing);
		var shifted = new LandmassEntry.Lattice(lattice.originX() + 1, lattice.originZ(), lattice.width(), lattice.height(), lattice.spacing());
		int[] box = RealisticFluvialOverlay.ownedBox(prepared.stored());
		var owned = new LandmassEntry.OwnedBox(box[0], box[1], box[2], box[3]);
		var clipped = new LandmassEntry.OwnedBox(box[0] + 1, box[1], box[2], box[3]);
		List<Long> continents = Arrays.stream(prepared.details().riverContinents()).boxed().toList();
		int budget = prepared.details().nodeBudget();
		assertThrows(IOException.class, () -> creation.seed(0, new Island(id, shifted, owned, true, continents, budget, keys.storedFormHash(), raster, vectors), descriptor));
		assertThrows(IOException.class, () -> creation.seed(0, new Island(id, lattice, clipped, true, continents, budget, keys.storedFormHash(), raster, vectors), descriptor));
		Island exact = new Island(id, lattice, owned, true, continents, budget, keys.storedFormHash(), raster, vectors);
		byte[] vectorBytes = Files.readAllBytes(vectorFile);
		Files.write(vectorFile, Arrays.copyOf(vectorBytes, vectorBytes.length - 1));
		assertThrows(IOException.class, () -> creation.seed(0, exact, descriptor));
		assertFalse(Files.exists(creation.directory().resolve(LandmassEntry.fileName(id))));
		Files.write(vectorFile, vectorBytes);
		LandmassEntry seeded = creation.seed(0, exact, descriptor);
		WorldRecord record = creation.finish();
		var reopened = LandmassStore.openSealed(this.root, REPOSITORY, descriptor.presetFingerprint(), identity, ignored -> {});
		assertEquals(seeded.hash(), reopened.seeded().getFirst().hash());

		var stored = seeded.storedForm();
		var oldForm = new LandmassEntry.StoredFormRef(stored.storedFormVersion(), stored.prodAlgorithmVersion() - 1, stored.raster(),
			stored.vectors(), stored.storedFormHash(), stored.rasterLeadBytes(), stored.rasterLeadHash());
		var oldSeed = LandmassEntry.ready(record.identityKey(), id, LandmassEntry.Origin.SEEDED, 0, budget, seeded.coarseLand(), oldForm,
			lattice, owned, true, seeded.riverContinents(), descriptor);
		var oldRecord = new WorldRecord(record.seed(), record.dimension(), record.inputFingerprint(), record.settingsFingerprint(),
			record.rules(), record.initialNodeBudget(), List.of(new WorldRecord.Seeded(id, oldSeed.hash())), record.seal());
		Path recordFile = Files.write(creation.directory().resolve(WorldRecord.FILE_NAME), oldRecord.serialize());
		Path entryFile = Files.write(creation.directory().resolve(oldSeed.fileName()), oldSeed.serialize());
		var old = assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openSealed(this.root, REPOSITORY, descriptor.presetFingerprint(), identity, ignored -> {}));
		assertEquals(Reason.UNSUPPORTED_VERSION, old.reason());
		assertEquals(VersionDirection.OLDER, old.versionDirection());
		assertArrayEquals(oldRecord.serialize(), Files.readAllBytes(recordFile));
		assertArrayEquals(oldSeed.serialize(), Files.readAllBytes(entryFile));
	}

	private static LandmassEntry refusal(WorldRecord record, String id) {
		return LandmassEntry.legacyRivers(record.identityKey(), id, StoreLandmasses.NODE_BUDGET, CoarseLand.of(256, new long[] { 0 }),
			"NO_COASTAL_BASIN", "fixture");
	}

	private static FluvialTransportIdentity transport(FluvialWorldPolicy policy) {
		return new FluvialTransportIdentity(REPOSITORY.seed(), WorldFluvialBinding.DIMENSION_ID, ArtifactFingerprint.hashUtf8("preset"),
			REPOSITORY.inputFingerprint(), REPOSITORY.settingsFingerprint(), ArtifactFingerprint.hashUtf8("registry"),
			REPOSITORY.unitsPerNormalized(), REPOSITORY.seaLevel(), policy);
	}

	private static int producerOffset(byte[] encoded) throws IOException {
		try (var input = new DataInputStream(new ByteArrayInputStream(encoded))) {
			input.skipNBytes(4L * Integer.BYTES + Long.BYTES);
			input.readUTF();
			input.skipNBytes(2L * ArtifactFingerprint.BYTE_LENGTH + Byte.BYTES + 3L * Integer.BYTES);
			return encoded.length - input.available();
		}
	}
}
