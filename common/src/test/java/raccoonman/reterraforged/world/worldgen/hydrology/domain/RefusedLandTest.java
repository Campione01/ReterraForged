package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.IncompleteReason;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand.Grid;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand.Patch;

class RefusedLandTest {
	@Test
	void patchBoundsMatchFloodRehashPeaksAndImportedClones() {
		for (int count : new int[] {1, 24, 25, 48, 49, 80}) {
			var limits = new Limits(count, 4096, 3);
			long[] nodes = new long[count];
			for (int i = 0; i < count; i++) nodes[i] = HydrologyDomainDescriptor.pack(16 * i, 0);
			var grants = new ArrayList<Long>();
			var patch = Patch.of(Grid.RAW, limits, null, nodes, grants::add);
			assertEquals(count, patch.bucketCount());
			long reached = 32L + ((8L * count + 15L) & ~15L);
			long peak = reached + grants.stream().mapToLong(Long::longValue).max().orElseThrow();
			assertEquals(peak, RefusedLand.actualPatchWorkspaceBytes(nodes.length, patch.bucketCount()));
			assertEquals(peak, RefusedLand.aprioriPatchWorkspaceBytes(Grid.RAW, limits));
			assertEquals(patch.bytes(), RefusedLand.aprioriPatchBytes(Grid.RAW, limits));
			assertEquals(patch.bytes(), RefusedLand.actualPatchBytes(patch));
			assertEquals(256 + 608 + 3 * 64, RefusedLand.aprioriPatchBytes(Grid.FINE, limits));
		}

		// A one-step span can straddle a bucket boundary on both axes, even with negative coordinates.
		var limits = new Limits(400, 256, 6);
		long[] corners = {-1L, HydrologyDomainDescriptor.pack(-1, 0), HydrologyDomainDescriptor.pack(0, -1), 0};
		var original = Patch.of(Grid.COARSE, limits, null, corners);
		assertEquals(4, original.bucketCount());
		assertEquals(original.bytes(), RefusedLand.aprioriPatchBytes(Grid.COARSE, limits));
		long[] keys = original.bucketKeys();
		long[][] masks = new long[keys.length][];
		for (int i = 0; i < keys.length; i++) masks[i] = original.bucketMask(keys[i]);
		var copy = Patch.ofBuckets(Grid.COARSE, limits, null, keys, masks);
		assertTrue(copy.bytes() < original.bytes());
		assertEquals(copy.bytes(), RefusedLand.actualPatchBytes(copy));
		assertEquals(copy.bytes() + 2 * 64 + 4 * 64, RefusedLand.actualPatchImportBytes(keys.length));
		assertTrue(RefusedLand.actualPatchImportBytes(keys.length) <= RefusedLand.aprioriPatchImportBytes(5));
		assertThrows(IllegalArgumentException.class, () -> RefusedLand.actualPatchWorkspaceBytes(1, 2));
		assertThrows(IllegalArgumentException.class, () -> RefusedLand.actualPatchImportBytes(0));
		assertThrows(IllegalArgumentException.class, () -> RefusedLand.actualPatchImportBytes(Integer.MAX_VALUE));
	}

	@Test
	void importedDuplicatesKeepTheirOwnMasksAndTheEarliestReason() {
		var limits = Limits.PRODUCTION;
		var original = Patch.of(Grid.FINE, limits, IncompleteReason.EXTENT, new long[] {-1, 0});
		long[] keys = original.bucketKeys();
		long[][] masks = {original.bucketMask(keys[0]), original.bucketMask(keys[1])};
		var duplicate = Patch.ofBuckets(Grid.FINE, limits, IncompleteReason.CLASSIFIED_NODES, keys, masks);
		var land = new RefusedLand();
		assertTrue(land.add(original));
		assertFalse(land.add(duplicate));
		assertSame(original, land.find(Grid.FINE, limits, -1, -1));
		assertArrayEquals(original.nodes(), duplicate.nodes());
		for (long key : keys) assertArrayEquals(original.bucketMask(key), duplicate.bucketMask(key));
		assertEquals(64, RefusedLand.aprioriCrossIslandImportBytes(0, 0));
		long before = RefusedLand.actualCrossIslandImportBytes(2, 20, 0, 1000, 2, 2);
		long both = RefusedLand.actualCrossIslandImportBytes(2, 20, 2 * duplicate.bytes(), 1000, 2, 2);
		assertEquals(2 * duplicate.bytes(), both - before);
		int cap = (64 << 20) / 40;
		long damaged = RefusedLand.actualCrossIslandImportBytes(2, 20, duplicate.bytes(), 1000, cap, 2);
		assertTrue(damaged > RefusedLand.actualPatchImportBytes(cap));
		assertTrue(damaged <= RefusedLand.aprioriCrossIslandImportBytes(2, 20));
		assertThrows(IllegalArgumentException.class, () -> RefusedLand.actualCrossIslandImportBytes(2, 0, 0, 1000, cap + 1, 0));
	}

	@Test
	void patchTransferCountsOneOwnerAndBothGrowingDirectories() {
		var limits = new Limits(1, 256, 1);
		var land = new RefusedLand();
		long sum = 0;
		assertEquals(land.bytes(), RefusedLand.actualRefusedLandBytes(0, sum));
		for (int i = 0; i < 16; i++) {
			var patch = Patch.of(Grid.RAW, limits, null, new long[] {HydrologyDomainDescriptor.pack(i, 0)});
			long transfer = RefusedLand.actualPatchTransferBytes(i, patch);
			var grants = new ArrayList<Long>();
			assertTrue(land.add(patch, grants::add));
			assertEquals(grants.stream().mapToLong(Long::longValue).max().orElseThrow(), transfer);
			assertTrue(transfer <= RefusedLand.aprioriPatchTransferBytes(i + 1, Grid.RAW, limits));
			sum += RefusedLand.actualPatchBytes(patch);
			assertFalse(land.add(patch));
			assertEquals(land.bytes(), RefusedLand.actualRefusedLandBytes(i + 1, sum));
			assertEquals(land.bytes(), RefusedLand.aprioriRefusedLandBytes(i + 1, RefusedLand.aprioriPatchBytes(Grid.RAW, limits)));
		}
		assertThrows(IllegalArgumentException.class, () -> RefusedLand.actualRefusedLandBytes(0, 928));
		assertThrows(ArithmeticException.class, () -> RefusedLand.aprioriRefusedLandBytes(2, Long.MAX_VALUE));
	}

	@Test
	void identicalPatchesChargeTheirActualDirectoriesAndPreserveFirstMatch() {
		var limits = Limits.PRODUCTION;
		long negative = HydrologyDomainDescriptor.pack(-1, -1), corner = HydrologyDomainDescriptor.pack(15, 15);
		var original = Patch.of(Grid.FINE, limits, IncompleteReason.EXTENT, new long[] {corner, 0, negative, corner});
		long[] keys = original.bucketKeys();
		assertArrayEquals(new long[] {-1, 0}, keys);
		long[][] masks = {original.bucketMask(keys[0]), original.bucketMask(keys[1])};
		var grants = new ArrayList<Long>();
		var restored = Patch.ofBuckets(Grid.FINE, limits, IncompleteReason.EXTENT, keys, masks, grants::add);
		masks[1][0] = 0;
		assertArrayEquals(new long[] {negative, 0, corner}, original.nodes());
		assertArrayEquals(original.nodes(), restored.nodes());
		assertArrayEquals(original.bucketKeys(), restored.bucketKeys());
		for (long key : keys) assertArrayEquals(original.bucketMask(key), restored.bucketMask(key));
		// The default table has 33 slots. A two-key import has five, including the zero-key slot.
		assertEquals(256 + 2 * 304 + 2 * 64, original.bytes());
		assertEquals(256 + 2 * 80 + 2 * 64, restored.bytes());
		assertEquals(List.of(restored.bytes(), 0L), grants);
		assertEquals(original.retainedBytes(), restored.retainedBytes());

		var land = new RefusedLand();
		assertEquals(64, land.bytes());
		assertTrue(land.add(original));
		assertFalse(land.add(restored));
		assertEquals(64 + 112 + original.bytes(), land.bytes());
		assertEquals(64 + 16 + 256 + 2 * 160, land.retainedBytes());
		var snapshot = land.patches();
		var overlap = Patch.of(Grid.FINE, limits, IncompleteReason.CLASSIFIED_NODES, new long[] {0, HydrologyDomainDescriptor.pack(16, 0)});
		assertTrue(land.add(overlap));
		assertEquals(List.of(original), snapshot);
		assertEquals(List.of(original, overlap), land.patches());
		assertSame(original, land.find(Grid.FINE, limits, -1, -1));
		assertSame(original, land.find(Grid.FINE, limits, 0, 0));
		assertSame(overlap, land.find(Grid.FINE, limits, 256, 0));
		assertNull(land.find(Grid.RAW, limits, 0, 0));
	}

	@Test
	void growthGrantsOldAndNewDirectoriesWithoutDuplicatingMasks() {
		var limits = Limits.PRODUCTION;
		var grants = new ArrayList<Long>();
		long[] nodes = new long[25];
		for (int i = 0; i < nodes.length; i++) nodes[i] = HydrologyDomainDescriptor.pack(i * 16, 0);
		var patch = Patch.of(Grid.COARSE, limits, null, nodes, grants::add);
		assertArrayEquals(nodes, patch.nodes());
		assertEquals(256 + 2 * 560 + 25 * 64, patch.bytes());
		assertEquals(List.of(2464L, 3584L, 2976L, 0L), grants.subList(grants.size() - 4, grants.size()));

		var land = new RefusedLand();
		for (int i = 0; i < 10; i++) assertTrue(land.add(Patch.of(Grid.RAW, limits, null, new long[] {nodes[i]})));
		assertEquals(64 + 112 + 10 * 928, land.bytes());
		grants.clear();
		assertThrows(CancellationException.class, () -> land.add(patch, bytes -> {
			grants.add(bytes);
			if (bytes == 272L) throw new CancellationException();
		}));
		assertEquals(List.of(240L, 272L, 0L), grants);
		assertEquals(10, land.patches().size());
		assertEquals(64 + 112 + 10 * 928, land.bytes());
		assertTrue(land.add(patch));
		assertEquals(64 + 160 + 10 * 928 + patch.bytes(), land.bytes());
	}
}
