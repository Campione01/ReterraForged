package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Follow-up 6: the store's entry reads where it holds no lock (opening: the seeded entries; listing: explored() and inventory())
 * take the shared admission collection once when free heap is short, and a lasting shortage is a typed session refusal: the
 * world's NOT_ENOUGH_MEMORY, a listing's NotEnoughMemoryException. Nothing is damaged and nothing is written.
 */
class StoreOpenAdmissionTest {
	private static final long SHORT = 1, AMPLE = 1L << 30;
	@TempDir
	static Path temp;
	static Path root;
	static PreparedLandmass seeded;

	@BeforeAll
	static void build() throws Exception {
		seeded = StoreLandmasses.solve(0, 0);
		root = temp.resolve("store");
		FluvialRepository.Identity identity = StoreLandmasses.identity();
		LandmassStore.Creation creation = LandmassStore.create(root, identity, StoreLandmasses.NODE_BUDGET);
		StoredForm form = seeded.stored();
		StoredFormFiles.Written written = StoredFormFiles.write(creation.artifacts(), identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(),
			seeded.details().domainId(), identity.unitsPerNormalized(), seeded.inputContentHash(), form);
		int[] box = RealisticFluvialOverlay.ownedBox(form);
		creation.seed(new WorldFluvialManifest.IslandEntryV3(0, seeded.details().domainId(), written.raster().fingerprint(), written.vectors().fingerprint(),
			written.storedFormHash(), (int) form.header.originX, (int) form.header.originZ, form.header.width, form.header.height, (int) form.header.spacing,
			box[0], box[1], box[2], box[3], true, new long[] { 5L }), 12 << 20, null);
		creation.finish();
		open(new AtomicLong(AMPLE), new AdmissionCollector(System::nanoTime, () -> {})).commit(StoreLandmasses.at(seeded, 2));
	}

	@AfterAll
	static void release() {
		seeded = null;
	}

	private static LandmassStore open(AtomicLong heap, AdmissionCollector collector) throws FluvialOverlayUnavailableException {
		return LandmassStore.open(root, StoreLandmasses.identity(), message -> {}, new LandmassStore.EntryAdmission(heap::get, collector));
	}

	@Test
	void aShortHeapAtOpenTakesTheSharedCollectionOnce() throws Exception {
		AtomicLong heap = new AtomicLong(SHORT);
		var collector = new AdmissionCollector(System::nanoTime, () -> heap.set(AMPLE));
		assertEquals(1, open(heap, collector).seeded().size());
		assertEquals(1, collector.collections());
	}

	@Test
	void aLastingShortageAtOpenIsNotEnoughMemoryAndNotDamage() throws Exception {
		Map<String, String> before = LandmassStoreCorruptionTest.tree(root);
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> open(new AtomicLong(SHORT), collector));
		assertEquals(Reason.NOT_ENOUGH_MEMORY, failure.reason(), failure.getMessage());
		assertTrue(failure.getMessage().contains("nothing is damaged"), failure.getMessage());
		assertEquals(1, collector.collections());
		assertEquals(before, LandmassStoreCorruptionTest.tree(root));
		assertEquals(1, open(new AtomicLong(AMPLE), collector).seeded().size(), "the same world opens with heap to spare");
	}

	@Test
	void aLookupRefusedForHeapIsReadAgainAfterTheSharedCollection() throws Exception {
		AtomicLong heap = new AtomicLong(AMPLE);
		var collector = new AdmissionCollector(System::nanoTime, () -> heap.set(AMPLE));
		LandmassStore store = open(heap, collector);
		heap.set(SHORT);
		assertEquals(LandmassStore.State.COMMITTED, store.lookup(StoreLandmasses.domainId(2)).state());
		assertEquals(1, collector.collections());
	}

	@Test
	void aShortHeapWhileListingTakesTheCollectionOnceAndALastingOneIsTyped() throws Exception {
		AtomicLong heap = new AtomicLong(AMPLE);
		var collector = new AdmissionCollector(System::nanoTime, () -> heap.set(AMPLE));
		LandmassStore store = open(heap, collector);
		heap.set(SHORT);
		assertEquals(2, store.inventory().entries().size());
		assertEquals(1, collector.collections());

		AtomicLong lasting = new AtomicLong(AMPLE);
		var none = new AdmissionCollector(System::nanoTime, () -> {});
		LandmassStore listing = open(lasting, none);
		lasting.set(SHORT);
		assertThrows(LandmassStore.NotEnoughMemoryException.class, listing::inventory);
		assertThrows(LandmassStore.NotEnoughMemoryException.class, listing::explored);
		lasting.set(AMPLE);
		assertEquals(1, listing.explored().size(), "nothing was remembered as damage");
	}
}
