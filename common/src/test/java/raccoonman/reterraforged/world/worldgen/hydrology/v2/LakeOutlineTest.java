package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

import static org.junit.jupiter.api.Assertions.*;

/** The shore of a new landmass, read through placement as the game does. */
class LakeOutlineTest {
    private static final int NODES = 96, STEP = 12;
    static final float LEVEL = 105.375f;
    /** The lake holds the rows of nodes before this one, so its last node stands at 564 and the first dry one at 576. */
    static final int SHORE = 48;

    @FunctionalInterface interface Mask { boolean lake(int i, int j); }
    @FunctionalInterface private interface Ground { double at(int x, int z); }

    private static StoredForm land(Mask mask, double beside, int flag, GateFixtures.Drawn... rivers) {
        return land(mask, beside, flag, 0, rivers);
    }

    /** Dry nodes stand {@code beside} blocks over the level, {@code change} of it by the solve. */
    private static StoredForm land(Mask mask, double beside, int flag, float change, GateFixtures.Drawn... rivers) {
        return land(mask, 2, beside, flag, change, rivers);
    }

    /** The nodes of the lake lie {@code deep} blocks under it. */
    static StoredForm land(Mask mask, double deep, double beside, int flag, float change, GateFixtures.Drawn... rivers) {
        var read = GateFixtures.flatForm(0, null, 0, 0).header.read.copy();
        read.lakeEnds = read.sameLakeInletBed = read.softWaters = read.riverTable = true;
        read.forProducer(StoredForm.WATERFALLS_PRODUCER);
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, STEP, NODES, NODES, 64, read);
        int n = NODES * NODES, count = 0;
        var flags = new byte[n];
        var ids = new short[n];
        var heights = new float[n];
        var changes = new float[n];
        for (int i = 0; i < n; i++) {
            boolean lake = mask.lake(i % NODES, i / NODES);
            if (!lake) changes[i] = change;
            flags[i] = (byte) (StoredForm.OWNED | (lake ? StoredForm.LAKE : flag));
            heights[i] = (float) (lake ? LEVEL - deep : LEVEL + beside);
            if (!lake) continue;
            ids[i] = 1;
            count++;
        }
        var tiles = StoredForm.buildTiles(h, changes, heights, flags, ids, new byte[n]);
        int cells = (int) Math.ceil((NODES - 1) * (double) STEP / ChannelVectors.INDEX_CELL) + 1;
        var none = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[]{LEVEL}, new int[]{count}, 0, 0, cells, cells, new int[cells * cells + 1], new int[0]);
        var bare = new StoredForm.Header(StoredForm.VERSION, 0, 0, STEP, NODES, NODES, 64, GateFixtures.flatForm(0, null, 0, 0).header.read);
        var v = rivers.length == 0 ? none : GateFixtures.drawnVectors(new StoredForm(bare, tiles, none), rivers);
        return new StoredForm(h, tiles, v.withTable(RiverTable.neutral(v, 1)));
    }

    private static double wander(int x) {
        return 570 + 6 * Math.sin(x / 17.0);
    }

    @Test void theEdgeIsTheLineWhereTheGroundCrossesTheLevel() {
        Ground hill = (x, z) -> LEVEL + 0.1 * (z - wander(x));
        try (var r = new FluvialReader(land((i, j) -> j < SHORE, 3, 0))) {
            var point = new BlockSample();
            for (int x = 400; x < 640; x++) {
                for (int z = 545; z < 600; z++) {
                    double ground = hill.at(x, z);
                    r.sampleForPlacement(x, z, ground, point);
                    assertEquals(ground <= LEVEL, Double.isFinite(point.water), x + " / " + z);
                    if (ground > LEVEL) assertEquals(ground, point.height, "the bank is the hill's own at " + x + " / " + z);
                }
            }
        }
    }

    @Test void theFloorIsTheHillUnderTheWater() {
        // Hollows of 25 blocks across on a slope, and a gully that runs out into the lake.
        Ground hill = (x, z) -> LEVEL + 0.12 * (z - 569) + Math.sin(x / 8.0) * Math.sin(z / 8.0) - 3 * Math.exp(-(x - 520) * (x - 520) / 40.0);
        try (var r = new FluvialReader(land((i, j) -> j < SHORE, 3, 0))) {
            var point = new BlockSample();
            for (int x = 460; x < 580; x++) {
                for (int z = 500; z < 580; z++) {
                    double ground = hill.at(x, z);
                    r.sampleForPlacement(x, z, ground, point);
                    if (Double.isFinite(point.water)) {
                        assertEquals(Math.min(ground, LEVEL - 1), point.bed, 1e-9, "the floor at " + x + " / " + z);
                    }
                }
            }
        }
    }

    private static int edge(FluvialReader r, Ground ground, int x, BlockSample point) {
        for (int z = 540; z < 610; z++) {
            r.sampleForPlacement(x, z, ground.at(x, z), point);
            if (!Double.isFinite(point.water)) return z;
        }
        return fail("no shore at " + x);
    }

    @Test void aHillsidePlanedDownToTheWaterKeepsTheShoreOfTheHill() {
        Ground hill = (x, z) -> LEVEL + 0.15 * (z - wander(x));
        try (var r = new FluvialReader(land((i, j) -> j < SHORE, 0, 0, -3))) {
            var point = new BlockSample();
            for (int x = 400; x < 640; x++) {
                assertEquals((int) Math.floor(wander(x)) + 1, edge(r, hill, x, point), "at " + x);
                assertTrue(point.height >= LEVEL, "the planed ground lies under the water at " + x);
            }
        }
    }

    @Test void theLakeStaysBehindARimThatIsStoredFlushWithIt() {
        // Beyond the rim the terrain lies a hundredth of a block under the level, less than a stored step.
        Ground flat = (x, z) -> LEVEL - Math.max(0.01, 0.05 * (570 - z));
        try (var r = new FluvialReader(land((i, j) -> j < SHORE, 0, 0))) {
            var point = new BlockSample();
            for (int x = 400; x < 640; x++) {
                int edge = edge(r, flat, x, point);
                assertTrue(edge >= 560 && edge <= 574, "the edge at " + x + " is " + edge);
                assertEquals(LEVEL, point.height, 1e-9);
            }
        }
    }

    @Test void lowerLandIsHeldByABankAlongASmoothLineAndNotAlongTheLattice() {
        // A shore in steps of one node, with ground a block under the level on both sides.
        try (var r = new FluvialReader(land((i, j) -> j < SHORE + i / 4 - 10, -1, 0))) {
            var point = new BlockSample();
            int last = 0, run = 0, longest = 0;
            for (int x = 300; x < 800; x++) {
                int edge = 0;
                for (int z = 480; z < 660 && edge == 0; z++) {
                    r.sampleForPlacement(x, z, LEVEL - 1.25, point);
                    if (Double.isFinite(point.water)) continue;
                    edge = z;
                    assertTrue(point.height >= LEVEL, "leaks at " + x + " / " + z + ", " + point.height);
                    r.sampleForPlacement(x, z + 12, LEVEL - 1.25, point);
                    assertEquals(LEVEL - 1.25, point.height, "raised far behind the shore at " + x);
                }
                if (x > 300) assertTrue(Math.abs(edge - last) <= 1, "a corner at " + x);
                run = edge == last ? run + 1 : 1;
                longest = Math.max(longest, run);
                last = edge;
            }
            // The row of nodes runs straight for four of them, 48 blocks. Pieces of up to 15 are natural.
            assertTrue(longest <= 15, "straight for " + longest);
        }
    }

    @Test void waterIsHeldEverywhereWhateverTheGroundDoes() {
        Ground rough = (x, z) -> LEVEL + 0.06 * (z - 570) + 2.5 * (ValueNoise.at(77, x / 14.0, z / 14.0) - 0.5) + 4 * (ValueNoise.at(78, x / 60.0, z / 60.0) - 0.5);
        for (double beside : new double[]{-1, 0.3, 0.6, 2}) {
            var form = land((i, j) -> j < SHORE + i / 7 - 6, beside, 0);
            try (var a = new FluvialReader(form); var b = FluvialReader.fromStored(form.header, form.source(), form.vectors, form.adaptiveFacts())) {
                int x0 = 380, z0 = 500, w = 240, h = 160;
                var water = new double[w * h];
                var height = new double[w * h];
                var point = new BlockSample();
                for (int p = 0; p < w * h; p++) {
                    a.sampleForPlacement(x0 + p % w, z0 + p / w, rough.at(x0 + p % w, z0 + p / w), point);
                    water[p] = point.water;
                    height[p] = point.height;
                }
                int wet = 0;
                for (int p = w * h - 1; p >= 0; p--) {
                    int x = x0 + p % w, z = z0 + p / w;
                    var other = new BlockSample();
                    if (p % 37 == 0) {
                        // Backwards, each with a scratch of its own, through the reader of a stored land.
                        b.sampleForPlacement(x, z, rough.at(x, z), other);
                        assertEquals(water[p], other.water);
                        assertEquals(height[p], other.height);
                    }
                    if (p % w == 0 || p % w == w - 1 || p < w || p >= w * h - w || !Double.isFinite(water[p])) continue;
                    wet++;
                    assertEquals(LEVEL, water[p]);
                    assertTrue(height[p] <= LEVEL - 1, "no water over the floor at " + x + " / " + z);
                    for (int q : new int[]{p - 1, p + 1, p - w, p + w}) {
                        assertTrue(Double.isFinite(water[q]) || Math.floor(height[q]) >= Math.floor(LEVEL),
                            "water of " + x + " / " + z + " runs off over " + height[q] + " with " + beside);
                    }
                }
                assertTrue(wet > 5000);
            }
        }
    }

    @Test void theGroundKeepsItsWordBesideARiverOnTheSameBlockWithoutACorner() {
        // The land falls away behind the shore on the left, away from the river, and the ground would lead the edge ten blocks out.
        Ground out = (x, z) -> LEVEL + 0.1 * (z - 580);
        var river = new GateFixtures.Drawn().at(800, 700, LEVEL + 1, 8).to(800, 540, LEVEL, 8, 10);
        var form = land((i, j) -> j < SHORE, 3, 0, river);
        form.vectors.end[0] = ChannelVectors.END_LAKE;
        try (var r = new FluvialReader(form)) {
            var point = new BlockSample();
            int last = -1, beside = -1, far = -1;
            for (int x = 700; x < 796; x++) {
                int edge = 0;
                for (int z = 545; z < 600 && edge == 0; z++) {
                    r.sampleForPlacement(x, z, out.at(x, z), point);
                    if (!Double.isFinite(point.water)) edge = z;
                }
                if (last >= 0) assertTrue(Math.abs(edge - last) <= 2, "a corner of " + (edge - last) + " at " + x);
                last = edge;
                if (x == 700) far = edge;
                if (x == 770) beside = edge;
            }
            assertEquals(581, far);
            assertEquals(581, beside, "the lake ends in its own hollow beside the river");
        }
    }

    @Test void aLakeReachesARiverAtTheTipOfAnArm() {
        for (float width : new float[]{3, 12, 40}) {
            reaches("beyond the shore", (i, j) -> j < SHORE || i == 50 && j <= 49, 50, 49, width, 0);
            reaches("round a corner", (i, j) -> j < SHORE || i == 50 && j == 49 || i == 51 && j == SHORE, 50, 49, width, 0);
            reaches("at the tip of a long arm", (i, j) -> j < SHORE || i == 50 && j <= 53, 50, 53, width, 0);
        }
    }

    @Test void aLakeReachesARiverThatTouchesItOnlyAtACorner() {
        for (float width : new float[]{3, 12, 40}) reaches("at a corner", (i, j) -> j < SHORE && i <= 50 || i == 51 && j == SHORE, 51, SHORE, width, 0);
    }

    @Test void aLakeStaysOpenToANarrowRiverThatFallsRightBesideIt() {
        // The river stands three blocks lower, or higher, a single block from the lake, as at the outlet 29676 / 13608 of the full X 42.
        for (float width : new float[]{3, 5}) reaches("on the shore", (i, j) -> j < SHORE, 50, SHORE - 1, width, 3);
    }

    @Test void theArmThatLeadsToAnOutletKeepsClearOfALowerRiverBesideIt() {
        // The arm runs from the shore to its tip at 648. The other river passes a block lower, nine blocks beside its middle.
        int x = 600, tip = 648;
        var outlet = new GateFixtures.Drawn().at(x, tip, LEVEL, 6).to(x - 100, 800, LEVEL, 6, 12);
        for (int side : new int[]{-1, 1}) {
            var other = new GateFixtures.Drawn().at(x + side * 9, 584, LEVEL - 1, 6).to(x + side * 9, 780, LEVEL - 1, 6, 12);
            var form = land((i, j) -> j < SHORE || i == 50 && j <= 54, 3, 0, side < 0 ? new GateFixtures.Drawn().at(x, tip, LEVEL, 6).to(x + 100, 800, LEVEL, 6, 12) : outlet, other);
            try (var r = new FluvialReader(form)) {
                var point = new BlockSample();
                var water = new int[64][64];
                int left = x - 32, top = 584, lower = 0, arm = 0;
                for (int j = 0; j < 64; j++) {
                    for (int i = 0; i < 64; i++) {
                        r.sampleForPlacement(left + i, top + j, LEVEL + 0.6, point);
                        water[j][i] = !Double.isFinite(point.water) ? 0 : point.landform == BlockSample.LAKE ? 1 : Math.floor(point.water) < Math.floor(LEVEL) ? 2 : 3;
                        if (water[j][i] == 2) lower++;
                    }
                }
                // The outlet may fall beside its own lake, so the last eight blocks are left out.
                for (int j = 3; top + j < tip - 8; j++) {
                    for (int i = 3; i < 61; i++) {
                        if (water[j][i] != 1) continue;
                        arm++;
                        // Three blocks of ground stay between the two.
                        for (int m = -3; m <= 3; m++) for (int k = -3; k <= 3; k++) {
                            if (m * m + k * k > 9) continue;
                            assertNotEquals(2, water[j + m][i + k], "lower water beside the lake at " + (left + i) + " / " + (top + j));
                        }
                    }
                }
                assertTrue(lower > 200, "the other river has " + lower + " columns");
                assertTrue(arm > 200, "the arm has " + arm + " columns");
                assertTrue(joins(r, x, tip), "the lake is cut off from its outlet");
            }
        }
    }

    private static void reaches(String place, Mask mask, int i, int j, float width, float fall) {
        int x = i * STEP, z = j * STEP;
        var outlet = new GateFixtures.Drawn().at(x, z, LEVEL, width).at(x - 0.75, z + 0.75, LEVEL - fall, width).to(x - 100, 800, LEVEL - fall - 1, width, 12);
        var inflow = new GateFixtures.Drawn().at(x - 100, 800, LEVEL + fall + 1, width).to(x - 0.75, z + 0.75, LEVEL + fall, width, 12).at(x, z, LEVEL, width);
        for (var river : new GateFixtures.Drawn[]{outlet, inflow}) {
            var form = land(mask, 3, 0, river);
            if (river == inflow) form.vectors.end[0] = ChannelVectors.END_LAKE;
            else form.vectors.table.reach[0] = ColumnClass.PLACE_ROCK;
            try (var r = new FluvialReader(form)) {
                assertTrue(joins(r, x, z), (river == inflow ? "inflow " : "outlet ") + width + " wide, fall " + fall + ", " + place);
            }
        }
    }

    /** Whether water on the lake's level leads over faces from a place to the open lake. The ground stands a little over the level. */
    private static boolean joins(FluvialReader r, int x, int z) {
        // The first ten rows lie in the open lake, fourteen blocks from its shore.
        int side = 128, left = x - side / 2, top = 546;
        var wet = new boolean[side * side];
        var point = new BlockSample();
        for (int p = 0; p < wet.length; p++) {
            r.sampleForPlacement(left + p % side, top + p / side, LEVEL + 0.6, point);
            wet[p] = Double.isFinite(point.water) && Math.floor(point.water) == Math.floor(LEVEL);
        }
        var todo = new java.util.ArrayDeque<Integer>();
        todo.add((z - top) * side + side / 2);
        while (!todo.isEmpty()) {
            int p = todo.pop();
            if (p < 0 || p >= wet.length || !wet[p]) continue;
            if (p < 10 * side) return true;
            wet[p] = false;
            if (p % side > 0) todo.add(p - 1);
            if (p % side < side - 1) todo.add(p + 1);
            todo.add(p - side);
            todo.add(p + side);
        }
        return false;
    }

    @Test void aTileKeepsTheWordOfTheGroundBeforeItsFilters() {
        Ground hill = (x, z) -> LEVEL + 0.1 * (z - wander(x));
        try (var r = new FluvialReader(land((i, j) -> j < SHORE, 3, 0))) {
            var point = new BlockSample();
            int dry = 0, wet = 0;
            for (int x = 400; x < 460; x++) {
                // Within the room of the ground, 14 blocks either way of the line at 569.
                for (int z = 558; z < 579; z++) {
                    double ground = hill.at(x, z);
                    FilterMark.read(r, x, z, ground, point);
                    assertEquals(ground <= LEVEL, point.landform == BlockSample.LAKE);
                    assertEquals(ground <= LEVEL, point.absolute, "only water is locked for the filters at " + x + " / " + z);
                    var word = FilterMark.divide(r, x, z, ground, null, point);
                    assertEquals(FilterMark.Divide.on(ground, LEVEL), word, x + " / " + z);
                    // The filters take most of a block from a bank and nothing from water.
                    r.sampleForPlacement(x, z, ground > LEVEL ? ground - 0.8 : ground, point, false, null, word);
                    assertEquals(ground <= LEVEL, Double.isFinite(point.water));
                    if (ground > LEVEL) {
                        assertEquals(Math.max(LEVEL, ground - 0.8), point.height);
                        dry++;
                    } else wet++;
                    // A point that brings only the filtered height asks for the terrain itself.
                    r.sampleForPlacement(x, z, ground - 0.8, point, false, null, (bx, bz, level) -> FilterMark.Divide.on(hill.at(bx, bz), level));
                    assertEquals(ground <= LEVEL, Double.isFinite(point.water));
                }
            }
            assertTrue(dry > 200 && wet > 200);
        }
    }

    @Test void theFiltersShapeTheFloorNearTheShoreAndLeaveOpenWaterAndRiversAlone() {
        int units = 512;
        Ground hill = (x, z) -> LEVEL + 0.3 * (z - wander(x));
        var river = new GateFixtures.Drawn().at(800, 700, LEVEL + 1, 8).to(800, 540, LEVEL, 8, 10);
        var form = land((i, j) -> j < SHORE, 3, 0, river);
        form.vectors.end[0] = ChannelVectors.END_LAKE;
        try (var r = new FluvialReader(form)) {
            var overlay = new RealisticFluvialOverlay(java.util.List.of(new RealisticFluvialOverlay.Island(r, 0, 0, 1140, 1140)), units);
            var sample = overlay.newScratch();
            int open = 0, locked = 0, beside = 0, dug = 0;
            for (int x = 400; x < 816; x += 3) {
                for (int z = 500; z < 600; z++) {
                    float height = (float) (hill.at(x, z) / units);
                    Cell marked = new Cell(), alone = new Cell(), before = new Cell();
                    marked.height = alone.height = before.height = height;
                    before.erosionMask = true;
                    overlay.mark(before, x, z, sample);
                    assertTrue(before.erosionMask, "a lock that was there is gone at " + x + " / " + z);
                    overlay.mark(marked, x, z, sample);
                    overlay.lock(alone, x, z, sample);
                    assertEquals(marked.erosionMask, alone.erosionMask, x + " / " + z);
                    if (!marked.erosionMask) assertSame(marked.terrain, alone.terrain);
                    if (marked.fluvialLandform != FluvialLandform.LAKE) continue;
                    if (z < 540) {
                        assertTrue(marked.erosionMask, "open water at " + x + " / " + z);
                        locked++;
                    } else if (x > 790) {
                        assertTrue(marked.erosionMask, "beside the river at " + x + " / " + z);
                        beside++;
                    } else if (x < 700 && z > 559) {
                        String place = x + " / " + z;
                        assertFalse(marked.erosionMask, "near the shore at " + place);
                        // The filters may dig or fill. The water stays where the ground before them put it, a block deep at least.
                        double ground = height * units, change = (x + z) % 7 - 4, deep = LEVEL - ground;
                        marked.height += (float) (change / units);
                        overlay.compose(marked, x, z, sample);
                        assertEquals(FluvialLandform.LAKE, marked.fluvialLandform);
                        assertEquals(LEVEL, marked.fluvialWaterLevel * units, 1e-3);
                        // However much the hill has lost, there is no wall at the edge. A floor becomes deeper by a fifth at most.
                        assertEquals(Math.min(ground + Math.max(change, -deep / 5), LEVEL - 1), marked.height * units, 1e-3, "the floor at " + place);
                        if (change < 0 && deep > 1.5) dug++;
                        open++;
                    }
                }
            }
            assertTrue(open > 500 && locked > 500 && beside > 50 && dug > 50, open + ", " + locked + ", " + beside + ", " + dug);
        }
    }

    @Test void filledAndPlanedGroundKeepsTheSmoothLine() {
        Ground hill = (x, z) -> LEVEL + 0.1 * (z - wander(x));
        for (int flag : new int[]{StoredForm.FILLED, StoredForm.FLOODPLAIN}) {
            try (var r = new FluvialReader(land((i, j) -> j < SHORE, 0.75, flag))) {
                var point = new BlockSample();
                int least = Integer.MAX_VALUE, most = 0;
                for (int x = 400; x < 640; x++) {
                    int edge = 0;
                    for (int z = 550; z < 600 && edge == 0; z++) {
                        r.sampleForPlacement(x, z, hill.at(x, z), point);
                        if (!Double.isFinite(point.water)) edge = z;
                    }
                    least = Math.min(least, edge);
                    most = Math.max(most, edge);
                }
                assertTrue(most - least <= 1, "the line wanders by " + (most - least));
            }
        }
    }
}
