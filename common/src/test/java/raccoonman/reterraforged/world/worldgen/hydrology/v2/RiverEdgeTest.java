package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverEdgeTest {
    private static FluvialReader reach(int width, int cause, int count) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, width).to(500, 400, 90, width, 20));
        var rows = RiverTable.neutral(v, 1);
        rows.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_BED);
        // A slump stands against the one-block outer bank written by RiverRows.
        if (cause != RiverTable.CAUSE_SLUMP) Arrays.fill(rows.bankRight, (byte) 0);
        for (int k = 0; k < count; k++) {
            int row = 20 + 2 * k;
            rows.causes[row] = (byte) (cause << RiverTable.CAUSE_RIGHT_SHIFT);
            rows.phase[row] = (byte) (width < 21 ? 1 : 5);
        }
        return new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows));
    }

    @Test void rootsAndRockBreakTheWaterInGroupsWithClearGaps() {
        for (int cause : new int[]{RiverTable.CAUSE_ROOTS, RiverTable.CAUSE_ROCK}) {
            int count = cause == RiverTable.CAUSE_ROOTS ? 2 : 3;
            int place = cause == RiverTable.CAUSE_ROOTS ? ColumnClass.PLACE_ROOT_SPUR : ColumnClass.PLACE_ROCK;
            try (var r = reach(14, cause, count)) {
                var p = new BlockSample();
                for (int k = 0; k < count; k++) {
                    int x = 180 + 8 * k;
                    r.sampleForPlacement(x, 405, 91, p);
                    assertTrue(Double.isNaN(p.water));
                    assertEquals(place, ColumnClass.place(p.columnClass));
                    assertEquals(Double.NEGATIVE_INFINITY, ChannelBanks.channelWater(r, x, 405, p, true));
                    r.sample(x, 404, 91, p);
                    assertEquals(90, p.water);
                    r.sample(x + 4, 406, 91, p);
                    assertEquals(90, p.water);
                }
                for (int x = 180 + 8 * count; x < 210 + 8 * count; x++) {
                    r.sample(x, 406, 91, p);
                    assertEquals(90, p.water);
                }
            }
        }
    }

    @Test void scarAndSealFollowTheSameEdgeAndTheAddedCutStopsOnHighGround() {
        for (int width : new int[]{6, 14, 30}) {
            int limit = width == 6 ? 1 : width == 14 ? 2 : 3;
            int bank = 400 + width / 2;
            try (var r = reach(width, RiverTable.CAUSE_SCAR, 2)) {
                var p = new BlockSample();
                for (int x : new int[]{180, 188}) {
                    for (int z = bank; z < bank + limit; z++) {
                        r.sampleForPlacement(x, z, 90, p);
                        assertEquals(90, p.water, "width " + width + " at " + z);
                        assertEquals(89, p.height);
                        assertEquals(p.water, ChannelBanks.channelWater(r, x, z, p, true));
                        r.sample(x, z, 90, p);
                        assertEquals(90, p.water);
                    }
                    r.sample(x, bank + limit, 90, p);
                    assertTrue(Double.isNaN(p.water));
                    assertTrue(p.height >= 90);
                }
                p.sideCut = 0;
                p.distanceToWater = 0;
                double high = DryBankCut.strip(r, 180, bank, 4, 0, 0, width, 110, StoredForm.OWNED, p);
                assertEquals(110 - limit, high);
                assertEquals(limit, p.sideCut);
                assertTrue(Double.isNaN(p.water));
            }
        }
    }

    @Test void aSingleStepOfSlumpedEarthLiesBetweenTheWaterAndTheFace() {
        for (int cause : new int[]{RiverTable.CAUSE_SCAR, RiverTable.CAUSE_SLUMP}) {
            try (var r = reach(14, cause, 2)) {
                var p = new BlockSample();
                int toe = cause == RiverTable.CAUSE_SCAR ? 409 : 406;
                r.sampleForPlacement(180, toe, 91, p);
                assertTrue(Double.isNaN(p.water));
                assertEquals(90, p.height);
                assertEquals(ColumnClass.PLACE_SCAR, ColumnClass.place(p.columnClass));
                assertEquals(ColumnClass.GRAIN_GRAVEL_SAND, ColumnClass.grain(p.columnClass));
                r.sample(180, toe - 1, 91, p);
                assertEquals(90, p.water);
                r.sample(180, toe + 1, 91, p);
                assertNotEquals(ColumnClass.PLACE_SCAR, ColumnClass.place(p.columnClass));
                assertTrue(p.height > 90);
            }
        }
    }

    @Test void opposingSpursCannotCloseANarrowCreek() {
        try (var r = reach(3, RiverTable.CAUSE_ROOTS, 1)) {
            var table = r.v.table;
            table.causes[20] |= RiverTable.CAUSE_ROCK;
            double left = RiverSection.edge(table, 0, 20, 1.5, 0, false);
            double right = RiverSection.edge(table, 0, 20, 1.5, 0, true);
            assertTrue(right - left > 2);
            assertTrue(left > -1.5 && right < 1.5);
        }
    }
}
