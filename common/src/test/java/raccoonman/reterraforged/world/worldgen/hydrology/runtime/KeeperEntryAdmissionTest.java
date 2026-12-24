package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.StoreHeapRefusalTest;

/**
 * Review B m7: an entry the store refuses to read for heap is read again after the shared admission collection, outside the
 * store's locks; a lasting shortage is a session refusal (LandmassUnavailableException), never damage that keeps RTF's rivers.
 */
class KeeperEntryAdmissionTest {
	private static final String ID = "ab".repeat(16);
	private static final long SHORT = 1, AMPLE = 1L << 30;

	@TempDir Path temp;

	@Test
	void aRefusedEntryReadIsReadAgainAfterTheSharedCollection() throws Exception {
		var heap = new AtomicLong(SHORT);
		var collector = new AdmissionCollector(System::nanoTime, () -> heap.set(AMPLE));
		var keeper = new StoredLandmassKeeper(store(heap), 4, collector, heap::get);
		var kept = keeper.recall(plan());
		assertNotNull(kept);
		assertEquals("TOO_LARGE", kept.refusal().kind());
		assertEquals(1, collector.collections());
	}

	@Test
	void aLastingShortageIsASessionRefusal() throws Exception {
		var heap = new AtomicLong(SHORT);
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var keeper = new StoredLandmassKeeper(store(heap), 4, collector, heap::get);
		var refused = assertThrows(LandmassUnavailableException.class, () -> keeper.recall(plan()));
		assertTrue(refused.memoryRefusal(), refused.getMessage());
		heap.set(AMPLE);
		assertEquals("TOO_LARGE", keeper.recall(plan()).refusal().kind(), "nothing was remembered as damage");
	}

	/**
	 * Follow-up 6: the repair of a corrupt canonical entry reads it again under the landmass's lock; refused there for heap, it is
	 * read again after the shared collection, outside that lock, and the landmass is cleared for its computation.
	 */
	@Test
	void aRepairReadRefusedForHeapIsReadAgainAfterTheSharedCollection() throws Exception {
		var heap = new AtomicLong(SHORT);
		var collector = new AdmissionCollector(System::nanoTime, () -> heap.set(AMPLE));
		var plan = canonicalPlan();
		var identity = new FluvialRepository.Identity(42L, ArtifactFingerprint.hashUtf8("input"), ArtifactFingerprint.hashUtf8("settings"), 192, 63.0);
		LandmassStore.create(this.temp, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		LandmassStore.open(this.temp, identity, ignored -> {}).commitRefusal(plan.id(), FluvialQuality.DRAFT.nodeBudget(), CoarseLand.of(16, plan.identity().coarseLandMask()),
			new PreparedLandmass.Refusal("TOO_LARGE", false, "fixture"), plan.identity());
		var store = LandmassStore.open(this.temp, identity, ignored -> {});
		Path entry = store.directory().resolve(LandmassEntry.fileName(plan.id()));
		byte[] bytes = Files.readAllBytes(entry);
		bytes[bytes.length / 2] ^= 0x04;
		Files.write(entry, bytes);
		var reads = new AtomicInteger();
		store.entryReadHeap(() -> reads.getAndIncrement() == 0 ? AMPLE : heap.get());
		var keeper = new StoredLandmassKeeper(store, 4, collector, heap::get);
		assertNull(keeper.recall(plan), "the corrupt landmass is cleared to be computed");
		assertEquals(1, collector.collections());
		assertFalse(Files.exists(entry));
	}

	@Test
	void verificationChargeIsHeldUntilTheKeeperReturnsAndUnwindsOnFailure() {
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		var account = new HeapReservations(collector);
		long bytes = 2L << 20;
		try (var held = LandmassPreparation.reserveReadback(account, bytes, () -> bytes, collector, () -> {})) {
			assertEquals(bytes, account.reserved());
			assertEquals(bytes, held.bytes());
		}
		assertEquals(0, account.live());
		var shortage = assertThrows(HeapReservations.Shortage.class,
			() -> LandmassPreparation.reserveReadback(account, bytes, () -> bytes - 1, collector, () -> {}));
		assertEquals(bytes, shortage.required());
		assertEquals(0, account.live());
	}

	@Test
	void unknownByteCountStillPreservesMemoryClassification() {
		for (Throwable refused : StoreHeapRefusalTest.unmeasuredRefusals()) {
			for (Throwable failure : List.of(refused, new IOException("wrapped", refused))) {
				var observed = assertThrows(LandmassUnavailableException.class,
					() -> StoredLandmassKeeper.checkMemoryFailure(failure));
				assertTrue(observed.memoryRefusal());
				assertEquals(-1L, observed.requiredHeapBytes());
				assertEquals(failure, observed.getCause());
			}
		}
		var exact = LandmassUnavailableException.memory("nested", 12345, null);
		var outer = LandmassUnavailableException.memory("no threshold", exact);
		assertEquals(12345, StoredLandmassKeeper.unavailable("wrapper", outer).requiredHeapBytes());
		assertFalse(StoredLandmassKeeper.unavailable("ordinary", new IOException("NOT_ENOUGH_MEMORY")).memoryRefusal());
	}

	@Test
	void aWrappedMemoryRefusalIsNeverTreatedAsCorruptData() throws Exception {
		var heap = new AtomicLong(SHORT);
		var store = store(heap);
		var keeper = new StoredLandmassKeeper(store, 4);
		var memory = assertThrows(LandmassStore.MemoryRefusedException.class, () -> store.lookup(ID));
		var failure = new StoredLandmassException(ID, StoredLandmassException.Reason.CORRUPT,
			StoredLandmassException.Part.VECTORS, "verification failed", new IOException(memory));
		var lookup = new LandmassStore.Lookup(LandmassStore.State.DAMAGED, null, List.of(), failure);
		heap.set(AMPLE);
		var refused = assertThrows(LandmassUnavailableException.class, () -> keeper.recall(plan(), lookup, true));
		assertTrue(refused.memoryRefusal());
		assertEquals(memory.requiredBytes(), refused.requiredHeapBytes());
		assertEquals(0, keeper.damaged());
		assertEquals("TOO_LARGE", keeper.recall(plan()).refusal().kind());
	}

	@Test
	void commitLookupRefusalIsRecoverableAndLeavesTheEntryAlone() throws Exception {
		var heap = new AtomicLong(SHORT);
		var keeper = new StoredLandmassKeeper(store(heap), 4);
		var unavailable = assertThrows(LandmassUnavailableException.class, () -> keeper.refuse(plan(),
			FluvialQuality.DRAFT.nodeBudget(), new LandmassSource.Refused("OTHER", "must not replace the committed answer")));
		assertTrue(unavailable.memoryRefusal());
		assertEquals(0, keeper.damaged());
		assertEquals(0, keeper.refused());
		heap.set(AMPLE);
		assertEquals("TOO_LARGE", keeper.recall(plan()).refusal().kind());
	}

	private static LandmassSource.Plan canonicalPlan() {
		long[] nodes = { HydrologyDomainDescriptor.pack(1, 1) };
		LandmassKind kind = LandmassKind.FINE_ONLY;
		IslandDomainFingerprint preset = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("keeper repair fixture").value());
		int x = kind.spacing(), z = kind.spacing();
		HydrologyBounds land = new HydrologyBounds(x, z, x, z), sample = land.expand(2 * kind.spacing());
		long[] empty = new long[0];
		long hash = HydrologyDomainIntegrity.hash(42L, preset.value(), kind.identityVersion(), x, z, land, sample, kind.spacing(), 16, 2, nodes, empty, empty);
		var descriptor = new HydrologyDomainDescriptor(HydrologyDomainId.create(42L, preset, x, z, kind.identityVersion()), 42L, preset, kind.identityVersion(),
			x, z, land, sample, kind.spacing(), 16, 2, nodes, empty, empty, hash);
		return new LandmassSource.Plan(descriptor.id().value(), 0L, CoarseMask.of(16, nodes), null, descriptor);
	}

	private LandmassStore store(AtomicLong heap) throws Exception {
		var identity = new FluvialRepository.Identity(42L, ArtifactFingerprint.hashUtf8("input"), ArtifactFingerprint.hashUtf8("settings"), 192, 63.0);
		LandmassStore.create(this.temp, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		var writer = LandmassStore.open(this.temp, identity, ignored -> {});
		writer.commitRefusal(ID, FluvialQuality.DRAFT.nodeBudget(), CoarseLand.of(256, new long[] {0L}), new PreparedLandmass.Refusal("TOO_LARGE", false, "fixture"));
		var store = LandmassStore.open(this.temp, identity, ignored -> {});
		store.entryReadHeap(heap::get);
		return store;
	}

	private static LandmassSource.Plan plan() {
		return new LandmassSource.Plan(ID, 0L, CoarseMask.of(256, new long[] {0L}), null);
	}
}
