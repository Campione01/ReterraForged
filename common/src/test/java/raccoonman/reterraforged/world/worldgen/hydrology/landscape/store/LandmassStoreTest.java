package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.ReadStep;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.State;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.Step;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * The landmass store on small solved landmasses: the write order and its commit point as another reader of the same folder sees
 * them, the read layer of a committed landmass against the solved one, refusals, adoption, parallel commits, and the player's
 * settings.
 */
class LandmassStoreTest {
	@TempDir
	static Path temp;
	static PreparedLandmass first, second;
	static int stores;

	@BeforeAll
	static void solve() {
		first = StoreLandmasses.solve(0, 0);
		second = StoreLandmasses.solve(1, 1);
	}

	@AfterAll
	static void release() {
		first = null;
		second = null;
	}

	static Path newStore() throws IOException {
		Path root = temp.resolve("store-" + stores++);
		StoreLandmasses.createEmptyStore(root);
		return root;
	}

	static LandmassStore open(Path root) throws Exception {
		return LandmassStore.open(root, StoreLandmasses.identity(), message -> {
		});
	}

	static Set<String> names(Path directory) throws IOException {
		try (var files = Files.list(directory)) {
			return new TreeSet<>(files.map(file -> file.getFileName().toString()).toList());
		}
	}

	static Map<String, String> tree(Path directory) throws IOException {
		Map<String, String> hashes = new TreeMap<>();
		try (var files = Files.list(directory)) {
			for (Path file : files.toList()) {
				hashes.put(file.getFileName().toString(), ArtifactFingerprint.hash(Files.readAllBytes(file)).value());
			}
		}
		return hashes;
	}

	/** Compares the read layer of an opened landmass with the solved form's on a grid of blocks; returns the owned blocks compared. */
	static int assertReadsAs(PreparedLandmass solved, RealisticFluvialOverlay.Island island) {
		StoredForm.Header h = solved.stored().header;
		FluvialReader expected = new FluvialReader(h, solved.stored().source(), solved.stored().vectors), actual = island.reader();
		BlockSample a = new BlockSample(), b = new BlockSample();
		int owned = 0;
		for (int z = (int) h.originZ - 16; z < h.originZ + h.height * h.spacing + 16; z += 5) {
			for (int x = (int) h.originX - 16; x < h.originX + h.width * h.spacing + 16; x += 7) {
				assertEquals(expected.owned(x, z), actual.owned(x, z), "owned at " + x + "," + z);
				if (!expected.owned(x, z)) {
					continue;
				}
				double base = 60 + Math.floorMod(x * 31 + z * 17, 40);
				expected.sample(x, z, base, a);
				actual.sample(x, z, base, b);
				assertTrue(a.owned == b.owned && a.absolute == b.absolute && a.landform == b.landform && a.stream == b.stream && a.lake == b.lake
					&& bits(a.height) == bits(b.height) && bits(a.correction) == bits(b.correction) && bits(a.water) == bits(b.water) && bits(a.bed) == bits(b.bed)
					&& bits(a.channelWidth) == bits(b.channelWidth) && bits(a.floor) == bits(b.floor), "sample at " + x + "," + z);
				owned++;
			}
		}
		assertTrue(owned > 10_000, "only " + owned + " owned blocks compared");
		return owned;
	}

	static long bits(double value) {
		return Double.doubleToRawLongBits(value);
	}

	@Test
	void aCommitGoesThroughItsStepsAndAnotherReaderSeesNothingUntilTheRename() throws Exception {
		Path root = newStore();
		LandmassStore store = open(root);
		String id = first.details().domainId();
		List<String> seen = new ArrayList<>();
		store.probe((step, landmass) -> {
			try {
				// A reader with no memory of this store: what the folder alone says at this step.
				LandmassStore.Lookup other = open(root).lookup(landmass);
				boolean entryFile = Files.exists(store.directory().resolve(LandmassEntry.fileName(landmass)));
				seen.add(step + " " + other.state() + (entryFile ? " entry" : ""));
				if (other.state() == State.COMMITTED) {
					try (LandmassStore.Opened opened = open(root).open(other.entry(), 4)) {
						assertEquals(landmass, opened.entry().domainId());
					}
				}
			} catch (Exception failure) {
				throw new AssertionError(step.toString(), failure);
			}
		});
		LandmassStore.Committed committed = store.commit(first);
		assertEquals(List.of("BEGIN ABSENT", "RASTER_PARTIAL ABSENT", "RASTER_STAGED ABSENT", "RASTER_MOVED ORPHANED", "VECTORS_STAGED ORPHANED", "VECTORS_MOVED ORPHANED",
			"VERIFIED ORPHANED", "ENTRY_PARTIAL ORPHANED", "ENTRY_STAGED ORPHANED", "ENTRY_RENAMED COMMITTED entry", "PUBLISHED COMMITTED entry"), seen);
		assertTrue(committed.rasterWritten() && committed.vectorsWritten() && committed.entryWritten());
		LandmassEntry entry = committed.entry();
		assertEquals(Set.of(WorldRecord.FILE_NAME, LandmassWorldSettings.FILE_NAME, entry.fileName(), entry.storedForm().raster().fileName(),
			entry.storedForm().vectors().fileName()), names(store.directory()), "the store holds the entry, its two files and nothing temporary");
		assertEquals(LandmassEntry.Origin.EXPLORED, entry.origin());
		assertEquals(-1, entry.seededOrdinal());
		assertEquals(StoreLandmasses.NODE_BUDGET, entry.nodeBudget());
		assertEquals(first.storedFormHash(), entry.storedForm().storedFormHash());
		assertEquals(StoredFormFiles.STORED_FORM_VERSION, entry.storedForm().storedFormVersion());
		assertEquals(first.details().coarseLand(), entry.coarseLand());
		int[] box = RealisticFluvialOverlay.ownedBox(first.stored());
		assertEquals(new LandmassEntry.OwnedBox(box[0], box[1], box[2], box[3]), entry.ownedBox());
		assertEquals(new LandmassEntry.Lattice((int) first.stored().header.originX, (int) first.stored().header.originZ, StoreLandmasses.NODES, StoreLandmasses.NODES,
			StoreLandmasses.SPACING), entry.lattice());
		assertArrayEquals(Files.readAllBytes(store.directory().resolve(entry.fileName())), entry.serialize());
		assertEquals(State.COMMITTED, store.lookup(id).state());
		assertEquals(entry, open(root).lookup(id).entry(), "a later session reads the same entry");
		System.out.println("[store] commit steps as another reader sees them: " + seen);
	}

	@ParameterizedTest
	@EnumSource(value = StoredLandmassException.Part.class, names = {"RASTER", "VECTORS"})
	void readerPartRefusalIsNotEvidenceOfDamage(StoredLandmassException.Part part) throws Exception {
		var store = open(newStore());
		var entry = store.commit(first).entry();
		var stored = entry.storedForm();
		var path = store.directory().resolve(stored.raster().fileName());
		var artifacts = HydrologyArtifactStore.at(store.directory(), LandmassStore.LIMITS,
			HydrologyArtifactCodecs.production(), CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		var index = RasterContainer.openIndexOnly(path, stored.raster(), LandmassStore.LIMITS, stored.rasterLeadBytes(), stored.rasterLeadHash());
		var before = tree(store.directory());
		for (boolean wrapped : new boolean[] {false, true}) {
			var refusal = StoreMemoryFaults.refused();
			var thrown = assertThrows(LandmassStore.MemoryRefusedException.class, () -> StoredFormReaders.readPart(entry, part, () -> {
				var header = StoredFormFiles.readHeader(index.header());
				if (part == StoredLandmassException.Part.VECTORS) {
					StoredFormFiles.readReaderData(artifacts, stored.raster(), stored.vectors(), index.header(), header);
				}
				if (wrapped) throw StoreMemoryFaults.wrapped(refusal);
				throw refusal;
			}));
			assertSame(refusal, thrown);
			assertEquals(before, tree(store.directory()));
		}
		try (var opened = store.open(entry, 1)) {
			assertEquals(entry, opened.entry());
		}
	}

	@Test
	void aCommittedLandmassReadsAsTheSolvedOneAndOpeningReadsNoTile() throws Exception {
		Path root = newStore();
		open(root).commit(first);
		open(root).commit(second);
		LandmassStore store = open(root);
		for (PreparedLandmass solved : List.of(first, second)) {
			LandmassEntry entry = store.lookup(solved.details().domainId()).entry();
			LandmassStore.Opened opened = store.open(entry, 4);
			assertEquals(0, opened.island().tiles().loads(), "opening a landmass decoded a tile");
			int owned = assertReadsAs(solved, opened.island());
			long loads = opened.island().tiles().loads();
			opened.close();
			// Opened again after it was dropped: the same answers, from the index alone until a tile is asked for.
			LandmassStore.Opened again = store.open(entry, 4);
			assertEquals(0, again.island().tiles().loads());
			assertReadsAs(solved, again.island());
			System.out.printf("[store] landmass %s: %d owned blocks bit-identical to the solve, twice; %d tile loads through a cache of 4%n", entry.domainId(), owned, loads);
		}
	}

	@Test
	void committingAgainReturnsTheEntryAndAnotherFormOfTheLandmassIsRefused() throws Exception {
		Path root = newStore();
		LandmassStore store = open(root);
		LandmassEntry entry = store.commit(first).entry();
		Map<String, String> before = tree(store.directory());
		LandmassStore.Committed again = store.commit(first);
		assertEquals(entry, again.entry());
		assertFalse(again.rasterWritten() || again.vectorsWritten() || again.entryWritten());
		assertEquals(entry, open(root).commit(first).entry(), "a later session finds the committed landmass");
		// The other terrain under the first landmass's id: what another solver or other lattice rules would compute.
		PreparedLandmass other = new PreparedLandmass(first.details(), second.stored(), second.storedFormHash(), second.inputContentHash());
		for (LandmassStore session : List.of(store, open(root))) {
			StoredLandmassException refused = assertThrows(StoredLandmassException.class, () -> session.commit(other));
			assertEquals(StoredLandmassException.Reason.CONFLICT, refused.reason());
		}
		assertEquals(before, tree(store.directory()), "a refused commit changed the store");
	}

	@Test
	void aRefusalOfTheWorldIsStoredForGoodAndARefusalOfTheMachineNever() throws Exception {
		Path root = newStore();
		LandmassStore store = open(root);
		String id = StoreLandmasses.domainId(7);
		CoarseLand land = first.details().coarseLand();
		for (String kind : List.of("NOT_ENOUGH_MEMORY", "UNSUPPORTED_TERRAIN_TYPES")) {
			assertThrows(IllegalArgumentException.class, () -> store.commitRefusal(id, 500_000, land, new PreparedLandmass.Refusal(kind, true, "this machine")));
		}
		assertEquals(State.ABSENT, store.lookup(id).state());
		assertEquals(Set.of(WorldRecord.FILE_NAME, LandmassWorldSettings.FILE_NAME), names(store.directory()), "a machine refusal left a file");
		LandmassEntry refused = store.commitRefusal(id, 500_000, land, new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "no basin reaches the sea"));
		assertEquals(LandmassEntry.Status.LEGACY_RIVERS, refused.status());
		LandmassStore later = open(root);
		LandmassStore.Lookup found = later.lookup(id);
		assertEquals(State.COMMITTED, found.state());
		assertEquals(refused, found.entry());
		assertEquals("NO_COASTAL_BASIN", found.entry().refusalKind());
		assertEquals(500_000, found.entry().nodeBudget());
		assertEquals(land, found.entry().coarseLand());
		// It is never computed afterwards, and it has no stored form to open.
		PreparedLandmass late = new PreparedLandmass(new PreparedLandmass.Details(id, 500_000, true, new long[0], land), first.stored(), first.storedFormHash(),
			first.inputContentHash());
		assertEquals(StoredLandmassException.Reason.CONFLICT, assertThrows(StoredLandmassException.class, () -> later.commit(late)).reason());
		assertThrows(IllegalStateException.class, () -> later.open(found.entry(), 4));
		assertEquals(refused, later.commitRefusal(id, 500_000, land, new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "again")), "the same refusal again");
	}

	@Test
	void filesWithoutAnEntryAreAdoptedAsTheEntryACommitWouldHaveWritten() throws Exception {
		Path reference = newStore();
		LandmassEntry committed = open(reference).commit(first).entry();
		Path root = newStore();
		Path directory = LandmassStore.directory(root);
		// What a writer leaves that dies after the vectors and before the entry.
		for (String name : List.of(committed.storedForm().raster().fileName(), committed.storedForm().vectors().fileName())) {
			assertTrue(name.endsWith(".rtfh"), "the orphan fixture uses the current artifact name");
			Files.copy(LandmassStore.directory(reference).resolve(name), directory.resolve(name));
		}
		String id = first.details().domainId();
		LandmassStore store = open(root);
		LandmassStore.Lookup found = store.lookup(id);
		assertEquals(State.ORPHANED, found.state(), "orphan discovery reads the .rtfh raster");
		assertEquals(List.of(new LandmassStore.Orphan(id, committed.storedForm().raster(), StoredFormFiles.STORED_FORM_VERSION,
			StoredFormFiles.PROD_ALGORITHM_VERSION)), found.orphans());
		assertEquals(found.orphans(), store.orphans());
		// Another computation of the landmass must not replace what may already be terrain.
		PreparedLandmass other = new PreparedLandmass(first.details(), second.stored(), second.storedFormHash(), second.inputContentHash());
		StoredLandmassException refused = assertThrows(StoredLandmassException.class, () -> store.commit(other));
		assertEquals(StoredLandmassException.Reason.CONFLICT, refused.reason());
		assertEquals(StoredLandmassException.Part.RASTER, refused.part());
		assertThrows(StoredLandmassException.class, () -> store.commitRefusal(id, 1, first.details().coarseLand(), new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "")));
		LandmassEntry adopted = store.adopt(first.details());
		assertEquals(committed, adopted);
		assertArrayEquals(Files.readAllBytes(LandmassStore.directory(reference).resolve(committed.fileName())), Files.readAllBytes(directory.resolve(adopted.fileName())));
		assertEquals(tree(LandmassStore.directory(reference)), tree(directory), "the adopted store is the committed store, byte for byte");
		assertEquals(State.COMMITTED, store.lookup(id).state());
		assertTrue(store.orphans().isEmpty());
		assertEquals(adopted, store.adopt(first.details()), "adopting again");
		assertReadsAs(first, open(root).open(adopted, 4).island());
		// The same computation instead of an adoption: it finds its own files and writes only the entry.
		Path recomputed = newStore();
		for (String name : List.of(committed.storedForm().raster().fileName(), committed.storedForm().vectors().fileName())) {
			Files.copy(LandmassStore.directory(reference).resolve(name), LandmassStore.directory(recomputed).resolve(name));
		}
		LandmassStore.Committed again = open(recomputed).commit(first);
		assertTrue(!again.rasterWritten() && !again.vectorsWritten() && again.entryWritten());
		assertEquals(tree(LandmassStore.directory(reference)), tree(LandmassStore.directory(recomputed)));
		// Nothing to adopt is a conflict, not a computation.
		assertEquals(StoredLandmassException.Reason.CONFLICT, assertThrows(StoredLandmassException.class, () -> store.adopt(second.details())).reason());
	}

	@ParameterizedTest
	@EnumSource(ReadStep.class)
	void aMemoryRefusalCannotAuthorizeAStoreMutation(ReadStep point) throws Exception {
		Path root = newStore();
		var entry = open(root).commit(first).entry();
		var directory = LandmassStore.directory(root);
		var entryPath = directory.resolve(entry.fileName());
		if (point == ReadStep.COMMIT || point == ReadStep.ADOPT || point == ReadStep.ORPHAN_SCAN) {
			// An interrupted publication left both valid files but no entry.
			Files.move(entryPath, root.resolve(entry.fileName()));
		} else if (point == ReadStep.REPAIR_SCAN) {
			var bytes = Files.readAllBytes(entryPath);
			bytes[bytes.length / 2] ^= 1;
			Files.write(entryPath, bytes);
		}
		String id = entry.domainId();
		var observed = new StoredLandmassException(id, StoredLandmassException.Reason.CORRUPT,
			StoredLandmassException.Part.RASTER, "reported damage", null);
		var alternate = new PreparedLandmass(first.details(), first.stored(), first.storedFormHash(),
			first.inputContentHash(), ComputationProfile.FAST);
		var before = tree(directory);
		for (boolean wrapped : new boolean[] {false, true}) {
			var store = open(root);
			var refusal = StoreMemoryFaults.shortage();
			var writes = new ArrayList<Step>();
			var repairs = new ArrayList<LandmassStore.RepairStep>();
			store.repairProbe((step, ignored) -> repairs.add(step));
			store.probe(new LandmassStore.Probe() {
				@Override public void at(Step step, String domain) {
					if (step != Step.BEGIN) writes.add(step);
				}
				@Override public void beforeRead(ReadStep step) throws IOException {
					if (step != point) return;
					if (wrapped) throw StoreMemoryFaults.wrapped(refusal);
					throw refusal;
				}
			});
			try {
				var thrown = assertThrows(RuntimeException.class, () -> {
					switch (point) {
						case COMMIT -> store.commit(first);
						case ADOPT -> store.adopt(first.details());
						case READY -> store.commit(alternate);
						case INDEX -> store.open(entry, 1).close();
						case ORPHAN_SCAN -> store.orphans();
						case REPAIR, REPAIR_HEADER, REPAIR_VECTORS, REPAIR_SCAN -> store.prepareRecompute(id, observed);
					}
				});
				assertSame(refusal, thrown);
			} finally {
				assertEquals(before, tree(directory), "file set and every SHA-256");
				assertEquals(List.of(), writes, "even a byte-identical rewrite is forbidden");
				assertEquals(List.of(), repairs, "must not reach destructive repair");
			}
		}
	}

	@Test
	void cancelledRecheckOfHealthyEntryCannotAuthorizeRepair() throws Exception {
		var store = open(newStore());
		var entry = store.commit(first).entry();
		assertNull(entry.rills());
		var before = tree(store.directory());
		var id = entry.domainId();
		var observed = new StoredLandmassException(id, StoredLandmassException.Reason.CORRUPT,
			StoredLandmassException.Part.RASTER, "stale damage report", null);
		var repairs = new ArrayList<LandmassStore.RepairStep>();
		store.repairProbe((step, ignored) -> repairs.add(step));
		for (boolean wrapped : new boolean[]{false, true}) {
			var cancel = new CancellationException("one cancelled reread");
			store.probe(new LandmassStore.Probe() {
				boolean fired;
				@Override public void at(Step step, String domain) {}
				@Override public void beforeRead(ReadStep step) throws IOException {
					if (fired || step != ReadStep.REPAIR) return;
					fired = true;
					if (wrapped) throw StoreMemoryFaults.wrapped(cancel);
					throw cancel;
				}
			});
			try {
				assertSame(cancel, assertThrows(CancellationException.class, () -> store.prepareRecompute(id, observed)));
			} finally {
				assertEquals(before, tree(store.directory()));
				assertTrue(repairs.isEmpty());
			}
			assertEquals(State.COMMITTED, store.prepareRecompute(id, observed).state());
		}
	}

	@Test
	void cancelledPublicationCannotCommitCompleteOrphans() throws Exception {
		Path root = newStore();
		var entry = open(root).commit(first).entry();
		var directory = LandmassStore.directory(root);
		Files.move(directory.resolve(entry.fileName()), root.resolve(entry.fileName()));
		var store = open(root);
		assertEquals(State.ORPHANED, store.lookup(entry.domainId()).state());
		var before = tree(directory);
		assertThrows(CancellationException.class, () -> store.commit(first, HydrologyParallelism.direct(), () -> true));
		assertEquals(before, tree(directory));
		assertEquals(State.ORPHANED, store.lookup(entry.domainId()).state());
	}

	@Test
	void aWrappedRefusalCannotAuthorizeRepairOfAnAlreadyDamagedEntry() throws Exception {
		Path root = newStore();
		var store = open(root);
		var entry = store.commit(first).entry();
		var path = store.directory().resolve(entry.fileName());
		byte[] bytes = Files.readAllBytes(path);
		bytes[bytes.length / 2] ^= 1;
		Files.write(path, bytes);
		var before = tree(store.directory());
		var memory = StoreMemoryFaults.refused();
		var observed = new StoredLandmassException(entry.domainId(), StoredLandmassException.Reason.CORRUPT,
			StoredLandmassException.Part.ENTRY, "reported damage", StoreMemoryFaults.wrapped(memory));
		assertSame(memory, assertThrows(LandmassStore.MemoryRefusedException.class,
			() -> store.prepareRecompute(entry.domainId(), observed)));
		assertEquals(before, tree(store.directory()));
		var fresh = open(root).lookup(entry.domainId());
		assertEquals(State.DAMAGED, fresh.state());
		assertEquals(StoredLandmassException.Reason.CORRUPT, fresh.failure().reason());
	}

	@ParameterizedTest
	@ValueSource(ints = {1, 4})
	void aDamagedFileOfAnInterruptedWriteIsWrittenAgainByTheSameComputation(int workers) throws Exception {
		var scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("store test", 1, workers, 4, Thread.NORM_PRIORITY));
		try {
			writtenAgain(scheduler);
		} finally {
			scheduler.closeAndAwait();
		}
	}

	private static void writtenAgain(HydrologyParallelism workers) throws Exception {
		Path reference = newStore();
		LandmassEntry committed = open(reference).commit(first).entry();
		for (String damagedName : List.of(committed.storedForm().raster().fileName(), committed.storedForm().vectors().fileName())) {
			Path root = newStore();
			Path directory = LandmassStore.directory(root);
			for (String name : List.of(committed.storedForm().raster().fileName(), committed.storedForm().vectors().fileName())) {
				Files.copy(LandmassStore.directory(reference).resolve(name), directory.resolve(name));
			}
			byte[] bytes = Files.readAllBytes(directory.resolve(damagedName));
			bytes[bytes.length / 2] ^= 0x20;
			Files.write(directory.resolve(damagedName), bytes);
			List<String> warnings = new ArrayList<>();
			LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
			// Adoption does not accept the damaged files.
			StoredLandmassException unusable = assertThrows(StoredLandmassException.class, () -> store.adopt(first.details()));
			assertEquals(StoredLandmassException.Reason.CORRUPT, unusable.reason());
			assertFalse(Files.exists(directory.resolve(committed.fileName())), "a damaged orphan got an entry");
			LandmassStore.Committed again = store.commit(first, workers, () -> false);
			// The failed read-back does not say which of the two files was the damaged one: both are written again.
			assertTrue(again.rasterWritten() && again.vectorsWritten() && again.entryWritten());
			assertEquals(1, warnings.size(), warnings.toString());
			assertEquals(tree(LandmassStore.directory(reference)), tree(directory), "the store after the repair is the committed store");
		}
	}

	@Test
	void aSeparateStandardReaderFollowsTheEntryRename() throws Exception {
		Path root = newStore();
		LandmassStore writer = open(root);
		LandmassStore reader = open(root);
		String id = first.details().domainId();
		CountDownLatch staged = new CountDownLatch(1), allowRename = new CountDownLatch(1);
		CountDownLatch renamed = new CountDownLatch(1), allowFinish = new CountDownLatch(1);
		writer.probe((step, domainId) -> {
			switch (step) {
				case ENTRY_STAGED -> pausePublication(staged, allowRename);
				case ENTRY_RENAMED -> pausePublication(renamed, allowFinish);
				default -> {}
			}
		});
		try (var threads = Executors.newFixedThreadPool(2)) {
			var commit = threads.submit(() -> writer.commit(first));
			LandmassEntry observed;
			try {
				assertTrue(TestDeadlines.await(staged, 30, TimeUnit.SECONDS), "writer did not stage its entry");
				LandmassStore.Lookup before;
				try {
					before = TestDeadlines.get(threads.submit(() -> reader.lookup(id)), 10, TimeUnit.SECONDS);
				} catch (TimeoutException timeout) {
					fail("independent STANDARD lookup waited for the writer", timeout);
					return;
				}
				assertTrue(before.state() == State.ABSENT || before.state() == State.ORPHANED, before.state().toString());
				assertNull(before.entry());
				allowRename.countDown();
				assertTrue(TestDeadlines.await(renamed, 30, TimeUnit.SECONDS), "writer did not rename its entry");
				var after = TestDeadlines.get(threads.submit(() -> reader.lookup(id)), 10, TimeUnit.SECONDS);
				assertEquals(State.COMMITTED, after.state());
				observed = after.entry();
				try (var opened = reader.open(observed, 2)) {
					assertTrue(assertReadsAs(first, opened.island()) > 0);
				}
			} finally {
				allowRename.countDown();
				allowFinish.countDown();
			}
			assertEquals(observed, TestDeadlines.get(commit, 30, TimeUnit.SECONDS).entry());
		}
		System.out.println("PASS independent STANDARD reader observes absence before the rename and complete data after it");
	}

	private static void pausePublication(CountDownLatch reached, CountDownLatch resume) {
		reached.countDown();
		try {
			assertTrue(TestDeadlines.await(resume, 30, TimeUnit.SECONDS), "test did not release the parked writer");
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new AssertionError("parked writer was interrupted", interrupted);
		}
	}

	@Test
	void differentLandmassesCommitInParallelAndAReaderSeesNothingOrACompleteLandmass() throws Exception {
		Path root = newStore();
		LandmassStore store = open(root);
		int count = 10;
		List<PreparedLandmass> landmasses = new ArrayList<>();
		for (int index = 0; index < count; index++) {
			landmasses.add(StoreLandmasses.at(index % 2 == 0 ? first : second, 20 + index));
		}
		// Each writer pauses at every step, so readers get every intermediate state of the folder many times.
		Set<Thread> writing = ConcurrentHashMap.newKeySet();
		AtomicInteger together = new AtomicInteger();
		store.probe((step, id) -> {
			together.accumulateAndGet(writing.size(), Math::max);
			try {
				Thread.sleep(3);
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
			}
		});
		CountDownLatch start = new CountDownLatch(1);
		AtomicReference<Throwable> failure = new AtomicReference<>();
		AtomicInteger absent = new AtomicInteger(), complete = new AtomicInteger(), done = new AtomicInteger();
		List<Thread> threads = new ArrayList<>();
		for (PreparedLandmass landmass : landmasses) {
			threads.add(new Thread(() -> {
				try {
					start.await();
					writing.add(Thread.currentThread());
					store.commit(landmass);
					writing.remove(Thread.currentThread());
				} catch (Throwable thrown) {
					failure.compareAndSet(null, thrown);
				} finally {
					done.incrementAndGet();
				}
			}));
		}
		for (int reader = 0; reader < 4; reader++) {
			int seed = reader;
			threads.add(new Thread(() -> {
				SplittableRandom random = new SplittableRandom(seed);
				BlockSample sample = new BlockSample();
				try {
					start.await();
					while (done.get() < count && failure.get() == null) {
						PreparedLandmass landmass = landmasses.get(random.nextInt(count));
						// Half of the reads through the committing store, half as a session that knows only the folder.
						LandmassStore session = random.nextBoolean() ? store : open(root);
						LandmassStore.Lookup found = session.lookup(landmass.details().domainId());
						if (found.state() == State.COMMITTED) {
							try (LandmassStore.Opened opened = session.open(found.entry(), 2)) {
								StoredForm.Header h = landmass.stored().header;
								int x = (int) h.originX + random.nextInt(h.width * (int) h.spacing), z = (int) h.originZ + random.nextInt(h.height * (int) h.spacing);
								if (opened.island().reader().owned(x, z)) {
									opened.island().reader().sample(x, z, 70, sample);
								}
							}
							complete.incrementAndGet();
						} else {
							assertTrue(found.state() == State.ABSENT || found.state() == State.ORPHANED, found.state().toString());
							assertNull(found.entry());
							absent.incrementAndGet();
						}
					}
				} catch (Throwable thrown) {
					failure.compareAndSet(null, thrown);
				}
			}));
		}
		threads.forEach(Thread::start);
		start.countDown();
		for (Thread thread : threads) {
			TestDeadlines.join(thread, 300, TimeUnit.SECONDS);
		}
		if (failure.get() != null) {
			throw new AssertionError("a writer or a reader failed", failure.get());
		}
		assertTrue(together.get() > 1, "the commits never overlapped");
		assertTrue(absent.get() > 0 && complete.get() > 0, "readers saw " + absent.get() + " absent and " + complete.get() + " complete landmasses");
		LandmassStore later = open(root);
		for (PreparedLandmass landmass : landmasses) {
			assertEquals(store.lookup(landmass.details().domainId()).entry(), later.lookup(landmass.details().domainId()).entry());
		}
		assertEquals(2 + 3 * count, names(store.directory()).size(), "one entry, raster and vectors per landmass, nothing temporary");
		LandmassStore.Inventory inventory = later.inventory();
		assertEquals(count, inventory.entries().size());
		assertTrue(inventory.entries().stream().allMatch(listed -> listed.failure() == null) && inventory.orphans().isEmpty() && inventory.leftovers().isEmpty()
			&& inventory.unreferencedArtifacts().isEmpty() && inventory.unknown().isEmpty(), inventory.toString());
		System.out.printf("[store] %d landmasses committed by %d threads (up to %d inside a commit at once); 4 readers saw %d times nothing and %d times a complete landmass%n",
			count, count, together.get(), absent.get(), complete.get());
	}

	@Test
	void thePlayersSettingsAreMutableVersionedAndNeverFailTheWorld() throws Exception {
		Path root = newStore();
		Path file = LandmassStore.directory(root).resolve(LandmassWorldSettings.FILE_NAME);
		List<String> warnings = new ArrayList<>();
		LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		LandmassWorldSettings defaults = LandmassWorldSettings.defaults();
		assertEquals(defaults, store.settings(), "a new world follows its preset's quality");
		assertTrue(defaults.followsPreset() && defaults.quality() == null);
		assertEquals(FluvialQuality.BALANCED.nodeBudget(), defaults.nodeBudget(FluvialQuality.BALANCED));
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), defaults.nodeBudget(FluvialQuality.DETAILED));
		assertEquals(StoreLandmasses.NODE_BUDGET, store.world().initialNodeBudget());
		LandmassWorldSettings changed = store.settings().withQuality(FluvialQuality.DRAFT).withPaused(true).withStartAheadBlocks(768).withWorkers(1, 6);
		assertEquals(FluvialQuality.DRAFT.nodeBudget(), changed.nodeBudget(FluvialQuality.BALANCED), "the player's choice wins over the preset's quality");
		store.saveSettings(changed);
		assertEquals(changed, store.settings());
		LandmassStore later = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		assertEquals(changed, later.settings());
		assertEquals(StoreLandmasses.NODE_BUDGET, later.world().initialNodeBudget(), "the world record keeps the budget of the world's creation");
		assertEquals(store.world().identityKey(), later.world().identityKey());
		assertTrue(warnings.isEmpty(), warnings.toString());
		// A landmass computed now records the budget in effect, whatever other entries say.
		PreparedLandmass cheaper = new PreparedLandmass(new PreparedLandmass.Details(first.details().domainId(), later.settings().nodeBudget(FluvialQuality.BALANCED), true,
			new long[0], first.details().coarseLand()), first.stored(), first.storedFormHash(), first.inputContentHash());
		assertEquals(FluvialQuality.DRAFT.nodeBudget(), later.commit(cheaper).entry().nodeBudget());
		assertEquals(StoreLandmasses.NODE_BUDGET, later.commit(second).entry().nodeBudget());
		// A line of a newer build survives a save by this one.
		String text = Files.readString(file);
		assertTrue(text.startsWith("reterraforged-exploration-settings 1\nquality=DRAFT\npaused=true\nstartAheadBlocks=768\nbusyWorkers=1\nidleWorkers=6\n"
			+ "idleGenerationEnabled=true\nidleTargetMspt=35\n"
			+ "idleCpuDutyPercent=25\nidleNeighbourCount=2\nsha256="), text);
		String body = text.substring(0, text.indexOf("sha256=")) + "pregenerationPriority=low\n";
		Files.writeString(file, body + "sha256=" + ArtifactFingerprint.hash(body.getBytes(StandardCharsets.UTF_8)).value() + "\n");
		LandmassStore newer = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		assertEquals(FluvialQuality.DRAFT, newer.settings().quality());
		newer.saveSettings(newer.settings().withPaused(false));
		assertTrue(Files.readString(file).contains("\npregenerationPriority=low\n"));
		// Back to the preset's quality.
		newer.saveSettings(newer.settings().withQuality(null));
		assertTrue(Files.readString(file).contains("\nquality=PRESET\n"));
		assertTrue(LandmassStore.open(root, StoreLandmasses.identity(), warnings::add).settings().followsPreset());
		assertTrue(warnings.isEmpty(), warnings.toString());
		// Damaged, then missing: the defaults and a warning each time; the world opens and its landmasses read.
		byte[] bytes = Files.readAllBytes(file);
		bytes[40] ^= 1;
		Files.write(file, bytes);
		LandmassStore damaged = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		assertEquals(defaults, damaged.settings());
		assertEquals(1, warnings.size(), warnings.toString());
		assertEquals(State.COMMITTED, damaged.lookup(first.details().domainId()).state());
		damaged.saveSettings(damaged.settings().withQuality(FluvialQuality.DETAILED));
		assertEquals(FluvialQuality.DETAILED, LandmassStore.open(root, StoreLandmasses.identity(), warnings::add).settings().quality());
		Files.move(file, temp.resolve("settings-moved-away-" + stores));
		LandmassStore missing = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		assertEquals(defaults, missing.settings());
		assertEquals(2, warnings.size(), warnings.toString());
		System.out.println("[store] settings warnings: " + warnings);
	}

	// startAheadBlocks: a file without the line means the default; 0 means no start ahead.
	@Test
	void anAbsentStartAheadIsTheDefaultAndZeroTurnsItOff() throws Exception {
		assertEquals(2048, LandmassWorldSettings.DEFAULT_START_AHEAD_BLOCKS);
		assertEquals(LandmassWorldSettings.DEFAULT_START_AHEAD_BLOCKS, LandmassWorldSettings.defaults().startAheadBlocks());
		Path root = newStore();
		Path file = LandmassStore.directory(root).resolve(LandmassWorldSettings.FILE_NAME);
		List<String> warnings = new ArrayList<>();
		LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		store.saveSettings(store.settings().withStartAheadBlocks(0));
		assertEquals(0, LandmassStore.open(root, StoreLandmasses.identity(), warnings::add).settings().startAheadBlocks(), "0 is read as off, not as the default");
		String text = Files.readString(file);
		assertTrue(text.contains("\nstartAheadBlocks=0\n"), text);
		String body = text.substring(0, text.indexOf("sha256=")).replace("startAheadBlocks=0\n", "");
		Files.writeString(file, body + "sha256=" + ArtifactFingerprint.hash(body.getBytes(StandardCharsets.UTF_8)).value() + "\n");
		LandmassWorldSettings absent = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add).settings();
		assertEquals(LandmassWorldSettings.DEFAULT_START_AHEAD_BLOCKS, absent.startAheadBlocks(), "a file without the line has the default");
		assertEquals(LandmassWorldSettings.defaults(), absent);
		assertTrue(warnings.isEmpty(), warnings.toString());
	}

	// A later session lists the explored landmasses with their coarse land from the entries alone, without locating them again.
	@Test
	void theExploredLandmassesAreListedWithTheirCoarseLandFromTheirEntries() throws Exception {
		Path root = newStore();
		LandmassStore store = open(root);
		assertTrue(store.explored().isEmpty());
		LandmassEntry a = store.commit(first).entry(), b = store.commit(second).entry();
		Files.write(store.directory().resolve(a.fileName() + ".0a0b0c0d.tmp"), new byte[] { 1, 2, 3 });
		Map<String, String> before = tree(store.directory());
		List<String> warnings = new ArrayList<>();
		LandmassStore later = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		List<LandmassStore.Listed> listed = later.explored();
		assertEquals(List.of(a.domainId(), b.domainId()).stream().sorted().toList(), listed.stream().map(LandmassStore.Listed::domainId).toList());
		for (LandmassStore.Listed entry : listed) {
			PreparedLandmass solved = entry.domainId().equals(a.domainId()) ? first : second;
			assertEquals(solved.details().coarseLand(), entry.entry().coarseLand(), entry.domainId());
			assertNull(entry.failure());
			assertEquals(State.COMMITTED, later.lookup(entry.domainId()).state());
		}
		assertEquals(before, tree(store.directory()), "listing wrote or removed a file");
		// A damaged entry is listed with its failure, the other one still with its coarse land.
		byte[] damaged = Files.readAllBytes(store.directory().resolve(b.fileName()));
		damaged[damaged.length / 2] ^= 1;
		Files.write(store.directory().resolve(b.fileName()), damaged);
		List<LandmassStore.Listed> again = open(root).explored();
		LandmassStore.Listed broken = again.stream().filter(entry -> entry.domainId().equals(b.domainId())).findFirst().orElseThrow();
		assertNull(broken.entry());
		assertEquals(StoredLandmassException.Reason.CORRUPT, broken.failure().reason());
		assertEquals(first.details().coarseLand(), again.stream().filter(entry -> entry.domainId().equals(a.domainId())).findFirst().orElseThrow().entry().coarseLand());
	}

	@Test
	void pregenerationRequestsLiveInTheirOwnFile() throws Exception {
		Path root = newStore();
		List<String> warnings = new ArrayList<>();
		LandmassStore store = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		assertTrue(store.pregenerationRequests().requests().isEmpty());
		assertFalse(Files.exists(store.directory().resolve(PregenerationRequests.FILE_NAME)), "no request, no file");
		var here = new PregenerationRequests.Request(120, -4500, 0);
		var around = new PregenerationRequests.Request(0, 0, 4096);
		store.savePregenerationRequests(store.pregenerationRequests().with(here).with(around));
		LandmassStore later = LandmassStore.open(root, StoreLandmasses.identity(), warnings::add);
		assertEquals(List.of(here, around), later.pregenerationRequests().requests());
		Path requests = store.directory().resolve(PregenerationRequests.FILE_NAME);
		var legacy = Files.readAllBytes(requests);
		var quick = new PregenerationRequests.Request(120, -4500, 0, FastMode.FAST);
		var full = new PregenerationRequests.Request(0, 0, 4096, FastMode.STANDARD);
		later.savePregenerationRequests(later.pregenerationRequests().with(quick).with(full));
		assertEquals(List.of(quick, full), store.pregenerationRequests().requests());
		assertTrue(Files.readString(requests).contains("requestQuick=120,-4500,0\nrequestFull=0,0,4096\n"));
		store.savePregenerationRequests(store.pregenerationRequests().with(here).with(around));
		assertArrayEquals(legacy, Files.readAllBytes(requests));
		later.savePregenerationRequests(later.pregenerationRequests().without(here));
		assertEquals(List.of(around), store.pregenerationRequests().requests());
		Path file = store.directory().resolve(PregenerationRequests.FILE_NAME);
		Files.writeString(file, Files.readString(file).replace("4096", "4097"));
		assertTrue(store.pregenerationRequests().requests().isEmpty());
		assertEquals(1, warnings.size(), warnings.toString());
		assertEquals(LandmassWorldSettings.defaults(), store.settings(), "damaged requests do not touch the settings");
	}

	@Test
	void theWorldRecordAndAnEntryHaveOneEncodingEach() throws Exception {
		var identity = StoreLandmasses.identity();
		LandmassEntry ready = open(newStoreWith(first)).lookup(first.details().domainId()).entry();
		WorldRecord record = new WorldRecord(identity.seed(), "minecraft:overworld", identity.inputFingerprint(), identity.settingsFingerprint(),
			ExplorationRules.CURRENT, 1_000_000, List.of(new WorldRecord.Seeded(ready.domainId(), ready.hash())));
		WorldRecord parsed = WorldRecord.parse(record.serialize(), "test");
		assertArrayEquals(record.serialize(), parsed.serialize());
		assertEquals(record.identityKey(), parsed.identityKey());
		assertEquals(List.of(new WorldRecord.Seeded(ready.domainId(), ready.hash())), parsed.seeded());
		// The budget chosen at creation and the seeded entries are not identity; seed, fingerprints and rules are.
		WorldRecord otherBudget = new WorldRecord(identity.seed(), "minecraft:overworld", identity.inputFingerprint(), identity.settingsFingerprint(),
			ExplorationRules.CURRENT, 250_000, List.of());
		assertEquals(record.identityKey(), otherBudget.identityKey());
		assertNotEquals(record.identityKey(), new WorldRecord(identity.seed() + 1, "minecraft:overworld", identity.inputFingerprint(), identity.settingsFingerprint(),
			ExplorationRules.CURRENT, 1_000_000, List.of()).identityKey());
		assertNotEquals(record.identityKey(), new WorldRecord(identity.seed(), "minecraft:overworld", identity.inputFingerprint(), identity.settingsFingerprint(),
			new ExplorationRules(1, 2), 1_000_000, List.of()).identityKey());
		assertEquals(ready, LandmassEntry.parse(ready.serialize(), ready.domainId()));
		LandmassEntry legacy = LandmassEntry.legacyRivers(record.identityKey(), StoreLandmasses.domainId(3), 500_000, first.details().coarseLand(), "LAND_EXCLUDED",
			"12 nodes");
		assertEquals(legacy, LandmassEntry.parse(legacy.serialize(), legacy.domainId()));
		// Coarse land: any order and duplicates give one bitmap over the tight box.
		long[] nodes = first.details().coarseLand().packed();
		long[] shuffled = new long[nodes.length + 1];
		for (int index = 0; index < nodes.length; index++) {
			shuffled[index] = nodes[nodes.length - 1 - index];
		}
		shuffled[nodes.length] = nodes[0];
		CoarseLand again = CoarseLand.of(256, shuffled);
		assertEquals(first.details().coarseLand(), again);
		assertEquals(nodes.length, again.count());
		assertTrue(again.containsBlock((int) (nodes[0] >> 32) * 256 + 255, (int) nodes[0] * 256) && !again.contains(again.minX() - 1, again.minZ()));
	}

	@Test
	void aCommitWritesTheFilesTheEditorsWriterWritesAndTheLeadAloneReopensTheRaster() throws Exception {
		Path root = newStore();
		LandmassEntry entry = open(root).commit(second).entry();
		var identity = StoreLandmasses.identity();
		var preview = new HydrologyArtifactStore(temp.resolve("preview-" + stores++), LandmassStore.LIMITS,
			HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		var written = StoredFormFiles.write(preview, identity.seed(), identity.inputFingerprint(),
			identity.settingsFingerprint(), second.details().domainId(), identity.unitsPerNormalized(), second.inputContentHash(), second.stored());
		assertEquals(written.raster(), entry.storedForm().raster());
		assertEquals(written.vectors(), entry.storedForm().vectors());
		Path raster = LandmassStore.directory(root).resolve(written.raster().fileName());
		assertArrayEquals(Files.readAllBytes(preview.directory().resolve(written.raster().fileName())), Files.readAllBytes(raster), "raster");
		assertArrayEquals(Files.readAllBytes(preview.directory().resolve(written.vectors().fileName())),
			Files.readAllBytes(LandmassStore.directory(root).resolve(written.vectors().fileName())), "vectors");
		// The entry's lead: where the tile data starts, and the hash a full verification computes for it.
		var codecs = HydrologyArtifactCodecs.production();
		var full = RasterContainer.openIndex(raster, written.raster(), codecs, LandmassStore.LIMITS);
		assertEquals(full.leadBytes(), entry.storedForm().rasterLeadBytes());
		assertEquals(full.leadHash(), entry.storedForm().rasterLeadHash());
		byte[] bytes = Files.readAllBytes(raster);
		assertEquals(ArtifactFingerprint.hash(Arrays.copyOf(bytes, full.leadBytes())), full.leadHash());
		long firstTile = Long.MAX_VALUE;
		int present = 0;
		for (int tz = 0; tz < full.header().tilesZ(); tz++) {
			for (int tx = 0; tx < full.header().tilesX(); tx++) {
				var tile = full.tileMetadata(tx, tz);
				if (tile.present()) {
					firstTile = Math.min(firstTile, ArtifactStreams.HEADER_BYTES + tile.offset());
					present++;
				}
			}
		}
		assertEquals(firstTile, full.leadBytes(), "the lead ends where the first tile begins");
		var lead = RasterContainer.openIndexOnly(raster, written.raster(), LandmassStore.LIMITS, full.leadBytes(),
			full.leadHash());
		assertEquals(full.header(), lead.header());
		for (int tz = 0; tz < full.header().tilesZ(); tz++) {
			for (int tx = 0; tx < full.header().tilesX(); tx++) {
				assertEquals(full.tileMetadata(tx, tz), lead.tileMetadata(tx, tz));
				var a = full.readTile(raster, tx, tz);
				var b = lead.readTile(raster, tx, tz);
				assertTrue(a == null ? b == null : Arrays.equals(a.dz(), b.dz()) && Arrays.equals(a.flags(), b.flags()));
			}
		}
		// A lead of another length or another hash is not accepted, and an unverified peek still names the landmass.
		assertThrows(IOException.class, () -> RasterContainer.openIndexOnly(raster, written.raster(),
			LandmassStore.LIMITS, full.leadBytes() - 18, ArtifactFingerprint.hash(Arrays.copyOf(bytes, full.leadBytes() - 18))));
		assertThrows(IOException.class, () -> RasterContainer.openIndexOnly(raster, written.raster(),
			LandmassStore.LIMITS, full.leadBytes(), ArtifactFingerprint.hashUtf8("another lead")));
		assertEquals(second.details().domainId(),
			RasterContainer.peekHeader(raster, written.raster(), LandmassStore.LIMITS).domainId());
		System.out.printf("[store] a commit's raster (%d bytes, lead %d bytes, %d tiles) and vectors are byte for byte the editor writer's%n", bytes.length, full.leadBytes(), present);
	}

	static Path newStoreWith(PreparedLandmass landmass) throws Exception {
		Path root = newStore();
		open(root).commit(landmass);
		return root;
	}
}
