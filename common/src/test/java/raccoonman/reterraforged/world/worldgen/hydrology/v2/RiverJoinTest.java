package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverJoinTest {
    private static StoredForm river(GateFixtures.Drawn... lines) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, lines);
        var table = RiverTable.neutral(v, 1);
        Arrays.fill(table.types.type(), (byte) RiverTypes.POOL_RIFFLE);
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_BED);
        return new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
    }

    private static StoredForm fall(int blocks, int width) {
        var line = new GateFixtures.Drawn().at(100, 400, 100, width).to(201, 400, 100, width, 8)
            .at(201.6, 400, 100.9 - blocks, width).to(300, 400, 100.9 - blocks, width, 8);
        var form = river(line);
        Arrays.fill(form.vectors.depth, 10);
        RiverSteps.finish(form);
        RiverRows.grade(form.vectors);
        return form;
    }

    @Test void brookCornersHaveOneBridgeInEitherDirection() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        for (int z : new int[]{255, 256}) {
            int end = z == 255 ? 256 : 255;
            var line = new GateFixtures.Drawn().at(255, z, 100, 3).at(255.5, 255.5, 100, 3)
                .at(256, end, 100, 3).at(255, z, 100, 3).at(255.875, end, 100, 3);
            var v = GateFixtures.drawnVectors(flat, line);
            for (int x = 255; x <= 256; x++) {
                for (int k = 255; k <= 256; k++) {
                    boolean wet = x == 256 || k == z;
                    assertEquals(wet, BrookPath.crosses(v, 0, x, k) || BrookPath.crosses(v, 1, x, k));
                    assertEquals(wet, BrookPath.crosses(v, 2, x, k));
                    // Just west of the same corner the other bridge carries the chord.
                    assertEquals(x == 255 || k == end, BrookPath.crosses(v, 3, x, k));
                }
            }
        }
    }

    @Test void brookCrossingKeepsItsWetFaceThroughABar() {
        brookCrossing(false);
        brookCrossing(true);
    }

    private static void brookCrossing(boolean enabled) {
        var form = river(new GateFixtures.Drawn().at(240, 240, 100, 3).at(272, 272, 100, 3));
        form.header.read.softWaters = true;
        form.header.read.waterfalls = enabled;
        var v = form.vectors;
        Arrays.fill(v.table.barLeft, (byte) (1 / RiverTable.FINE_BLOCKS));
        Arrays.fill(v.table.causes, (byte) RiverTable.CAUSE_SPIT);
        try (var reader = new FluvialReader(form)) {
            for (int direction : new int[]{1, -1}) {
                var out = new BlockSample();
                for (int i = -2; i <= 2; i++) {
                    int x = 256 + direction * i, z = x - 1;
                    double t = ChannelBanks.parameterOn(v, 0, x, z);
                    assertEquals(!enabled, RiverSection.landAt(reader, 0, t, x, z, out));
                    reader.sample(x, z, 150, out);
                    assertEquals(enabled, Double.isFinite(out.water));
                    if (enabled) {
                        assertEquals(100, out.water);
                        assertTrue(out.bed <= out.water - 1);
                        assertTrue((out.columnClass & ColumnClass.OPEN_WATER) != 0);
                    }
                    reader.sample(x, x, 150, out);
                    assertEquals(100, out.water);
                    reader.sample(x, z - 1, 150, out);
                    assertTrue(Double.isNaN(out.water));
                }
            }
        }
    }

    @Test void theLowBankOfABrookLiesAwayFromItsDeepLine() {
        var table = river(new GateFixtures.Drawn().at(100, 256, 100, 3).to(400, 256, 100, 3, 4)).vectors.table;
        for (int row = 0; row < table.deepAt.length; row++) table.deepAt[row] = (byte) (row < 37 ? 60 : -60);
        assertTrue(BrookCourse.low(table, 0, 20.5, false) && BrookCourse.low(table, 0, 60.5, true));
        assertFalse(BrookCourse.low(table, 0, 20.5, true) || BrookCourse.low(table, 0, 60.5, false));
        assertFalse(BrookCourse.low(table, 0, 36.5, false) || BrookCourse.low(table, 0, 36.5, true));
    }

    @Test void aStraightBrookKeepsBothBanksAndNarrowsOnlyAtItsRootsAndRock() {
        var trunk = new GateFixtures.Drawn().at(384, 128, 100, 10).to(384, 384, 100, 10, 8);
        var brook = new GateFixtures.Drawn().at(128, 256, 100, 3).to(384, 256, 100, 3, 8);
        for (boolean enabled : new boolean[]{false, true}) {
            var form = river(trunk, brook);
            form.header.read.softWaters = true;
            form.header.read.waterfalls = enabled;
            var v = form.vectors;
            v.receiving[1] = 0;
            v.end[1] = ChannelVectors.END_JOIN;
            int pool = v.table.start[1] + 128 / RiverTable.ROW_BLOCKS;
            v.table.phase[pool] = (byte) 128;
            v.table.causes[pool - 3] = RiverTable.CAUSE_ROOTS;
            v.table.causes[pool + 3] = RiverTable.CAUSE_ROCK << RiverTable.CAUSE_RIGHT_SHIFT;
            try (var reader = new FluvialReader(form)) {
                var out = new BlockSample();
                int masks = 0;
                for (int x = 160; x <= 384; x++) {
                    reader.sample(x, 256, 150, out);
                    assertEquals(100, out.water);
                    if (x > 376) continue;
                    reader.sample(x, 255, 150, out);
                    int sides = Double.isFinite(out.water) ? 1 : 0;
                    reader.sample(x, 257, 150, out);
                    if (Double.isFinite(out.water)) sides |= 2;
                    if (x == 244) assertEquals(2, sides);
                    if (x == 268) assertEquals(1, sides);
                    if (x == 256 || x == 376) assertEquals(3, sides);
                    if (Math.abs(x - 256) > 20) masks |= 1 << sides;
                }
                assertEquals(8, masks);
            }
        }
    }

    @Test void aTenBlockHoleRisesToRockAcrossTheLipAndKeepsThePoolBelowIt() {
        var form = fall(4, 16);
        var reader = new FluvialReader(form.header, form.source(), form.vectors);
        var out = new BlockSample();
        for (int z = 393; z <= 407; z++) {
            reader.sample(201, z, 65, out);
            assertTrue(ColumnClass.sill(out.columnClass));
            assertTrue(out.water - out.bed >= 1 && out.water - out.bed <= 2);
        }
        var rows = form.vectors.table;
        for (int i = 1; i <= 25; i++) {
            assertTrue((rows.deepBy[i - 1] - rows.deepBy[i]) * RiverTable.FINE_BLOCKS <= RiverTable.ROW_BLOCKS);
        }
        reader.sample(208, 400, 150, out);
        assertTrue(out.water - out.bed >= 5);
        var single = fall(1, 16);
        new FluvialReader(single.header, single.source(), single.vectors).sample(201, 400, 150, out);
        assertTrue(out.water - out.bed <= 3);
        assertFalse(ColumnClass.sill(out.columnClass));
    }

    @Test void tributaryAndReturningArmMeetTheDeepBedWithoutAWall() {
        var trunk = new GateFixtures.Drawn().at(100, 400, 100, 24).to(500, 400, 100, 24, 10);
        var side = new GateFixtures.Drawn().at(200, 300, 100, 5).to(200, 400, 100, 5, 6);
        var arm = new GateFixtures.Drawn().at(300, 400, 100, 5).to(300, 480, 100, 5, 6)
            .to(400, 480, 100, 5, 6).to(400, 400, 100, 5, 6);
        var form = river(trunk, side, arm);
        var v = form.vectors;
        Arrays.fill(v.depth, 0, v.start[1], 10);
        for (int i = 1; i <= 2; i++) {
            v.receiving[i] = 0;
            v.end[i] = ChannelVectors.END_JOIN;
        }
        var reader = new FluvialReader(form.header, form.source(), v);
        var out = new BlockSample();
        for (int x : new int[]{200, 300, 400}) {
            double previous = 98;
            for (int d = 16; d >= 0; d--) {
                reader.sample(x, 400 + (x == 200 ? -d : d), 150, out);
                assertEquals(100, out.water);
                assertTrue(previous >= out.bed && previous - out.bed <= 1);
                previous = out.bed;
            }
            assertEquals(90, previous);
        }
        int pin = RiverJoin.contact(v, 0, v.start[2] - 1);
        var banks = RiverEdges.at(reader, pin, 0, out);
        assertEquals(-12, banks.left());
        assertEquals(12, banks.right());
        assertEquals(.75, banks.ratio(-9));
        assertEquals(0, banks.ratio(0));
    }

    @Test void theParentRunsOutAtTheSubmergedRimOnlyOnMarkedLand() {
        double side = 9 - 8 * Math.pow(0.6, 4);
        double parent = 9 - 8 * Math.pow(0.9, 4);
        double weight = 20.0 / 27;
        assertEquals(4.8432, side + weight * (parent - side), 1e-12);

        // The reader also grades the tributary towards the nine-block centre before borrowing the parent.
        double graded = side + 0.352 * (9 - side);
        assertEquals(4.9378176, graded + weight * (parent - graded), 1e-12);
        // Four blocks from the 6/10 handoff to the bank, one left at z=391.
        // A cubic at one quarter retains 5/32 of the 3.390336-block lift.
        double eased = weight * 5 / 32;
        assertEquals(7.7984136, graded + eased * (parent - graded), 1e-12);
        for (boolean soft : new boolean[]{false, true}) {
            var trunk = new GateFixtures.Drawn().at(100, 400, 100, 20).to(500, 400, 100, 20, 10);
            var branch = new GateFixtures.Drawn().at(200, 300, 100, 20).to(200, 400, 100, 20, 10);
            var form = river(trunk, branch);
            form.header.read.softWaters = soft;
            Arrays.fill(form.vectors.depth, 9);
            form.vectors.receiving[1] = 0;
            form.vectors.end[1] = ChannelVectors.END_JOIN;
            var reader = new FluvialReader(form.header, form.source(), form.vectors);
            var out = new BlockSample();
            for (int x : new int[]{194, 206}) {
                reader.sample(x, 391, 150, out);
                assertEquals(100, out.water);
                assertEquals(100 - graded - (soft ? eased : weight) * (parent - graded), out.bed, 1e-8);
                assertEquals(soft ? 92 : 95, Math.floor(out.bed));
                reader.sample(x, 390, 150, out);
                assertEquals(100 - graded, out.bed, 1e-8);
                assertEquals(91, Math.floor(out.bed));
                if (soft) {
                    double previous = out.bed;
                    for (int z = 391; z <= 394; z++) {
                        reader.sample(x, z, 150, out);
                        assertEquals(100, out.water);
                        assertTrue(Math.abs(previous - out.bed) <= 1);
                        previous = out.bed;
                    }
                    assertEquals(100 - side, previous, 1e-8);
                }
            }
        }
    }

    @Test void theSubmergedRimContinuesPastAStepOrADropWithoutAnotherEdge() {
        for (boolean drop : new boolean[]{false, true}) {
            try (var old = flank(false, drop); var soft = flank(true, drop)) {
                var a = new BlockSample();
                var b = new BlockSample();
                double previous = 0;
                int oldTop = 0, newTop = 0;
                for (int x = 188; x <= 199; x++) {
                    // The arm runs parallel for the last twelve samples. Both ratios stay at .6 and .9.
                    old.sample(x, 391, 150, a);
                    soft.sample(x, 391, 150, b);
                    assertEquals(1, b.stream);
                    assertEquals(100, a.water);
                    assertEquals(a.water, b.water);
                    double change = a.bed - b.bed;
                    int before = (int) Math.floor(a.bed), after = (int) Math.floor(b.bed);
                    if (x > 188) {
                        assertTrue(Math.abs(change - previous) <= 1, "Added step at " + x);
                        assertTrue(Math.abs(after - newTop) <= Math.max(1, Math.abs(before - oldTop)), "Bed at " + x);
                    }
                    assertEquals(3.390336 * 27 / 32, change, 1e-8);
                    previous = change;
                    oldTop = before;
                    newTop = after;
                }
            }
        }
    }

    private static FluvialReader flank(boolean soft, boolean drop) {
        double upstream = drop ? 102 : 100;
        var trunk = new GateFixtures.Drawn().at(100, 400, upstream, 20).at(180, 400, upstream, 20)
            .at(200, 400, 100, 20).to(500, 400, 100, 20, 10);
        var side = new GateFixtures.Drawn().at(100, 397, 100, 20).to(200, 397, 100, 20, 10).at(200, 400, 100, 20);
        var form = river(trunk, side);
        form.header.read.softWaters = soft;
        var v = form.vectors;
        Arrays.fill(v.depth, 9);
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        if (!drop) v.table.reach[100 / RiverTable.ROW_BLOCKS] = ColumnClass.PLACE_STEP;
        return new FluvialReader(form);
    }

    @Test void aLevelRockRapidStillDescendsIntoTheReceiver() {
        var trunk = new GateFixtures.Drawn().at(100, 400, 100.35, 9).to(300, 400, 100.35, 9, 10);
        var side = new GateFixtures.Drawn().at(200, 374, 103, 3.6).at(200, 384, 103, 3.6)
            .at(200, 385, 100.35, 3.6).to(200, 400, 100.35, 3.6, 8);
        var form = river(trunk, side);
        var v = form.vectors;
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        Arrays.fill(v.depth, 0, v.start[1], 4);
        var rows = v.table;
        int end = rows.start[2];
        for (int i = end - 2; i < end; i++) {
            rows.reach[i] = ColumnClass.PLACE_STEP;
            rows.grain[i] = ColumnClass.GRAIN_ROCK | ColumnClass.STRENGTH_MAX << RiverTable.GRAIN_STRENGTH_SHIFT;
            rows.deepBy[i] = -7;
        }
        var reader = new FluvialReader(form.header, form.source(), v);
        var out = new BlockSample();
        int previous = 98;
        for (int z = 385; z <= 400; z++) {
            reader.sample(200, z, 150, out);
            int floor = (int) Math.floor(out.bed);
            assertTrue(previous >= floor && previous - floor <= 1);
            previous = floor;
        }
        assertEquals(96, previous);
    }

    @Test void waterAndRockFollowTheNotchesInsideTheSealedBanks() {
        waterAndRockFollowTheNotches(false);
        waterAndRockFollowTheNotches(true);
    }

    // Released land has two to four notches of two or four blocks. Later land has one, up to a row long.
    private static void waterAndRockFollowTheNotches(boolean soft) {
        for (int width : new int[]{8, 24}) {
            var form = fall(4, width);
            form.header.read.softWaters = soft;
            var reader = new FluvialReader(form.header, form.source(), form.vectors);
            var out = new BlockSample();
            int lobes = 0;
            boolean cut = false;
            for (int z = 401 - width / 2; z < 400 + width / 2; z++) {
                double high = 100, lip = -1;
                for (int x = 196; x <= 203; x++) {
                    reader.sample(x, z, 150, out);
                    assertTrue(out.water <= high);
                    if (out.water == 100) {
                        lip = x;
                        if (x >= 200) assertTrue(ColumnClass.sill(out.columnClass));
                    }
                    high = out.water;
                }
                assertTrue(lip >= 201 - (width < 20 && !soft ? 2 : RiverTable.ROW_BLOCKS) && lip <= 201);
                if (lip < 201 && !cut) lobes++;
                cut = lip < 201;
            }
            if (soft) assertEquals(1, lobes);
            else assertTrue(lobes >= 2 && lobes <= 4);
            for (int side : new int[]{-1, 1}) {
                reader.sample(201, 400 + side * width / 2, 150, out);
                assertTrue(Double.isNaN(out.water));
                assertTrue(out.height >= 100);
            }
        }
    }
}
