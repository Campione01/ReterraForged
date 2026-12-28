package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class RiverIslandsTest {
    private static final int START = 96, AXIS = 240, WATER = 90;

    @Test void braidedBarsStaggerTheirTailsAndLeaveFourBlocksInEveryArm() {
        var line = new GateFixtures.Drawn().at(START, AXIS, 99, 44).to(936, AXIS, WATER, 44, 8);
        var table = river(RiverTypes.BRAIDED, line).vectors.table;
        assertNotNull(table.island2Half);
        int bars = 0, overlaps = 0, previous = -1, end = -1;
        boolean previousRight = false;
        var lengths = new java.util.HashSet<Integer>();
        var spans = new java.util.HashSet<Double>();
        for (int row = 1; row < table.rows() - 1; row++) {
            boolean left = table.islandHalf[row] != 0, right = table.island2Half[row] != 0;
            boolean newLeft = left && table.islandHalf[row - 1] == 0;
            boolean newRight = right && table.island2Half[row - 1] == 0;
            assertFalse(newLeft && newRight);
            assertFalse(left && right && table.islandHalf[row + 1] == 0 && table.island2Half[row + 1] == 0);
            if (newLeft || newRight) {
                byte[] widths = newLeft ? table.islandHalf : table.island2Half;
                int last = row, peak = row;
                while (widths[last + 1] != 0) {
                    last++;
                    if (widths[last] > widths[peak]) peak = last;
                }
                int length = (last - row) * RiverTable.ROW_BLOCKS;
                double width = 2 * widths[peak] * RiverTable.ISLAND_HALF_BLOCKS;
                assertTrue(width >= 8 && width <= 18);
                assertTrue(length >= 30 && length <= 80);
                assertTrue(length >= 3 * width && length <= 5 * width);
                assertTrue(peak - row < last - peak);
                for (int i = row; i < peak; i++) assertTrue(widths[i] <= widths[i + 1]);
                for (int i = peak; i < last; i++) assertTrue(widths[i] >= widths[i + 1]);
                if (row <= end) {
                    assertNotEquals(previousRight, newRight);
                    assertTrue(3 * (row - previous) >= 2 * (end - previous));
                    assertTrue(row < end && last > end);
                    overlaps++;
                }
                previous = row;
                previousRight = newRight;
                end = last;
                bars++;
                lengths.add(length);
                spans.add(width);
            }
            for (double at = row; at < row + 1; at += 0.25) {
                checkArm(table, at, 22, -22);
                checkArm(table, at, 22, 22);
                if ((left || table.islandHalf[row + 1] != 0) && (right || table.island2Half[row + 1] != 0)) {
                    double a = middle(table.islandAt, at), b = middle(table.island2At, at);
                    assertTrue(a < b);
                    checkArm(table, at, 22, (a + b) * 0.5);
                }
            }
        }
        assertTrue(bars > 3 && overlaps > 0);
        assertTrue(lengths.size() > 1 && spans.size() > 1);
    }

    private static double middle(byte[] centers, double at) {
        int i = (int) at;
        return (centers[i] + (at - i) * (centers[i + 1] - centers[i])) * RiverTable.ISLAND_AT_BLOCKS;
    }

    private static void checkArm(RiverTable table, double at, double half, double across) {
        double left = RiverSection.edge(table, 0, at, half, across, false);
        double right = RiverSection.edge(table, 0, at, half, across, true);
        assertTrue(right - left >= 4);
        assertTrue(Math.ceil(right) - Math.floor(left) - 1 >= 4);
    }

    @Test void aSwampCanDivideBelowTwentyFourAndOnlyOpenArmsCarryTheCurrent() {
        var form = river(RiverTypes.ANASTOMOSING, straight(20));
        var table = form.vectors.table;
        var out = new BlockSample();
        int flowing = 0;
        try (var reader = new FluvialReader(form)) {
            for (int row = 0; row < table.rows(); row++) {
                if (table.islandHalf[row] == 0 || table.reach[row] == ColumnClass.PLACE_POOL) continue;
                int x = START + row * RiverTable.ROW_BLOCKS;
                int z = AXIS + (int) Math.round(table.islandAt[row] * RiverTable.ISLAND_AT_BLOCKS);
                assertEquals(0, RiverCurrent.at(reader, x, z, out));
                assertEquals(BlockSample.BANK, out.landform);
                assertTrue(Double.isNaN(out.water));
                for (int side : new int[] {-1, 1}) {
                    checkArm(table, row, 10, 9 * side);
                    // Roots and rock can stand in the outer blocks of an arm.
                    int middle = AXIS + (int) Math.round(0.5 * (RiverSection.edge(table, 0, row, 10, 9 * side, false)
                        + RiverSection.edge(table, 0, row, 10, 9 * side, true)));
                    byte current = RiverCurrent.at(reader, x, middle, out);
                    assertNotEquals(0, current);
                    assertEquals(WATER, out.water);
                    assertEquals(current, RiverCurrent.planned(reader, x, middle, WATER, table.reach[row], out));
                }
                flowing++;
            }
        }
        assertTrue(flowing > 0);
    }

    @Test void theWholeDepositStaysUnderWaterWhenTooShortTooNarrowOrPinchedBetweenRows() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var narrow = new GateFixtures.Drawn().at(START, AXIS, WATER, 24)
            .to(START + 42, AXIS, WATER, 24, 4).at(START + 43, AXIS, WATER, 12).at(START + 44, AXIS, WATER, 24)
            .to(START + 92, AXIS, WATER, 24, 4);
        var pinch = GateFixtures.drawnVectors(flat, narrow);
        var shortReach = GateFixtures.drawnVectors(flat, straight(24));
        var medium = GateFixtures.drawnVectors(flat, straight(23));
        var wide = GateFixtures.drawnVectors(flat, straight(24));
        checkSite(flat, pinch, 20, false);
        checkSite(flat, shortReach, 6, false);
        checkSite(flat, medium, 20, false);
        checkSite(flat, wide, 20, true);
    }

    @Test void moderateRiversCanCarryOneDryBarAndTwoBoatPassages() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        checkSite(flat, GateFixtures.drawnVectors(flat, straight(17)), 20, false, true);
        for (int width = 18; width < 24; width++) {
            checkSite(flat, GateFixtures.drawnVectors(flat, straight(width)), 20, true, true);
        }
    }

    private static void checkSite(StoredForm flat, ChannelVectors v, int rows, boolean dry) {
        checkSite(flat, v, rows, dry, false);
    }

    private static void checkSite(StoredForm flat, ChannelVectors v, int rows, boolean dry, boolean middleBars) {
        var table = RiverTable.neutral(v, 1);
        var deposits = new RiverIslands(table, v, 42, middleBars);
        var rhythm = new RiverRhythm(42);
        rhythm.shape = 0.6;
        int q = 0;
        for (int row = 1; row <= rows; row++) {
            double at = START + row * RiverTable.ROW_BLOCKS;
            while (v.x[q + 1] <= at) q++;
            double width = RiverSection.width(v, q, (at - v.x[q]) / (v.x[q + 1] - v.x[q]));
            deposits.include(row, q, RiverTypes.MEANDERING, width, 0, rhythm, true, false);
        }
        deposits.finish();
        int x = START + rows / 2 * RiverTable.ROW_BLOCKS;
        var out = new BlockSample();
        try (var reader = new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table))) {
            reader.sample(x, AXIS, WATER + 2, out);
            assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(out.columnClass));
            if (dry) {
                assertEquals(BlockSample.BANK, out.landform);
                assertTrue(Double.isNaN(out.water));
                assertTrue(out.height >= WATER);
                for (double at = 1; at < rows; at += 0.25) {
                    double half = v.width[0] * 0.5;
                    checkArm(table, at, half, -half);
                    checkArm(table, at, half, half);
                }
            } else {
                assertEquals(BlockSample.CHANNEL, out.landform);
                assertEquals(WATER, out.water);
                assertEquals(WATER - 1, out.bed);
                assertEquals(0, RiverCurrent.at(reader, x, AXIS, out));
                for (byte half : table.islandHalf) assertEquals(0, half);
            }
        }
    }

    @Test void steepDryMouthAndGorgeReachesDoNotGrowIslands() {
        for (int kind : new int[] {RiverTypes.STEP_POOL, RiverTypes.BEDROCK, RiverTypes.KARST, RiverTypes.WADI,
                RiverTypes.MOUTH, RiverTypes.MEANDERING | RiverTypes.GORGE}) {
            var table = river(kind, straight(36)).vectors.table;
            for (byte half : table.islandHalf) assertEquals(0, half);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void theExposedBarAndTheShallowWaterMeetTheBankGraduallyAtBothEnds(int sign) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, straight(40));
        var table = RiverTable.neutral(v, flat.header.read.freeboard);
        byte[] widths = sign > 0 ? table.barRight : table.barLeft;
        int shift = sign > 0 ? RiverTable.CAUSE_RIGHT_SHIFT : 0;
        int first = 9, last = 27, peak = 12;
        Arrays.fill(widths, first - 5, last + 6, (byte) (8 / RiverTable.FINE_BLOCKS));
        Arrays.fill(widths, first + 1, last, (byte) (peak / RiverTable.FINE_BLOCKS));
        Arrays.fill(table.causes, first + 1, last, (byte) (RiverTable.CAUSE_BAR << shift));
        RiverBarEnds.taper(table, 0, v.x[v.x.length - 1] - v.x[0]);
        for (int direction : new int[] {-1, 1}) {
            int tip = direction > 0 ? first : last;
            assertEquals(0, widths[tip]);
            assertTrue((widths[tip - direction] & 255) * RiverTable.FINE_BLOCKS < 2);
            double previous = 0;
            int dry = 0;
            for (int d = 0; d <= 2 * peak; d++) {
                double at = tip + direction * (double) d / RiverTable.ROW_BLOCKS;
                double edge = RiverSection.edge(table, 0, at, 20, sign * 19, sign > 0);
                double shallow = 20 - sign * edge;
                assertTrue(shallow >= previous && shallow <= previous + 1);
                if (d < peak) assertTrue(shallow < peak);
                int exposed = 0;
                for (int i = 1; i <= peak; i++) {
                    if (RiverSection.bar(table, 0, at, 20, sign * (20 - i))) exposed++;
                }
                assertTrue(exposed >= dry && exposed <= dry + 1 && exposed <= shallow);
                previous = shallow;
                dry = exposed;
            }
            assertEquals(peak, dry);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void onlyTheInsideOfTheBendHasLevelGravelAllTheWayToTheBank(int sign) {
        var line = new GateFixtures.Drawn().at(START, AXIS, WATER, 20)
            .to(400, AXIS, WATER, 20, 8).to(560, AXIS + sign * 120, WATER, 20, 8);
        var form = river(RiverTypes.POOL_RIFFLE, line);
        var out = new BlockSample();
        try (var reader = new FluvialReader(form)) {
            int bars = 0;
            for (int across = 0; across < 10; across++) {
                int z = AXIS + sign * across;
                reader.sample(392, z, WATER, out);
                if (Double.isFinite(out.water)) {
                    assertEquals(0, bars, "the beach cannot be cut off by water");
                    continue;
                }
                assertEquals(WATER, out.height);
                assertEquals(BlockSample.BANK, out.landform);
                assertEquals(ColumnClass.GRAIN_COARSE_GRAVEL, ColumnClass.grain(out.columnClass));
                assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(out.columnClass));
                int q = (392 - START) / 8;
                assertTrue(RiverSection.landAt(reader, q, 0, 392, z));
                assertFalse(RiverSection.islandAt(reader, q, 0, 392, z));
                assertEquals(0, RiverCurrent.at(reader, 392, z, out));
                bars++;
            }
            assertTrue(bars > 0);
            reader.sample(392, AXIS + sign * 10, WATER, out);
            assertTrue(Double.isNaN(out.water));
            reader.sample(392, AXIS - sign * 9, WATER, out);
            assertEquals(WATER, out.water);
        }
    }

    private static GateFixtures.Drawn straight(double width) {
        return new GateFixtures.Drawn().at(START, AXIS, WATER, width).to(936, AXIS, WATER, width, 8);
    }

    private static StoredForm river(int type, GateFixtures.Drawn line) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, line);
        var river = new ChannelNetwork.Stream();
        int n = v.x.length;
        river.param = new double[n];
        river.width = new double[n];
        double[] along = new double[n];
        byte[] kinds = new byte[n], gorge = new byte[n];
        Arrays.fill(kinds, (byte) (type & 127));
        if ((type & RiverTypes.GORGE) != 0) Arrays.fill(gorge, (byte) 1);
        for (int i = 0; i < n; i++) {
            river.param[i] = i;
            river.width[i] = v.width[i];
            if (i > 0) along[i] = along[i - 1] + Math.hypot(v.x[i] - v.x[i - 1], v.z[i] - v.z[i - 1]);
        }
        river.kinds = new RiverKinds(river.param, along, river.width, kinds, gorge, kinds);
        String property = "rtf.fluvial." + RiverPieces.TYPES.key(), old = System.setProperty(property, "true");
        try {
            return RiverTable.lay(new StoredForm(flat.header, flat.tiles, v), List.of(river));
        } finally {
            if (old == null) System.clearProperty(property);
            else System.setProperty(property, old);
        }
    }
}
