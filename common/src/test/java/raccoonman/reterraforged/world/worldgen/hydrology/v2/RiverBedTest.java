package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverBedTest {
    @Test void bothTurnsCarryTheirOwnGradeWhenTheirPinRangesMerge() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 90, 64).at(300, 400, 90, 64)
            .at(300, 500, 90, 64).at(100, 500, 90, 64);
        var form = new StoredForm(flat.header, flat.tiles, GateFixtures.drawnVectors(flat, line));
        form = form.withRiverTable(rows(form.vectors, RiverTypes.MEANDERING));
        form.header.read.riffleFronts = form.header.read.softWaters = true;
        try (var r = new FluvialReader(form)) {
            var turn = new BedTurn();
            // Stations 50 and 75 are 100 blocks apart, each with 64 blocks
            // of reach on either side. Both bisectors need two rows of pull.
            assertEquals(2, turn.shift(r, 0, 48, 8, 292, 408), 1e-10);
            assertEquals(2, turn.shift(r, 0, 73, 8, 292, 492), 1e-10);
            assertEquals(-2, turn.shift(r, 0, 77, 8, 292, 492), 1e-10);
            assertEquals(-2, turn.shift(r, 0, 52, 8, 292, 408), 1e-10);
        }
    }

    @Test void coincidentWaterVerticesShareOneTurnOfTheBedAndLevel() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(236, 400, 116, 32).at(300, 400, 100, 32)
            .at(300, 400, 100, 32).at(300, 464, 84, 32);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows(v, RiverTypes.MEANDERING));
        form.header.read.riffleFronts = true;
        for (boolean soft : new boolean[]{false, true}) {
            form.header.read.softWaters = soft;
            try (var r = new FluvialReader(form)) {
                // At a right angle the 16-block half-width and three-block
                // margin put the end of the level reach 19 blocks past the turn.
                assertEquals(soft ? 95.25 : 101.5, r.effectiveLevel(0, 58.0 / 64));
                assertEquals(soft ? 95.25 : 98.5, r.effectiveLevel(2, 6.0 / 64));
                if (soft) {
                    assertEquals(RiffleFront.PIN, r.derived().fronts()[14]);
                    assertEquals(1.5, new BedTurn().shift(r, 0, 14.5, 6, 294, 406), 1e-10);
                }
            }
        }
    }

    @Test void anInsideTurnKeepsTheWaterChordButCarriesTheGradeThroughItsBisector() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 90, 64).at(300, 400, 90, 64).at(300, 600, 90, 64);
        var v = GateFixtures.drawnVectors(flat, line);
        Arrays.fill(v.depth, 12);
        var table = rows(v, RiverTypes.MEANDERING);
        for (int i = 0; i < table.rows(); i++) table.deepBy[i] = (byte) Math.clamp(8 * (i - 54), -64, 0);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        form.header.read.riffleFronts = true;
        form.header.read.softWaters = true;
        try (var r = new FluvialReader(form)) {
            var p = new BlockSample();
            for (int z : new int[]{400, 408}) {
                var fresh = new BlockSample();
                r.sampleForPlacement(292, z, 100, fresh);
                r.sampleForPlacement(292, z, 100, p);
                assertEquals(fresh.bed, p.bed, "after the centreline at z=" + z);
                assertEquals(fresh.water, p.water);
            }
            for (int d = 8; d <= 21; d++) {
                double previous = 0;
                for (int k = -1; k <= 1; k++) {
                    r.sampleForPlacement(300 - d, 400 + d + k, 100, p);
                    assertEquals(90, p.water);
                    if (k != 0) assertEquals(k < 0 ? 0 : 1, p.waterSegment);
                    if (k >= 0) assertEquals(previous, p.bed, 1.0, "distance " + d);
                    previous = p.bed;
                }
            }
        }
    }

    @Test void aClosingGapBetweenShoalsCannotCutADeepSlot() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, 24).to(300, 400, 90, 24, 20));
        var rows = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(rows.deepBy, (byte) 48);
        Arrays.fill(rows.islandHalf, (byte) 12);
        Arrays.fill(rows.barRight, (byte) 56);
        try (var r = legacy(flat, v, rows)) {
            assertEquals(1, depth(r, 160, 404));
            assertEquals(5.5, depth(r, 160, 393), "nine-block arm");
        }
        try (var r = read(flat, v, rows)) {
            var out = new BlockSample();
            int wet = 0;
            // Include the original station and walk a full swing of its shore.
            for (int x = 140; x <= 180; x++) {
                var e = section(r, x);
                for (int z = 404; z == 404 || z < 400 + e.right() - 7; z++) {
                    r.sampleForPlacement(x, z, 93, out);
                    if (onIsland(r, x, z, out)) continue;
                    assertEquals(90, out.water);
                    assertEquals(out.height, out.bed);
                    assertEquals(1, out.water - out.bed);
                    wet++;
                }
            }
            assertTrue(wet > 0);
            checkArm(r, 160, section(r, 160).left(), -3, 5.5);
        }
    }

    // Both straight fixtures have a centred island in a 24-block channel.
    // Even on the fullest lobe it must leave the bank swing and the fairway.
    static boolean onIsland(FluvialReader r, int x, int z, BlockSample out) {
        if (!Double.isNaN(out.water)) return false;
        assertEquals(BlockSample.BANK, out.landform);
        assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(out.columnClass));
        assertTrue(out.height >= 90);
        assertTrue(Math.abs(z - 400) <= 12 - RiverEdges.amplitude(24) - RiverIslands.BANK_GAP);
        double at = (x - r.v.x[0]) / RiverTable.ROW_BLOCKS;
        assertTrue(Double.isFinite(RiverSection.island(r.v.table, 0, at, z - 400)));
        return true;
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
        for (boolean mark : new boolean[]{false, true}) {
            form.header.read.softWaters = mark;
            checkRiffle(form);
        }
    }

    private static void checkRiffle(StoredForm form) {
        try (var r = new FluvialReader(form)) {
            for (int x = 159; x <= 161; x++) {
                for (int z = 399; z <= 401; z++) assertEquals(1, depth(r, x, z), "riffle at " + x + "," + z);
            }
            assertEquals(1.8, depth(r, 157, 402), 0.01);
            assertEquals(1.8, depth(r, 163, 398), 0.01);
            assertEquals(3, depth(r, 154, poolCentre(r, 154, 405)));
            assertEquals(3, depth(r, 166, poolCentre(r, 166, 395)));
        }
    }

    private static int poolCentre(FluvialReader r, int x, int z) {
        if (!r.rp.softWaters) return z;
        // This line runs four east to three north. At each x the two
        // closest lattice points straddle its original centre.
        var probe = new BlockSample();
        int best = z;
        double gap = Double.POSITIVE_INFINITY;
        for (int i = z - 1; i <= z + 1; i++) {
            var c = RiverChoice.scan(r, x, i, probe, true);
            double across = RiverSection.offset(r.v, c.segment, c.parameter, x, i);
            double d = Math.abs(across - RiverEdges.at(r, c.segment, c.parameter, probe).centre());
            if (d < gap) {
                gap = d;
                best = i;
            }
        }
        return best;
    }

    @Test void theOutsideTroughHoldsEachHighAndLowForTwoBlocksInBothDirections() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100.5, 400, 90, 6).to(300.5, 400, 90, 6, 20));
        for (int change : new int[]{-1, 1}) {
            var rows = rows(v, RiverTypes.MEANDERING);
            Arrays.fill(rows.deepAt, (byte) 64);
            Arrays.fill(rows.deepBy, (byte) (8 - change));
            rows.deepBy[60 / RiverTable.ROW_BLOCKS] = (byte) (8 + change);
            try (var r = legacy(flat, v, rows)) {
                double target = 3 + change * RiverTable.FINE_BLOCKS;
                for (int x = 160; x <= 161; x++) {
                    assertEquals(target, depth(r, x, 401));
                    assertEquals(target, depth(r, x, 402));
                    assertTrue(depth(r, x, 399) < depth(r, x, 400));
                    assertTrue(depth(r, x, 400) < target);
                }
                assertEquals(3 - change * RiverTable.FINE_BLOCKS, depth(r, 164, 401));
            }
            try (var r = read(flat, v, rows)) {
                for (int x : new int[]{160, 161, 164}) {
                    var e = section(r, x);
                    double line = Math.min(e.centre() + 0.5 * e.halfWidth(), e.right() - 1.5);
                    double target = 3 + (x == 164 ? -change : change) * RiverTable.FINE_BLOCKS;
                    int lower = (int) Math.floor(line);
                    assertEquals(target, depth(r, x, 400 + lower), 1e-10);
                    assertEquals(target, depth(r, x, 401 + lower), 1e-10);
                    if (x == 164) continue;
                    int first = (int) Math.floor(e.left()) + 1;
                    assertTrue(depth(r, x, 400 + first) < depth(r, x, 401 + first));
                    assertTrue(depth(r, x, 401 + first) < target);
                }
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

    private static FluvialReader legacy(StoredForm flat, ChannelVectors v, RiverTable rows) {
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        form.header.read.softWaters = false;
        return new FluvialReader(form);
    }

    private static RiverEdges section(FluvialReader reader, int x) {
        return RiverEdges.atArc(reader, 0, x - reader.v.x[0], new BlockSample());
    }

    // At the nearest block to an arm's centre the shoulder term is zero. Only
    // the negative half of the shoals can reduce the capped depth.
    private static void checkArm(FluvialReader reader, int x, double left, double right, double cap) {
        double radius = (right - left) / 2, centre = (left + right) / 2;
        int z = 400 + (int) Math.round(centre);
        double peak = Math.min(cap, radius + 1);
        double expected = centreDepth(RiverEdges.key(reader.v, 0), x - reader.v.x[0], z - 400 - centre, peak, radius);
        assertEquals(expected, depth(reader, x, z), 1e-9);
    }

    // The shoals of a river 24 wide, along it and across it from the middle of its arm.
    private static double centreDepth(int seed, double along, double across, double peak, double radius) {
        double broad = (0.6 * ShoreCurve.noise(seed, along / 20, across / 6, 1) + 0.4 * ShoreCurve.noise(seed, along / 40, across / 12, 1))
            / Math.hypot(0.6, 0.4);
        double n = 1.4 * (0.68 * broad + 0.32 * ShoreCurve.noise(seed + 1, along / 12, across / 4, 1));
        double shoal = 0.8 * Math.min(0, n / (1 + 0.35 * Math.abs(n))) * 0.45 * Math.min(2, 0.34 * (peak - 1));
        return peak + Planform.smooth((radius - Math.abs(across)) / 2.5) * shoal;
    }

    private static FluvialReader read(StoredForm flat, ChannelVectors v, RiverTable rows) {
        return new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows));
    }

    private static double depth(FluvialReader reader, int x, int z) {
        return depth(reader, x, z, new BlockSample());
    }

    private static double depth(FluvialReader reader, int x, int z, BlockSample p) {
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
        try (var r = legacy(flat, v, rows)) {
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
        try (var r = read(flat, v, rows)) {
            for (int x : new int[]{164, 166, 172}) {
                var e = section(r, x);
                double target = x == 164 ? 8 : x == 166 ? 5 : 1;
                double line = Math.min(e.centre() + e.halfWidth() * 64 / 127, e.right() - Math.max(0.75 * (target - 1), e.halfWidth() / 4));
                int trough = 400 + (int) Math.round(line);
                assertEquals(target, depth(r, x, trough), 1e-9);
                if (x == 164) {
                    int mid = 400 + (int) Math.round(e.centre());
                    assertTrue(depth(r, x, mid - 6) < depth(r, x, mid));
                    assertTrue(depth(r, x, mid) < depth(r, x, trough));
                }
            }
            var e = section(r, 196);
            for (int side : new int[]{-1, 1}) {
                double radius = (e.bank(side) - 3) / 2;
                double cap = Math.min(5.5, radius + 1);
                double margin = Math.max(1.5, Math.min(radius * 0.65, 0.75 * (cap - 1)));
                double line = side * (3 + radius) + Math.min(radius * 0.25, radius - margin);
                assertEquals(cap, depth(r, 196, 400 + (int) Math.round(line)), 1e-9);
            }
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
        try (var r = legacy(flat, v, rows)) {
            assertEquals(11, depth(r, 160, 400));
            assertEquals(6, depth(r, 164, 400));
            assertEquals(1, depth(r, 168, 400));
            assertEquals(6, depth(r, 168, 393));
            assertEquals(6, depth(r, 168, 407));
            assertEquals(6, depth(r, 172, 400));
            assertEquals(11, depth(r, 176, 400));
        }
        var wholeRows = rows(v, RiverTypes.MEANDERING);
        Arrays.fill(wholeRows.deepBy, (byte) 72);
        try (var r = read(flat, v, rows); var undivided = read(flat, v, wholeRows)) {
            for (int x : new int[]{160, 176}) {
                var e = section(r, x);
                checkArm(r, x, e.left(), e.right(), 11);
            }
            var column = new BlockSample();
            for (int x : new int[]{164, 168, 172}) {
                double whole = depth(undivided, x, 400);
                double actual = depth(r, x, 400, column);
                // The radius grows one block per row to two at row 17.
                assertEquals(0, ChannelWindow.edges(column).bedShift);
                double row = (x - 100.0) / RiverTable.ROW_BLOCKS;
                double radius = Math.max(0, 2 - Math.abs(row - 17));
                double u = radius / 2;
                double share = u * u * (3 - 2 * u);
                assertEquals(x == 168 ? 1 : 0.5, share);
                assertEquals(whole + share * (1 - whole), actual, 1e-9);
            }
            var e = section(r, 168);
            checkArm(r, 168, e.left(), -2, 6);
            checkArm(r, 168, 2, e.right(), 6);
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
        for (boolean mark : new boolean[]{false, true}) {
            form.header.read.softWaters = mark;
            try (var r = new FluvialReader(form)) {
                for (int x = 102; x <= 184; x++) {
                    int z = mark ? 400 + (int) Math.round(section(r, x).centre()) : 400;
                    int previous = mark ? 400 + (int) Math.round(section(r, x - 2).centre()) : 400;
                    assertTrue(Math.abs(depth(r, x, z) - depth(r, x - 2, previous)) <= 1, "grade at " + x);
                }
            }
        }
        for (int row = 1; row < rows.rows(); row++) {
            assertTrue(Math.abs(rows.deepBy[row] - rows.deepBy[row - 1]) <= 16);
        }
    }

    @Test void writtenPoolsAndRifflesHaveTheDepthOfTheirSize() {
        checkSizes(false);
        checkSizes(true);
    }

    private static void checkSizes(boolean moved) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        for (int width : new int[]{4, 14, 30}) {
            var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, width).to(940, 400, 90, width, 20));
            var rows = rows(v, RiverTypes.POOL_RIFFLE);
            RiverRows.write(rows, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null, BankMarks.Land.UNKNOWN);
            boolean pool = false, riffle = false;
            try (var r = moved ? read(flat, v, rows) : legacy(flat, v, rows)) {
                var p = new BlockSample();
                for (int i = 1; i < rows.rows() - 1; i++) {
                    int x = 100 + i * RiverTable.ROW_BLOCKS;
                    int max = 0;
                    int extra = moved ? 1 + (int) Math.ceil(RiverEdges.amplitude(width)) : 0;
                    for (int z = 400 - width / 2 + 1 - extra; z < 400 + width / 2 + extra; z++) {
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
                            if (moved) {
                                var e = section(r, x);
                                double wetLeft = Math.min(0, -e.left() - width * 0.5);
                                double wetRight = Math.min(0, e.right() - width * 0.5);
                                widest = Math.max(centre - divide - left + wetLeft, right - centre - divide + wetRight);
                            }
                            double peak = Math.min(wanted, 1 + widest * 0.5);
                            double share = Planform.smooth(divide * 0.5);
                            // At a fading tip the deepest points of the whole bed and the two arms need not coincide.
                            low = (int) Math.ceil(1 + share * (peak - 1));
                            high = (int) Math.ceil(wanted + share * (peak - wanted));
                        }
                        assertTrue(max >= low && max <= high, "pool at " + x + " width " + width + " depth " + max
                            + " moved " + moved + " expected " + low + " to " + high + " divide " + divide);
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
        for (boolean moved : new boolean[]{false, true}) {
            try (var reader = moved ? read(flat, v, table) : legacy(flat, v, table)) {
                checkShortRim(reader, table, moved);
            }
        }
        assertEquals(254, RiverTable.bank(table.bankRight, 20, RiverTable.rimHeight(false, 0)));
    }

    private static void checkShortRim(FluvialReader reader, RiverTable table, boolean moved) {
        assertEquals(moved, reader.header().read.softWaters);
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
        double bank = section(reader, 180).right();
        int first = (int) Math.ceil(bank);
        double edge = first - bank;
        assertEquals(91, DryBankCut.strip(reader, 180, 400 + first, 4, 0, edge, 24, 92.5, 91, StoredForm.OWNED, out));
        assertEquals(90, DryBankCut.strip(reader, 180, 400 + first, 4, 0, edge, 24, 91, StoredForm.OWNED, out));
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
            RiverRows.write(table, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null, BankMarks.Land.UNKNOWN);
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
        RiverRows.write(table, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null, BankMarks.Land.UNKNOWN);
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
        for (boolean moved : new boolean[]{false, true}) checkBars(flat, moved);
    }

    private static void checkBars(StoredForm flat, boolean moved) {
        for (int width : new int[]{9, 10, 14, 30}) {
            var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 400, 90, width).to(940, 400, 90, width, 20));
            var rows = rows(v, RiverTypes.POOL_RIFFLE);
            RiverRows.write(rows, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null, BankMarks.Land.UNKNOWN);
            int left = 0, right = 0, before = 0, changes = 0;
            try (var r = moved ? read(flat, v, rows) : legacy(flat, v, rows)) {
                double half = RiverSection.halfWidth(width, r.rp.minHalfWidth);
                int first = (int) Math.floor(400 - half) + 1;
                int last = (int) Math.ceil(400 + half) - 1;
                var p = new BlockSample();
                for (int x = 140; x < 900; x++) {
                    if (moved) {
                        int radius = (int) Math.ceil(half + RiverEdges.amplitude(width));
                        first = 400 - radius;
                        last = 400 + radius;
                        var ref = ChannelWindow.edges(p);
                        while (first < 400 && !RiverEdgesTest.wetBank(r, x, first, ref)) first++;
                        while (last > 400 && !RiverEdgesTest.wetBank(r, x, last, ref)) last--;
                    }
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
        RiverRows.write(rows, v, Collections.nCopies(2, new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null, BankMarks.Land.UNKNOWN);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        RiverRows.grade(form.vectors);
        for (int row = 75; row < 90; row++) assertTrue(Math.abs(rows.deepBy[row + 1] - rows.deepBy[row]) <= 16);
        for (int row = 147; row <= 153; row++) {
            assertTrue(rows.islandHalf[row] != 0 || RiverIslands.halfSteps(rows, row) == 0);
        }
        try (var r = new FluvialReader(form)) {
            // Sixteen blocks below the join the bed is still held. From there on its own unevenness comes in.
            int row = rows.start[0] + (416 - 100) / RiverTable.ROW_BLOCKS;
            double outside = depth(r, 416, 394);
            assertTrue(outside >= v.depth[0] + 1.5, "depth " + outside);
            assertEquals(v.depth[0] + rows.deepBy[row] * RiverTable.FINE_BLOCKS, outside, 1e-9);
            assertTrue(outside > depth(r, 416, 404));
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
            // The bed has its own unevenness there, up to two blocks.
            assertEquals(82, outside, 0.5);
            int q = RiverEdges.segment(r, 0, 76);
            assertEquals(RiverSection.bed(r, q, RiverEdges.fraction(r, q, 76), 90, 0.25, 296, 486, new BlockSample()), outside, 1e-9);
            assertTrue(LakeColumns.sameLakeInletBed(r, 296, 474, 0, 90, 89, null) > outside);
            assertEquals(89, LakeColumns.sameLakeInletBed(r, 296, 486, 1, 90, 89, null));
            double approach = LakeColumns.sameLakeInletBed(r, 336, 486, 0, 90, 89, null);
            assertTrue(approach > outside && approach < 89);
            assertEquals(89, LakeColumns.sameLakeInletBed(r, 340, 486, 0, 90, 89, null));
        }
    }
}
