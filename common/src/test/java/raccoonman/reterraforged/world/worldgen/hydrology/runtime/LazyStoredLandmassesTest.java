package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SolvedLandmasses.Land;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SolvedLandmasses.Mode;

/**
 * The lazy overlay over a real landmass store in a temporary folder, with really solved landmasses ({@link SolvedLandmasses}):
 * what a first touch does when the store has the landmass, has only its files, has it damaged, or has nothing; that a landmass is
 * committed before anyone reads it; and what a later session finds.
 */
@Timeout(value = 120 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LazyStoredLandmassesTest {
	static final int BALANCED = FluvialQuality.BALANCED.nodeBudget(), DRAFT = FluvialQuality.DRAFT.nodeBudget();
	@TempDir
	Path temp;
	final List<LazyFluvialOverlay> overlays = new ArrayList<>();
	final List<String> warnings = new ArrayList<>();
	final List<Thread> threads = new ArrayList<>();

	@AfterEach
	void close() throws InterruptedException {
		this.overlays.forEach(LazyFluvialOverlay::close);
		for (Thread thread : this.threads) {
			TestDeadlines.join(thread, 20, TimeUnit.SECONDS);
			assertFalse(thread.isAlive());
		}
	}

	Path world() {
		return this.temp.resolve("world");
	}

	LandmassStore open() throws Exception {
		if (!Files.exists(LandmassStore.directory(this.world()))) {
			StoreLandmasses.createEmptyStore(this.world());
		}
		return LandmassStore.open(this.world(), StoreLandmasses.identity(), this.warnings::add);
	}

	// One session of the game: an overlay over the store as it is now. The exploration quality follows a BALANCED preset.
	LazyFluvialOverlay session(SolvedLandmasses world, LandmassStore store) {
		return this.session(world, Exploration.stored(store, FluvialQuality.BALANCED, 8));
	}

	LazyFluvialOverlay session(SolvedLandmasses world, Exploration exploration) {
		LazyFluvialOverlay overlay = new LazyFluvialOverlay(world.bitmap(), world, LocalSeaRules.PROVISIONAL, StoreLandmasses.UNITS, exploration);
		this.overlays.add(overlay);
		return overlay;
	}

	static boolean owns(LazyFluvialOverlay overlay, Land land) {
		return overlay.owns(land.landX, land.landZ);
	}

	// Ownership and composed height on a grid of blocks over the landmass's lattice.
	static double[] answers(LazyFluvialOverlay overlay, Land land) {
		double[] answers = new double[2 * 45 * 45];
		int next = 0;
		for (int j = -22; j <= 22; j++) {
			for (int i = -22; i <= 22; i++) {
				int x = land.landX + i * 52, z = land.landZ + j * 52;
				answers[next++] = overlay.owns(x, z) ? 1.0 : 0.0;
				answers[next++] = LazyFluvialOverlayTest.composed(overlay, x, z, 70.0);
			}
		}
		return answers;
	}

	static ExplorationStatus.Entry status(LazyFluvialOverlay overlay, Land land) {
		return overlay.status().landmasses().stream().filter(entry -> entry.id().equals(land.id)).findFirst().orElseThrow();
	}

	// The raster and vectors of a landmass as a writer leaves them that dies before its entry is committed.
	void leaveFilesWithoutTheirEntry(PreparedLandmass prepared) throws Exception {
		Path elsewhere = this.temp.resolve("elsewhere-" + prepared.details().domainId());
		StoreLandmasses.createEmptyStore(elsewhere);
		LandmassStore other = LandmassStore.open(elsewhere, StoreLandmasses.identity(), this.warnings::add);
		LandmassEntry entry = other.commit(prepared).entry();
		if (!Files.exists(LandmassStore.directory(this.world()))) {
			StoreLandmasses.createEmptyStore(this.world());
		}
		for (ArtifactKey key : List.of(entry.storedForm().raster(), entry.storedForm().vectors())) {
			Files.copy(other.directory().resolve(key.fileName()), LandmassStore.directory(this.world()).resolve(key.fileName()));
		}
	}

	TreeSet<String> files() throws IOException {
		try (Stream<Path> files = Files.list(LandmassStore.directory(this.world()))) {
			return new TreeSet<>(files.map(file -> file.getFileName().toString()).toList());
		}
	}

	@Test
	void secondIslandDropsRebuildableTilesBeforeTheReadbackReread() throws Exception {
		var world = new SolvedLandmasses();
		var first = world.add(0);
		var second = world.add(1);
		var store = this.open();
		var free = new AtomicLong(1L << 30);
		var previous = new AtomicReference<RasterTileCache>();
		var collector = new AdmissionCollector(() -> 0L, () -> {
			assertEquals(0, previous.get().resident(), "old cache still owns the decoded tile during collection");
			free.set(1L << 30);
		});
		world.account = new HeapReservations(collector);
		var keeper = new StoredLandmassKeeper(store, 4, collector, free::get);
		var overlay = this.session(world, Exploration.inMemory(1).withKeeper(keeper));
		assertTrue(owns(overlay, first));
		var tiles = overlay.screenKnownLandmass(first.id).island().tiles();
		previous.set(tiles);
		var tile = Arrays.stream(first.prepared.stored().tiles).filter(value -> value != null).findFirst().orElseThrow();
		var borrowed = tiles.tile(tile.tx, tile.tz);
		assertTrue(tiles.resident() > 0);
		free.set(0L);
		assertTrue(owns(overlay, second));
		assertEquals(1, collector.collections());
		assertEquals(2, keeper.committed());
		assertEquals(1, second.computes.get());
		assertArrayEquals(borrowed.flags, tiles.tile(tile.tx, tile.tz).flags);
	}

	@Test
	void aComputedLandmassIsCommittedBeforeAnyoneReadsItAndTheNextSessionOpensIt() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1);
		LandmassStore store = this.open();
		StoredLandmassKeeper stored = new StoredLandmassKeeper(store, 8);
		CountDownLatch kept = new CountDownLatch(1), release = new CountDownLatch(1);
		// The store's keeper, held once right after it has kept a landmass and before it hands the landmass back.
		LandmassKeeper holding = new LandmassKeeper() {
			@Override
			public Kept recall(LandmassSource.Plan plan) throws IOException {
				return stored.recall(plan);
			}

			@Override
			public Kept keep(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Computed computed, int workers) throws IOException, Conflict {
				Kept result = stored.keep(plan, nodeBudget, computed, workers);
				kept.countDown();
				try {
					assertTrue(TestDeadlines.await(release, 30, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					throw new IOException(interrupted);
				}
				return result;
			}

			@Override
			public Kept refuse(LandmassSource.Plan plan, int nodeBudget, LandmassSource.Refused refusal) throws IOException, Conflict {
				return stored.refuse(plan, nodeBudget, refusal);
			}
		};
		LazyFluvialOverlay overlay = this.session(world, Exploration.stored(store, FluvialQuality.BALANCED, 8).withKeeper(holding));
		assertEquals(LandmassStore.State.ABSENT, store.lookup(first.id).state());
		AtomicReference<Object> answer = new AtomicReference<>();
		Thread asking = new Thread(() -> {
			try {
				answer.set(owns(overlay, first));
			} catch (Throwable failure) {
				answer.set(failure);
			}
		});
		this.threads.add(asking);
		asking.start();
		try {
			assertTrue(TestDeadlines.await(kept, 30, TimeUnit.SECONDS), "the landmass never reached the store");
			TestDeadlines.await(() -> asking.getState() == Thread.State.WAITING || answer.get() != null,
				20, TimeUnit.SECONDS, "the asking thread waits for the keeper or answers prematurely");
			// The entry is committed, and still nothing can read the landmass.
			assertEquals(LandmassStore.State.COMMITTED, store.lookup(first.id).state());
			assertNull(answer.get(), "a query was answered before the keeper handed the landmass back");
			assertNull(overlay.landmasses().get(0).island(), "the landmass was published before the keeper handed it back");
			assertFalse(overlay.ready(first.landX, first.landZ, first.landX, first.landZ));
		} finally {
			release.countDown();
		}
		TestDeadlines.join(asking, 20, TimeUnit.SECONDS);
		assertEquals(Boolean.TRUE, answer.get());
		LandmassEntry entry = store.lookup(first.id).entry();
		assertTrue(entry.ready());
		assertEquals(BALANCED, entry.nodeBudget(), "the entry does not record the budget the landmass was computed with");
		assertSame(LandmassEntry.Origin.EXPLORED, entry.origin());
		assertEquals(first.mask.size(), entry.coarseLand().count());
		assertEquals(first.prepared.storedFormHash(), entry.storedForm().storedFormHash());
		double[] answers = answers(overlay, first);
		assertTrue(java.util.Arrays.stream(answers).filter(value -> value == 1.0).count() > 100, "the landmass owns next to nothing");
		assertFalse(status(overlay, first).recalled());
		assertTrue(status(overlay, first).bytes() > 0L);

		// The player chooses another quality in the store's settings: the next landmass is computed and recorded with it.
		store.saveSettings(store.settings().withQuality(FluvialQuality.DRAFT));
		assertTrue(owns(overlay, second));
		assertEquals(List.of(DRAFT), second.budgets);
		assertEquals(DRAFT, store.lookup(second.id).entry().nodeBudget());
		assertEquals(BALANCED, store.lookup(first.id).entry().nodeBudget());
		assertEquals(2L, stored.committed());
		overlay.close();

		// The next session: the store has both, nothing is computed, and every answer is the same.
		SolvedLandmasses again = new SolvedLandmasses();
		Land firstAgain = again.add(0), secondAgain = again.add(1);
		LandmassStore reopened = this.open();
		LazyFluvialOverlay next = this.session(again, reopened);
		assertTrue(owns(next, firstAgain));
		assertTrue(owns(next, secondAgain));
		assertEquals(0, again.computes(), "a committed landmass was computed again");
		assertArrayEquals(answers, answers(next, firstAgain), 0.0);
		ExplorationStatus.Entry recalled = status(next, firstAgain);
		assertSame(ExplorationStatus.State.READY, recalled.state());
		assertTrue(recalled.recalled());
		assertSame(FluvialQuality.BALANCED, recalled.quality());
		assertSame(FluvialQuality.DRAFT, status(next, secondAgain).quality());
		assertTrue(recalled.bytes() > 0L);
		assertTrue(next.stats().flights().stream().allMatch(flight -> flight.result().equals("RECALLED")), next.stats().flights().toString());
		assertTrue(this.warnings.isEmpty(), this.warnings.toString());
	}

	@Test
	void aRefusalOfTheWorldIsCommittedAndAFailureOfTheMachineIsNot() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land refused = world.add(0), failing = world.add(1), planned = world.add(2);
		refused.mode = Mode.REFUSED_BY_THE_WORLD;
		failing.mode = Mode.UNAVAILABLE;
		planned.planRefusal = new LandmassSource.Refused("TOO_LARGE", "refused when it was located");
		LandmassStore store = this.open();
		LazyFluvialOverlay overlay = this.session(world, store);
		assertFalse(owns(overlay, refused));
		assertFalse(owns(overlay, planned));
		assertThrows(LandmassUnavailableException.class, () -> owns(overlay, failing));
		LandmassEntry entry = store.lookup(refused.id).entry();
		assertFalse(entry.ready());
		assertEquals("NO_COASTAL_BASIN", entry.refusalKind());
		assertEquals(BALANCED, entry.nodeBudget());
		assertEquals(refused.mask.size(), entry.coarseLand().count());
		assertEquals("TOO_LARGE", store.lookup(planned.id).entry().refusalKind());
		assertEquals(0, planned.computes.get());
		assertEquals(LandmassStore.State.ABSENT, store.lookup(failing.id).state(), "a failure of the machine was stored");
		assertEquals(2, store.inventory().entries().size());
		overlay.close();

		// The next session keeps the refusals without computing, and computes what the machine could not before.
		SolvedLandmasses again = new SolvedLandmasses();
		Land refusedAgain = again.add(0), failedBefore = again.add(1), plannedAgain = again.add(2);
		LazyFluvialOverlay next = this.session(again, this.open());
		assertFalse(owns(next, refusedAgain));
		assertFalse(owns(next, plannedAgain));
		assertEquals(0, refusedAgain.computes.get(), "a refused landmass was computed again");
		assertSame(ExplorationStatus.State.LEGACY_RIVERS, status(next, refusedAgain).state());
		assertTrue(status(next, refusedAgain).recalled());
		assertEquals("NO_COASTAL_BASIN", status(next, refusedAgain).refusalKind());
		assertEquals("TOO_LARGE", status(next, plannedAgain).refusalKind());
		assertTrue(owns(next, failedBefore));
		assertEquals(1, failedBefore.computes.get());
	}

	@Test
	void filesLeftWithoutTheirEntryAreCompletedByTheSameComputation() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land land = world.add(1);
		this.leaveFilesWithoutTheirEntry(land.prepared);
		LandmassStore store = this.open();
		assertEquals(LandmassStore.State.ORPHANED, store.lookup(land.id).state());
		StoredLandmassKeeper keeper = new StoredLandmassKeeper(store, 8);
		LazyFluvialOverlay overlay = this.session(world, Exploration.stored(store, FluvialQuality.BALANCED, 8).withKeeper(keeper));
		TreeSet<String> before = this.files();
		assertTrue(owns(overlay, land));
		assertEquals(1, land.computes.get());
		assertEquals(1L, keeper.completed(), "the files that were there were written again");
		assertEquals(LandmassStore.State.COMMITTED, store.lookup(land.id).state());
		assertTrue(store.orphans().isEmpty());
		TreeSet<String> after = this.files();
		after.removeAll(before);
		assertEquals(new TreeSet<>(List.of(LandmassEntry.fileName(land.id))), after, "only the entry was added");
		assertSame(ExplorationStatus.State.READY, status(overlay, land).state());
	}

	@Test
	void filesLeftByAComputationAtAnotherQualityAreCompletedAtThatQuality() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land land = world.add(1);
		// At the exploration quality of now the computation gives another stored form than the one whose files were left.
		land.atBudget.put(BALANCED, StoreLandmasses.at(SolvedLandmasses.solved(2), 1));
		this.leaveFilesWithoutTheirEntry(land.prepared);
		LandmassStore store = this.open();
		LazyFluvialOverlay overlay = this.session(world, store);
		assertTrue(owns(overlay, land));
		assertEquals(List.of(BALANCED, DRAFT), land.budgets, "the quality of now first, then the others from the lowest");
		LandmassEntry entry = store.lookup(land.id).entry();
		assertEquals(DRAFT, entry.nodeBudget(), "the entry records the budget of the computation that gave the files");
		assertEquals(land.prepared.storedFormHash(), entry.storedForm().storedFormHash());
		assertSame(FluvialQuality.DRAFT, status(overlay, land).quality());
	}

	@Test
	void filesNoComputationGivesAgainLeaveTheirLandmassToRtfsRiversAndNothingElse() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land land = world.add(1), other = world.add(0);
		PreparedLandmass different = StoreLandmasses.at(SolvedLandmasses.solved(2), 1);
		for (FluvialQuality quality : FluvialQuality.values()) {
			land.atBudget.put(quality.nodeBudget(), different);
		}
		this.leaveFilesWithoutTheirEntry(land.prepared);
		LandmassStore store = this.open();
		LazyFluvialOverlay overlay = this.session(world, store);
		TreeSet<String> before = this.files();
		assertFalse(owns(overlay, land), "the world failed, or the landmass was answered from other files");
		assertEquals(FluvialQuality.values().length, land.computes.get(), "every quality's budget is tried once");
		ExplorationStatus.Entry status = status(overlay, land);
		assertSame(ExplorationStatus.State.DAMAGED, status.state());
		assertEquals("STORE_CONFLICT", status.refusalKind());
		assertEquals(before, this.files(), "something was written beside the files that were left");
		assertEquals(LandmassStore.State.ORPHANED, store.lookup(land.id).state());
		// The answer holds for the session, and no other landmass is affected.
		assertFalse(owns(overlay, land));
		assertEquals(FluvialQuality.values().length, land.computes.get());
		assertTrue(owns(overlay, other));
		assertEquals(LandmassStore.State.COMMITTED, store.lookup(other.id).state());
	}

	@Test
	void aDamagedLandmassKeepsRtfsRiversAndTheWorldGoesOn() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1);
		LandmassStore store = this.open();
		LazyFluvialOverlay overlay = this.session(world, store);
		assertTrue(owns(overlay, first));
		assertTrue(owns(overlay, second));
		LandmassEntry secondEntry = store.lookup(second.id).entry();
		overlay.close();

		// One flipped byte in the second landmass's entry.
		Path entryFile = LandmassStore.directory(this.world()).resolve(LandmassEntry.fileName(second.id));
		byte[] damaged = Files.readAllBytes(entryFile);
		damaged[damaged.length / 2] ^= 0x10;
		Files.write(entryFile, damaged);
		SolvedLandmasses again = new SolvedLandmasses();
		Land firstAgain = again.add(0), secondAgain = again.add(1);
		LandmassStore reopened = this.open();
		StoredLandmassKeeper keeper = new StoredLandmassKeeper(reopened, 8);
		LazyFluvialOverlay next = this.session(again, Exploration.stored(reopened, FluvialQuality.BALANCED, 8).withKeeper(keeper));
		assertFalse(owns(next, secondAgain), "the world failed, or a damaged landmass was used");
		assertTrue(owns(next, firstAgain), "damage to one landmass cost another");
		assertEquals(0, again.computes(), "a landmass whose files are there was computed over them");
		ExplorationStatus.Entry status = status(next, secondAgain);
		assertSame(ExplorationStatus.State.DAMAGED, status.state());
		assertEquals("STORE_CORRUPT", status.refusalKind());
		assertEquals(1L, keeper.damaged());
		assertArrayEquals(damaged, Files.readAllBytes(entryFile), "the damaged entry was written over");
		assertFalse(next.suppressesLegacyRivers(LazyFluvialOverlayTest.cell(40.0), secondAgain.landX, secondAgain.landZ), "RTF's rivers are off at a landmass that keeps them");
		next.close();

		// A sound entry over a damaged raster: found when the landmass is opened, with the same outcome.
		Files.write(entryFile, secondEntry.serialize());
		Path raster = LandmassStore.directory(this.world()).resolve(secondEntry.storedForm().raster().fileName());
		byte[] bytes = Files.readAllBytes(raster);
		bytes[secondEntry.storedForm().rasterLeadBytes() / 2] ^= 0x10;
		Files.write(raster, bytes);
		SolvedLandmasses third = new SolvedLandmasses();
		Land firstThird = third.add(0), secondThird = third.add(1);
		LazyFluvialOverlay last = this.session(third, this.open());
		assertFalse(owns(last, secondThird));
		assertSame(ExplorationStatus.State.DAMAGED, status(last, secondThird).state());
		assertEquals("STORE_CORRUPT", status(last, secondThird).refusalKind());
		assertTrue(owns(last, firstThird));
		assertEquals(0, third.computes());
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void canonicalFineOnlyCorruptionIsRecomputedAndRecalledWithTheSameIdentity(boolean corruptEntry) throws Exception {
		FineFixture fine = new FineFixture(new Land(0), null, 192);
		LandmassStore store = this.open();
		assertSame(LandmassStore.State.ABSENT, store.lookup(fine.id()).state());
		var first = this.fineSession(fine, new StoredLandmassKeeper(store, 4));
		assertTrue(owns(first, fine.land));
		assertEquals(1, fine.computes.get());
		LandmassEntry entry = assertFineIdentity(fine, store);
		TreeSet<String> originalFiles = this.files();
		first.close();

		Path damagedFile = store.directory().resolve(corruptEntry ? entry.fileName() : entry.storedForm().raster().fileName());
		byte[] original = Files.readAllBytes(damagedFile);
		byte[] broken = original.clone();
		broken[corruptEntry ? broken.length - 1 : entry.storedForm().rasterLeadBytes() / 2] ^= 0x10;
		Files.write(damagedFile, broken);

		LandmassStore reopened = this.open();
		assertSame(corruptEntry ? LandmassStore.State.DAMAGED : LandmassStore.State.COMMITTED, reopened.lookup(fine.id()).state());
		StoredLandmassKeeper keeper = new StoredLandmassKeeper(reopened, 4);
		var repair = this.fineSession(fine, keeper);
		assertTrue(owns(repair, fine.land));
		assertEquals(2, fine.computes.get(), "one fresh computation repairs the corrupt explored landmass");
		assertEquals(1L, keeper.committed());
		assertEquals(0L, keeper.damaged());
		assertEquals(entry.hash(), assertFineIdentity(fine, reopened).hash());
		assertEquals(originalFiles, this.files());
		assertArrayEquals(original, Files.readAllBytes(damagedFile));
		repair.close();

		var last = this.fineSession(fine, new StoredLandmassKeeper(this.open(), 4));
		assertTrue(owns(last, fine.land));
		assertEquals(2, fine.computes.get(), "the repaired landmass is recalled without computing again");
		var status = last.status().landmasses().getFirst();
		assertTrue(status.recalled());
		assertEquals(16, status.identitySpacing());
		assertEquals(fine.plan.startBlockX(), status.startBlockX());
	}

	@Test
	void aCanonicalFineOnlyOrphanAddsItsDescriptorWithoutRewritingTheArtifacts() throws Exception {
		FineFixture fine = new FineFixture(new Land(0), null, 192);
		var source = fine.land.prepared;
		this.leaveFilesWithoutTheirEntry(new PreparedLandmass(new PreparedLandmass.Details(fine.id(), BALANCED, true,
			source.details().riverContinents(), CoarseLand.of(16, fine.plan.coarseLand().nodes()), fine.plan.identity()),
			source.stored(), source.storedFormHash(), source.inputContentHash()));
		LandmassStore store = this.open();
		assertSame(LandmassStore.State.ORPHANED, store.lookup(fine.id()).state());
		TreeSet<String> before = this.files();
		StoredLandmassKeeper keeper = new StoredLandmassKeeper(store, 4);
		assertTrue(owns(this.fineSession(fine, keeper), fine.land));
		assertEquals(1, fine.computes.get());
		assertEquals(1L, keeper.completed());
		assertFineIdentity(fine, store);
		TreeSet<String> after = this.files();
		after.removeAll(before);
		assertEquals(new TreeSet<>(List.of(LandmassEntry.fileName(fine.id()))), after);
	}

	@Test
	void aFineOnlyRefusalKeepsItsIdentityAndIsNeverComputed() throws Exception {
		var refusal = new LandmassSource.Refused("TOO_LARGE", "a canonical fixture that does not fit");
		FineFixture fine = new FineFixture(new Land(0), refusal, 192);
		LandmassStore store = this.open();
		var first = this.fineSession(fine, new StoredLandmassKeeper(store, 4));
		assertFalse(owns(first, fine.land));
		assertFalse(assertFineIdentity(fine, store).ready());
		first.close();
		var next = this.fineSession(fine, new StoredLandmassKeeper(this.open(), 4));
		assertFalse(owns(next, fine.land));
		assertEquals(0, fine.computes.get());
		assertTrue(next.status().landmasses().getFirst().recalled());
		assertEquals(refusal.kind(), next.status().landmasses().getFirst().refusalKind());
	}

	@Test
	void incompatibleCanonicalMetadataAndNewerEntriesStayProtected() throws Exception {
		FineFixture fine = new FineFixture(new Land(0), new LandmassSource.Refused("TOO_LARGE", "same id but protected entry"), 192);
		LandmassStore store = this.open();
		var first = this.fineSession(fine, new StoredLandmassKeeper(store, 4));
		assertFalse(owns(first, fine.land));
		LandmassEntry entry = assertFineIdentity(fine, store);
		first.close();
		Path file = store.directory().resolve(entry.fileName());
		byte[] original = Files.readAllBytes(file);
		FineFixture different = new FineFixture(fine.land, fine.plan.refusal(), 208);
		assertEquals(fine.id(), different.id());
		var conflict = new StoredLandmassKeeper(this.open(), 4).recall(different.plan);
		assertTrue(conflict.damaged());
		assertEquals("STORE_CONFLICT", conflict.refusal().kind());
		assertArrayEquals(original, Files.readAllBytes(file));

		byte[] newer = original.clone();
		ByteBuffer.wrap(newer).putInt(Integer.BYTES, LandmassEntry.VERSION + 1);
		int body = newer.length - ArtifactFingerprint.BYTE_LENGTH;
		System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(newer, body)).bytes(), 0, newer, body, ArtifactFingerprint.BYTE_LENGTH);
		Files.write(file, newer);
		var protectedResult = new StoredLandmassKeeper(this.open(), 4).recall(fine.plan);
		assertTrue(protectedResult.damaged());
		assertEquals("STORE_UNSUPPORTED_VERSION", protectedResult.refusal().kind());
		assertArrayEquals(newer, Files.readAllBytes(file));
		assertEquals(0, fine.computes.get());
	}

	private static LandmassEntry assertFineIdentity(FineFixture fine, LandmassStore store) throws Exception {
		var found = store.lookup(fine.id());
		assertSame(LandmassStore.State.COMMITTED, found.state());
		LandmassEntry entry = found.entry();
		assertNotNull(entry.descriptor());
		assertEquals(16, entry.coarseLand().spacing());
		assertArrayEquals(fine.plan.coarseLand().nodes(), entry.coarseLand().packed());
		var codec = new DomainArtifactSerializer();
		assertArrayEquals(codec.serialize(fine.plan.identity()), codec.serialize(entry.descriptor()));
		assertTrue(store.explored().stream().anyMatch(listed -> fine.id().equals(listed.domainId()) && listed.entry().descriptor() != null));
		return entry;
	}

	private LazyFluvialOverlay fineSession(FineFixture source, StoredLandmassKeeper keeper) {
		var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> {
			throw new AssertionError("fine-only discovery must not use the legacy bitmap");
		}), source, LocalSeaRules.PROVISIONAL, StoreLandmasses.UNITS,
			Exploration.stored(keeper.store(), FluvialQuality.BALANCED, 4).withKeeper(keeper).withWorkers(1, 1, 1));
		this.overlays.add(overlay);
		return overlay;
	}

	private static final class FineFixture implements LandmassSource {
		final Land land;
		final Plan plan;
		final AtomicInteger computes = new AtomicInteger();

		FineFixture(Land land, Refused refusal, int guard) {
			this.land = land;
			int spacing = LandmassKind.FINE_ONLY.spacing(), version = LandmassKind.FINE_ONLY.identityVersion();
			int x = Math.floorDiv(land.landX, spacing), z = Math.floorDiv(land.landZ, spacing);
			long start = CoarseMask.pack(x, z), end = CoarseMask.pack(x + 1, z);
			long[] nodes = {start, end}, coast = {start}, outlets = {end};
			int bx = x * spacing, bz = z * spacing;
			var landBounds = new HydrologyBounds(bx, bz, bx + spacing, bz);
			var sampling = landBounds.expand(guard);
			long seed = StoreLandmasses.SEED;
			var fingerprint = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("keeper identity fixture").value());
			var id = HydrologyDomainId.create(seed, fingerprint, bx, bz, version);
			long hash = HydrologyDomainIntegrity.hash(seed, fingerprint.value(), version, bx, bz, landBounds, sampling, spacing, 16, 2, nodes, coast, outlets);
			var identity = new HydrologyDomainDescriptor(id, seed, fingerprint, version, bx, bz, landBounds, sampling, spacing, 16, 2, nodes, coast, outlets, hash);
			this.plan = new Plan(id.value(), start, CoarseMask.of(spacing, nodes), refusal, identity);
		}

		String id() { return this.plan.id(); }
		@Override public List<Plan> locate(int x, int z) { throw new AssertionError("not a legacy source"); }
		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public CellDiscovery discoverCell(int x, int z, int reach) { return new CellDiscovery(List.of(this.plan), null); }

		@Override
		public Outcome compute(Plan requested, Work work) {
			assertEquals(this.id(), requested.id());
			this.computes.incrementAndGet();
			var result = this.land.prepared;
			return new Computed(result.stored(), result.storedFormHash(), result.inputContentHash(), true, result.details().riverContinents(), Timing.NONE);
		}
	}

	@Test
	void whatTheStoreHasNeverWaitsBehindAComputation() throws Exception {
		SolvedLandmasses world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1);
		LandmassStore store = this.open();
		LazyFluvialOverlay overlay = this.session(world, store);
		assertTrue(owns(overlay, first));
		overlay.close();

		// The next session: a computation holds the one slot while a chunk needs the landmass the store already has.
		SolvedLandmasses again = new SolvedLandmasses();
		again.gate = new CountDownLatch(1);
		again.begun = new CountDownLatch(1);
		Land firstAgain = again.add(0), secondAgain = again.add(1);
		LazyFluvialOverlay next = this.session(again, this.open());
		AtomicReference<Object> answer = new AtomicReference<>();
		Thread asking = new Thread(() -> answer.set(owns(next, secondAgain)));
		this.threads.add(asking);
		asking.start();
		assertTrue(TestDeadlines.await(again.begun, 30, TimeUnit.SECONDS));
		assertTrue(owns(next, firstAgain), "a stored landmass waited for the computation of another");
		assertNull(answer.get());
		assertEquals(0, firstAgain.computes.get());
		again.gate.countDown();
		await(() -> answer.get() != null, "the computed landmass is there");
		assertEquals(Boolean.TRUE, answer.get());
	}
}
