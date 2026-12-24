package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandPeak.Phase.*;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.OutputBytes;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class IslandPeakTest {
	@Test
	void frozenHandoffChargesRasterSupportJoinsAndTheVectorCache() {
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, 16, 16, 63, new ReadParameters());
		int n = StoredForm.EDGE * StoredForm.EDGE;
		var joins = new RasterContainer.JoinedColumns(new long[]{1, 2}, new double[]{1.5, -0.0});
		var page = new RasterContainer.Tile(new short[n], new byte[n], null, null, null, null, null, null, null, joins);
		int[] empty = {};
		float[] f = {};
		var v = ChannelVectors.of(new int[]{0}, f, f, f, f, f, empty, empty, new byte[0], f, empty,
			0, 0, 1, 1, new int[2], empty);
		var form = new StoredForm(header, new StoredForm.Tile[]{StoredFormFiles.toStoredTile(0, 0, page)}, v);
		long raster = RasterContainer.actualRasterColumnsBytes(form);
		long vector = ChannelVectors.actualVectorBytes(v);
		assertTrue(raster > form.rasterBytes() + joins.bytes());
		assertTrue(vector > v.bytes());
		assertEquals(raster + vector, RemainingWorkspace.frozen(form, true));
		long readers = FluvialReader.publicationReaderBytes(form);
		assertTrue(readers > 0);
		assertEquals(readers + FluvialReader.publicationPointBytes(form), RemainingWorkspace.readWorkspace(form));
	}

	@Test
	void committedProductLeavesTheGraphOnlyOnceAndPaysForVerificationBeforeReady() {
		long mib = 1L << 20;
		var account = new HeapReservations(AdmissionCollector.shared());
		var baseline = account.snapshot();
		try (var lease = account.open()) {
			lease.admitSolve(80 * mib, 80 * mib, 8 * mib, 0, 128 * mib, baseline);
			lease.parts(10 * mib, 0, 0, 0, 128 * mib, baseline);
			lease.parts(10 * mib, 10 * mib, 0, 0, 128 * mib, baseline);
			var peak = new IslandPeak();
			peak.phase(SERIALIZE, 40 * mib, 20 * mib);
			peak.phase(VERIFY, 40 * mib, 24 * mib);
			peak.phase(PUBLISH, 12 * mib);
			peak.remaining(SERIALIZE, false, true);
			lease.producer(40 * mib, 8 * mib, 10 * mib);
			assertEquals(40 * mib, account.reserved());
			assertTrue(peak.bind(lease, new HeapReservations.Handoff(40 * mib, 32 * mib, 8 * mib),
				64 * mib, baseline, false));
			lease.parts(24 * mib, 0, 0, 0, 0, baseline);
			assertEquals(64 * mib, account.reserved());
			lease.parts(0, 0, 0, 0, 0, baseline);
			lease.completedIsland(4 * mib, false);
			assertEquals(64 * mib, account.reserved());
			lease.parts(8 * mib, 0, 0, 0, 0, baseline);
			assertEquals(64 * mib, account.reserved());
		}
		assertEquals(0, account.reserved());
	}

	@Test
	void plannerCountsBothBitmapsSearchAndBuilderInTheActualRillBank() {
		for (int[] item : new int[][]{{3297, 2913, 12}, {2785, 2857, 16}}) {
			var lattice = new PreparationLattice(0, 0, item[2], item[0], item[1], true);
			long bytes = RemainingWorkspace.rillUpper(lattice);
			long fixed = (64L << 20) + 8L * lattice.nodes();
			assertTrue(bytes > 8L * lattice.nodes());
			assertTrue(bytes <= fixed, () -> "planner " + bytes + " fixed " + fixed);
		}
	}

	@Test
	void onlyACompleteRemainingProofCanBindAndNeverDowngrades() {
		var proof = new IslandPeak();
		var src = new OutputBytes(1, 120, 80, 20, 50, true, true);
		proof.remaining(EXACT, false, true);
		proof.phase(Q4_FINAL, 75, 200);
		proof.phase(RILL, 90, 90);
		proof.phase(SERIALIZE, 200, 45);
		proof.phase(VERIFY, 200, 110);
		proof.output(50, 20, src, 50, 11, 15);
		assertEquals(-1, proof.upper(), "publish still unknown");
		proof.phase(PUBLISH, 40);
		assertEquals(310, proof.upper());
		proof.output(50, 20, src, 49, 11, 15);
		assertEquals(-1, proof.upper());
		proof.output(50, 20, src, 50, -1, 15);
		assertEquals(-1, proof.upper());
		proof.output(50, 20, src, 50, 11, 15);
		proof.remaining(EXACT, true, true);
		assertEquals(-1, proof.upper());
		proof.remaining(SERIALIZE, false, false);
		assertEquals(-1, proof.upper());
		proof.remaining(SERIALIZE, false, true);
		var heap = new HeapReservations(AdmissionCollector.shared());
		var original = heap.snapshot();
		try (var lease = heap.open()) {
			var request = new HeapReservations.Handoff(200, 0, 200);
			assertFalse(proof.bind(lease, request, 309, original, false));
			assertEquals(0, lease.guaranteedBytes());
			assertTrue(proof.bind(lease, request, 310, original, false));
			proof.remaining(PUBLISH, true, false);
			assertTrue(proof.bind(lease, request, 0, original, false));
			assertEquals(310, lease.guaranteedBytes());
			assertEquals(310, proof.upper());
			assertThrows(HeapReservations.Shortage.class, () -> lease.parts(311, 0, 0, 0, 900, original));
			assertThrows(HeapReservations.Shortage.class, () -> lease.admitSolve(311, 311, 0, 0, 900, original));
			assertThrows(HeapReservations.Shortage.class, () -> lease.handoffPublication(311, 0, 0, 0, 900, original));
			assertEquals(310, lease.guaranteedBytes());
		}
		assertEquals(0, heap.reserved());
	}

	@Test
	void eachNecessaryWindowAndEveryOverlappingColumnIsCharged() {
		for (var peak : values()) {
			var proof = new IslandPeak();
			proof.remaining(FIRST, false, true);
			for (var phase : values()) proof.phase(phase, 150, phase == peak ? 40 : 2, 4);
			assertEquals(194, proof.upper());
			proof.phase(peak, 150, -1);
			assertEquals(-1, proof.upper());
		}
	}
}
