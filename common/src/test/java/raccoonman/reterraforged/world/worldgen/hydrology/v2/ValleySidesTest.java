package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ValleySidesTest {
    @Test void thePlungeWearsOneBankFartherBackButLeavesAQuietShelfAlone() {
        double left = FallLip.bench(false, 57, 102, 5, 20, 32);
        double right = FallLip.bench(true, 57, 102, 5, 20, 32);
        assertEquals(14, left + right, 1e-9);
        assertNotEquals(left, right);
        assertEquals(5, FallLip.bench(true, 57, 102, 5, 2, 32));
    }

    private static final int AXIS = 400;

    private static FluvialReader valley(boolean sides, int rock, int type) {
        return valley(sides, rock, type, RiverPieces.softWaters());
    }

    private static FluvialReader valley(boolean sides, int rock, int type, boolean moving) {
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
        form.header.read.softWaters = moving;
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

    @Test void theHollowOfAHeadRunsOnAcrossWornGround() {
        int line = AXIS + 4;
        for (int producer : new int[]{34, StoredForm.WATERFALLS_PRODUCER}) {
            var form = head(false);
            var worn = head(true);
            form.header.read.forProducer(producer);
            worn.header.read.forProducer(producer);
            try (var plain = new FluvialReader(form); var marked = new FluvialReader(worn)) {
                double standing = Math.abs(read(marked, 104, line, 110).height - read(marked, 104, line - 1, 110).height);
                if (producer < StoredForm.WATERFALLS_PRODUCER) {
                    // A stored landmass keeps its wall.
                    assertTrue(standing >= 3, standing + " blocks across the line");
                    continue;
                }
                assertTrue(standing < 3, standing + " blocks across the line");
                for (int z = AXIS - 20; z <= AXIS + 24; z++) for (int x = 80; x <= 130; x++) {
                    var a = read(plain, x, z, 110);
                    var b = read(marked, x, z, 110);
                    assertEquals(a.water, b.water);
                    // Only the low rim right beside the water still asks for the mark.
                    assertEquals(a.height, b.height, 1, x + "," + z);
                }
            }
        }
    }

    @Test void theHollowOfAHeadNeedsNoWriteMarkBesideTheRiver() {
        for (int producer : new int[]{34, StoredForm.WATERFALLS_PRODUCER}) {
            var marked = markedHead(false, 3);
            var alone = markedHead(true, 3);
            marked.header.read.forProducer(producer);
            alone.header.read.forProducer(producer);
            try (var whole = new FluvialReader(marked); var narrow = new FluvialReader(alone)) {
                // Nine blocks from the source, square to the river. The nodes there carry no mark.
                double side = read(narrow, AXIS - 6, AXIS + 6, 99).height;
                if (producer < StoredForm.WATERFALLS_PRODUCER) {
                    assertEquals(99, side, "a stored landmass keeps its square");
                    continue;
                }
                assertTrue(side <= 96, "nine blocks beside the source the ground stands at " + side);
                for (int dz = -10; dz <= 10; dz++) for (int dx = -10; dx <= 10; dx++) {
                    if (dx * dx + dz * dz > 100) continue;
                    var a = read(whole, AXIS + dx, AXIS + dz, 99);
                    var b = read(narrow, AXIS + dx, AXIS + dz, 99);
                    assertEquals(a.water, b.water);
                    assertEquals(a.height, b.height, 1, dx + "," + dz);
                }
                // Farther off the ground outside the mark is not touched.
                for (int d = 25; d <= 60; d += 5) {
                    assertEquals(99, read(narrow, AXIS - d, AXIS, 99).height);
                    assertEquals(99, read(narrow, AXIS, AXIS - d, 99).height);
                }
            }
        }
    }

    @Test void aSpringInAMeadowLiesInAShallowHollowWithoutAWall() {
        try (var r = new FluvialReader(spring(100, AXIS))) {
            // The water stands at 90, the meadow two and a half blocks higher.
            assertTrue(read(r, 95, AXIS, 92.6).height < 92, "five blocks behind the source: " + read(r, 95, AXIS, 92.6).height);
            for (int[] way : new int[][]{{-1, 0}, {0, -1}, {0, 1}, {-1, 1}, {-1, -1}}) {
                double before = Double.NaN;
                for (int d = 0; d <= 26; d++) {
                    var out = read(r, 100 + d * way[0], AXIS + d * way[1], 92.6);
                    if (!Double.isNaN(out.water)) continue;
                    double top = Math.floor(out.height);
                    if (!Double.isNaN(before)) assertTrue(Math.abs(top - before) <= 1, "a step from " + before + " to " + top + ", " + d + " blocks off");
                    before = top;
                }
                assertEquals(92, before);
            }
        }
    }

    @Test void theWallBehindASpringIsAsHighAsItsSlopeMakesIt() {
        try (var r = new FluvialReader(spring(100, AXIS))) {
            double last = 0;
            for (double slope : new double[]{0.1, 0.3, 0.6, 0.9}) {
                double floor = read(r, 95, AXIS, 91 + 5 * slope).height;
                assertTrue(floor < 92, "five blocks behind the source the ground stands at " + floor + " on a slope of " + slope);
                double steepest = 0;
                for (int d = 5; d <= 24; d++) {
                    double rise = read(r, 98 - d, AXIS, 91 + (d + 2) * slope).height - read(r, 100 - d, AXIS, 91 + d * slope).height;
                    steepest = Math.max(steepest, rise / 2);
                }
                assertTrue(steepest > last, slope + ": " + steepest + " after " + last);
                if (slope <= 0.1) assertTrue(steepest < 0.5, "a wall on nearly flat ground: " + steepest);
                if (slope >= 0.6) assertTrue(steepest > 1, "no wall on a slope: " + steepest);
                last = steepest;
            }
        }
    }

    @Test void springsAreOfManySizesAndLongerDownTheValley() {
        double least = 99, most = 0;
        int allDown = 0, allBehind = 0;
        for (int i = 0; i < 16; i++) {
            int x = 100 + 7 * i, z = AXIS + 3 * i;
            var form = spring(x, z);
            try (var with = new FluvialReader(form)) {
                int behind = 0, down = 0;
                for (int d = 2; d <= 40; d++) {
                    form.header.read.headHollows = false;
                    double a = read(with, x - d, z, 98).height, b = read(with, x + d, z + 6, 98).height;
                    form.header.read.headHollows = true;
                    if (a - read(with, x - d, z, 98).height > .25) behind = d;
                    if (b - read(with, x + d, z + 6, 98).height > .25) down = d;
                }
                // The ground gives way unevenly, so one hollow alone need not be the longer one down the valley.
                allDown += down;
                allBehind += behind;
                least = Math.min(least, behind);
                most = Math.max(most, behind);
            }
        }
        assertTrue(allDown > 1.25 * allBehind, "down the valley " + allDown + ", behind the sources " + allBehind);
        assertTrue(most >= least + 4, "all springs are alike: " + least + " to " + most);
        assertTrue(least >= 6 && most <= 17, least + " to " + most);
    }

    /** A brook of new land that begins 1.5 wide with its water at 90 and runs to the east. */
    private static StoredForm spring(int x, int z) {
        var plain = GateFixtures.flatForm(0, null, 0, 0, "bendAsymmetry", "1", "cliffBands", "1");
        var line = new GateFixtures.Drawn().at(x, z, 90, 1.5).to(900, z, 90, 3, 8);
        var v = GateFixtures.drawnVectors(plain, line);
        var form = new StoredForm(plain.header, plain.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.forProducer(StoredForm.WATERFALLS_PRODUCER);
        form.header.read.valleySides = form.header.read.headHollows = true;
        return form;
    }

    @Test void theSideOfABrookNeedsNoWriteMarkEither() {
        for (int producer : new int[]{34, StoredForm.WATERFALLS_PRODUCER}) {
            var marked = markedHead(false, 14);
            var alone = markedHead(true, 14);
            marked.header.read.forProducer(producer);
            alone.header.read.forProducer(producer);
            try (var whole = new FluvialReader(marked); var narrow = new FluvialReader(alone)) {
                double most = 0;
                String where = "";
                // Rows square to the river where it is 6 to 11 wide.
                for (int along = 120; along <= 230; along++) for (int off = -36; off <= 36; off++) {
                    int x = AXIS + along + off, z = AXIS + along - off;
                    var a = read(whole, x, z, 112);
                    var b = read(narrow, x, z, 112);
                    assertEquals(a.water, b.water);
                    assertTrue(b.height <= 112);
                    if (Math.abs(a.height - b.height) > most) {
                        most = Math.abs(a.height - b.height);
                        where = x + "," + z + ": " + a.height + " and " + b.height;
                    }
                }
                if (producer < StoredForm.WATERFALLS_PRODUCER) assertTrue(most > 3, "a stored landmass keeps its walls, " + where);
                else assertTrue(most <= 1, where);
            }
        }
    }

    @Test void aSideOfLessThanABlockChangesNothingOutsideTheMark() {
        var before = markedHead(true, 14);
        var after = markedHead(true, 14);
        before.header.read.forProducer(34);
        after.header.read.forProducer(StoredForm.WATERFALLS_PRODUCER);
        try (var old = new FluvialReader(before); var now = new FluvialReader(after)) {
            // A meadow hardly above the water. No side of it is worth a block.
            for (double base = 90.5; base < 93.5; base += .4) {
                for (int along = 60; along <= 230; along += 3) for (int off = -24; off <= 24; off++) {
                    int x = AXIS + along + off, z = AXIS + along - off;
                    int i = (int) Math.floor(x / GateFixtures.FLAT_SPACING + .5), j = (int) Math.floor(z / GateFixtures.FLAT_SPACING + .5);
                    if (i == j) continue;
                    var a = read(old, x, z, base);
                    var b = read(now, x, z, base);
                    String where = x + "," + z + " over " + base;
                    assertEquals(a.water, b.water, where);
                    assertTrue(b.height <= a.height, where + ": from " + a.height + " to " + b.height);
                    // The old toe beside the water may already have taken part of what the side takes.
                    if (b.sideCut < 1) assertEquals(a.height, b.height, where);
                }
            }
        }
    }

    /** A river that starts on a plain and runs along the diagonal of the lattice, as at 20280 / 16296 of seed 42. */
    private static StoredForm markedHead(boolean courseOnly, double width) {
        var plain = GateFixtures.flatForm(0, null, 0, 0, "bendAsymmetry", "1", "cliffBands", "1");
        int n = GateFixtures.FLAT_N, node = (int) (AXIS / GateFixtures.FLAT_SPACING);
        byte[] flags = new byte[n * n], marks = new byte[n * n];
        float[] surface = new float[n * n];
        java.util.Arrays.fill(flags, (byte) StoredForm.OWNED);
        java.util.Arrays.fill(surface, 300);
        if (courseOnly) for (int i = node; i < node + 40; i++) marks[i * n + i] = StoredForm.WRITE_SUPPORT;
        else java.util.Arrays.fill(marks, (byte) StoredForm.WRITE_SUPPORT);
        var tiles = StoredForm.buildTiles(plain.header, new float[n * n], surface, flags, new short[n * n], new byte[n * n], null, marks);
        var line = new GateFixtures.Drawn().at(AXIS, AXIS, 90, 1.5).to(AXIS + 312, AXIS + 312, 90, width, 8);
        var v = GateFixtures.drawnVectors(plain, line);
        var form = new StoredForm(plain.header, tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.valleySides = form.header.read.headHollows = form.header.read.confinedTerrainWrites = true;
        return form;
    }

    /** A source on a slope. All nodes on one side of it, from 8 blocks on, have been worn down. */
    private static StoredForm head(boolean worn) {
        var plain = GateFixtures.flatForm(0, null, 0, 0, "bendAsymmetry", "1", "cliffBands", "1");
        if (worn) {
            for (var tile : plain.tiles) for (int i = 0; i < tile.flags.length; i++) {
                int row = tile.tz * StoredForm.TILE + i / StoredForm.EDGE - StoredForm.APRON_LO;
                if (row * GateFixtures.FLAT_SPACING >= AXIS + 8) tile.flags[i] |= StoredForm.WALL;
            }
        }
        var line = new GateFixtures.Drawn().at(100, AXIS, 90, 1.5).to(900, AXIS, 90, 3, 8);
        var v = GateFixtures.drawnVectors(plain, line);
        var form = new StoredForm(plain.header, plain.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.valleySides = form.header.read.headHollows = true;
        return form;
    }

    @Test void wallsChangeSidesAlongAStraightCourseAndObeyTurns() {
        assertTrue(ValleySides.exposure(0.4, 100, 42, true) > 0.9);
        assertTrue(ValleySides.exposure(-0.4, 100, 42, true) < -0.9);
        for (boolean moving : new boolean[]{false, true}) try (
                var active = valley(true, 0, RiverTypes.POOL_RIFFLE, moving);
                var off = valley(false, 0, RiverTypes.POOL_RIFFLE, moving)) {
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
            // The outermost wet column used to be four blocks from the axis.
            int lastWet = moving ? (int) Math.ceil(RiverEdges.atArc(off, 0, 340, new BlockSample()).right()) - 1 : 4;
            assertEquals(90, read(off, 440, AXIS + lastWet, 126).water);
            assertTrue(Double.isNaN(read(off, 440, AXIS + lastWet + 1, 126).water));
            for (int z : new int[]{AXIS, AXIS + lastWet, AXIS + 32}) {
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

    @Test void theGroovesOfOneBankAreNotThoseOfTheOther() {
        // One number drew both banks before. The right one keeps it, the left one has its own now.
        for (int side : new int[]{1, -1}) {
            int before = 0, after = 0, same = 0;
            for (int x = 150; x < 850; x++) {
                boolean old = groove(x, side, false), now = groove(x, side, true);
                if (old) before++;
                if (now) after++;
                if (old && now) same++;
            }
            String found = "side " + side + ": " + before + " rows before, " + after + " now, " + same + " in both";
            assertTrue(before > 20 && after > 20, found);
            if (side > 0) assertTrue(same == before && same == after, found);
            else assertTrue(same < before / 2, found);
        }
    }

    private static boolean groove(int x, int side, boolean fresh) {
        try (var reader = valley(true, 0, RiverTypes.POOL_RIFFLE)) {
            reader.rp.gradedFills = fresh;
            for (int d = 15; d <= 26; d++) {
                if ((read(reader, x, AXIS + side * d, 125).columnClass & ColumnClass.GULLY) != 0) return true;
            }
            return false;
        }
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
