package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PoolLipsTest {
    @Test void theGradeOfARowDoesNotDependOnTheRowAskedBefore() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(64, 400, 92, 40).at(144, 400, 92, 40)
            .at(148, 400, 90, 40).at(320, 400, 90, 40);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverEdgesTest.meander(v.start, v.x, v.z);
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_POOL);
        table.deepBy[18] = 3;
        table.deepBy[23] = 7;
        try (var r = RiverEdgesTest.reader(RiverEdgesTest.river(flat, v, table), true, true)) {
            var shared = new RiverEdges();
            for (int step : new int[]{1, -1}) {
                for (int i = 20 - 6 * step; i != 20 + 7 * step; i += step) {
                    int bed = i + (i & 1);
                    assertEquals(PoolLips.grade(r, 0, bed, bed + 1, .25, new RiverEdges()),
                        PoolLips.grade(r, 0, bed, bed + 1, .25, shared));
                }
            }
        }
    }

    @Test void aPoolEndsSlantwiseTheWayTheDeepWaterCrosses() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        for (int key = 0; key < 3; key++) {
            int middle = 400 + 7 * key;
            var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, middle, 90, 24).to(960, middle, 90, 24, 16));
            Arrays.fill(v.depth, 3);
            var table = RiverEdgesTest.meander(v.start, v.x, v.z);
            // Rock, so that no shoal hides the line.
            Arrays.fill(table.grain, (byte) ColumnClass.GRAIN_ROCK);
            // Pools of 24 rows with a shallow of four between them, deep on either side in turn.
            for (int i = 0; i < table.rows(); i++) {
                int pool = i / 36, row = i % 36;
                double deep = Math.clamp(Math.min(row, 32 - row) / 6.0, 0, 1);
                table.deepBy[i] = (byte) Math.round(40 * deep);
                table.reach[i] = (byte) (deep == 0 ? ColumnClass.PLACE_RIFFLE : ColumnClass.PLACE_POOL);
                double side = row < 32 ? 1 : 1 - (row - 32) / 2.0;
                table.deepAt[i] = (byte) Math.round((pool % 2 == 0 ? 64 : -64) * side);
            }
            var form = RiverEdgesTest.river(flat, v, table);
            form.header.read.poolLips = form.header.read.riffleFronts = true;
            try (var r = RiverEdgesTest.reader(form, true, true)) {
                var out = new BlockSample();
                for (int pool = 1; pool < 5; pool++) {
                    double sumD = 0, sumX = 0, sumDX = 0, sumDD = 0;
                    int lanes = 0;
                    for (int d = -7; d <= 7; d++) {
                        int from = 64 + 4 * (36 * pool + 16), to = from + 4 * 18;
                        double low = 90, high = 0;
                        double[] bed = new double[to - from + 1];
                        for (int x = from; x <= to; x++) {
                            r.sampleForPlacement(x, middle + d, 120, out);
                            assertEquals(90, out.water);
                            bed[x - from] = out.bed;
                            low = Math.min(low, out.bed);
                            high = Math.max(high, out.bed);
                        }
                        // The last block that still lies in the lower half of its lane.
                        int end = bed.length - 1;
                        while (bed[end] > .5 * (low + high)) end--;
                        lanes++;
                        sumD += d;
                        sumX += end;
                        sumDX += d * end;
                        sumDD += d * d;
                    }
                    double slant = (sumDX - sumD * sumX / lanes) / (sumDD - sumD * sumD / lanes);
                    String seen = "river " + key + ", pool " + pool + ": its end lies " + slant + " blocks farther down for each block to the right";
                    System.out.println(seen);
                    assertTrue((pool % 2 == 0 ? slant : -slant) > .1, seen);
                }
            }
        }
    }

    @Test void aTenBlockScourUnderAThreeBlockRiffleShoalsWithoutMovingTheWater() {
        checkScour(false);
        checkScour(true);
    }

    private static void checkScour(boolean moved) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 400, 90, 40).to(340, 400, 90, 40, 20);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverTable.neutral(v, 1);
        table.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_RIFFLE);
        Arrays.fill(table.reach, 10, 51, (byte) ColumnClass.PLACE_POOL);
        Arrays.fill(table.deepBy, (byte) 64);
        Arrays.fill(table.deepAt, (byte) 35);
        var source = new StoredForm(flat.header, flat.tiles, v);
        var released = source.withRiverTable(table);
        var marked = source.withRiverTable(table);
        released.header.read.softWaters = marked.header.read.softWaters = moved;
        marked.header.read.set("poolLips", "1");
        assertFalse(released.header.read.asMap().containsKey("poolLips"));
        assertTrue(marked.header.read.copy().poolLips);
        try (var old = new FluvialReader(released); var shaped = new FluvialReader(marked)) {
            var section = new BlockSample();
            int a = lane(old, 137, 406, section), b = lane(old, 138, 406, section);
            assertEquals(7, bed(old, 137, a) - bed(old, 138, b), 1e-6);
            int centre = lane(shaped, 220, 406, section);
            double floor = bed(shaped, 220, centre);
            assertEquals(moved ? bed(old, 220, centre) : 80, floor, 1e-6);
            assertTrue(bed(shaped, 220, lane(shaped, 220, 394, section)) > floor);
            assertEquals(87, bed(shaped, 304, lane(shaped, 304, 406, section)), 1e-6);
            double slope = bed(shaped, 260, lane(shaped, 260, 406, section));
            assertTrue(slope > 80 && slope < 87);
            var before = new BlockSample();
            var after = new BlockSample();
            int left = Integer.MAX_VALUE, right = Integer.MIN_VALUE;
            for (int z = 379; z <= 421; z++) {
                int previous = 0, crest = -1;
                for (int x = 120; x <= 320; x++) {
                    int column = lane(shaped, x, z, section);
                    old.sampleForPlacement(x, column, 93, before);
                    shaped.sampleForPlacement(x, column, 93, after);
                    assertEquals(before.water, after.water);
                    assertEquals(before.columnClass, after.columnClass);
                    if (!Double.isFinite(after.water)) {
                        assertEquals(before.height, after.height);
                        previous = 0;
                        continue;
                    }
                    int y = (int) after.bed;
                    if (x > 120 && previous != 0) assertTrue(Math.abs(y - previous) <= 2, x + "," + z);
                    if (x > 220 && y == 87 && crest < 0) crest = x;
                    previous = y;
                }
                if (Math.abs(z - 406) <= 7) {
                    assertTrue(crest > 260 && crest <= 300);
                    left = Math.min(left, crest);
                    right = Math.max(right, crest);
                }
            }
            assertTrue(right - left >= 3, "The crest must cross several stations");
        }
    }

    // Follow each fixed fraction of the moved arm, including both banks.
    private static int lane(FluvialReader r, int x, int z, BlockSample scratch) {
        if (!r.rp.softWaters) return z;
        var section = RiverEdges.atArc(r, 0, x - 100, scratch);
        return 400 + (int) Math.round(section.centre() + (z - 400) * section.halfWidth() / 20);
    }

    private static double bed(FluvialReader reader, int x, int z) {
        var p = new BlockSample();
        reader.sampleForPlacement(x, z, 93, p);
        return p.bed;
    }
}
