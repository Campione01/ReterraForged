package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NetworkWorkspace;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

class NetworkWorkspaceTest {
	@Test
	void bothProductsOverlapInTheWindowThatReplacesTheProposal() {
		int n = 3297 * 2913;
		var next = NetworkWorkspace.bound(3297, 2913, 40, 10000, HeapRegions.NONE);
		long tiles = 26 * 23;
		long raster = tiles * 15 * 133 * 133;
		assertTrue(next.packing() >= 2 * raster + 14L * n);
		assertEquals(next.packing(), next.peak());
		// Three temporary masks and two results overlap the start mask that supplied the drawn count.
		long masks = 3 + 2 + (RiverPieces.STARTS.on() ? 1 : 0);
		long payload = Long.BYTES * Math.ceilDiv((long) n, Long.SIZE);
		assertEquals(masks * arrayBytes(payload), next.selection());
		var regions = new HeapRegions(1L << 20);
		assertEquals(masks * regions.array(payload), NetworkWorkspace.bound(3297, 2913, 40, 10000, regions).selection());
		assertEquals(arrayBytes(4L * n) + arrayBytes(n), next.heritage());
		long coarse = 365L * n, resident = 1372194340;
		var window = FullModeWorkspace.Coarse.of(coarse, resident, next.peak(), true);
		assertEquals(coarse, window.capacity());
		assertEquals(coarse - resident - next.peak(), window.deferred(), "only the window is still to be allocated");
		var dense = NetworkWorkspace.bound(3297, 2913, 40, n, HeapRegions.NONE);
		assertTrue(dense.extraction() > dense.packing());
		var full = FullModeWorkspace.Coarse.of(coarse, resident, dense.peak(), true);
		assertEquals(Math.max(coarse, resident + dense.peak()), full.capacity());
		assertEquals(full.capacity() - resident - dense.peak(), full.deferred());
	}

	@Test
	void readerPaysForHeritageAndCannotTransferThePrivateWindowToPublication() {
		long mib = 1L << 20;
		var free = new AtomicLong(200 * mib);
		var heap = new HeapReservations(AdmissionCollector.shared(), System::nanoTime, 200 * mib, free::get);
		try (var lease = heap.open()) {
			var baseline = heap.snapshot();
			lease.admitSolve(100 * mib, 100 * mib, 10 * mib, 0, 160 * mib, baseline,
				40 * mib, 20 * mib, true, 0);
			free.set(71 * mib);
			assertTrue(heap.underPressureFor(Thread.currentThread()));
			lease.finishNetwork(20 * mib);
			assertFalse(heap.underPressureFor(Thread.currentThread()));
			assertTrue(heap.underPressure());
			assertEquals(10 * mib, heap.settled());
			lease.parts(mib, 0, 0, 0, 160 * mib, baseline);
			assertEquals(101 * mib, heap.reserved());
			assertThrows(HeapReservations.Shortage.class, () -> lease.parts(mib + 1, 0, 0, 0, 160 * mib, baseline));
			assertThrows(HeapReservations.Shortage.class, () -> lease.handoffPublication(100 * mib, 0, 0, 0, 160 * mib, baseline));
			free.set(200 * mib);
			lease.handoffPublication(100 * mib, 0, 0, 0, 160 * mib, baseline);
			free.set(71 * mib);
			assertThrows(HeapReservations.Shortage.class, () -> lease.parts(mib + 1, 0, 0, 0, 160 * mib, baseline));
		}
	}
}
