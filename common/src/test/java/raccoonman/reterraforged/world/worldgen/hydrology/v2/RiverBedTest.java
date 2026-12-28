package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverBedTest {
    @Test void aClosingGapBetweenShoalsCannotCutADeepSlot() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(300, 400, 90, 24, 20));
        var rows = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(rows.deepBy, (byte) 48);
        Arrays.fill(rows.islandHalf, (byte) 12);
        Arrays.fill(rows.barRight, (byte) 56);
        try (var r = read(flat, v, rows)) {
            assertEquals(1, depth(r, 160, 404));
            assertEquals(5.5, depth(r, 160, 393), "nine-block arm");
        }
    }

    @Test void aSingleDeepColumnBetweenTwoShallowsStaysUnderOneBlockOfWater() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 6).to(300, 400, 90, 6, 20));
        var rows = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(rows.deepBy, (byte) 8);
        Arrays.fill(rows.barLeft, (byte) 16);
        Arrays.fill(rows.barRight, (byte) 16);
        try (var r = read(flat, v, rows)) {
            for (int z = 399; z <= 401; z++) assertEquals(1, depth(r, 160, z));
        }
    }

    @Test void aRoundedOneBlockRiffleStillPlacesOneWaterBlock() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 6).to(300, 400, 90, 6, 20));
        Arrays.fill(v.depth, 2.04f);
        var rows = rows(v, RiverTypes.POOL_RIFFLE);
        Arrays.fill(rows.deepBy, (byte) -8);
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_RIFFLE);
        try (var r = read(flat, v, rows)) {
            assertEquals(1, depth(r, 160, 400));
        }
    }

    @Test void anObliqueSmallRiffleHasNoPocketsBetweenPools() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(112, 436, 90, 6).to(272, 316, 90, 6, 20));
        var rows = rows(v, RiverTypes.POOL_RIFFLE);
        int riffle = 60 / RiverTable.ROW_BLOCKS;
        Arrays.fill(rows.deepBy, (byte) 8);
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_POOL);
        rows.deepBy[riffle] = -8;
        rows.reach[riffle] = ColumnClass.PLACE_RIFFLE;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        RiverRows.grade(form.vectors);
        try (var r = new FluvialReader(form)) {
            for (int x = 159; x <= 161; x++) {
                for (int z = 399; z <= 401; z++) assertEquals(1, depth(r, x, z), "riffle at " + x + "," + z);
            }
            assertEquals(1.8, depth(r, 157, 402), 0.01);
            assertEquals(1.8, depth(r, 163, 398), 0.01);
            assertEquals(3, depth(r, 154, 405));
            assertEquals(3, depth(r, 166, 395));
        }
    }

    @Test void theOutsideTroughHoldsEachHighAndLowForTwoBlocksInBothDirections() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100.5, 400, 90, 6).to(300.5, 400, 90, 6, 20));
        for (int change : new int[]{-1, 1}) {
            var rows = rows(v, RiverTypes.MEANDERING);
            Arrays.fill(rows.deepAt, (byte) 64);
            Arrays.fill(rows.deepBy, (byte) (8 - change));
            rows.deepBy[60 / RiverTable.ROW_BLOCKS] = (byte) (8 + change);
            try (var r = read(flat, v, rows)) {
                double target = 3 + change * RiverTable.FINE_BLOCKS;
                for (int x = 160; x <= 161; x++) {
                    assertEquals(target, depth(r, x, 401));
                    assertEquals(target, depth(r, x, 402));
                    assertTrue(depth(r, x, 399) < depth(r, x, 400));
                    assertTrue(depth(r, x, 400) < target);
                }
                assertEquals(3 - change * RiverTable.FINE_BLOCKS, depth(r, 164, 401));
            }
        }
    }

    private static RiverTable rows(ChannelVectors v, int type) {
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.types.type(), (byte) type);
        Arrays.fill(table.types.strength(), (byte) 255);
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_BED);
        return table;
    }

    private static FluvialReader read(StoredForm flat, ChannelVectors v, RiverTable rows) {
        return new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows));
    }

    private static double depth(FluvialReader reader, int x, int z) {
        var p = new BlockSample();
        reader.sampleForPlacement(x, z, 93, p);
        assertEquals(90, p.water);
        assertEquals(p.height, p.bed);
        assertTrue(p.bed <= 89);
        return p.water - p.bed;
    }

    @Test void theSignedLineAndDepthInterpolateInsideEachArm() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(300, 400, 90, 24, 20));
        var rows = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(rows.deepAt, (byte) 64);
        rows.deepBy[16] = 48;
        rows.deepBy[17] = 0;
        rows.deepBy[18] = -8;
        rows.deepBy[24] = 48;
        rows.islandHalf[24] = 12;
        rows.islandTop[24] = 8;
        try (var r = read(flat, v, rows)) {
            assertEquals(8, depth(r, 164, 406), 0.01);
            assertEquals(5, depth(r, 166, 406), 0.01);
            assertEquals(1, depth(r, 172, 406));
            assertTrue(depth(r, 164, 394) < depth(r, 164, 400));
            assertTrue(depth(r, 164, 400) < depth(r, 164, 406));
            assertEquals(5.5, depth(r, 196, 395));
            assertEquals(5.5, depth(r, 196, 410));
            var tip = new BlockSample();
            r.sample(196, 400, 93, tip);
            assertTrue(Double.isNaN(tip.water));
        }
    }

    @Test void theShoalTipSharesTheUndividedBedBeforeTwoTenBlockArmsTakeOver() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(300, 400, 90, 24, 20));
        var rows = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(rows.deepBy, (byte) 72);
        rows.islandTop[16] = 0x44;
        rows.islandTop[17] = 0x48;
        rows.islandTop[18] = 0x44;
        RiverRows.clearShoal(rows, 17, 0.0);
        rows.islandTop[24] = 0x48;
        rows.islandTop[25] = 0x48;
        RiverRows.clearShoal(rows, 24, 0.8);
        RiverRows.clearShoal(rows, 25, -0.8);
        assertEquals(0, RiverIslands.halfSteps(rows, 24));
        assertEquals(0, RiverIslands.halfSteps(rows, 25));
        try (var r = read(flat, v, rows)) {
            assertEquals(11, depth(r, 160, 400));
            assertEquals(6, depth(r, 164, 400));
            assertEquals(1, depth(r, 168, 400));
            assertEquals(6, depth(r, 168, 393));
            assertEquals(6, depth(r, 168, 407));
            assertEquals(6, depth(r, 172, 400));
            assertEquals(11, depth(r, 176, 400));
        }
    }

    @Test void theWrittenGradeReachesThePoolFromBothDirectionsAndFollowsTheBar() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(261, 400, 90, 24, 20));
        var rows = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(rows.deepBy, 8, 41, (byte) 72);
        rows.barRight[23] = 96;
        rows.islandTop[32] = 0x48;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        RiverRows.grade(form.vectors);
        assertEquals(11, 2 + rows.deepBy[15] * RiverTable.FINE_BLOCKS);
        assertEquals(7, 2 + rows.deepBy[23] * RiverTable.FINE_BLOCKS);
        assertEquals(6, 2 + rows.deepBy[32] * RiverTable.FINE_BLOCKS);
        assertEquals(2.5, 2 + rows.deepBy[40] * RiverTable.FINE_BLOCKS);
        try (var r = new FluvialReader(form)) {
            for (int x = 102; x <= 184; x++) {
                assertTrue(Math.abs(depth(r, x, 400) - depth(r, x - 2, 400)) <= 1);
            }
        }
        for (int row = 1; row < rows.rows(); row++) {
            assertTrue(Math.abs(rows.deepBy[row] - rows.deepBy[row - 1]) <= 16);
        }
    }

    @Test void writtenPoolsAndRifflesHaveTheDepthOfTheirSize() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        for (int width : new int[]{4, 14, 30}) {
            var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, width).to(940, 400, 90, width, 20));
            var rows = rows(v, RiverTypes.POOL_RIFFLE);
            RiverRows.write(rows, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null);
            boolean pool = false, riffle = false;
            try (var r = read(flat, v, rows)) {
                var p = new BlockSample();
                for (int i = 1; i < rows.rows() - 1; i++) {
                    int x = 100 + i * RiverTable.ROW_BLOCKS;
                    int max = 0;
                    for (int z = 400 - width / 2 + 1; z < 400 + width / 2; z++) {
                        r.sample(x, z, 93, p);
                        if (Double.isFinite(p.water)) max = Math.max(max, 90 - (int) p.bed);
                    }
                    if (rows.reach[i] == ColumnClass.PLACE_POOL) {
                        pool = true;
                        int low = width < 8 ? 2 : width < 21 ? 4 : 7;
                        int high = width < 8 ? 4 : width < 21 ? 7 : 12;
                        double wanted = 2 + rows.deepBy[i] * RiverTable.FINE_BLOCKS;
                        assertTrue(Math.ceil(wanted) >= low && Math.ceil(wanted) <= high);
                        double divide = RiverIslands.halfSteps(rows, i) * RiverTable.ISLAND_HALF_BLOCKS;
                        if (divide > 0) {
                            double centre = rows.islandAt[i] * RiverTable.ISLAND_AT_BLOCKS;
                            double left = RiverSection.edge(rows, 0, i, width * 0.5, -width, false);
                            double right = RiverSection.edge(rows, 0, i, width * 0.5, width, true);
                            double widest = Math.max(centre - divide - left, right - centre - divide);
                            double peak = Math.min(wanted, 1 + widest * 0.5);
                            double share = Planform.smooth(divide * 0.5);
                            // At a fading tip the deepest points of the whole bed and the two arms need not coincide.
                            low = (int) Math.ceil(1 + share * (peak - 1));
                            high = (int) Math.ceil(wanted + share * (peak - wanted));
                        }
                        assertTrue(max >= low && max <= high, "pool at " + x + " width " + width + " depth " + max);
                    } else if (rows.reach[i] == ColumnClass.PLACE_RIFFLE) {
                        riffle = true;
                        assertTrue(max >= (width < 21 ? 1 : 2) && max <= (width < 8 ? 1 : width < 21 ? 2 : 3));
                    }
                }
            }
            assertTrue(pool && riffle);
        }
    }

    /** Roots and rock beside a bank are dry as well. */
    private static boolean dryBar(BlockSample p) {
        return Double.isNaN(p.water) && ColumnClass.place(p.columnClass) == ColumnClass.PLACE_BAR
            && ColumnClass.grain(p.columnClass) == ColumnClass.GRAIN_COARSE_GRAVEL;
    }

    @Test void aShortRimKeepsTheOriginalSectionAndStripAtALeveeCrest() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(500, 400, 90, 24, 20));
        var table = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(table.bankLeft, (byte) 0);
        Arrays.fill(table.bankRight, (byte) RiverTable.SHORT_BANK);
        Arrays.fill(table.phase, (byte) 128);
        try (var reader = read(flat, v, table)) {
            assertTrue(reader.header().read.shortRims);
            assertEquals(91, RiverSection.bankTop(reader, 4, 0, 180, 416, 90, 92.5));
            assertEquals(90, RiverSection.bankTop(reader, 4, 0, 180, 416, 90, 91));
            assertEquals(90, RiverSection.bankTop(reader, 4, 0, 180, 384, 90, 92.5));
            assertEquals(3.5, DryBankCut.stripWidth(table, 20, true, 24, RiverTable.rimHeight(true, 2.5)));
            var out = new BlockSample();
            out.distanceToWater = 4;
            assertEquals(92.5, DryBankCut.strip(reader, 180, 416, 4, 0, 4, 24, 92.5, StoredForm.OWNED, out));
            assertEquals(90, out.edgeLevel);
            assertEquals(91, DryBankCut.strip(reader, 180, 416, 4, 0, 4, 24, 92.5, 91, StoredForm.OWNED, out));
            assertEquals(90, DryBankCut.strip(reader, 180, 416, 4, 0, 4, 24, 91, StoredForm.OWNED, out));
        }
        assertEquals(254, RiverTable.bank(table.bankRight, 20, RiverTable.rimHeight(false, 0)));
    }

    @Test void aGapUsesTheNearestKindEvenBeforeTheNextRow() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(500, 400, 90, 24, 4));
        var columns = RiverTable.neutral(v, 0).columns();
        var table = RiverTable.of(v.start, v.x, v.z, columns, new int[]{0, 1, 2, 3},
            new byte[]{RiverTypes.MEANDERING, RiverTypes.MOUTH, RiverTypes.POOL_RIFFLE, RiverTypes.ANASTOMOSING}, new byte[4]);
        try (var reader = read(flat, v, table)) {
            assertTrue(RiverSection.rimGap(reader, 0, 0.25));
            assertFalse(RiverSection.rimGap(reader, 0, 0.5));
            assertFalse(RiverSection.rimGap(reader, 0, 0.75));
            assertTrue(RiverSection.rimGap(reader, 1, 0.75));
            assertFalse(RiverSection.rimGap(reader, 2, 0.75));
        }
    }

    @Test void onlyALevelOrdinaryIntervalCanLeaveTheRimOpen() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 18).to(940, 400, 90, 18, 20));
        for (int kind : new int[] { RiverTypes.MEANDERING, RiverTypes.MEANDERING | RiverTypes.GORGE, RiverTypes.BEDROCK }) {
            var table = rows(v, kind);
            Arrays.fill(table.bankLeft, (byte) 0);
            Arrays.fill(table.bankRight, (byte) 0);
            try (var reader = read(flat, v, table)) {
                assertEquals(kind == RiverTypes.MEANDERING, RiverSection.rimGap(reader, 0, 0.1));
            }
            table.bankLeft[1] = 8;
            try (var reader = read(flat, v, table)) {
                assertFalse(RiverSection.rimGap(reader, 0, 0.1));
            }
        }
    }

    @Test void anOrdinaryGentleBankHasShortSeparatedRimsAtMostNineIntervalsInThirtyTwo() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 18).to(940, 400, 90, 18, 20));
        String key = "rtf.fluvial." + RiverPieces.SHORT_RIMS.key();
        String prior = System.setProperty(key, "true");
        try {
            var table = rows(v, RiverTypes.POOL_RIFFLE);
            RiverRows.write(table, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null);
            int groups = 0;
            for (var side : new byte[][] { table.bankLeft, table.bankRight }) {
                int mask = 0, run = 0;
                for (int i = 1; i < side.length; i++) {
                    boolean raised = RiverTable.bank(side, i - 1, 0) != 0 || RiverTable.bank(side, i, 0) != 0;
                    if (raised && run == 0) groups++;
                    run = raised ? run + 1 : 0;
                    mask = (mask << 1) | (raised ? 1 : 0);
                    assertTrue(run <= 3);
                    assertTrue(Integer.bitCount(mask) <= 9);
                }
            }
            assertTrue(groups >= 8);
        } finally {
            if (prior == null) System.clearProperty(key);
            else System.setProperty(key, prior);
        }
    }

    @Test void aShortDropInsideAGentleWindowDoesNotRestartTheRim() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 18)
            .to(320, 400, 90, 18, 4).to(380, 400, 89, 18, 4).to(600, 400, 89, 18, 4));
        var table = rows(v, RiverTypes.POOL_RIFFLE);
        RiverRows.write(table, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null);
        // The middle drops one in sixty locally, but every 128-block span drops at most one.
        int mask = 0;
        for (int i = 1; i < table.rows(); i++) {
            int ends = RiverTable.bank(table.bankLeft, i - 1, 0) | RiverTable.bank(table.bankRight, i - 1, 0)
                | RiverTable.bank(table.bankLeft, i, 0) | RiverTable.bank(table.bankRight, i, 0);
            mask = (mask << 1) | (ends == 0 ? 0 : 1);
            assertTrue(Integer.bitCount(mask) <= 9, "bank row " + i);
        }
    }

    @Test void dryBarsChangeSidesAlongAStraightRiverFromTenBlocksWide() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        for (int width : new int[]{9, 10, 14, 30}) {
            var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, width).to(940, 400, 90, width, 20));
            var rows = rows(v, RiverTypes.POOL_RIFFLE);
            RiverRows.write(rows, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null);
            int left = 0, right = 0, before = 0, changes = 0;
            try (var r = read(flat, v, rows)) {
                double half = RiverSection.halfWidth(width, r.rp.minHalfWidth);
                int first = (int) Math.floor(400 - half) + 1;
                int last = (int) Math.ceil(400 + half) - 1;
                var p = new BlockSample();
                for (int x = 140; x < 900; x++) {
                    int wet = 0;
                    for (int z = first; z <= last; z++) {
                        r.sampleForPlacement(x, z, 93, p);
                        if (Double.isFinite(p.water)) wet++;
                    }
                    assertTrue(wet >= width / 2, "water at " + x + " width " + width + ": " + wet);
                    r.sampleForPlacement(x, first, 93, p);
                    int side = 0;
                    if (dryBar(p)) { left++; side = -1; }
                    r.sampleForPlacement(x, last, 93, p);
                    if (dryBar(p)) {
                        assertEquals(0, side, "bars face each other at " + x);
                        right++;
                        side = 1;
                    }
                    if (side != 0 && before != 0 && side != before) changes++;
                    if (side == 0) continue;
                    before = side;
                    r.sampleForPlacement(x, 400, 93, p);
                    assertTrue(Double.isFinite(p.water), "an island beside the bar at " + x + " width " + width);
                }
            }
            if (width < 10) assertEquals(0, left + right);
            else assertTrue(left > 20 && right > 20 && changes >= 2, "width " + width + " left " + left + " right " + right + " changes " + changes);
        }
    }

    @Test void thePoolFollowsTheOutsideOfTheTurnAndScourIsBelowTheJoin() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var main = new GateFixtures.Drawn().at(100, 400, 90, 20).to(700, 400, 90, 20, 20).to(700, 700, 90, 20, 20);
        var side = new GateFixtures.Drawn().at(400, 500, 90, 8).to(400, 400, 90, 8, 20);
        var v = GateFixtures.drawnVectors(flat, main, side);
        Arrays.fill(v.depth, 0, v.start[1], 5);
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        var rows = rows(v, RiverTypes.POOL_RIFFLE);
        RiverRows.write(rows, v, Collections.nCopies(2, new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        RiverRows.grade(form.vectors);
        for (int row = 75; row < 90; row++) assertTrue(Math.abs(rows.deepBy[row + 1] - rows.deepBy[row]) <= 16);
        for (int row = 147; row <= 153; row++) {
            assertTrue(rows.islandHalf[row] != 0 || RiverIslands.halfSteps(rows, row) == 0);
        }
        try (var r = new FluvialReader(form)) {
            assertTrue(depth(r, 420, 394) >= 6.99);
            assertTrue(depth(r, 420, 394) > depth(r, 420, 404));
            assertTrue(depth(r, 400, 400) >= 1);
            var spit = new BlockSample();
            r.sampleForPlacement(408, 409, 94, spit);
            assertTrue(Double.isNaN(spit.water));
            assertEquals(90, spit.height);
            assertEquals(ColumnClass.PLACE_SPIT, ColumnClass.place(spit.columnClass));
            assertEquals(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.grain(spit.columnClass));
            assertEquals(Double.NEGATIVE_INFINITY, ChannelBanks.channelWater(r, 408, 409, spit, true));
            assertTrue(depth(r, 400, 409) >= 1);
            assertTrue(depth(r, 408, 407) >= 1);
            assertTrue(depth(r, 416, 409) >= 1);
            assertTrue(depth(r, 706, 420) > depth(r, 694, 420));
            assertEquals(ColumnClass.PLACE_POOL, rows.reach[620 / RiverTable.ROW_BLOCKS]);
        }
    }

    @Test void aNarrowActiveLineStillHasTwoClearColumns() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 1.5).to(200, 400, 90, 1.5, 20));
        try (var r = read(flat, v, rows(v, RiverTypes.POOL_RIFFLE))) {
            for (int z : new int[]{400, 401}) {
                assertTrue(depth(r, 132, z) >= 1);
                assertEquals(90, ChannelBanks.channelWater(r, 132, z, new BlockSample(), true));
            }
        }
    }

    @Test void aLevelInletCarriesItsOffCentreTroughIntoItsOwnLake() {
        var flat = GateFixtures.flatForm(0, new int[]{37, 40, 80, 80}, 89, 90, "c4Hydraulics", "1", "lakeEnds", "1");
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(220, 480, 90, 24).to(340, 480, 90, 24, 4));
        v.end[0] = ChannelVectors.END_LAKE;
        var rows = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(rows.deepAt, (byte) 64);
        Arrays.fill(rows.deepBy, (byte) 48);
        try (var r = read(flat, v, rows)) {
            // The waterline at 296 is upstream of the grade but inside the last two widths.
            double outside = LakeColumns.sameLakeInletBed(r, 296, 486, 0, 90, 89, null);
            assertEquals(82, outside, 0.01);
            assertTrue(LakeColumns.sameLakeInletBed(r, 296, 474, 0, 90, 89, null) > outside);
            assertEquals(89, LakeColumns.sameLakeInletBed(r, 296, 486, 1, 90, 89, null));
            double approach = LakeColumns.sameLakeInletBed(r, 336, 486, 0, 90, 89, null);
            assertTrue(approach > outside && approach < 89);
            assertEquals(89, LakeColumns.sameLakeInletBed(r, 340, 486, 0, 90, 89, null));
        }
    }
}
