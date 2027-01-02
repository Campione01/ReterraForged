package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverEdgeTest {
    private static FluvialReader reach(int width, int cause, int count, boolean moving) {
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
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        form.header.read.softWaters = moving;
        return new FluvialReader(form);
    }

    private static int bank(FluvialReader r, int width, int x) {
        if (!r.rp.softWaters) return 400 + width / 2;
        return 400 + (int) Math.ceil(RiverEdges.atArc(r, 0, x - 100, new BlockSample()).right());
    }

    @Test void rootsAndRockBreakTheWaterInGroupsWithClearGaps() {
        for (int cause : new int[]{RiverTable.CAUSE_ROOTS, RiverTable.CAUSE_ROCK}) {
            int count = cause == RiverTable.CAUSE_ROOTS ? 2 : 3;
            int place = cause == RiverTable.CAUSE_ROOTS ? ColumnClass.PLACE_ROOT_SPUR : ColumnClass.PLACE_ROCK;
            for (boolean moving : new boolean[]{false, true}) try (var r = reach(14, cause, count, moving)) {
                var p = new BlockSample();
                for (int k = 0; k < count; k++) {
                    int x = 180 + 8 * k;
                    int bank = bank(r, 14, x);
                    r.sampleForPlacement(x, bank - 2, 91, p);
                    assertTrue(Double.isNaN(p.water));
                    assertEquals(place, ColumnClass.place(p.columnClass));
                    assertEquals(Double.NEGATIVE_INFINITY, ChannelBanks.channelWater(r, x, bank - 2, p, true));
                    r.sample(x, bank - 3, 91, p);
                    assertEquals(90, p.water);
                    r.sample(x + 4, bank(r, 14, x + 4) - 1, 91, p);
                    assertEquals(90, p.water);
                }
                for (int x = 180 + 8 * count; x < 210 + 8 * count; x++) {
                    r.sample(x, bank(r, 14, x) - 1, 91, p);
                    assertEquals(90, p.water);
                }
            }
        }
    }

    @Test void scarAndSealFollowTheSameEdgeAndTheAddedCutStopsOnHighGround() {
        for (int width : new int[]{6, 14, 30}) {
            int limit = width == 6 ? 1 : width == 14 ? 2 : 3;
            for (boolean moving : new boolean[]{false, true}) try (var r = reach(width, RiverTable.CAUSE_SCAR, 2, moving)) {
                var p = new BlockSample();
                for (int x : new int[]{180, 188}) {
                    int bank = bank(r, width, x);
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
                double high = DryBankCut.strip(r, 180, bank(r, width, 180), 4, 0, 0, width, 110, StoredForm.OWNED, p);
                assertEquals(110 - limit, high);
                assertEquals(limit, p.sideCut);
                assertTrue(Double.isNaN(p.water));
            }
        }
    }

    @Test void aSingleStepOfSlumpedEarthLiesBetweenTheWaterAndTheFace() {
        for (int cause : new int[]{RiverTable.CAUSE_SCAR, RiverTable.CAUSE_SLUMP}) {
            for (boolean moving : new boolean[]{false, true}) try (var r = reach(14, cause, 2, moving)) {
                var p = new BlockSample();
                int toe = bank(r, 14, 180) + (cause == RiverTable.CAUSE_SCAR ? 2 : -1);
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

    @Test void bothEndsOfEachMarkTaperFromItsFullDepth() {
        for (int cause : new int[]{RiverTable.CAUSE_SCAR, RiverTable.CAUSE_WATERING_PLACE,
                RiverTable.CAUSE_ROCK, RiverTable.CAUSE_ROOTS, RiverTable.CAUSE_SLUMP}) {
            try (var r = reach(30, cause, 1, true)) {
                double peak = switch (cause) {
                    case RiverTable.CAUSE_SCAR, RiverTable.CAUSE_WATERING_PLACE -> 3;
                    case RiverTable.CAUSE_SLUMP -> -1;
                    default -> -3;
                };
                assertEquals(peak, BankLobe.at(r, 0, 4, 20, 15, true, 180, 415));
                double before = 1, after = 1;
                for (int d = 1; d <= 4; d++) {
                    double a = BankLobe.at(r, 0, 3, 20 - d / 4.0, 15, true, 180 - d, 415) / peak;
                    double b = BankLobe.at(r, 0, 4, 20 + d / 4.0, 15, true, 180 + d, 415) / peak;
                    if (d <= 3) assertTrue(a >= 0 && a < before && b >= 0 && b < after && a + b > 0);
                    if (d == 2) assertNotEquals(a, b);
                    before = a;
                    after = b;
                }
                assertTrue(before == 0 && after == 0);
            }
        }
    }

    @Test void aBendVertexDoesNotStretchOneScarAcrossItsWholeFan() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 44)
            .at(181, 400, 90, 44).at(261, 440, 90, 44));
        var rows = RiverTable.neutral(v, 1);
        rows.bankLeft[20] = 0;
        rows.causes[20] = RiverTable.CAUSE_SCAR;
        rows.phase[20] = 5;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        try (var old = RiverEdgesTest.reader(form, false, true); var r = RiverEdgesTest.reader(form, true, true)) {
            double previous = 3;
            for (int x = 181; x <= 191; x++) {
                assertEquals(3, RiverSection.recess(old, 0, 1, x, 376, 44));
                double move = RiverSection.recess(r, 0, 1, x, 376, 44);
                assertEquals(move, RiverSection.recess(r, 1, 0, x, 376, 44));
                assertTrue(move <= BankLobe.at(r, 0, -1, 20.25, 22, false, 0, 0));
                if (x < 184) assertTrue(move > 0 && move < previous);
                else assertEquals(0, move);
                previous = move;
            }
        }
    }

    @Test void opposingSpursCannotCloseANarrowCreek() {
        for (boolean moving : new boolean[]{false, true}) try (var r = reach(3, RiverTable.CAUSE_ROOTS, 1, moving)) {
            var table = r.v.table;
            table.causes[20] |= RiverTable.CAUSE_ROCK;
            double left = RiverSection.edge(table, 0, 20, 1.5, 0, false);
            double right = RiverSection.edge(table, 0, 20, 1.5, 0, true);
            assertTrue(right - left > 2);
            assertTrue(left > -1.5 && right < 1.5);
            assertEquals(left, -1.5 - BankLobe.at(r, 0, 4, 20, 1.5, false, 180, 399));
            assertEquals(right, 1.5 + BankLobe.at(r, 0, 4, 20, 1.5, true, 180, 401));
        }
    }
}
