package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

class ValleyBenchTest {
    @Test void aDryTileWithoutLakeRowsCannotBorrowAnotherIslandsShore() {
        try (var a = island(true); var b = island(false); var detail = new FluvialReader.PointDetail()) {
            assertEquals(1, b.v.lakeCount);
            assertNull(b.tiles.tile(0, 0).lake);
            var pool = new TileWork.Pool(1);
            var tile = pool.tile(192);
            var out = tile.scratch();
            SideSteps.tile(out, new Cell[192 * 192], 192, 192, 320, 256);
            a.sampleForPlacement(256, 400, 100, out);
            assertTrue(Double.isNaN(out.water));
            assertEquals(1, out.benchLake);
            assertEquals(12, out.benchLakeGap);
            b.sampleForPlacement(256, 400, 100, out);
            assertEquals(-1, out.benchLake);
            assertEquals(98, out.height, 1e-9);

            a.sampleForPlacement(256, 400, 100, out);
            tile.finish();
            assertEquals(-1, out.benchLake);
            assertTrue(Double.isNaN(out.benchLakeGap));

            var point = new Round6Contracts.PointFacts();
            a.samplePoint(256, 400, 100, point, detail, null);
            b.samplePoint(256, 400, 100, point, detail, null);
            assertTrue(point.owned);
            assertEquals(98, point.ground, 1e-9);
        }
    }

    private static FluvialReader island(boolean near) {
        var read = new ReadParameters().forProducer(35);
        read.waterfalls = true;
        var h = new StoredForm.Header(StoredForm.LEGACY_VERSION, 0, 0, 8, 256, 128, 63, read);
        int size = h.width * h.height;
        float[] dz = new float[size], surface = new float[size];
        byte[] flags = new byte[size];
        short[] lake = new short[size];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(dz, -2f);
        Arrays.fill(surface, 98f);
        int[] columns = near ? new int[]{180, 30} : new int[]{180};
        for (int k = 0; k < columns.length; k++) {
            int i = 50 * h.width + columns[k];
            flags[i] |= StoredForm.LAKE;
            lake[i] = (short) (k + 1);
        }
        var tiles = StoredForm.buildTiles(h, dz, surface, flags, lake, new byte[size]);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], near ? new float[]{101, 103} : new float[]{101},
            near ? new int[]{1, 1} : new int[]{1}, 0, 0, 1, 1, new int[2], new int[0]);
        return new FluvialReader(new StoredForm(h, tiles, vectors));
    }

    @Test void aHighFirstColumnCannotHideTheWaterFromALowerOneInTheSameWindow() {
        var river = new GateFixtures.Drawn().at(128, 400, 167, 16).to(320, 400, 167, 16, 8)
            .at(320.6, 400, 144, 16).to(600, 400, 144, 16, 8);
        var lake = GateFixtures.flatForm(0, new int[]{32, 68, 37, 72}, 154, 171);
        var wet = RillPlan.of(List.of(new RillPlan.Column(290, 740, 179, 180)));
        try (var r = valley(true, river, lake)) {
            var direct = new BlockSample();
            var tiled = new BlockSample();
            SideSteps.tile(tiled, new Cell[192 * 192], 192, 0, 0, 256);
            var tile = r.tiles.tile(0, 0);
            for (var plan : new RillPlan[]{null, wet, null}) {
                for (int z : new int[]{416, 520, 752}) {
                    for (int cap : new int[]{190, 202}) {
                        for (int x = 288; x < 360; x++) {
                            for (var point : new BlockSample[]{direct, tiled}) {
                                point.height = (x & 1) == 0 ? 188 : 130;
                                point.water = point.benchLakeGap = Double.NaN;
                                point.benchLake = -1;
                                ValleyBench.limit(r, plan, x, z, 190, tile, point, cap);
                            }
                            assertEquals(direct.height, tiled.height);
                        }
                    }
                }
            }
        }
    }

    // A 40-block dry incision, and a high shelf ending in a drop to a lower pool.
    private static FluvialReader valley(boolean enabled) {
        var line = new GateFixtures.Drawn().at(128, 400, 167, 16).to(320, 400, 167, 16, 8)
            .at(320.6, 400, 144, 16).to(440, 400, 144, 16, 8)
            .at(440.6, 400, 141, 16).to(600, 400, 141, 16, 8);
        return valley(enabled, line);
    }

    private static FluvialReader valley(boolean enabled, GateFixtures.Drawn line) {
        return valley(enabled, line, GateFixtures.flatForm(0, null, 0, 0));
    }

    private static FluvialReader valley(boolean enabled, GateFixtures.Drawn line, StoredForm flat) {
        return valley(enabled, flat, line);
    }

    private static FluvialReader valley(boolean enabled, GateFixtures.Drawn[] lines) {
        return valley(enabled, GateFixtures.flatForm(0, null, 0, 0), lines);
    }

    private static FluvialReader valley(boolean enabled, StoredForm flat, GateFixtures.Drawn... lines) {
        var vectors = GateFixtures.drawnVectors(flat, lines);
        var form = new StoredForm(flat.header, flat.tiles, vectors).withRiverTable(RiverTable.neutral(vectors, 1));
        for (var tile : form.tiles) {
            Arrays.fill(tile.dz, StoredForm.quantize(-40, StoredForm.DZ_QUANTUM));
        }
        form.header.read.forProducer(35).waterfalls = enabled;
        return RiverEdgesTest.reader(form, true, true);
    }

    @Test void aCutPlainFollowsBothShelvesAndTheSmallStepWithoutMovingWater() {
        try (var r = valley(true); var old = valley(false)) {
            var placed = new BlockSample();
            var before = new BlockSample();
            for (int x : new int[]{256, 376, 504}) {
                int top = x < 320 ? 167 : x < 440 ? 144 : 141;
                double base = top + 20;
                for (int side : new int[]{-1, 1}) {
                    for (int d = 4; d <= 24; d++) {
                        int z = 400 + side * (8 + d);
                        old.sampleForPlacement(x, z, base, before);
                        r.sampleForPlacement(x, z, base, placed);
                        assertTrue(Double.isNaN(placed.water));
                        assertTrue(placed.height >= top - 2 && placed.height <= top + 2);
                        if (d == 24) assertTrue(before.height < top - 10);
                    }
                }
                old.sampleForPlacement(x, 400, base, before);
                r.sampleForPlacement(x, 400, base, placed);
                assertTrue(Double.isFinite(placed.water));
                assertEquals(before.water, placed.water);
                assertEquals(before.bed, placed.bed);
                r.sampleForPlacement(x, 464, base, placed);
                old.sampleForPlacement(x, 464, base, before);
                assertEquals(before.height, placed.height);
            }
        }
    }

    @Test void dryCutAndStoredFillHaveIndependentRunOuts() {
        try (var r = valley(true)) {
            var out = new BlockSample();
            var tile = r.tiles.tile(0, 0);
            for (int base : new int[]{187, 152}) {
                for (int cap : new int[]{base, base + 1, base + 18}) {
                    double previous = Double.NaN;
                    for (int gap = 0; gap <= 100; gap++) {
                        out.height = 147;
                        out.water = Double.NaN;
                        ValleyBench.limit(r, null, 256, 408 + gap, base, tile, out, cap);
                        String point = "base " + base + " cap " + cap + " gap " + gap;
                        if (gap <= 24) assertEquals(Math.min(cap, 167), out.height, 1.5, point);
                        if (gap > 0) assertTrue(Math.abs(out.height - previous) <= 1, point + " at " + out.height);
                        if (gap >= 48 && (base == 187 || cap == base)) assertEquals(147, out.height, point);
                        if (gap == 56 && base == 152 && cap > base) assertTrue(out.height > 147, point);
                        previous = out.height;
                    }
                }
            }
        }
    }

    @Test void theCutCannotReturnMoreThanItRemovedAndLeavesAHollowAlone() {
        try (var r = valley(true)) {
            var out = new BlockSample();
            r.sampleForPlacement(256, 416, 152, out);
            assertEquals(152, out.height);
            assertEquals(0, out.correction);
            out.height = 147;
            ValleyBench.limit(r, null, 256, 416, 147, r.tiles.tile(0, 0), out, 147);
            assertEquals(147, out.height);
        }
    }

    @Test void theFootOfAPlungeDoesNotBorrowItsUpperLevelAcrossTheWindow() {
        try (var r = valley(true)) {
            var out = new BlockSample();
            r.sampleForPlacement(319, 420, 187, out);
            assertTrue(out.height >= 165);
            r.sampleForPlacement(336, 420, 163, out);
            assertTrue(out.height >= 142 && out.height <= 146);
        }
    }

    private static FluvialReader hollow(boolean active, boolean filled, int elevation, GateFixtures.Drawn... second) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var h = flat.header;
        h.read.forProducer(35);
        h.read.confinedTerrainWrites = true;
        h.read.waterfalls = active;
        int size = h.width * h.height;
        float[] dz = new float[size], surface = new float[size];
        byte[] flags = new byte[size], extra = new byte[size];
        Arrays.fill(dz, filled ? elevation - 152 : 0);
        Arrays.fill(surface, elevation);
        Arrays.fill(flags, (byte) (StoredForm.OWNED | (filled ? StoredForm.FILLED : 0)));
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        var tiles = StoredForm.buildTiles(h, dz, surface, flags, new short[size], new byte[size], null, extra);
        var lines = Arrays.copyOf(second, second.length + 1);
        lines[second.length] = new GateFixtures.Drawn().at(128, 400, 167, 16).to(640, 400, 167, 16, 8);
        var v = GateFixtures.drawnVectors(flat, lines);
        return RiverEdgesTest.reader(new StoredForm(h, tiles, v).withRiverTable(RiverTable.neutral(v, 1)), true, true);
    }

    @Test void dryFillCarriesOnlyItsOwnWaterAndStopsAtItsStoredSurface() {
        try (var r = hollow(true, true, 169); var old = hollow(false, true, 169);
             var low = hollow(true, true, 162); var none = hollow(true, false, 169)) {
            var now = new BlockSample();
            var before = new BlockSample();
            for (int z : new int[]{368, 432}) {
                r.sampleForPlacement(256, z, 152, now);
                old.sampleForPlacement(256, z, 152, before);
                assertTrue(before.height < 155 && now.height >= 165 && now.height <= 169);
                none.sampleForPlacement(256, z, 152, now);
                assertEquals(152, now.height, 1e-9);
                low.sampleForPlacement(256, z, 152, now);
                assertEquals(162, now.height, 1e-9);
            }
            r.sampleForPlacement(256, 400, 152, now);
            old.sampleForPlacement(256, 400, 152, before);
            assertEquals(before.water, now.water);
            assertEquals(before.bed, now.bed);
            r.sampleForPlacement(256, 512, 152, now);
            old.sampleForPlacement(256, 512, 152, before);
            assertEquals(before.height, now.height);
        }
    }

    @Test void quickAdmitsDryFillWithOrWithoutOtherDetailBitsButFullRequiresTheMask() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var h = flat.header;
        h.read.forProducer(35);
        h.read.waterfalls = true;
        int size = h.width * h.height;
        float[] dz = new float[size], surface = new float[size];
        byte[] flags = new byte[size], details = new byte[size];
        Arrays.fill(surface, 169);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        // One row contributes a sixth of the stencil at z 424, beside the river at 400.
        for (int i = 54 * h.width; i < 55 * h.width; i++) {
            dz[i] = 1;
            flags[i] |= StoredForm.FILLED;
        }
        var river = new GateFixtures.Drawn().at(128, 400, 167, 16).to(640, 400, 167, 16, 8);
        var v = GateFixtures.drawnVectors(flat, river);
        for (boolean confined : new boolean[]{false, true}) {
            h.read.confinedTerrainWrites = confined;
            for (byte detail : new byte[]{0, StoredForm.RAISED}) {
                Arrays.fill(details, detail);
                var tiles = StoredForm.buildTiles(h, dz, surface, flags, new short[size], new byte[size], null, details);
                try (var r = RiverEdgesTest.reader(new StoredForm(h, tiles, v).withRiverTable(RiverTable.neutral(v, 1)), true, true)) {
                    var out = new BlockSample();
                    r.sampleForPlacement(256, 424, 152, out);
                    assertTrue(Double.isNaN(out.water));
                    if (confined) assertEquals(152, out.height, 1e-9);
                    else assertTrue(out.height >= 165 && out.height <= 169);
                }
            }
        }
    }

    @Test void theFourthControlCannotCancelThreeAdmittedFills() {
        // Full 6426 / 1518, translated to the fixture's half-cell. The north-east
        // quadrant of the spline carries neither fill nor permission to write.
        try (var r = hollow(true, true, 169)) {
            var tile = r.tiles.tile(0, 0);
            int se = (52 + 1 + StoredForm.APRON_LO) * StoredForm.EDGE + 32 + 1 + StoredForm.APRON_LO;
            for (int j = 1; j <= 2; j++) {
                for (int i = 0; i < 2; i++) {
                    int p = se - j * StoredForm.EDGE + i;
                    tile.dz[p] = 0;
                    tile.flags2[p] = 0;
                    tile.flags[p] = StoredForm.OWNED;
                }
            }
            assertEquals(0, RasterStencil.support(r.rp, tile, se, -0.5, -0.5));
            var out = new BlockSample();
            r.sampleForPlacement(260, 420, 152, out);
            assertTrue(Double.isNaN(out.water));
            assertTrue(out.height >= 165 && out.height <= 169);
            Arrays.fill(tile.flags2, (byte) 0);
            r.sampleForPlacement(260, 420, 152, out);
            assertEquals(152, out.height, 1e-9);
        }
    }

    @Test void dryFillReturnsToGradeOverFortyToEightyAtMostOneInFive() {
        for (int height : new int[]{3, 9, 15, 20}) {
            for (int width : new int[]{8, 15, 24}) {
                double previous = ValleyBench.skirt(height, width, 24);
                for (int distance = 25; distance <= 104; distance++) {
                    double next = ValleyBench.skirt(height, width, distance);
                    assertTrue(next <= previous && previous - next <= 0.2 + 1e-10);
                    if (distance < 64) assertTrue(next > 0);
                    previous = next;
                }
                assertEquals(0, previous);
            }
        }
    }

    @Test void insideABendTheEarlierTreadReachesTheHillsideEvenWhereTheNextIsCloser() {
        // Keep the plunge beyond the bend zone. A drop on the vertex itself
        // lowers both projections to the downstream level in StreamBends.
        var bend = new GateFixtures.Drawn().at(128, 400, 167, 16).to(304, 400, 167, 16, 8)
            .at(308, 404, 167, 16).at(308.5, 404.5, 156, 16).to(400, 496, 156, 16, 8);
        try (var r = valley(true, bend)) {
            var out = new BlockSample();
            assertEquals(167, r.sectionLevel(20, 1));
            // Clear of the lower pool's eight-block shore, through the end of the 24-block bench.
            for (int z = 424; z <= 436; z++) {
                r.sampleForPlacement(296, z, 187, out);
                assertTrue(out.height >= 165, "trench at " + z + " Y " + out.height);
            }
            r.sampleForPlacement(360, 472, 187, out);
            assertTrue(out.height < 159);
        }
    }

    @FunctionalInterface
    private interface Gap {
        double at(int x, int z);
    }

    private static double shore(double x, double z, double ax, double az, double bx, double bz, double half) {
        double t = Math.clamp(((x - ax) * (bx - ax) + (z - az) * (bz - az)) / ((bx - ax) * (bx - ax) + (bz - az) * (bz - az)), 0, 1);
        return Math.hypot(x - ax - t * (bx - ax), z - az - t * (bz - az)) - half;
    }

    // Every pair of neighbours whose nearest water is 24 to 48 blocks away. Steps of two are accepted there.
    private static void assertNoWall(FluvialReader r, RillPlan rills, double base, int x0, int z0, int x1, int z1, Gap gap) {
        var out = new BlockSample();
        int width = x1 - x0 + 1;
        int[] row = new int[width];
        int faces = 0, worst = 0;
        String where = "";
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                double g = gap.at(x, z);
                int y = Integer.MIN_VALUE;
                if (g >= 24 && g <= 48) {
                    r.sampleForPlacement(x, z, base, out, false, rills);
                    assertTrue(Double.isNaN(out.water));
                    y = (int) Math.floor(out.height);
                }
                int i = x - x0, north = row[i], west = i > 0 ? row[i - 1] : Integer.MIN_VALUE;
                row[i] = y;
                for (int other : new int[]{z > z0 ? north : Integer.MIN_VALUE, west}) {
                    if (y == Integer.MIN_VALUE || other == Integer.MIN_VALUE) continue;
                    faces++;
                    if (Math.abs(y - other) > worst) {
                        worst = Math.abs(y - other);
                        where = " at " + x + " / " + z + ", Y " + y + " beside " + other + ", water " + g + " away";
                    }
                }
            }
        }
        assertTrue(faces > 1000, "only " + faces + " faces");
        assertTrue(worst <= 2, "a wall of " + worst + where);
    }

    @Test void theBenchesOfTwoRiversMeetWithoutAWall() {
        var high = new GateFixtures.Drawn().at(128, 400, 167, 16).to(640, 400, 167, 16, 8);
        for (int level : new int[]{159, 151}) {
            // The line between the two slants across the lattice, 26 to 38 blocks from both.
            var low = new GateFixtures.Drawn().at(128, 456, level, 16).to(640, 504, level, 16, 8);
            try (var both = valley(true, new GateFixtures.Drawn[]{high, low});
                 var one = valley(true, new GateFixtures.Drawn[]{low}); var other = valley(true, new GateFixtures.Drawn[]{high})) {
                assertNoWall(both, null, 187, 240, 400, 560, 500, (x, z) -> Math.min(shore(x, z, 128, 400, 640, 400, 8),
                    shore(x, z, 128, 456, 640, 504, 8)));
                var now = new BlockSample();
                var alone = new BlockSample();
                var tiled = new BlockSample();
                SideSteps.tile(tiled, new Cell[192 * 192], 192, 192, 320, 256);
                for (int z = 401; z < 500; z++) {
                    for (int x = 383; x >= 320; x--) {
                        double near = shore(x, z, 128, 456, 640, 504, 8), far = shore(x, z, 128, 400, 640, 400, 8);
                        both.sampleForPlacement(x, z, 187, now);
                        both.sampleForPlacement(x, z, 187, tiled);
                        assertEquals(now.height, tiled.height);
                        if (near > 0 && near <= 8) {
                            one.sampleForPlacement(x, z, 187, alone);
                            assertEquals(alone.height, now.height, "the shore of the lower river at " + x + " / " + z);
                        } else if (far > 0 && far <= 24) {
                            other.sampleForPlacement(x, z, 187, alone);
                            assertEquals(alone.height, now.height, 1.5, "the bench of the higher river at " + x + " / " + z);
                        }
                    }
                }
            }
        }
    }

    // Two tributaries of nearly one level, side by side, into a river below both of them. All four corners of a
    // square can stand beside the upper two while the lower one is the nearest water of a few columns between them.
    @Test void aThirdWaterBelowTwoOthersLeavesNoPitBetweenTheCorners() {
        var failed = new java.util.ArrayList<String>();
        for (boolean brooks : new boolean[]{false, true}) {
            for (int k = 0; k < 64; k++) {
                double dx = 400.5 + (k & 7), dz = 400.5 + (k >> 3), half = brooks ? 0 : 4;
                int left = 364 + (k & 7), right = left + 80, end = 440 + (k >> 3);
                var river = new GateFixtures.Drawn().at(dx - 296, dz + 48, 188, 16).to(dx + 304, dz + 48, 188, 16, 8);
                var west = new GateFixtures.Drawn().at(dx - 36, dz - 296, 200, 8).to(dx - 36, dz + 40, 200, 8, 8);
                var east = new GateFixtures.Drawn().at(dx + 44, dz - 296, 201, 8).to(dx + 44, dz + 40, 201, 8, 8);
                var wet = new java.util.ArrayList<RillPlan.Column>();
                for (int z = 260; brooks && z < end; z++) {
                    wet.add(new RillPlan.Column(left, z, 199, 200));
                    wet.add(new RillPlan.Column(right, z, 200, 201));
                }
                try (var r = valley(true, brooks ? new GateFixtures.Drawn[]{river} : new GateFixtures.Drawn[]{west, east, river})) {
                    assertNoWall(r, brooks ? RillPlan.of(wet) : null, 215, 370, 370, 440, 430,
                        (x, z) -> Math.min(shore(x, z, dx - 296, dz + 48, dx + 304, dz + 48, 8),
                            Math.min(shore(x, z, left + 0.5, 260, left + 0.5, end, half), shore(x, z, right + 0.5, 260, right + 0.5, end, half))));
                } catch (AssertionError e) {
                    failed.add((brooks ? "brooks" : "rivers") + " moved by " + (k & 7) + " / " + (k >> 3) + ": " + e.getMessage());
                }
            }
        }
        assertEquals(List.of(), failed);
    }

    // What a solve reads before its producer is stamped goes into the store, and a stored word may not move.
    @Test void aSolveStillReadsEachBenchByItsNearestWaterAlone() {
        var high = new GateFixtures.Drawn().at(128, 400, 167, 16).to(640, 400, 167, 16, 8);
        var low = new GateFixtures.Drawn().at(128, 472, 151, 16).to(640, 472, 151, 16, 8);
        try (var stamped = valley(true, new GateFixtures.Drawn[]{high, low}); var upper = valley(true, high); var lower = valley(true, low);
             var both = pending(stamped); var one = pending(upper); var other = pending(lower)) {
            var out = new BlockSample();
            var alone = new BlockSample();
            for (int z = 409; z < 464; z++) {
                both.sampleForPlacement(300, z, 187, out);
                (z <= 436 ? one : other).sampleForPlacement(300, z, 187, alone);
                assertEquals(alone.height, out.height, 1e-9, "at " + z);
            }
            both.sampleForPlacement(300, 440, 187, out);
            stamped.sampleForPlacement(300, 440, 187, alone);
            assertTrue(alone.height > out.height + 4);
        }
    }

    private static FluvialReader pending(FluvialReader finished) {
        var h = finished.h;
        var read = h.read.copy();
        read.gradedFills = false;
        return new FluvialReader(new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read),
            finished.tiles, finished.v);
    }

    @Test void theBenchesOfARillAndARiverMeetWithoutAWall() {
        var river = new GateFixtures.Drawn().at(128, 400, 144, 16).to(640, 400, 144, 16, 8);
        var brook = new java.util.ArrayList<RillPlan.Column>();
        for (int x = 160; x < 600; x++) brook.add(new RillPlan.Column(x, 462 + (x - 160) / 24, 154, 155));
        try (var r = valley(true, new GateFixtures.Drawn[]{river})) {
            assertNoWall(r, RillPlan.of(brook), 170, 240, 400, 520, 470, (x, z) -> {
                double best = shore(x, z, 128, 400, 640, 400, 8);
                for (var p : brook) best = Math.min(best, Math.hypot(x - p.x(), z - p.z()));
                return best;
            });
        }
    }

    @Test void theBenchesOfALakeAndARiverMeetWithoutAWall() {
        var river = new GateFixtures.Drawn().at(480, 200, 154, 16).to(470, 560, 154, 16, 8);
        var lake = GateFixtures.flatForm(0, new int[]{30, 30, 50, 60}, 154, 163);
        try (var r = valley(true, river, lake)) {
            assertNoWall(r, null, 180, 404, 260, 470, 460, (x, z) -> {
                double best = shore(x, z, 480, 200, 470, 560, 8);
                double dx = Math.max(0, x - 400), dz = Math.max(0, Math.max(240 - z, z - 480));
                return Math.min(best, Math.hypot(dx, dz) - 4);
            });
        }
    }

    @Test void theFallOfARillDoesNotRunOnAcrossTheSlope() {
        for (int fall : new int[]{5, 8}) {
            var brook = new java.util.ArrayList<RillPlan.Column>();
            for (int x = 200; x < 360; x++) {
                int y = x < 281 ? 130 : 130 - fall;
                brook.add(new RillPlan.Column(x, 752 + (x - 200) / 5, y - 1, y));
            }
            try (var r = valley(true)) {
                assertNoWall(r, RillPlan.of(brook), 150, 240, 700, 330, 830, (x, z) -> {
                    double best = 1000;
                    for (var p : brook) best = Math.min(best, Math.hypot(x - p.x(), z - p.z()));
                    return best;
                });
            }
        }
    }

    // A bank may drop with its own fall beside the water. From twelve blocks on nobody may see it as a line.
    private static void assertBrokenWall(FluvialReader r, RillPlan rills, double base, double fall, int upper, int lip,
                                         int x0, int z0, int x1, int z1, Gap gap) {
        var out = new BlockSample();
        var plain = new BlockSample();
        int width = x1 - x0 + 1;
        int[] row = new int[width];
        var faces = new java.util.ArrayList<double[]>();
        try (var pool = pending(r)) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    double g = gap.at(x, z);
                    int i = x - x0, y = Integer.MIN_VALUE, north = z > z0 ? row[i] : y, west = i > 0 ? row[i - 1] : y;
                    if (g > 0.5 && g <= 24) {
                        r.sampleForPlacement(x, z, base, out, false, rills);
                        pool.sampleForPlacement(x, z, base, plain, false, rills);
                        if (g <= 6) assertEquals(plain.height, out.height, "the shore at " + x + " / " + z);
                        // The slope is filled up from below. Inside sixteen blocks it takes two at most above the fall.
                        if (g <= 16 && x < lip - 8) assertTrue(out.height >= Math.min(upper, plain.height) - 2,
                            "above the fall at " + x + " / " + z + " Y " + out.height + ", without the slope " + plain.height);
                        if (g >= 12) y = (int) Math.floor(out.height);
                    }
                    row[i] = y;
                    if (y == Integer.MIN_VALUE) continue;
                    if (north != Integer.MIN_VALUE && Math.abs(y - north) >= 3) faces.add(new double[]{x, z - 0.5});
                    if (west != Integer.MIN_VALUE && Math.abs(y - west) >= 3) faces.add(new double[]{x - 0.5, z});
                }
            }
        }
        double longest = 0;
        String where = "";
        for (var a : faces) {
            var line = new java.util.ArrayList<>(List.of(a));
            for (int i = 0; i < line.size(); i++) {
                for (var b : faces) {
                    if (!line.contains(b) && Math.hypot(b[0] - line.get(i)[0], b[1] - line.get(i)[1]) <= 1.5) line.add(b);
                }
            }
            for (var b : line) {
                double length = Math.hypot(b[0] - a[0], b[1] - a[1]);
                if (length > longest) {
                    longest = length;
                    where = " from " + a[0] + " / " + a[1] + " to " + b[0] + " / " + b[1];
                }
            }
        }
        // Twenty blocks have to be climbed somewhere. No line may be longer than ten there either.
        assertTrue(longest <= (fall > 12 ? 10 : 3), "beside a fall of " + fall + " a wall runs on for " + longest + where);
    }

    @Test void theWallBesideTheFallOfARillBreaksUpWithinTwelveBlocks() {
        for (int fall : new int[]{5, 8, 12}) {
            var brook = new java.util.ArrayList<RillPlan.Column>();
            for (int x = 200; x < 360; x++) {
                int y = x < 281 ? 130 : 130 - fall;
                brook.add(new RillPlan.Column(x, 752 + (x - 200) / 5, y - 1, y));
            }
            try (var r = valley(true)) {
                assertBrokenWall(r, RillPlan.of(brook), 150, fall, 130, 281, 240, 730, 330, 810, (x, z) -> {
                    double best = 1000;
                    for (var p : brook) best = Math.min(best, Math.hypot(x - p.x(), z - p.z()));
                    return best;
                });
            }
        }
    }

    // Quick 14259 / 19351. This rill climbs five blocks in four for all of its length, faster than the slope below a fall.
    @Test void aRillThatClimbsSteeplyForLongGetsNoRidgeBesideIt() {
        var brook = new java.util.ArrayList<RillPlan.Column>();
        for (int x = 200; x < 360; x++) brook.add(new RillPlan.Column(x, 752, 79 + (x - 200) * 5 / 4, 80 + (x - 200) * 5 / 4));
        try (var r = valley(true)) {
            var out = new BlockSample();
            var plan = RillPlan.of(brook);
            for (int z = 756; z <= 790; z++) {
                for (int x = 240; x <= 290; x++) {
                    int water = 80 + (x - 200) * 5 / 4;
                    // Forty blocks are cut off this hillside. The bench finds it ten below the water.
                    r.sampleForPlacement(x, z, water + 30, out, false, plan);
                    assertTrue(out.height <= water + 5, "a ridge at " + x + " / " + z + " Y " + out.height + " beside water at " + water);
                }
            }
        }
    }

    // Full 30264 / 13272. The slope below a tall fall ended on a line of the lattice and dropped the rest there.
    @Test void theWallBesideTheFallOfARiverBreaksUpWithinTwelveBlocks() {
        for (int fall : new int[]{5, 8, 12, 20}) {
            var river = new GateFixtures.Drawn().at(128, 390, 167, 16).to(320, 410, 167, 16, 8)
                .at(320.6, 410, 167 - fall, 16).to(600, 440, 167 - fall, 16, 8);
            try (var r = valley(true, river)) {
                assertBrokenWall(r, null, 187, fall, 167, 320, 260, 360, 390, 470,
                    (x, z) -> Math.min(shore(x, z, 128, 390, 320, 410, 8), shore(x, z, 320.6, 410, 600, 440, 8)));
            }
        }
    }

    @Test void aLipInsideABendEndsInASlope() {
        var bend = new GateFixtures.Drawn().at(128, 400, 167, 16).to(304, 400, 167, 16, 8)
            .at(308, 404, 167, 16).at(308.5, 404.5, 162, 16).to(400, 496, 162, 16, 8);
        try (var r = valley(true, bend)) {
            assertNoWall(r, null, 187, 240, 424, 340, 480, (x, z) -> Math.min(shore(x, z, 128, 400, 304, 400, 8),
                shore(x, z, 304, 400, 400, 496, 8)));
        }
    }

    @Test void theFilledBenchesOfTwoRiversMeetWithoutAWall() {
        try (var r = hollow(true, true, 172, new GateFixtures.Drawn().at(128, 456, 157, 16).to(640, 504, 157, 16, 8))) {
            assertNoWall(r, null, 145, 240, 400, 560, 500, (x, z) -> Math.min(shore(x, z, 128, 400, 640, 400, 8),
                shore(x, z, 128, 456, 640, 504, 8)));
        }
    }

    // Beside a stored fill the search goes twice as far. Of two neighbours one may have some fill and the other none.
    @Test void aTraceOfFillDoesNotShowTheCutAnotherWater() {
        var low = new GateFixtures.Drawn().at(128, 400, 155, 16).to(640, 400, 155, 16, 8);
        var high = new GateFixtures.Drawn().at(128, 504, 175, 16).to(640, 504, 175, 16, 8);
        try (var r = valley(true, new GateFixtures.Drawn[]{low, high})) {
            var tile = r.tiles.tile(0, 0);
            var out = new BlockSample();
            for (int z = 409; z < 495; z++) {
                double[] height = new double[2];
                for (int k = 0; k < 2; k++) {
                    out.height = 150;
                    out.water = Double.NaN;
                    ValleyBench.limit(r, null, 300, z, 190, tile, out, 190 + 0.01 * k);
                    height[k] = out.height;
                }
                assertEquals(height[0], height[1], 1, "at " + z);
            }
        }
    }

    @Test void aWetRillOutsideTheIndexKeepsItsBedAndOwnsOnlyItsPlan() {
        try (var r = valley(true)) {
            var out = new BlockSample();
            var wet = RillPlan.of(List.of(new RillPlan.Column(256, 752, 109, 110)));
            r.sampleForPlacement(256, 776, 130, out, false, wet);
            assertTrue(out.height >= 108);
            r.sampleForPlacement(256, 752, 130, out, false, wet);
            assertTrue(out.height < 109);
            r.sampleForPlacement(256, 776, 130, out, false, RillPlan.EMPTY);
            assertTrue(out.height < 100);
        }
    }

    @Test void aFailedNeighbourReadLeavesTheLakeCornerUnseen() {
        var lake = GateFixtures.flatForm(0, new int[]{124, 50, 124, 50}, 154, 167);
        var west = lake.tiles[0];
        var east = new StoredForm.Tile(1, 0, west.dz, null, west.flags, null);
        var header = new StoredForm.Header(lake.header.version, 0, 0, 8, 256, 128, 63, lake.header.read);
        int[] reads = {0};
        TileSource tiles = (tx, tz) -> {
            if (tx != 0) return east;
            if (++reads[0] == 1) throw new IllegalStateException("interrupted lake scan");
            return west;
        };
        try (var r = FluvialReader.fromStored(header, tiles, lake.vectors, lake.adaptiveFacts())) {
            var out = new BlockSample();
            out.height = 147;
            out.water = out.benchLakeGap = Double.NaN;
            assertThrows(IllegalStateException.class, () -> ValleyBench.limit(r, null, 1024, 400, 187, east, out, 187));
            ValleyBench.limit(r, null, 1024, 400, 187, east, out, 187);
            assertEquals(5, reads[0]); // One aborted scan, then all four corners.
            assertEquals(28, out.benchLakeGap);
            assertTrue(out.height > 147);
        }
    }

    @Test void lakeBenchReachesPastTheDistanceCapButGivesWayToTheCloserOutlet() {
        var river = new GateFixtures.Drawn().at(444, 280, 144, 16).to(444, 640, 144, 16, 8);
        var lake = GateFixtures.flatForm(0, new int[]{30, 35, 50, 50}, 154, 167);
        try (var r = valley(true, river, lake)) {
            var out = new BlockSample();
            r.sampleForPlacement(212, 336, 187, out);
            assertTrue(out.height >= 165 && out.height <= 169);
            r.sampleForPlacement(416, 336, 187, out);
            assertTrue(out.height >= 165 && out.height <= 169);
            r.sampleForPlacement(428, 336, 164, out);
            assertTrue(out.height >= 142 && out.height <= 146);
            r.sampleForPlacement(212, 336, 159, out);
            assertEquals(159, out.height);
        }
    }
}
