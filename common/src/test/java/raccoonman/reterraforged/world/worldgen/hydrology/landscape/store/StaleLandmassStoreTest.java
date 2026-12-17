package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.State;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Decision 19: what an older production algorithm wrote is stale, not damaged. Its explored entries and their files are removed at
 * the first lookup and the landmass is computed again; its rasters are no orphans; its seeds are dropped from the world record.
 * A newer version is refused and real damage stays DAMAGED, both with every file left as it was.
 */
class StaleLandmassStoreTest {
	private static final int OLDER = OlderBuildFiles.UNREADABLE_OLDER_ALGORITHM, NEWER = StoredFormFiles.PROD_ALGORITHM_VERSION + 1;
	@TempDir
	static Path temp;
	static PreparedLandmass current, old;
	static int roots;

	@BeforeAll
	static void solve() {
		current = StoreLandmasses.solve(0, 0);
		old = StoreLandmasses.solve(1, 1);
	}

	@AfterAll
	static void release() {
		current = old = null;
	}

	private static LandmassStore open(Path root) throws FluvialOverlayUnavailableException {
		return LandmassStore.open(root, StoreLandmasses.identity(), message -> {});
	}

	private static Path store() throws Exception {
		Path root = temp.resolve("store-" + roots++);
		StoreLandmasses.createEmptyStore(root);
		return root;
	}

	private static OlderBuildFiles.Written files(Path root, PreparedLandmass landmass, int algorithm) throws Exception {
		return OlderBuildFiles.write(LandmassStore.directory(root), StoreLandmasses.identity(), landmass.details().domainId(), landmass.inputContentHash(),
			landmass.stored(), algorithm);
	}

	private static LandmassEntry explore(Path root, PreparedLandmass landmass, OlderBuildFiles.Written files) throws Exception {
		var d = landmass.details();
		return OlderBuildFiles.explore(LandmassStore.directory(root), open(root).world().identityKey(), d.domainId(), files, d.nodeBudget(), d.coarseLand(),
			d.enclosed(), d.riverContinents(), null);
	}

	@Test
	void anExploredLandmassOfAnOlderAlgorithmIsDiscardedAndComputedAgain() throws Exception {
		Path root = store();
		LandmassEntry kept = open(root).commit(current).entry();
		var files = files(root, old, OLDER);
		explore(root, old, files);
		Map<String, String> healthy = LandmassStoreCorruptionTest.tree(root);
		LandmassStore store = open(root);
		assertTrue(store.orphans().isEmpty(), "the older raster has its entry and is not an orphan");
		assertEquals(1, store.staleLandmasses(), "the raster scan at open counts the older landmass");
		String id = old.details().domainId();
		assertEquals(State.ABSENT, store.lookup(id).state(), "the stale landmass is absent: it is computed again");
		assertEquals(1, store.staleDiscarded());
		for (String name : List.of(LandmassEntry.fileName(id), files.keys().raster().fileName(), files.keys().vectors().fileName())) {
			assertFalse(Files.exists(LandmassStoreCorruptionTest.file(root, name)), name + " of the older build is removed");
			healthy.remove(name);
		}
		assertEquals(healthy, LandmassStoreCorruptionTest.tree(root), "nothing else changed");
		assertEquals(kept, store.lookup(current.details().domainId()).entry(), "the current landmass is untouched");
		LandmassEntry recomputed = store.commit(old).entry();
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, recomputed.storedForm().prodAlgorithmVersion());
		assertEquals(files.keys().storedFormHash(), recomputed.storedForm().storedFormHash(), "the same stored form, now of this build");
		LandmassStore reopened = open(root);
		assertEquals(recomputed, reopened.lookup(id).entry());
		assertEquals(0, reopened.staleDiscarded());
		try (LandmassStore.Opened opened = reopened.open(recomputed, 1)) {
			LandmassStoreTest.assertReadsAs(old, opened.island());
		}
	}

	@Test
	void aLandmassOfANewerAlgorithmIsRefusedAndLeftAsItIs() throws Exception {
		Path root = store();
		explore(root, old, files(root, old, NEWER));
		Map<String, String> before = LandmassStoreCorruptionTest.tree(root);
		LandmassStore store = open(root);
		assertEquals(0, store.staleLandmasses());
		LandmassStore.Lookup found = store.lookup(old.details().domainId());
		assertEquals(State.COMMITTED, found.state(), "a newer entry is read; its stored form is refused when it is opened");
		StoredLandmassException refused = assertThrows(StoredLandmassException.class, () -> store.open(found.entry(), 1));
		assertEquals(StoredLandmassException.Reason.UNSUPPORTED_VERSION, refused.reason());
		assertEquals(VersionDirection.NEWER, refused.versionDirection());
		assertEquals(0, store.staleDiscarded());
		assertEquals(before, LandmassStoreCorruptionTest.tree(root));
	}

	@Test
	void aCorruptEntryIsDamagedWhateverVersionItNames() throws Exception {
		Path root = store();
		LandmassEntry entry = open(root).commit(current).entry();
		explore(root, old, files(root, old, OLDER));
		LandmassStoreCorruptionTest.flip(LandmassStoreCorruptionTest.file(root, entry.fileName()), 40);
		LandmassStoreCorruptionTest.flip(LandmassStoreCorruptionTest.file(root, LandmassEntry.fileName(old.details().domainId())), 40);
		Map<String, String> before = LandmassStoreCorruptionTest.tree(root);
		LandmassStore store = open(root);
		for (String id : List.of(current.details().domainId(), old.details().domainId())) {
			LandmassStore.Lookup found = store.lookup(id);
			assertEquals(State.DAMAGED, found.state(), id);
			assertEquals(StoredLandmassException.Reason.CORRUPT, found.failure().reason(), id);
		}
		assertEquals(0, store.staleDiscarded(), "an entry whose checksum fails is never judged stale");
		assertEquals(before, LandmassStoreCorruptionTest.tree(root));
	}

	@Test
	void anEntryOfAnOlderFormatIsDiscardedAndTheCurrentFilesItNamedAreAdoptable() throws Exception {
		Path root = store();
		LandmassEntry entry = open(root).commit(current).entry();
		byte[] older = entry.serialize();
		ByteBuffer.wrap(older).putInt(4, LandmassEntry.VERSION - 1);
		Files.write(LandmassStoreCorruptionTest.file(root, entry.fileName()), LandmassStoreCorruptionTest.withTrailer(older));
		LandmassStore store = open(root);
		// Review B delta md1: the raster scan at open runs while the older entry still stands, so it skips the raster beside it.
		assertTrue(store.orphans().isEmpty(), "the raster beside its entry is no orphan yet");
		LandmassStore.Lookup found = store.lookup(entry.domainId());
		assertEquals(State.ORPHANED, found.state(), "the entry is gone; this build's raster stays for adoption");
		assertEquals(List.of(entry.storedForm().raster()), found.orphans().stream().map(LandmassStore.Orphan::raster).toList());
		assertEquals(1, store.staleDiscarded());
		assertFalse(Files.exists(LandmassStoreCorruptionTest.file(root, entry.fileName())));
		assertTrue(Files.exists(LandmassStoreCorruptionTest.file(root, entry.storedForm().raster().fileName())));
		LandmassEntry adopted = store.adopt(current.details());
		assertEquals(entry.storedForm().raster(), adopted.storedForm().raster(), "adopted in this session, not only after a reopen");
		assertEquals(State.COMMITTED, store.lookup(entry.domainId()).state());
	}

	@Test
	void refusedRescanAfterDiscardRebuildsOrphansOnNextLookup() throws Exception {
		Path root = store();
		var entry = open(root).commit(current).entry();
		byte[] older = entry.serialize();
		ByteBuffer.wrap(older).putInt(4, LandmassEntry.VERSION - 1);
		Files.write(LandmassStoreCorruptionTest.file(root, entry.fileName()), LandmassStoreCorruptionTest.withTrailer(older));
		var store = open(root);
		assertTrue(store.orphans().isEmpty());
		var refusal = StoreMemoryFaults.shortage();
		store.probe(new LandmassStore.Probe() {
			boolean fired;
			@Override public void at(LandmassStore.Step step, String id) {}
			@Override public void beforeRead(LandmassStore.ReadStep point) {
				if (!fired && point == LandmassStore.ReadStep.ORPHAN_SCAN) {
					fired = true;
					throw refusal;
				}
			}
		});
		assertEquals(refusal, assertThrows(raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations.Shortage.class,
			() -> store.lookup(entry.domainId())));
		var found = store.lookup(entry.domainId());
		assertEquals(State.ORPHANED, found.state());
		assertEquals(entry.storedForm().raster(), found.orphans().getFirst().raster());
		assertEquals(entry.storedForm().raster(), store.adopt(current.details()).storedForm().raster());
	}

	/**
	 * Review B delta md2 (attack case C): an older entry that names another landmass's vectors loses only the files its names prove
	 * its own; the other landmass keeps its vectors and still opens.
	 */
	@Test
	void anOlderEntryNamingAnotherLandmasssVectorsLeavesThatLandmassUntouched() throws Exception {
		Path root = store();
		LandmassEntry other = open(root).commit(current).entry();
		var files = files(root, old, OLDER);
		var forged = new OlderBuildFiles.Written(new StoredFormFiles.Written(files.keys().raster(), other.storedForm().vectors(), files.keys().storedFormHash()),
			files.form(), files.algorithm(), files.index());
		explore(root, old, forged);
		LandmassStore store = open(root);
		String id = old.details().domainId();
		assertEquals(State.ABSENT, store.lookup(id).state());
		assertEquals(1, store.staleDiscarded());
		assertFalse(Files.exists(LandmassStoreCorruptionTest.file(root, LandmassEntry.fileName(id))));
		assertFalse(Files.exists(LandmassStoreCorruptionTest.file(root, files.keys().raster().fileName())), "its own older raster is proven and removed");
		assertTrue(Files.exists(LandmassStoreCorruptionTest.file(root, other.storedForm().vectors().fileName())), "the other landmass's vectors stay");
		assertTrue(Files.exists(LandmassStoreCorruptionTest.file(root, files.keys().vectors().fileName())), "vectors the entry does not name stay");
		LandmassStore.Lookup kept = store.lookup(current.details().domainId());
		assertEquals(other, kept.entry());
		try (LandmassStore.Opened opened = store.open(kept.entry(), 1)) {
			LandmassStoreTest.assertReadsAs(current, opened.island());
		}
	}

	@Test
	void aRasterOfAnOlderBuildWithoutEntryIsNoOrphanAndDoesNotBlockTheComputation() throws Exception {
		Path root = store();
		var files = files(root, old, OLDER);
		LandmassStore store = open(root);
		assertTrue(store.orphans().isEmpty());
		assertEquals(1, store.staleLandmasses());
		assertEquals(State.ABSENT, store.lookup(old.details().domainId()).state());
		LandmassEntry committed = store.commit(old).entry();
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, committed.storedForm().prodAlgorithmVersion());
		assertTrue(Files.exists(LandmassStoreCorruptionTest.file(root, files.keys().raster().fileName())), "left alone: no entry proves it");
	}

	@Test
	void seedsOfAnOlderBuildAreDroppedFromTheWorldRecordAndThenDiscarded() throws Exception {
		Path root = temp.resolve("seeded-" + roots++);
		FluvialRepository.Identity identity = StoreLandmasses.identity();
		LandmassStore.Creation creation = LandmassStore.create(root, identity, StoreLandmasses.NODE_BUDGET);
		var files = OlderBuildFiles.write(creation.directory(), identity, old.details().domainId(), old.inputContentHash(), old.stored(), OLDER);
		LandmassEntry seed = creation.seed(OlderBuildFiles.island(0, old.details().domainId(), files, true, new long[] { 5L }), 12 << 20, null);
		assertEquals(OLDER, seed.storedForm().prodAlgorithmVersion());
		WorldRecord created = creation.finish();
		LandmassStore store = open(root);
		assertTrue(store.seeded().isEmpty(), "the older seed is not used");
		assertTrue(store.world().seeded().isEmpty());
		assertEquals(created.identityKey(), store.world().identityKey(), "the world's identity does not change");
		WorldRecord onDisk = WorldRecord.parse(Files.readAllBytes(LandmassStoreCorruptionTest.file(root, WorldRecord.FILE_NAME)), "test");
		assertTrue(onDisk.seeded().isEmpty(), "the record was rewritten without it");
		assertEquals(State.ABSENT, store.lookup(old.details().domainId()).state(), "the dropped seed is stale explored work");
		assertEquals(1, store.staleDiscarded());
		assertFalse(Files.exists(LandmassStoreCorruptionTest.file(root, files.keys().raster().fileName())));
		assertEquals(StoredFormFiles.PROD_ALGORITHM_VERSION, store.commit(old).entry().storedForm().prodAlgorithmVersion());
		assertTrue(open(root).seeded().isEmpty());
	}

	@Test
	void seedsOfDifferentBuildsAreDamage() throws Exception {
		Path root = temp.resolve("mixed-" + roots++);
		FluvialRepository.Identity identity = StoreLandmasses.identity();
		LandmassStore.Creation creation = LandmassStore.create(root, identity, StoreLandmasses.NODE_BUDGET);
		StoredForm form = current.stored();
		StoredFormFiles.Written written = StoredFormFiles.write(creation.artifacts(), identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(),
			current.details().domainId(), identity.unitsPerNormalized(), current.inputContentHash(), form);
		int[] box = RealisticFluvialOverlay.ownedBox(form);
		creation.seed(new raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3(0, current.details().domainId(),
			written.raster().fingerprint(), written.vectors().fingerprint(), written.storedFormHash(), (int) form.header.originX, (int) form.header.originZ,
			form.header.width, form.header.height, (int) form.header.spacing, box[0], box[1], box[2], box[3], true, new long[] { 5L }), 12 << 20, null);
		var files = OlderBuildFiles.write(creation.directory(), identity, old.details().domainId(), old.inputContentHash(), old.stored(), OLDER);
		creation.seed(OlderBuildFiles.island(1, old.details().domainId(), files, true, new long[] { 6L }), 12 << 20, null);
		creation.finish();
		Map<String, String> before = LandmassStoreCorruptionTest.tree(root);
		FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class, () -> open(root));
		assertEquals(Reason.CORRUPT, failure.reason());
		assertTrue(failure.getMessage().contains("different builds"), failure.getMessage());
		assertEquals(before, LandmassStoreCorruptionTest.tree(root));
	}
}
