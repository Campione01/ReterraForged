package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NetworkWorkspace;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

class NetworkWorkspaceTest {
	@Test
	void bothProductsOverlapAndTheUnclassifiedBalanceSurvives() {
		int n = 3297 * 2913;
		var budget = new ErosionSolver.ProposalBudget(1101903618L, 155629432, 60780544, 115420864,
			0, 20049312, 275464496, 84009344, 83242208, 167802336, 38416688, 740147958, 14781872, 215793152);
		long exclusive = NetworkWorkspace.exclusive(n, budget);
		assertEquals(1_394_706_332L, exclusive);
		var next = NetworkWorkspace.bound(3297, 2913, 40, 10000);
		long tiles = 26 * 23;
		long raster = tiles * 15 * 133 * 133;
		assertTrue(next.packing() >= 2 * raster + 14L * n);
		assertEquals(next.packing(), next.peak());
		assertEquals(5 * arrayBytes(8L * Math.ceilDiv(n, 64)), next.selection());
		assertEquals(arrayBytes(4L * n) + arrayBytes(n), next.heritage());
		long coarse = 365L * n, resident = 1372194340;
		long proposal = 69L * n + budget.total();
		long retired = LandmassPreparation.HeapAllowance.networkDeferral(coarse, resident, proposal, exclusive, next.peak());
		assertEquals(coarse - resident - exclusive + next.peak(), coarse - resident - retired);
		assertTrue(2436806041L - (2525374301L - retired) >= (256L << 20));
		var dense = NetworkWorkspace.bound(3297, 2913, 40, n);
		assertTrue(dense.extraction() > dense.packing());
		assertEquals(0, LandmassPreparation.HeapAllowance.networkDeferral(coarse, resident, proposal, exclusive, dense.peak()));
		assertEquals(0, LandmassPreparation.HeapAllowance.networkDeferral(coarse, resident, coarse + 1, exclusive, next.peak()));
		assertEquals(0, LandmassPreparation.HeapAllowance.networkDeferral(coarse, resident, resident + exclusive - 1, exclusive, next.peak()));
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
