package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ValleySidesTest {
    private static final int AXIS = 400;

    private static FluvialReader valley(boolean sides, int rock, int type) {
        var plain = GateFixtures.flatForm(rock, null, 0, 0, "bendAsymmetry", "1", "cliffBands", "1");
        var line = new GateFixtures.Drawn().at(100, AXIS, 90, 10).to(900, AXIS, 90, 10, 8);
        var v = GateFixtures.drawnVectors(plain, line);
        var rows = RiverTable.rowStarts(v.start, v.x, v.z);
        var columns = RiverTable.neutralColumns(rows[1], 1);
        if (type == RiverTypes.STEP_POOL) {
            java.util.Arrays.fill(columns[RiverTable.Column.BANK_LEFT.ordinal()], (byte) RiverTable.BANK_AS_GROUND);
            java.util.Arrays.fill(columns[RiverTable.Column.BANK_RIGHT.ordinal()], (byte) RiverTable.BANK_AS_GROUND);
        }
        var table = RiverTable.of(v.start, v.x, v.z, columns,
            new int[]{0}, new byte[]{(byte) type}, new byte[]{-1});
        var form = new StoredForm(plain.header, plain.tiles, v).withRiverTable(table);
        form.header.read.valleySides = sides;
        return new FluvialReader(form);
    }

    private static BlockSample read(FluvialReader reader, int x, int z, double base) {
        var out = new BlockSample();
        reader.sampleForPlacement(x, z, base, out);
        return out;
    }

    @Test void aTaperedHeadLosesItsHighSideStepsButKeepsTheUpstreamScarpAndWater() {
        var plain = GateFixtures.flatForm(0, null, 0, 0, "bendAsymmetry", "1", "cliffBands", "1");
        var line = new GateFixtures.Drawn().at(100, AXIS, 90, 1.5).to(900, AXIS, 90, 3, 8);
        var v = GateFixtures.drawnVectors(plain, line);
        var form = new StoredForm(plain.header, plain.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.valleySides = true;
        form.header.read.headHollows = false;
        try (var reader = new FluvialReader(form)) {
            var before = read(reader, 100, AXIS + 4, 99);
            var water = read(reader, 100, AXIS, 99);
            var far = read(reader, 220, AXIS + 4, 99);
            form.header.read.headHollows = true;
            var side = read(reader, 100, AXIS + 4, 99);
            assertTrue(side.height < before.height);
            assertTrue(side.height >= 90);
            assertTrue(read(reader, 96, AXIS, 99).height > side.height);
            assertEquals(water.water, read(reader, 100, AXIS, 99).water);
            assertEquals(far.height, read(reader, 220, AXIS + 4, 99).height);
        }
    }

    @Test void wallsChangeSidesAlongAStraightCourseAndObeyTurns() {
        assertTrue(ValleySides.exposure(0.4, 100, 42, true) > 0.9);
        assertTrue(ValleySides.exposure(-0.4, 100, 42, true) < -0.9);
        try (var active = valley(true, 0, RiverTypes.POOL_RIFFLE);
             var off = valley(false, 0, RiverTypes.POOL_RIFFLE)) {
            double lowest = 0, highest = 0;
            for (int x = 200; x <= 800; x += 8) {
                double left = read(active, x, AXIS - 17, 126).height;
                double right = read(active, x, AXIS + 17, 126).height;
                assertTrue(left <= 126 && right <= 126);
                lowest = Math.min(lowest, left - right);
                highest = Math.max(highest, left - right);
            }
            // Both proposed walls exceed the free cut here. Their height difference
            // reaches the ground with the same shoulder weight on both sides.
            double u = 12 / RiverSection.sideReach(active.rp, 10);
            double retained = (1 - u) * (1 - u) * (1 + u);
            assertTrue(lowest / retained < -4 && highest / retained > 4);
            for (int z : new int[]{AXIS, AXIS + 4, AXIS + 32}) {
                var old = read(off, 440, z, 126);
                var now = read(active, 440, z, 126);
                assertEquals(old.water, now.water);
                assertEquals(old.bed, now.bed);
                assertEquals(old.height, now.height);
            }
            var shallow = read(active, 440, AXIS + 17, 99);
            double ordinary = read(off, 440, AXIS + 17, 99).height;
            assertEquals(Planform.smooth(1.0 / 8), shallow.sideShare, 1e-9);
            assertEquals(ordinary + shallow.sideShare * (99 - shallow.sideWide - ordinary), shallow.height, 1e-9);
        }
    }

    @Test void looseShoulderMeetsTheSandBarWithoutEasingRockOrGorges() {
        try (var r = valley(true, 0, RiverTypes.DESERT_GUEST)) {
            var table = r.v.table;
            java.util.Arrays.fill(table.causes, (byte) RiverTable.CAUSE_BAR);
            java.util.Arrays.fill(table.barLeft, (byte) 32);
            double bank = LooseBank.target(r, 0, 0.5, 104, AXIS - 7, 10, 2, 90, 94, 1);
            assertTrue(bank >= 90 && bank <= 90 + 2 * 2.0 / 3);
            table.types.type()[0] = RiverTypes.MEANDERING;
            assertEquals(90, LooseBank.target(r, 0, 0.5, 104, AXIS - 7, 10, 2, 90, 92, 0.02));
            table.types.type()[0] |= RiverTypes.GORGE;
            assertEquals(94, LooseBank.target(r, 0, 0.5, 104, AXIS - 7, 10, 2, 90, 94, 1));
            table.types.type()[0] = RiverTypes.BEDROCK;
            assertEquals(94, LooseBank.target(r, 0, 0.5, 104, AXIS - 7, 10, 2, 90, 94, 1));
        }
    }

    @Test void bothWallsClimbAwayFromTheWaterAcrossTheOldBank() {
        try (var active = valley(true, 255, RiverTypes.STEP_POOL);
             var old = valley(false, 255, RiverTypes.STEP_POOL)) {
            int x = 440;
            double level = read(active, x, AXIS, 120).water;
            double reach = RiverSection.sideReach(active.rp, 10);
            for (int bank : new int[]{2, 8, 15}) {
                double lower = Double.POSITIVE_INFINITY;
                for (int sign : new int[]{-1, 1}) {
                    int edge = AXIS + sign * 5;
                    assertEquals(level + bank, read(old, x, edge, level + bank).height);
                    double previous = level;
                    for (int d = 0; d < reach; d++) {
                        double ground = level + bank + Math.max(0, d - 1) * 1.25;
                        var column = read(active, x, edge + sign * d, ground);
                        String where = "bank=" + bank + " side=" + sign + " distance=" + d;
                        assertTrue(Double.isNaN(column.water), where);
                        assertTrue(column.height >= level + 1 && column.height <= ground, where);
                        if (d == 0) {
                            lower = Math.min(lower, column.height);
                            assertTrue(column.height <= level + 6, where);
                        }
                        assertTrue(column.height >= previous - 1, where + " from " + previous + " to " + column.height);
                        previous = column.height;
                    }
                }
                assertTrue(lower <= level + 2);
            }
        }
    }

    @Test void screeDriftsAndSteepensTowardTheWallWithinTheCutAllowance() {
        double mild = ValleySides.apron(10, -1, 24, 42);
        double steep = ValleySides.apron(10, 1, 24, 42);
        assertTrue(mild >= 8 && mild <= 18);
        assertTrue(steep >= 0 && steep <= 6);
        assertEquals(mild * 0.5, ValleySides.apron(6, -1, 24, 42));
        assertNotEquals(mild, ValleySides.apron(10, -1, 52, 42));
        double previous = 0, lastSlope = 0;
        for (int d = 1; d <= mild; d++) {
            double y = ValleySides.wall(d, 30, 35, mild, 1.5);
            assertTrue(y - previous > lastSlope && y - previous <= 0.7);
            lastSlope = y - previous;
            previous = y;
        }
        assertEquals(35, ValleySides.wall(30, 30, 35, mild, 1.5));
        for (double grade : new double[]{1.5, 3}) {
            double foot = ValleySides.wall(mild, 30, 35, mild, grade);
            assertEquals(grade * 2, ValleySides.wall(mild + 2, 30, 35, mild, grade) - foot, 1.0e-9);
        }
        try (var r = valley(true, 0, RiverTypes.POOL_RIFFLE)) {
            var north = read(r, 220, AXIS - 11, 117);
            var south = read(r, 220, AXIS + 11, 117);
            assertTrue(ColumnClass.place(north.columnClass) == ColumnClass.PLACE_SCREE
                || ColumnClass.place(south.columnClass) == ColumnClass.PLACE_SCREE);
        }
    }

    @Test void dryGroovesBranchAboveTheApronAndLeaveAGapBetweenGroups() {
        int grooves = 0, toes = 0;
        boolean inside = false, common = false;
        for (int x = 0; x < 190; x++) {
            double high = SideGullies.cut(0, x, 15, 14, 20.5, 44);
            double low = SideGullies.cut(0, x, 12.99, 14, 5.8, 44);
            if (high > 0 && !inside) grooves++;
            if (low > 0 && !common) toes++;
            inside = high > 0;
            common = low > 0;
            assertTrue(high >= 0 && high <= 2);
            if (x <= 30 || x >= 160) assertEquals(0, high);
            assertEquals(0, SideGullies.cut(0, x, 10, 14, 6, 44));
            assertEquals(0, SideGullies.cut(0, x, 15, 14, 12, 20));
        }
        assertEquals(3, grooves);
        assertEquals(2, toes);
        int marked = 0;
        try (var reader = valley(true, 0, RiverTypes.POOL_RIFFLE)) {
            var out = new BlockSample();
            for (int x = 150; x < 850; x++) for (int z = AXIS - 26; z <= AXIS + 26; z++) {
                reader.sampleForPlacement(x, z, 125, out);
                if ((out.columnClass & ColumnClass.GULLY) == 0) continue;
                marked++;
                assertTrue(Math.abs(z - AXIS) >= 15);
                assertTrue(Double.isNaN(out.water));
                assertEquals(0, RiverCurrent.at(reader, x, z, out));
            }
        }
        assertTrue(marked > 0);
    }

    @Test void onlyHardShelvesWithTwoBlocksOfRoomKeepTheirTurf() {
        var out = new BlockSample();
        double left = ValleySides.ledge(out, 10, 24, 90, 30, 4, 3, 20);
        assertEquals(ColumnClass.LEDGE, out.columnClass);
        assertEquals(left, ValleySides.ledge(out, 12, 24, 90, 30, 4, 3, 24));
        out.columnClass = 0;
        assertEquals(18, ValleySides.ledge(out, 10, 10, 90, 30, 6, 3, 18));
        // A partial shelf eases the grade but has no two-block tread to carry turf.
        double partial = 7 * 0.24;
        double shelf = 0.6 * 6 + 3 * (10 - 6 - partial);
        assertEquals(18 + Planform.smooth(partial - 1) * (shelf - 18),
            ValleySides.ledge(out, 10, 13, 90, 30, 6, 3, 18), 1e-9);
        assertEquals(0, out.columnClass);
        try (var reader = valley(true, 255, RiverTypes.BEDROCK)) {
            int widest = 0;
            for (int x = 140; x < 260; x += 4) {
                int span = 0;
                for (int z = AXIS + 6; z < AXIS + 28; z++) {
                    var sample = read(reader, x, z, 119);
                    span = (sample.columnClass & ColumnClass.LEDGE) == 0 ? 0 : span + 1;
                    widest = Math.max(widest, span);
                }
            }
            assertTrue(widest >= 2);
        }
    }

    @Test void snowKeepsTheOriginalSection() {
        try (var snowy = valley(true, 0, RiverTypes.SNOW);
             var active = valley(true, 0, RiverTypes.POOL_RIFFLE);
             var off = valley(false, 0, RiverTypes.POOL_RIFFLE)) {
            for (int z = AXIS + 6; z <= AXIS + 28; z++) {
                var original = read(off, 430, z, 126);
                var result = new BlockSample();
                active.sampleForPlacement(430, z, 126, result, true);
                assertEquals(original.height, result.height);
                assertEquals(original.columnClass, result.columnClass);
                assertEquals(original.height, read(snowy, 430, z, 126).height);
            }
        }
    }
}
