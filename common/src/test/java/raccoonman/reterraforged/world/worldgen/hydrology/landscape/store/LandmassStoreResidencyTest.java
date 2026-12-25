package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LandmassStoreResidencyTest {
	private static final CoarseLand LAND = CoarseLand.of(16, new long[] { 0 });
	private static final PreparedLandmass.Refusal REFUSAL = new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "no basin reaches the sea");

	@TempDir
	Path root;

	@Test
	void aCommitAfterHistoryIsDiscoverableAfterItsSlotIsEvicted() throws Exception {
		LandmassStore store = this.open();
		long before = store.screenRevision();
		assertTrue(historicalIds(store).isEmpty());

		String id = StoreLandmasses.domainId(0);
		LandmassEntry committed = store.commitRefusal(id, StoreLandmasses.NODE_BUDGET, LAND, REFUSAL);
		for (int i = 1; i <= 64; i++) {
			String other = StoreLandmasses.domainId(i);
			LandmassEntry persisted = LandmassEntry.legacyRivers(store.world().identityKey(), other, StoreLandmasses.NODE_BUDGET, LAND,
				REFUSAL.kind(), REFUSAL.detail());
			Files.write(store.directory().resolve(persisted.fileName()), persisted.serialize());
			assertEquals(LandmassStore.State.COMMITTED, store.lookup(other).state());
		}
		var changes = store.screenChanges(before, 16);
		assertFalse(changes.rescan());
		assertEquals(before + 1, changes.revision());
		assertEquals(List.of(id), changes.ids());

		AtomicInteger reads = new AtomicInteger();
		store.entryReadHeap(() -> {
			reads.incrementAndGet();
			return Long.MAX_VALUE;
		});
		assertEquals(committed, store.screenEntry(id).entry());
		assertEquals(1, reads.get(), "the old slot was evicted");
		assertEquals(committed, store.lookup(id).entry());
		assertEquals(2, reads.get(), "the passive screen read did not warm the runtime cache");
		assertEquals(committed, store.lookup(id).entry());
		assertEquals(2, reads.get(), "the runtime lookup warmed the cache again");
	}

	@Test
	void aCursorBehindTheChangeBufferCanReopenTheHistoricalScan() throws Exception {
		LandmassStore store = this.open();
		long before = store.screenRevision();
		assertTrue(historicalIds(store).isEmpty());
		for (int i = 0; i < 257; i++) {
			store.commitRefusal(StoreLandmasses.domainId(i), StoreLandmasses.NODE_BUDGET, LAND, REFUSAL);
		}

		var expired = store.screenChanges(before, 16);
		assertTrue(expired.rescan());
		assertEquals(store.screenRevision(), expired.revision());
		assertTrue(expired.ids().isEmpty());
		var firstRetained = store.screenChanges(before + 1, 2);
		assertFalse(firstRetained.rescan());
		assertEquals(before + 3, firstRetained.revision());
		assertEquals(List.of(StoreLandmasses.domainId(1), StoreLandmasses.domainId(2)), firstRetained.ids());

		List<String> rescanned = historicalIds(store);
		assertEquals(257, rescanned.size());
		assertTrue(rescanned.contains(StoreLandmasses.domainId(0)));
		assertTrue(rescanned.contains(StoreLandmasses.domainId(256)));
		String next = StoreLandmasses.domainId(257);
		store.commitRefusal(next, StoreLandmasses.NODE_BUDGET, LAND, REFUSAL);
		assertEquals(List.of(next), store.screenChanges(expired.revision(), 16).ids());
	}

	private LandmassStore open() throws Exception {
		StoreLandmasses.createEmptyStore(this.root);
		LandmassStore store = LandmassStore.open(this.root, StoreLandmasses.identity(), ignored -> { });
		store.entryReadHeap(() -> Long.MAX_VALUE);
		return store;
	}

	private static List<String> historicalIds(LandmassStore store) throws Exception {
		List<String> ids = new ArrayList<>();
		try (var history = store.screenScan()) {
			while (history.step(entry -> ids.add(entry.id()))) {
				// A historical step can advance past a file without an entry.
			}
		}
		return ids;
	}
}
