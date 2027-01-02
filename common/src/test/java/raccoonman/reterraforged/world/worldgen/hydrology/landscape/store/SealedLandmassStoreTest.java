package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.World;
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
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBandTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class SealedLandmassStoreTest {
	private static final FluvialRepository.Identity REPOSITORY = StoreLandmasses.identity();
	private static final ArtifactFingerprint BINDING = ArtifactFingerprint.hashUtf8("initial binding");
	private static final IslandDomainFingerprint DOMAIN = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("canonical domain").value());
	private static final int OLDER_PRODUCER = StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION;
	private static final ArtifactFingerprint OLDER_SETTINGS = ArtifactFingerprint.hashUtf8("the settings as that build hashed them");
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
		opensOnlyWithItsSettings(StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION);
		opensOnlyWithItsSettings(StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION);
		opensOnlyWithItsSettings(StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION);
		opensOnlyWithItsSettings(StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION);
		opensOnlyWithItsSettings(StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION);
	}

	@ParameterizedTest
	@ValueSource(ints = { StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION,
			StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION })
	void exploredRiversKeepTheKeysOfTheirWriterAcrossUpgrades(int founding) throws Exception {
		int kinds = StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION;
		int pools = StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION;
		int plan = StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION;
		var today = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		var previous = ArtifactFingerprint.hashUtf8("river kinds");
		var lips = ArtifactFingerprint.hashUtf8("pool ends");
		var rims = ArtifactFingerprint.hashUtf8("river plan");
		var seal = founding == plan ? rims : founding == pools ? lips : founding == kinds ? previous : OLDER_SETTINGS;
		var created = LandmassStore.createSealed(this.root, REPOSITORY.withSettings(seal), StoreLandmasses.NODE_BUDGET,
			new WorldRecord.Seal(today.withShaping(seal), BINDING)).finish();
		var directory = LandmassStore.directory(this.root);
		byte[] record = begunBy(founding, created.serialize());
		Files.write(directory.resolve(WorldRecord.FILE_NAME), record);
		IntFunction<World> identities = number -> {
			if (number == kinds) return new World(REPOSITORY.withSettings(previous), today.withShaping(previous));
			if (number == plan) return new World(REPOSITORY.withSettings(rims), today.withShaping(rims));
			if (number == pools) {
				return new World(REPOSITORY.withSettings(lips), today.withShaping(lips));
			}
			return projections(today, founding, seal).apply(number);
		};
		var store = LandmassStore.openSealed(this.root, DOMAIN, identities, ignored -> {});
		var geometry = GeodesicCheckpointProcess.regions(REPOSITORY.seed(), DOMAIN).a();
		try (var index = store.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) { index.publish(geometry); }
		var proof = EnvelopeRef.of(ArtifactStreams.verify(directory.resolve(geometry.key().fileName()), geometry.key(),
			HydrologyArtifactCodecs.production(), LandmassStore.LIMITS));

		var input = ArtifactFingerprint.hashUtf8("drawn river");
		var earlier = new ArrayList<LandmassEntry>();
		var saved = new java.util.LinkedHashMap<Path, byte[]>();
		for (int producer : new int[] { kinds, pools, plan }) {
			if (producer < founding) continue;
			var old = drawnRiver();
			old.header.read.poolLips = producer >= pools;
			old.header.read.bayGrass = old.header.read.shortRims = producer == plan;
			old.header.read.headHollows = old.header.read.looseBanks = old.header.read.variedBars = old.header.read.softWaters = false;
			var details = StoreLandmasses.details(earlier.size(), old);
			var files = OlderBuildFiles.write(directory, identities.apply(producer).repository(), details.domainId(), input, old, producer);
			var entry = OlderBuildFiles.explore(directory, store.world().identityKey(), details.domainId(), files, details.nodeBudget(),
				details.coarseLand(), details.enclosed(), details.riverContinents(), null);
			LandmassCommitReceipt.of(entry, List.of(proof)).publish(directory);
			earlier.add(entry);
			for (var key : List.of(files.keys().raster(), files.keys().vectors())) {
				Path file = directory.resolve(key.fileName());
				saved.put(file, Files.readAllBytes(file));
			}
		}

		// Open the world with the old land already present before exploring a new landmass.
		store = LandmassStore.openSealed(this.root, DOMAIN, identities, ignored -> {});
		assertEquals(founding, store.world().prodAlgorithmVersion());
		var next = drawnRiver();
		next.header.read.poolLips = true;
		var prepared = new PreparedLandmass(StoreLandmasses.details(earlier.size(), next), next, ArtifactFingerprint.parse(ContentHash.of(next)), input);
		var added = store.commit(prepared, List.of(geometry.key()), HydrologyParallelism.direct(), () -> false).entry();
		var reopened = LandmassStore.openSealed(this.root, DOMAIN, identities, ignored -> {});
		for (var entry : earlier) {
			int producer = entry.storedForm().prodAlgorithmVersion();
			try (var original = reopened.open(entry, 4)) {
				var reader = original.island().reader();
				assertEquals(producer >= pools, reader.header().read.poolLips);
				assertEquals(producer == plan, reader.header().read.bayGrass);
				assertEquals(producer == plan, reader.header().read.shortRims);
				assertFalse(reader.header().read.headHollows || reader.header().read.looseBanks || reader.header().read.riffleFronts);
				assertFalse(reader.header().read.variedBars || reader.header().read.softWaters);
				if (producer == pools) assertPoolBanks(reader);
			}
			if (producer != founding) {
				var missing = LandmassStore.openSealed(this.root, DOMAIN, number -> number == producer ? null : identities.apply(number), ignored -> {});
				var failure = assertThrows(StoredLandmassException.class, () -> missing.open(entry, 4));
				assertEquals(StoredLandmassException.Reason.UNSUPPORTED_VERSION, failure.reason());
			}
		}
		for (var file : saved.entrySet()) assertArrayEquals(file.getValue(), Files.readAllBytes(file.getKey()));
		try (var current = reopened.open(added, 4)) {
			var marks = current.island().reader().header().read;
			assertTrue(marks.poolLips && marks.bayGrass && marks.shortRims);
			assertTrue(marks.headHollows && marks.looseBanks && marks.variedBars && marks.softWaters);
			assertFalse(marks.waterfalls || marks.tallFalls || marks.glaciers);
			assertEquals(StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION, added.storedForm().prodAlgorithmVersion());
			assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, added.storedForm().prodAlgorithmVersion());
		}
		assertArrayEquals(record, reopened.world().serialize());
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, NewerLandmassMark.read(directory));
	}

	/** Compare every block across both banks and the ends of the drawn channel with its original placement. */
	private static void assertPoolBanks(FluvialReader reopened) {
		var release = drawnRiver();
		release.header.read.poolLips = true;
		release.header.read.bayGrass = release.header.read.shortRims = false;
		release.header.read.headHollows = release.header.read.looseBanks = release.header.read.variedBars = release.header.read.softWaters = false;
		try (var original = new FluvialReader(release)) {
			var before = new BlockSample();
			var after = new BlockSample();
			for (int z = 180; z <= 220; z++) {
				for (int x = 80; x <= 280; x++) {
					original.sampleForPlacement(x, z, 91, before);
					reopened.sampleForPlacement(x, z, 91, after);
					assertEquals(before.height, after.height);
					assertEquals(before.water, after.water);
					assertEquals(before.bed, after.bed);
					assertEquals(before.landform, after.landform);
					assertEquals(before.columnClass, after.columnClass);
					assertEquals(RiverDeposit.layers(original, before, x, z, true), RiverDeposit.layers(reopened, after, x, z, true));
				}
			}
		}
	}

	private static StoredForm drawnRiver() {
		var river = RiverBandTest.table(RiverBandTest.straight(16));
		var h = river.header;
		var header = new StoredForm.Header(StoredFormFiles.STORED_FORM_VERSION, h.originX, h.originZ, h.spacing,
			h.width, h.height, REPOSITORY.seaLevel(), h.read);
		return new StoredForm(header, river.tiles, river.vectors);
	}

	private void opensOnlyWithItsSettings(int producer) throws Exception {
		var settings = OLDER_SETTINGS;
		var today = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		IntFunction<World> older = projections(today, producer, settings);
		Path root = this.root.resolve("older" + producer);
		byte[] newer = LandmassStore.createSealed(root, REPOSITORY.withSettings(settings), StoreLandmasses.NODE_BUDGET,
			new WorldRecord.Seal(today.withShaping(settings), BINDING)).finish().serialize();
		// This build never writes the older settings.
		assertOtherSettings(root, older);
		byte[] record = begunBy(producer, newer);
		Path recordFile = Files.write(LandmassStore.directory(root).resolve(WorldRecord.FILE_NAME), record);
		LandmassStore store = LandmassStore.openSealed(root, DOMAIN, older, ignored -> {});
		assertEquals(producer, store.world().prodAlgorithmVersion());
		assertEquals(REPOSITORY.withSettings(settings), store.identity());
		assertArrayEquals(record, store.world().serialize());
		assertArrayEquals(record, Files.readAllBytes(recordFile));
		assertOtherSettings(root, projections(today, producer, ArtifactFingerprint.hashUtf8("other settings")));

		// A development build with this build's rules, but still with the older number.
		Path interim = this.root.resolve("interim" + producer);
		byte[] current = LandmassStore.createSealed(interim, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(today, BINDING)).finish().serialize();
		Files.write(LandmassStore.directory(interim).resolve(WorldRecord.FILE_NAME), begunBy(producer, current));
		assertOtherSettings(interim, older);
	}

	/** The land geometry is on the disk long before its landmass, which the game may never finish and which may be refused. */
	@Test
	void anOlderWorldIsMarkedBeforeTheFirstGeometryOfThisBuild() throws Exception {
		beginOlderWorld(this.root);
		LandmassStore store = openOlderWorld(this.root);
		var geometry = GeodesicCheckpointProcess.regions(REPOSITORY.seed(), DOMAIN).a();
		Path mark = store.directory().resolve(NewerLandmassMark.FILE_NAME), file = store.directory().resolve(geometry.key().fileName());
		try (var index = store.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) {
			assertTrue(index.findPoint(0, 0).isEmpty());
			assertFalse(Files.exists(mark), "a world that is only read is not marked");

			// A mark that cannot be written, then no geometry either.
			Path obstacle = Files.createDirectories(mark.resolve("obstacle"));
			assertThrows(IOException.class, () -> index.publish(geometry));
			assertFalse(Files.exists(file));
			Files.delete(obstacle);
			Files.delete(mark);

			index.probe(stage -> { throw new CancellationException("the game stops at " + stage); });
			assertEquals("the game stops at GEOMETRY_VERIFIED", assertThrows(CancellationException.class, () -> index.publish(geometry)).getMessage());
		}
		assertTrue(Files.isRegularFile(file));
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, NewerLandmassMark.read(store.directory()));

		Path current = this.root.resolve("current");
		var today = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		LandmassStore.createSealed(current, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(today, BINDING)).finish();
		LandmassStore own = LandmassStore.openSealed(current, REPOSITORY, DOMAIN, today, ignored -> {});
		try (var index = own.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) { index.publish(geometry); }
		assertTrue(Files.isRegularFile(own.directory().resolve(geometry.key().fileName())));
		assertFalse(Files.exists(own.directory().resolve(NewerLandmassMark.FILE_NAME)), "a world of this build needs no mark");
	}

	/** A page that is gone is built again without any new landmass, and the build that began the world would find a form it does not know. */
	@Test
	void anOlderWorldIsMarkedBeforeAPageIsBuiltAgain() throws Exception {
		beginOlderWorld(this.root);
		LandmassStore first = openOlderWorld(this.root);
		var geometry = GeodesicCheckpointProcess.regions(REPOSITORY.seed(), DOMAIN).a();
		try (var index = first.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) { index.publish(geometry); }
		// The older build that stored this geometry knew no mark.
		Path mark = first.directory().resolve(NewerLandmassMark.FILE_NAME), page = GeodesicCheckpointProcess.page(first.directory(), 0, 0);
		Files.delete(mark);

		var land = GeodesicCheckpointProcess.A_START;
		LandmassStore store = openOlderWorld(this.root);
		try (var index = store.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) { assertTrue(index.findPoint(land.x(), land.z()).isPresent()); }
		assertFalse(Files.exists(mark), "a world whose pages are only read is not marked");

		Files.delete(page);
		Path obstacle = Files.createDirectories(mark.resolve("obstacle"));
		try (var index = store.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) {
			assertThrows(IOException.class, () -> index.findPoint(land.x(), land.z()));
			assertFalse(Files.exists(page), "no mark, then no page");
			Files.delete(obstacle);
			Files.delete(mark);
			assertTrue(index.findPoint(land.x(), land.z()).isPresent());
		}
		assertTrue(Files.isRegularFile(page));
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, NewerLandmassMark.read(store.directory()));
	}

	/** The geometry of a landmass can be a file of the build that began the world. Then no file of this build comes before the landmass. */
	@Test
	void anOlderWorldIsMarkedBeforeALandmassWhoseGeometryIsThereAlready() throws Exception {
		beginOlderWorld(this.root);
		LandmassStore first = openOlderWorld(this.root);
		var geometry = GeodesicCheckpointProcess.regions(REPOSITORY.seed(), DOMAIN).a();
		try (var index = first.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) { index.publish(geometry); }
		Path mark = first.directory().resolve(NewerLandmassMark.FILE_NAME);
		Files.delete(mark);

		LandmassStore store = openOlderWorld(this.root);
		try (var index = store.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) { assertEquals(geometry.key(), index.publish(geometry)); }
		assertFalse(Files.exists(mark));
		store.probe((step, id) -> { throw new CancellationException("the game stops at " + step); });
		PreparedLandmass prepared = StoreLandmasses.solve(0, 0);
		var stopped = assertThrows(CancellationException.class,
			() -> store.commit(prepared, List.of(geometry.key()), HydrologyParallelism.direct(), () -> false));
		assertEquals("the game stops at BEGIN", stopped.getMessage());
		assertEquals(LandmassStore.State.ABSENT, store.lookup(prepared.details().domainId()).state());
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, NewerLandmassMark.read(store.directory()));
		var keys = StoredFormFiles.keys(REPOSITORY.seed(), REPOSITORY.inputFingerprint(), REPOSITORY.settingsFingerprint(),
			prepared.details().domainId(), prepared.stored().header, prepared.storedFormHash());
		for (var key : List.of(keys.raster(), keys.vectors())) assertFalse(Files.exists(store.directory().resolve(key.fileName())), key.fileName());
	}

	private static void beginOlderWorld(Path root) throws Exception {
		byte[] record = LandmassStore.createSealed(root, REPOSITORY.withSettings(OLDER_SETTINGS), StoreLandmasses.NODE_BUDGET,
			new WorldRecord.Seal(transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION).withShaping(OLDER_SETTINGS), BINDING)).finish().serialize();
		Files.write(LandmassStore.directory(root).resolve(WorldRecord.FILE_NAME), begunBy(OLDER_PRODUCER, record));
	}

	private static LandmassStore openOlderWorld(Path root) throws Exception {
		return LandmassStore.openSealed(root, DOMAIN,
			projections(transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION), OLDER_PRODUCER, OLDER_SETTINGS), ignored -> {});
	}

	private static IntFunction<World> projections(FluvialTransportIdentity today, int producer, ArtifactFingerprint settings) {
		return number -> number == StoredFormFiles.PROD_ALGORITHM_VERSION ? new World(REPOSITORY, today)
			: number == producer ? new World(REPOSITORY.withSettings(settings), today.withShaping(settings)) : null;
	}

	private static void assertOtherSettings(Path root, IntFunction<World> projections) {
		var failure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openSealed(root, DOMAIN, projections, ignored -> {}));
		assertEquals(Reason.BOUND_ELSEWHERE, failure.reason(), failure::getMessage);
		assertEquals(BindingMismatch.Field.SETTINGS, failure.bindingMismatch());
	}

	static byte[] begunBy(int producer, byte[] record) throws Exception {
		byte[] older = record.clone();
		ByteBuffer.wrap(older).putInt(producerOffset(older) + Integer.BYTES, producer);
		FineOnlyStoreTest.rehash(older);
		return older;
	}

	@ParameterizedTest
	@EnumSource(value = LandmassStore.Step.class, names = { "BEGIN", "VERIFIED", "ENTRY_PARTIAL", "ENTRY_STAGED", "ENTRY_RENAMED", "PUBLISHED" })
	void restartingASealedRefusalCompletesExactlyThePublishedIntent(LandmassStore.Step stop) throws Exception {
		var identity = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		var record = LandmassStore.createSealed(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(identity, BINDING)).finish();
		var store = LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {});
		String id = StoreLandmasses.domainId(1);
		var expected = refusal(record, id);
		store.probe((step, domain) -> {
			if (step == stop) throw new CancellationException(step.name());
		});
		var failure = assertThrows(CancellationException.class, () -> store.commitRefusal(id, expected.nodeBudget(), expected.coarseLand(),
			new PreparedLandmass.Refusal(expected.refusalKind(), false, expected.refusalDetail())));
		assertEquals(stop.name(), failure.getMessage());
		Path pending = PendingLandmassCommit.path(store.directory(), id);
		boolean durable = stop != LandmassStore.Step.BEGIN;
		assertEquals(durable, Files.exists(pending));
		var restarted = LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {});
		assertFalse(Files.exists(pending));
		assertEquals(durable ? LandmassStore.State.COMMITTED : LandmassStore.State.ABSENT, restarted.lookup(id).state());
		assertEquals(durable ? expected : null, restarted.lookup(id).entry());
		assertEquals(durable ? LandmassCommitReceipt.of(expected, List.of()) : null,
			LandmassCommitReceipt.read(store.directory(), id, record.identityKey()));
	}

	@Test
	void aRefusedReceiptWriteKeepsTheIntentUntilTheDiskAcceptsIt() throws Exception {
		var identity = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		var record = LandmassStore.createSealed(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(identity, BINDING)).finish();
		var store = LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {});
		String id = StoreLandmasses.domainId(2);
		Path receipt = LandmassCommitReceipt.path(store.directory(), id);
		store.probe((step, domain) -> {
			if (step == LandmassStore.Step.ENTRY_RENAMED) {
				try {
					Files.createDirectories(receipt);
				} catch (IOException failure) {
					throw new AssertionError(failure);
				}
			}
		});
		assertThrows(IOException.class, () -> store.commitRefusal(id, StoreLandmasses.NODE_BUDGET, CoarseLand.of(256, new long[] { 0 }),
			new PreparedLandmass.Refusal("TOO_LARGE", false, "over budget")));
		var journal = PendingLandmassCommit.path(store.directory(), id);
		var entry = LandmassEntry.parse(Files.readAllBytes(store.directory().resolve(LandmassEntry.fileName(id))), id);
		assertEquals("TOO_LARGE", entry.refusalKind());
		assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {}));
		assertTrue(Files.exists(journal));
		Files.move(receipt, this.root.resolve("obstacle"));
		var reopened = LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {});
		assertEquals(entry, reopened.lookup(id).entry());
		assertEquals(LandmassCommitReceipt.of(entry, List.of()), LandmassCommitReceipt.read(store.directory(), id, record.identityKey()));
		assertFalse(Files.exists(journal));
	}

	@Test
	void olderRefusalsProveTheirOwnEmptyCoverageOnce() throws Exception {
		var identity = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		var record = LandmassStore.createSealed(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(identity, BINDING)).finish();
		Path directory = LandmassStore.directory(this.root);
		var entries = List.of(refusal(record, StoreLandmasses.domainId(1)), refusal(record, StoreLandmasses.domainId(2)));
		for (var entry : entries) Files.write(directory.resolve(entry.fileName()), entry.serialize());
		var messages = new ArrayList<String>();
		var store = LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, messages::add);
		assertEquals(1, messages.size());
		assertTrue(messages.getFirst().contains("2 REALISTIC landmass refusals"));
		for (var entry : entries) {
			assertEquals(entry, store.lookup(entry.domainId()).entry());
			assertArrayEquals(entry.serialize(), Files.readAllBytes(directory.resolve(entry.fileName())));
			assertEquals(LandmassCommitReceipt.of(entry, List.of()), LandmassCommitReceipt.read(directory, entry.domainId(), record.identityKey()));
		}
		LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, messages::add);
		assertEquals(1, messages.size());
	}

	@Test
	void aRefusalIntentCannotAddCoverageOrChangeAnUnsealedStore() throws Exception {
		var record = LandmassStore.create(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET).finish();
		var store = LandmassStore.open(this.root, REPOSITORY, ignored -> {});
		var entry = refusal(record, StoreLandmasses.domainId(1));
		var region = GeodesicCheckpointProcess.regions(REPOSITORY.seed(), DOMAIN).a();
		try (var index = store.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) { index.publish(region); }
		var proof = EnvelopeRef.of(ArtifactStreams.verify(store.directory().resolve(region.key().fileName()), region.key(),
			HydrologyArtifactCodecs.production(), LandmassStore.LIMITS));
		assertThrows(IllegalArgumentException.class, () -> new PendingLandmassCommit(entry, List.of(proof)));
		new PendingLandmassCommit(entry, List.of()).publish(store.directory());
		assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.open(this.root, REPOSITORY, ignored -> {}));
		assertFalse(Files.exists(store.directory().resolve(entry.fileName())));
	}

	@Test
	void aReadyEntryWithoutAReceiptOrJournalStillFails() throws Exception {
		var identity = transport(FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		LandmassStore.createSealed(this.root, REPOSITORY, StoreLandmasses.NODE_BUDGET, new WorldRecord.Seal(identity, BINDING)).finish();
		var store = LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {});
		var region = GeodesicCheckpointProcess.regions(REPOSITORY.seed(), DOMAIN).a();
		try (var index = store.geometryStore(DOMAIN, () -> Long.MAX_VALUE)) { index.publish(region); }
		var entry = store.commit(StoreLandmasses.solve(0, 0), List.of(region.key()), HydrologyParallelism.direct(), () -> false).entry();
		Path receipt = LandmassCommitReceipt.path(store.directory(), entry.domainId());
		Files.move(receipt, this.root.resolve("withheld"));
		var failure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openSealed(this.root, REPOSITORY, DOMAIN, identity, ignored -> {}));
		assertEquals(Reason.CORRUPT, failure.reason());
		assertFalse(Files.exists(receipt));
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
