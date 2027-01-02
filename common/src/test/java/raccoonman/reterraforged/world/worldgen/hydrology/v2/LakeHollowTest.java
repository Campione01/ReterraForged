package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

/** A hollow of a lake's own basin reaches beyond the line through the lattice, and other water is near. */
class LakeHollowTest {
    private static final float LEVEL = LakeOutlineTest.LEVEL;
    private static final int BLOCK = (int) Math.floor(LEVEL);
    /** The line through the lattice, ten twelfths of a step behind the last node, which lies five blocks deep before one of a block's height. */
    private static final int LINE = 574;
    private static final int TOP = 550, LEFT = 480, RIGHT = 620;

    @FunctionalInterface private interface Ground { double at(int x, int z); }
    @FunctionalInterface private interface Lakes { int at(int i, int j); }

    /** Where the floor of the hollow ends at a bank of its own, eight to twelve blocks beyond the line, as at 6871 / 2037 of the quick X 42. */
    private static double rim(int x) {
        return LINE + 10 + 2 * Math.sin(x / 13.0);
    }

    private static double ground(int x, int z) {
        double beyond = z - rim(x);
        return beyond < 0 ? LEVEL - 5.2 : LEVEL + 0.4 + 0.5 * beyond;
    }

    private static double rough(int x, int z) {
        return LEVEL + 0.06 * (z - 570) + 2.5 * (ValueNoise.at(77, x / 14.0, z / 14.0) - 0.5) + 4 * (ValueNoise.at(78, x / 60.0, z / 60.0) - 0.5);
    }

    private static GateFixtures.Drawn river(double z, double water, double width) {
        return new GateFixtures.Drawn().at(200, z, water, width).to(900, z, water, width, 10);
    }

    private static StoredForm land(double beside, GateFixtures.Drawn... rivers) {
        return LakeOutlineTest.land((i, j) -> j < LakeOutlineTest.SHORE, 5, beside, 0, 0, rivers);
    }

    /** As above with two lakes. The mask has 1 and 2 for them, and the dry nodes stand {@code beside} blocks over the first. */
    private static StoredForm lakes(Lakes mask, float second, double beside) {
        var one = LakeOutlineTest.land((i, j) -> mask.at(i, j) != 0, 5, beside, 0, 0);
        var h = one.header;
        int n = h.width * h.height;
        var flags = new byte[n];
        var ids = new short[n];
        var heights = new float[n];
        var count = new int[2];
        for (int e = 0; e < n; e++) {
            int id = mask.at(e % h.width, e / h.width);
            flags[e] = (byte) (StoredForm.OWNED | (id == 0 ? 0 : StoredForm.LAKE));
            ids[e] = (short) id;
            heights[e] = (float) (id == 0 ? LEVEL + beside : (id == 1 ? LEVEL : second) - 5);
            if (id != 0) count[id - 1]++;
        }
        var tiles = StoredForm.buildTiles(h, new float[n], heights, flags, ids, new byte[n]);
        var none = one.vectors;
        var v = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0], new int[0], new int[0], new byte[0],
            new float[]{LEVEL, second}, count, 0, 0, none.cellsX, none.cellsZ, none.cellStart, none.cellSegment);
        return new StoredForm(h, tiles, v.withTable(RiverTable.neutral(v, 1)));
    }

    /** All columns of a rectangle as placed. A brook stands there as its plan has it. */
    private static final class Window {
        final int left, top, wide, high;
        final double[] water, height;
        final boolean[] lake;

        Window(StoredForm form, int left, int top, int wide, int high, Ground ground, RillPlan rills) {
            this.left = left;
            this.top = top;
            this.wide = wide;
            this.high = high;
            water = new double[wide * high];
            height = new double[wide * high];
            lake = new boolean[wide * high];
            try (var a = new FluvialReader(form); var b = FluvialReader.fromStored(form.header, form.source(), form.vectors, form.adaptiveFacts())) {
                var point = new BlockSample();
                for (int p = 0; p < water.length; p++) {
                    read(a, p, ground, rills, point);
                    water[p] = point.water;
                    height[p] = point.height;
                    lake[p] = point.landform == BlockSample.LAKE;
                }
                for (int p = water.length - 1; p >= 0; p -= 37) {
                    // Backwards, each with a scratch of its own, through the reader of a stored land.
                    var other = new BlockSample();
                    read(b, p, ground, rills, other);
                    assertEquals(water[p], other.water, place(p));
                    assertEquals(height[p], other.height, place(p));
                }
            }
            if (rills != null) for (var c : rills.columns()) {
                int p = (c.z() - top) * wide + c.x() - left;
                if (c.x() < left || c.x() >= left + wide || c.z() < top || c.z() >= top + high) continue;
                water[p] = c.waterY();
                height[p] = c.bedY();
                lake[p] = false;
            }
        }

        private void read(FluvialReader r, int p, Ground ground, RillPlan rills, BlockSample point) {
            int x = left + p % wide, z = top + p / wide;
            r.sampleForPlacement(x, z, ground.at(x, z), point, false, rills);
        }

        String place(int p) { return (left + p % wide) + " / " + (top + p / wide); }

        boolean wet(int x, int z) { return Double.isFinite(water[(z - top) * wide + x - left]); }

        int lakes() {
            int n = 0;
            for (boolean b : lake) if (b) n++;
            return n;
        }

        /** No water of the lake runs off, and three blocks of ground at least part it from lower water. */
        void holds(String what) {
            for (int z = 3; z < high - 3; z++) {
                for (int x = 3; x < wide - 3; x++) {
                    int p = z * wide + x;
                    if (!lake[p]) continue;
                    int y = (int) Math.floor(water[p]);
                    assertTrue(height[p] <= water[p] - 1, "no water over the floor at " + place(p) + ", " + what);
                    for (int q : new int[]{p - 1, p + 1, p - wide, p + wide}) {
                        assertTrue(Double.isFinite(water[q]) ? Math.floor(water[q]) >= y : Math.floor(height[q]) >= y,
                            "the lake at " + place(p) + " runs off over " + height[q] + " / " + water[q] + ", " + what);
                    }
                    for (int k = 0; FluvialReader.OFFSET_D[k] <= 3; k++) {
                        int q = p + FluvialReader.OFFSET_X[k] + FluvialReader.OFFSET_Z[k] * wide;
                        assertFalse(Double.isFinite(water[q]) && Math.floor(water[q]) < y,
                            "lower water at " + place(q) + " beside the lake at " + place(p) + ", " + what);
                    }
                }
            }
        }
    }

    @Test void aHollowBesideABrookOnTheSameBlockIsLakeUpToItsOwnBank() {
        fills(land(1, river(590, LEVEL, 3.6)), LakeHollowTest::ground, null, LEFT, RIGHT);
    }

    @Test void aHollowBeforeAHillIsLakeWhateverFlowsBehindTheHill() {
        // Its bank lies 18 to 22 blocks behind the rim.
        fills(land(1, river(608, LEVEL - 5, 8)), LakeHollowTest::ground, null, LEFT, RIGHT);
    }

    @Test void aHollowFarFromOtherWaterIsLake() {
        fills(land(1), LakeHollowTest::ground, null, LEFT, RIGHT);
    }

    @Test void aHollowBeforeAHillIsLakeWithALowerLakeBehindTheHill() {
        // The line of the lower one runs at 619.
        Ground ridge = (x, z) -> Math.min(ground(x, z), LEVEL - 5 + 0.9 * (617 - z));
        var w = fills(lakes((i, j) -> j < LakeOutlineTest.SHORE ? 1 : j >= 52 ? 2 : 0, LEVEL - 5, 1), ridge, null, LEFT, RIGHT);
        w.holds("a lower lake behind the hill");
        for (int x = LEFT; x < RIGHT; x++) assertTrue(w.wet(x, 625), "the lower lake is gone at " + x);
    }

    /** A brook two blocks wide at 590, on the lake's block up to 540, then four blocks down within forty. */
    private static RillPlan falling() {
        var columns = new ArrayList<RillPlan.Column>();
        for (int x = 400; x < 680; x++) {
            int water = BLOCK - Math.clamp((x - 530) / 10, 0, 4);
            for (int z = 590; z < 592; z++) columns.add(new RillPlan.Column(x, z, water - 1, water));
        }
        return RillPlan.of(columns);
    }

    @Test void aHollowBesideABrookThatFallsFartherDownIsLakeAsFarAsTheBrookStandsOnItsBlock() {
        fills(land(1), LakeHollowTest::ground, falling(), LEFT, 526).holds("a brook that falls");
    }

    @Test void waterIsHeldEverywhereWhateverTheGroundDoesBesideOtherWater() {
        for (double beside : new double[]{-1, 0.3, 0.6, 2}) {
            for (int z = 582; z <= 618; z += 9) {
                String what = "a lower river at " + z + ", nodes at " + beside;
                new Window(land(beside, river(z, LEVEL - 3, 6)), LEFT, 530, 130, 110, LakeHollowTest::rough, null).holds(what);
            }
            new Window(land(beside), LEFT, 530, 130, 90, LakeHollowTest::rough, falling()).holds("a brook that falls, nodes at " + beside);
            for (int first = 50; first <= 52; first++) {
                int j0 = first;
                var form = lakes((i, j) -> j < LakeOutlineTest.SHORE ? 1 : j >= j0 ? 2 : 0, LEVEL - 4, beside);
                var w = new Window(form, LEFT, 530, 130, 120, LakeHollowTest::rough, null);
                w.holds("a lower lake from " + 12 * first + ", nodes at " + beside);
                assertTrue(w.lakes() > 5000);
            }
        }
    }

    @Test void alongLowerWaterTheLakeKeepsItsLineAndABankOfThreeBlocks() {
        // The river's bank runs eight blocks behind the line, and the ground between them lies under the level.
        var w = new Window(land(1, river(LINE + 12, LEVEL - 3, 8)), LEFT, 540, 140, 60, (x, z) -> LEVEL - 2.5, null);
        w.holds("a lower river along the whole bay");
        for (int x = LEFT + 3; x < RIGHT - 3; x++) {
            int edge = 540;
            while (w.lake[(edge - 540) * 140 + x - LEFT]) edge++;
            assertTrue(Math.abs(edge - LINE) <= 2, "the shore at " + x + " stands at " + edge);
        }
    }

    @Test void theGroundLosesItsWordTowardLowerWaterWithoutACorner() {
        // A river eight wide comes down slantwise and passes a few blocks behind the line. The ground would lead the edge to 581.
        Ground out = (x, z) -> LEVEL + 0.1 * (z - 580);
        double slope = 0.25, length = Math.sqrt(1 + slope * slope);
        var w = new Window(land(1, new GateFixtures.Drawn().at(200, 730, LEVEL - 3, 8).to(840, 570, LEVEL - 3, 8, 10)), 500, 540, 296, 70, out, null);
        w.holds("a lower river that comes nearer");
        int last = 581, parted = 0, line = 0;
        for (int x = 503; x < 793; x++) {
            int edge = 540;
            while (w.lake[(edge - 540) * 296 + x - 500]) edge++;
            assertTrue(edge <= last && last - edge <= 2, "from " + last + " to " + edge + " at " + x);
            last = edge;
            if (edge <= LINE + 1) {
                line++;
                continue;
            }
            // The lake goes half the way less five blocks. The other half is for a lake that comes from there. Along a flat shore the
            // outline counts a block beyond its line as three quarters of one.
            double bank = (730 - slope * (x - 200) - edge) / length - 4, beyond = edge - LINE;
            String what = "the lake comes " + beyond + " beyond its line and leaves " + bank + " at " + x;
            assertTrue(bank > 4 && bank > 3 + 0.7 * beyond, what);
            if (edge == 581) continue;
            assertTrue(bank <= 5.5 + beyond, what);
            parted++;
        }
        assertTrue(parted >= 15 && line >= 5, parted + " columns share the way, " + line + " keep the line");
    }

    /** The middle of a gully between two hills. It begins slantwise behind the lake, which has its last node there at 504 / 564. */
    private static final int GULLY = 516;

    /**
     * A lake with its shore at 45 degrees. The node on the rim before the gully stands a stored step over the water and the next one
     * six blocks under it, as at 14040 / -300 of the quick X 42.
     */
    private static StoredForm pass(GateFixtures.Drawn... rivers) {
        var even = land(1, rivers);
        var h = even.header;
        int n = h.width * h.height;
        var flags = new byte[n];
        var ids = new short[n];
        var heights = new float[n];
        for (int e = 0; e < n; e++) {
            int x = (int) (e % h.width * h.spacing), z = (int) (e / h.width * h.spacing);
            boolean lake = beyond(x, z) <= 0;
            flags[e] = (byte) (StoredForm.OWNED | (lake ? StoredForm.LAKE : 0));
            ids[e] = (short) (lake ? 1 : 0);
            double over = lake ? -5 : x != GULLY || z < 576 ? 14 : z == 576 ? StoredForm.Z_QUANTUM : -6;
            heights[e] = (float) (LEVEL + over);
        }
        return new StoredForm(h, StoredForm.buildTiles(h, new float[n], heights, flags, ids, new byte[n]), even.vectors);
    }

    /** Blocks from the last node of the lake towards the gully. */
    private static double beyond(int x, int z) {
        return (x - 504 + z - 564) * Math.sqrt(0.5);
    }

    /** A narrow rim, two blocks high and eleven before the last node of the lake. Right behind it lies the floor of the gully. */
    private static double gully(int x, int z) {
        double d = beyond(x, z), rim = Math.max(d < 11 ? -5 : -9, 2 - 3 * Math.abs(d - 11));
        return LEVEL + Math.max(rim, 1.5 * Math.min(d - 6, Math.abs(x - GULLY) - 7));
    }

    @Test void aLakeStaysBeforeItsRimWhereTheLandFallsAwayBehindIt() {
        for (var other : new GateFixtures.Drawn[]{null, river(605, LEVEL - 9, 4)}) {
            String what = other == null ? "no other water" : "a lower river";
            var w = new Window(other == null ? pass() : pass(other), LEFT, 540, 80, 60, LakeHollowTest::gully, null);
            w.holds(what);
            int wet = 0, raised = 0;
            for (int x = LEFT + 3; x < LEFT + 77; x++) {
                for (int z = 543; z < 592; z++) {
                    double d = beyond(x, z);
                    if (d <= 0) assertTrue(w.wet(x, z), "no lake at " + x + " / " + z + ", " + what);
                    if (d < 12) continue;
                    if (w.wet(x, z)) wet++;
                    // The bank along the line itself ends before this.
                    else if (d > 17 && w.height[(z - 540) * 80 + x - LEFT] > gully(x, z) + 1e-6) raised++;
                }
            }
            assertEquals(0, wet + raised, wet + " columns behind the rim are water, " + raised + " are raised to hold it, " + what);
        }
    }

    @Test void noGroundTakesALakeWithinItsLineBesideARiver() {
        for (double water : new double[]{LEVEL, LEVEL - 3}) {
            var form = land(1, river(LINE + 14, water, 6));
            var low = new Window(form, LEFT, 540, 140, 40, (x, z) -> LEVEL + 0.1, null);
            var high = new Window(form, LEFT, 540, 140, 40, (x, z) -> LEVEL + 9 + 3 * Math.sin(x / 9.0), null);
            for (int z = 540; z < 572; z++) {
                for (int x = LEFT; x < RIGHT; x++) {
                    int p = (z - 540) * 140 + x - LEFT;
                    assertTrue(low.lake[p] && high.lake[p], "no lake at " + low.place(p));
                    assertEquals(low.height[p], high.height[p], "the floor at " + low.place(p));
                }
            }
        }
    }

    @Test void twoLakesOnOneBlockMeetOverLowGround() {
        // Their lines run fifteen blocks from each other.
        var form = lakes((i, j) -> j < LakeOutlineTest.SHORE ? 1 : j >= 50 ? 2 : 0, LEVEL + 0.25f, 1);
        var w = new Window(form, LEFT, TOP, 140, 70, (x, z) -> LEVEL - 3, null);
        int dry = 0;
        for (int p = 0; p < w.water.length; p++) {
            if (!Double.isFinite(w.water[p])) dry++;
            else assertEquals(BLOCK, Math.floor(w.water[p]));
        }
        assertEquals(0, dry, "columns of a dam between two lakes on one block");
    }

    @Test void aBrookThatEndsInTheLakeStaysJoinedToIt() {
        var columns = new ArrayList<RillPlan.Column>();
        for (int z = 570; z < 640; z++) {
            int water = BLOCK + Math.max(0, (z - 575) / 10);
            columns.add(new RillPlan.Column(550, z, water - 1, water));
        }
        for (Ground ground : new Ground[]{LakeHollowTest::ground, LakeHollowTest::rough, (x, z) -> LEVEL + 2}) {
            var w = new Window(land(1), LEFT, 540, 140, 60, ground, RillPlan.of(columns));
            int p = (570 - 540) * 140 + 550 - LEFT;
            assertTrue(w.lake[p - 140] || w.lake[p - 1] || w.lake[p + 1], "no lake at the end of the brook");
        }
    }

    @Test void aTileTakesTheWordOfTheGroundInAHollowBeforeItsFilters() {
        for (var rills : new RillPlan[]{null, falling()}) {
            var form = rills == null ? land(1, river(590, LEVEL, 3.6)) : land(1);
            try (var r = new FluvialReader(form)) {
                var point = new BlockSample();
                int beyond = 0;
                for (int x = LEFT; x < 526; x++) {
                    for (int z = 565; z < 588; z++) {
                        double ground = ground(x, z);
                        r.sampleForPlacement(x, z, ground, point, false, rills);
                        boolean wet = Double.isFinite(point.water);
                        assertEquals(ground < LEVEL, wet, x + " / " + z);
                        FilterMark.read(r, x, z, ground, point);
                        boolean locked = point.absolute && !point.shapedFloor();
                        var word = FilterMark.divide(r, x, z, ground, rills, point);
                        // The filters bury a hollow and take the top off its bank.
                        double filtered = locked ? ground : wet ? LEVEL + 0.5 : LEVEL - 0.5;
                        r.sampleForPlacement(x, z, filtered, point, false, rills, word);
                        assertEquals(wet, Double.isFinite(point.water), "the tile at " + x + " / " + z + ", word " + word);
                        // A point that brings only the filtered height asks for the terrain itself.
                        r.sampleForPlacement(x, z, filtered, point, false, rills, (bx, bz, level) -> FilterMark.Divide.on(ground(bx, bz), level));
                        assertEquals(wet, Double.isFinite(point.water), "the point at " + x + " / " + z);
                        if (wet && !locked) beyond++;
                    }
                }
                assertTrue(beyond > 200, "only " + beyond + " columns of the hollow were left to the filters");
            }
        }
    }

    /** Every column of the hollow is lake, and no sill stands under water where the line runs. */
    private static Window fills(StoredForm form, Ground ground, RillPlan rills, int from, int to) {
        var w = new Window(form, LEFT, 540, RIGHT - LEFT, 90, ground, rills);
        int dry = 0, raised = 0, walls = 0, wet = 0;
        double lowest = LEVEL, sill = 0;
        for (int x = from; x < to; x++) {
            for (int z = TOP; z < rim(x); z++) {
                int p = (z - w.top) * w.wide + x - w.left;
                double terrain = ground.at(x, z), height = w.height[p];
                if (w.wet(x, z)) {
                    assertEquals(LEVEL, w.water[p], "another water in the basin at " + w.place(p));
                    if (Math.abs(z - LINE) <= 3) sill = Math.max(sill, height - terrain);
                    wet++;
                    continue;
                }
                dry++;
                if (height > terrain + 1e-6) raised++;
                if (Math.floor(height) < BLOCK) walls++;
                lowest = Math.min(lowest, height);
            }
        }
        assertTrue(wet > 400, "the lake has " + wet + " columns");
        assertEquals(0, dry, "columns of the basin stay dry, " + raised + " of them raised to a bank in it, " + walls
            + " below the water beside them, the lowest by " + (LEVEL - lowest));
        assertTrue(sill <= 1, "a sill of " + sill + " blocks stands under water before the hollow");
        return w;
    }
}
