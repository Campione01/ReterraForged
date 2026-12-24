package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository.Identity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;

class LandmassStoreTerrainMigrationTest {
	private static final Identity OLD = StoreLandmasses.identity();
	private static final Identity CURRENT = withInput("new terrain inputs");
	private static final IslandDomainFingerprint OLD_DOMAIN = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("old domain").value());
	private static final IslandDomainFingerprint CURRENT_DOMAIN = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("new domain").value());
	private static final LandmassStore.LegacyTerrainIdentity PREDECESSOR = new LandmassStore.LegacyTerrainIdentity(OLD.inputFingerprint(), OLD_DOMAIN);
	private static final int ALGORITHM = StoredFormFiles.PROD_ALGORITHM_VERSION;
	private static final int OLDER = OlderBuildFiles.UNREADABLE_OLDER_ALGORITHM;

	private static PreparedLandmass prepared;

	@TempDir Path root;

	@BeforeAll
	static void solve() {
		prepared = StoreLandmasses.solve(0, 0);
	}

	@AfterAll
	static void release() {
		prepared = null;
	}

	@Test
	void migratesSeededAndExploredWorkAndReopensTheNewArtifactDirectory() throws Exception {
		WorldRecord old = seeded(this.root, ALGORITHM);
		LandmassStore before = LandmassStore.openCanonical(this.root, OLD, OLD_DOMAIN, ignored -> {});
		LandmassEntry explored = before.commit(prepared).entry();
		before.saveSettings(before.settings().withWorkers(2, 1));
		var request = new PregenerationRequests.Request(512, -1024, 64);
		before.savePregenerationRequests(PregenerationRequests.NONE.with(request));
		Map<String, String> oldFiles = LandmassStoreCorruptionTest.tree(this.root);
		oldFiles.remove(WorldRecord.FILE_NAME);
		assertEquals(WorldRecord.FLAT_VERSION, ByteBuffer.wrap(old.serialize()).getInt(4));

		LandmassStore migrated = migrate(this.root);
		assertEquals(WorldRecord.VERSION, ByteBuffer.wrap(migrated.world().serialize()).getInt(4));
		assertEquals(CURRENT, migrated.identity());
		assertEquals(old.seed(), migrated.world().seed());
		assertEquals(old.dimension(), migrated.world().dimension());
		assertEquals(old.rules(), migrated.world().rules());
		assertEquals(old.initialNodeBudget(), migrated.world().initialNodeBudget());
		assertNotEquals(old.identityKey(), migrated.world().identityKey());
		assertTrue(migrated.seeded().isEmpty());
		assertEquals(before.directory(), migrated.directory().getParent());
		assertEquals(2, migrated.settings().busyWorkers());
		assertEquals(List.of(request), migrated.pregenerationRequests().requests());
		assertTrue(migrated.orphans().isEmpty());
		assertEquals(LandmassStore.State.ABSENT, migrated.lookup(explored.domainId()).state());
		assertEquals(LandmassStore.State.ABSENT, migrated.lookup(old.seeded().getFirst().domainId()).state());
		for (var file : oldFiles.entrySet()) {
			assertEquals(file.getValue(), ArtifactFingerprint.hash(Files.readAllBytes(before.directory().resolve(file.getKey()))).value());
		}

		LandmassEntry recomputed = migrated.commit(prepared).entry();
		assertEquals(migrated.world().identityKey(), recomputed.identityKey());
		assertNotEquals(explored.storedForm().raster(), recomputed.storedForm().raster());
		LandmassStore reopened = migrate(this.root);
		assertEquals(migrated.directory(), reopened.directory());
		assertEquals(recomputed, reopened.lookup(recomputed.domainId()).entry());
		assertArrayEquals(migrated.world().serialize(), reopened.world().serialize());
		assertEquals(BindingMismatch.Field.PRESET,
			assertThrows(FluvialOverlayUnavailableException.class, () -> open(this.root, withInput("another current profile"))).bindingMismatch());
	}

	@Test
	void resumesBeforeTheRecordSwitchAndRefusesAMissingCommittedDirectory() throws Exception {
		WorldRecord old = LandmassStore.create(this.root, OLD, StoreLandmasses.NODE_BUDGET).finish();
		Path layout = LandmassStore.directory(this.root);
		WorldRecord next = old.migrateTerrain(CURRENT.inputFingerprint());
		Path destination = layout.resolve("terrain-" + next.identityKey().value());
		Files.createDirectory(destination);
		Files.write(layout.resolve("world.bin.interrupted.tmp"), new byte[] { 1, 2, 3 });
		assertArrayEquals(old.serialize(), LandmassStore.open(this.root, OLD, ignored -> {}).world().serialize());

		LandmassStore migrated = migrate(this.root);
		assertEquals(destination, migrated.directory());
		assertArrayEquals(next.serialize(), Files.readAllBytes(layout.resolve(WorldRecord.FILE_NAME)));
		Files.delete(destination);
		assertEquals(Reason.CORRUPT, assertThrows(FluvialOverlayUnavailableException.class, () -> migrate(this.root)).reason());
		assertFalse(Files.exists(destination));
	}

	@Test
	void refusesForeignSettingsAndRecordVersionsBeforeMigration() throws Exception {
		WorldRecord old = LandmassStore.create(this.root, OLD, StoreLandmasses.NODE_BUDGET).finish();
		assertFalse(LandmassStore.openCanonical(this.root, OLD, OLD_DOMAIN, ignored -> {}).world().usesTerrainDirectory());
		assertEquals(BindingMismatch.Field.PRESET, assertThrows(FluvialOverlayUnavailableException.class,
			() -> LandmassStore.openCanonical(this.root, CURRENT, CURRENT_DOMAIN, ignored -> {})).bindingMismatch());
		assertEquals(new BindingMismatch.Seed(OLD.seed(), OLD.seed() + 1), assertThrows(FluvialOverlayUnavailableException.class,
			() -> open(this.root, new Identity(OLD.seed() + 1, CURRENT.inputFingerprint(), OLD.settingsFingerprint(), OLD.unitsPerNormalized(),
				OLD.seaLevel()))).bindingMismatch());
		assertEquals(BindingMismatch.Field.SETTINGS, assertThrows(FluvialOverlayUnavailableException.class,
			() -> open(this.root, new Identity(OLD.seed(), CURRENT.inputFingerprint(), ArtifactFingerprint.hashUtf8("different settings"),
				OLD.unitsPerNormalized(), OLD.seaLevel()))).bindingMismatch());
		Path record = LandmassStore.directory(this.root).resolve(WorldRecord.FILE_NAME);
		assertArrayEquals(old.serialize(), Files.readAllBytes(record));
		byte[] future = old.serialize();
		ByteBuffer.wrap(future).putInt(4, WorldRecord.VERSION + 1);
		Files.write(record, LandmassStoreCorruptionTest.withTrailer(future));
		assertUnchanged(this.root, Reason.UNSUPPORTED_VERSION, VersionDirection.NEWER);
		LandmassStoreCorruptionTest.flip(record, 20);
		assertUnchanged(this.root, Reason.CORRUPT, null);
	}

	@Test
	void refusesForeignAndNewerEntriesWithoutRebindingTheStore() throws Exception {
		Path foreign = this.root.resolve("foreign");
		LandmassStore.create(foreign, OLD, StoreLandmasses.NODE_BUDGET).finish();
		var details = prepared.details();
		var entry = LandmassEntry.legacyRivers(ArtifactFingerprint.hashUtf8("foreign world"), details.domainId(), details.nodeBudget(),
			details.coarseLand(), "TOO_LARGE", "foreign fixture");
		Files.write(LandmassStore.directory(foreign).resolve(entry.fileName()), entry.serialize());
		assertUnchanged(foreign, Reason.BOUND_ELSEWHERE, null);

		Path newer = this.root.resolve("newer");
		seeded(newer, ALGORITHM + 1);
		assertUnchanged(newer, Reason.UNSUPPORTED_VERSION, VersionDirection.NEWER);
	}

	@Test
	void verifiesOlderProducerFilesEvenAfterDecisionNineteenClearsTheirSeedList() throws Exception {
		Path retained = this.root.resolve("retained");
		WorldRecord initial = seeded(retained, OLDER);
		String id = initial.seeded().getFirst().domainId();
		Path retainedSeed = LandmassStore.directory(retained).resolve(LandmassEntry.fileName(id));
		byte[] oldEntry = Files.readAllBytes(retainedSeed);
		LandmassStore producerUpgrade = LandmassStore.openCanonical(retained, OLD, OLD_DOMAIN, ignored -> {});
		assertEquals(initial.identityKey(), producerUpgrade.world().identityKey());
		assertTrue(producerUpgrade.seeded().isEmpty());
		assertTrue(migrate(retained).seeded().isEmpty());
		assertArrayEquals(oldEntry, Files.readAllBytes(retainedSeed));

		Path damaged = this.root.resolve("damaged");
		WorldRecord stillNamed = seeded(damaged, OLDER);
		Path directory = LandmassStore.directory(damaged);
		Path damagedSeed = directory.resolve(LandmassEntry.fileName(stillNamed.seeded().getFirst().domainId()));
		var parsed = LandmassEntry.parse(Files.readAllBytes(damagedSeed), stillNamed.seeded().getFirst().domainId());
		LandmassStoreCorruptionTest.flip(directory.resolve(parsed.storedForm().raster().fileName()), 256);
		assertUnchanged(damaged, Reason.CORRUPT, null);
	}

	@Test
	void decisionNineteenRecomputesUnderAnAlreadyMigratedTerrainIdentity() throws Exception {
		LandmassStore.create(this.root, OLD, StoreLandmasses.NODE_BUDGET).finish();
		LandmassStore migrated = migrate(this.root);
		var details = prepared.details();
		var files = OlderBuildFiles.write(migrated.directory(), CURRENT, details.domainId(), prepared.inputContentHash(), prepared.stored(), OLDER);
		var older = OlderBuildFiles.explore(migrated.directory(), migrated.world().identityKey(), details.domainId(), files, details.nodeBudget(),
			details.coarseLand(), details.enclosed(), details.riverContinents(), details.descriptor());
		LandmassStore upgraded = migrate(this.root);
		assertEquals(LandmassStore.State.ABSENT, upgraded.lookup(older.domainId()).state());
		assertEquals(1, upgraded.staleDiscarded());
		assertEquals(ALGORITHM, upgraded.commit(prepared).entry().storedForm().prodAlgorithmVersion());
		assertArrayEquals(migrated.world().serialize(), upgraded.world().serialize());
	}

	private static WorldRecord seeded(Path root, int algorithm) throws Exception {
		LandmassStore.Creation creation = LandmassStore.create(root, OLD, StoreLandmasses.NODE_BUDGET);
		var kind = LandmassKind.COARSE;
		int x = -7168, z = 2048;
		var land = new HydrologyBounds(x, z, x, z).expand(kind.spacing());
		var sample = land.expand(kind.spacing() * 2);
		long[] nodes = { HydrologyDomainDescriptor.pack(x / kind.spacing(), z / kind.spacing()) };
		long[] empty = {};
		var id = HydrologyDomainId.create(OLD.seed(), OLD_DOMAIN, x, z, kind.identityVersion());
		long hash = HydrologyDomainIntegrity.hash(OLD.seed(), OLD_DOMAIN.value(), kind.identityVersion(), x, z, land, sample,
			kind.spacing(), 16, 2, nodes, empty, empty);
		var descriptor = new HydrologyDomainDescriptor(id, OLD.seed(), OLD_DOMAIN, kind.identityVersion(), x, z, land, sample,
			kind.spacing(), 16, 2, nodes, empty, empty, hash);
		var files = OlderBuildFiles.write(creation.directory(), OLD, id.value(), prepared.inputContentHash(), prepared.stored(), algorithm);
		creation.seed(OlderBuildFiles.island(0, id.value(), files, true, new long[] { 5L }),
			StoreLandmasses.NODE_BUDGET, CoarseLand.of(kind.spacing(), nodes), descriptor);
		return creation.finish();
	}

	private static void assertUnchanged(Path root, Reason reason, VersionDirection version) throws Exception {
		Map<String, String> files = LandmassStoreCorruptionTest.tree(root);
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> migrate(root));
		assertEquals(reason, failure.reason());
		assertEquals(version, failure.versionDirection());
		assertEquals(files, LandmassStoreCorruptionTest.tree(root));
	}

	private static Identity withInput(String input) {
		return new Identity(OLD.seed(), ArtifactFingerprint.hashUtf8(input), OLD.settingsFingerprint(), OLD.unitsPerNormalized(), OLD.seaLevel());
	}

	private static LandmassStore migrate(Path root) throws FluvialOverlayUnavailableException {
		return open(root, CURRENT);
	}

	private static LandmassStore open(Path root, Identity expected) throws FluvialOverlayUnavailableException {
		return LandmassStore.openCanonical(root, expected, CURRENT_DOMAIN, ignored -> {}, PREDECESSOR);
	}
}
