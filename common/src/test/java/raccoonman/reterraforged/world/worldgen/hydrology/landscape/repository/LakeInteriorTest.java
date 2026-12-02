package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;

/**
 * "This lake cell is interior" on a small synthetic lake: lake 7 is a disc of radius 10 around the origin, lake 8 a disc of radius 6
 * touching it on the east, everything else no lake. A cell of lake 7 is interior exactly when lake 7 itself lies
 * FluvialMarks.LAKE_RIVER_CLIMATE_MARGIN blocks from it in all four directions; lake 8 there does not count.
 */
class LakeInteriorTest {
	static int lakeAt(int x, int z) {
		if (x * x + z * z <= 100) {
			return 7;
		}
		int dx = x - 16;
		if (dx * dx + z * z <= 36) {
			return 8;
		}
		return RealisticFluvialOverlay.NO_LAKE;
	}

	@Test
	void interiorCellsHaveTheirOwnLakeAtTheMarginInEveryDirection() {
		int m = FluvialMarks.LAKE_RIVER_CLIMATE_MARGIN;
		int interior = 0, shore = 0, besideTheOtherLake = 0;
		for (int z = -12; z <= 12; z++) {
			for (int x = -12; x <= 12; x++) {
				if (lakeAt(x, z) != 7) {
					continue;
				}
				boolean expected = lakeAt(x + m, z) == 7 && lakeAt(x - m, z) == 7 && lakeAt(x, z + m) == 7 && lakeAt(x, z - m) == 7;
				boolean actual = RealisticFluvialOverlay.lakeInterior(LakeInteriorTest::lakeAt, x, z, 7);
				assertEquals(expected, actual, "at " + x + "," + z);
				if (actual) {
					interior++;
				} else {
					shore++;
					besideTheOtherLake += lakeAt(x + m, z) == 8 ? 1 : 0;
				}
			}
		}
		assertTrue(RealisticFluvialOverlay.lakeInterior(LakeInteriorTest::lakeAt, 0, 0, 7), "the centre");
		assertTrue(!RealisticFluvialOverlay.lakeInterior(LakeInteriorTest::lakeAt, 10, 0, 7), "the east shore");
		assertTrue(!RealisticFluvialOverlay.lakeInterior(LakeInteriorTest::lakeAt, 0, 0, 8), "another lake's id");
		// x = 7: the cell 4 blocks east (x = 11) is lake 8, not lake 7.
		assertTrue(!RealisticFluvialOverlay.lakeInterior(LakeInteriorTest::lakeAt, 7, 0, 7), "the neighbouring lake does not count");
		System.out.println("[lake interior] synthetic lake: " + interior + " interior, " + shore + " shore (" + besideTheOtherLake + " beside the other lake)");
		assertTrue(interior > 0 && shore > 0 && besideTheOtherLake > 0);
	}
}
