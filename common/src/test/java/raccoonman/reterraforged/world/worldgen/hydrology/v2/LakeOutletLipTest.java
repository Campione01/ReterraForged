package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.*;

class LakeOutletLipTest {
    @Test void aTributaryOnTheStraightApproachPinsOnlyANonOutlet() {
        for (boolean outlet : new boolean[]{true, false}) {
            int node = outlet ? 0 : 8;
            var land = GateFixtures.flatForm(0, new int[]{node, 0, node, 0}, 110, 120);
            var lines = GateFixtures.drawnVectors(land,
                new GateFixtures.Drawn().at(0, 0, 120, 20).at(4, 0, 120, 20).at(12, 0, 120, 20)
                    .at(12, 8, 120, 20).at(12, 12, 119, 20),
                new GateFixtures.Drawn().at(4, 24, 120, 6).at(4, 0, 120, 6));
            lines.receiving[1] = 0;
            lines.end[1] = ChannelVectors.END_JOIN;
            var table = RiverTable.neutral(lines, 1);
            Arrays.fill(table.types.type(), (byte) RiverTypes.MEANDERING);
            Arrays.fill(table.reach, (byte) ColumnClass.PLACE_BED);
            var h = land.header;
            var read = h.read.copy();
            read.softWaters = read.riverTable = read.c4Hydraulics = read.poolLips = read.riffleFronts = read.lakeEnds = true;
            var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, h.spacing, h.width, h.height, 40, read);
            var form = new StoredForm(header, land.tiles, lines.withTable(table));
            var source = form.source();
            int[] reads = {0};
            TileSource counted = (x, z) -> {
                reads[0]++;
                return source.tile(x, z);
            };
            try (var eager = new FluvialReader(form);
                 var lazy = new FluvialReader(form.header, counted, form.vectors)) {
                assertEquals(0, reads[0]);
                same(outlet ? 119 : 120, eager.sectionLevel(2, .5));
                assertEquals(outlet, StepFront.held(eager.fronts(0)[2]));
                assertArrayEquals(eager.fronts(0), lazy.fronts(0));
                same(eager.sectionLevel(2, .5), lazy.sectionLevel(2, .5));
                same(eager.sectionLevel(2, 0), lazy.sectionLevel(2, 0));
                same(eager.referenceLevel(2, .5, 2), lazy.referenceLevel(2, .5, 2));
                assertEquals(1, reads[0]);
            }
        }
    }

    @Test void deferredFrontsUseTheSameLakeLipAsTheLiveProjection() {
        var land = GateFixtures.flatForm(0, new int[]{40, 60, 40, 60}, 110, 120);
        var line = GateFixtures.drawnVectors(land,
            new GateFixtures.Drawn().at(320, 480, 120, 10).at(352, 480, 120, 10).at(352, 488, 119, 10));
        var h = land.header;
        var read = h.read.copy();
        read.softWaters = read.riverTable = read.c4Hydraulics = read.poolLips = read.riffleFronts = true;
        read.lakeEnds = read.sameLakeInletBed = true;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, h.spacing, h.width, h.height, 40, read);
        var form = new StoredForm(header, land.tiles, line.withTable(RiverTable.neutral(line, 1)));
        var source = form.source();
        int[] reads = {0};
        TileSource tiles = (x, z) -> {
            reads[0]++;
            return source.tile(x, z);
        };
        try (var eager = new FluvialReader(form);
             var lazy = new FluvialReader(header, tiles, form.vectors)) {
            assertEquals(0, reads[0]);
            var expected = new BlockSample();
            var actual = new BlockSample();
            eager.sampleForPlacement(351, 480, 128, expected);
            lazy.sampleForPlacement(351, 480, 128, actual);
            assertEquals(119, expected.water);
            assertEquals(1, expected.waterSegment);
            assertEquals(expected.water, actual.water);
            assertEquals(expected.waterSegment, actual.waterSegment);
            assertArrayEquals(eager.derived().fronts(), lazy.derived().fronts());
        }
    }

    // A stream leaving a lake at 150 from a vertex in it, the outlet at (-24, -40) on a right-angle bend whose run
    // reaches 9 blocks back up the first segment, then a 29-block fall to (-24, -8).
    private static final float[] X = {-56, -24, -24, -24};
    private static final float[] Z = {-40, -40, -8, 24};
    private static final float[] WATER = {150, 149, 120, 119};
    private static final float[] WIDTH = {12, 12, 12, 12};

    private static void same(double expected, double actual) {
        assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual),
            expected + " vs " + actual);
    }

    private static float[] twice(float[] a) {
        float[] b = Arrays.copyOf(a, 2 * a.length);
        System.arraycopy(a, 0, b, a.length, a.length);
        return b;
    }

    // Collinear control at 1008. Only the head at 976 identifies the
    // originating lake. The approach and first bend reach into tile 1.
    private static StoredForm crossing(boolean lake, boolean sides) {
        int n = EDGE * EDGE;
        Tile[] tiles = new Tile[2];
        for (int tx = 0; tx < 2; tx++) {
            byte[] flags = new byte[n];
            short[] floor = new short[n], ids = new short[n];
            Arrays.fill(flags, (byte) OWNED);
            Arrays.fill(floor, (short) (160 / Z_QUANTUM));
            if (tx == 0) {
                int source = (APRON_LO + 3) * EDGE + APRON_LO + (lake ? 122 : 100);
                flags[source] |= LAKE;
                ids[source] = 1;
                floor[source] = (short) (149 / Z_QUANTUM);
            }
            tiles[tx] = new Tile(tx, 0, new short[n], floor, flags, ids);
        }
        var rp = new ReadParameters();
        if (!sides) rp.sideReach = 0;
        var h = new Header(VERSION, 0, -64, 8, 144, 16, 63, rp);
        int[] offsets = new int[145], segments = new int[144 * 4];
        Arrays.setAll(offsets, i -> 4 * i);
        Arrays.setAll(segments, i -> i % 4);
        var vectors = ChannelVectors.of(new int[]{0, 5},
            new float[]{976, 1008, 1040, 1040, 1040}, new float[]{-40, -40, -40, -8, 24},
            new float[]{151, 150, 149, 120, 119}, new float[]{3, 3, 3, 3, 3}, new float[]{12, 12, 12, 12, 12},
            new int[]{1}, new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN}, new float[]{151}, new int[]{1},
            0, -64, 36, 4, offsets, segments);
        return new StoredForm(h, tiles, vectors);
    }

    @Test
    void oneBendReservesTheAlternativePrefixWithoutAnInheritanceAllowance() {
        // Three vertices saturate the bend estimate. No unused run or
        // correction integral can hide the deferred outlet's allocation.
        var v = ChannelVectors.of(new int[]{0, 3}, Arrays.copyOf(X, 3), Arrays.copyOf(Z, 3),
            Arrays.copyOf(WATER, 3), new float[]{3, 3, 3}, Arrays.copyOf(WIDTH, 3), new int[]{1},
            new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN}, new float[]{150}, new int[]{1},
            -64, -64, 1, 1, new int[]{0, 2}, new int[]{0, 1});
        var h = new Header(VERSION, -64, -64, 8, 16, 16, 63, new ReadParameters());
        try (var reader = new FluvialReader(h, (x, z) -> fail("unexpected tile read"), v)) {
            assertEquals(reader.bytes(), FluvialReader.actualReaderBytes(v, h.read, false));
        }
    }

    @Test
    void damagedHeadIsOnlyNeededWhereTheLakeCanChangeTheAnswer() {
        StoredForm form = crossing(true, true);
        var source = form.source();
        int[] reads = new int[2];
        TileSource damaged = (tx, tz) -> {
            reads[tx]++;
            if (tx == 0) throw new IllegalStateException("damaged head");
            return source.tile(tx, tz);
        };
        try (var reader = FluvialReader.fromStored(form.header, damaged, form.vectors, AdaptiveFacts.EMPTY)) {
            assertArrayEquals(new int[2], reads);
            var out = new BlockSample();
            reader.sample(1025, -40, 160, out);
            same(149.46875, out.water);
            // A dry projection on the previous segment must not reach
            // across the tile boundary before this wet winner is known.
            reader.sample(1040, -24, 160, out);
            same(134.5, out.water);
            assertEquals(0, reads[0]);
            for (int i = 1; i <= 2; i++) {
                var failure = assertThrows(IllegalStateException.class, () -> reader.sample(1034, -40, 160, out));
                assertEquals("damaged head", failure.getMessage());
                assertEquals(i, reads[0]);
                reader.sample(1040, 8, 160, out);
                same(119.5, out.water);
            }
            assertEquals(2, reads[0]);
        }
    }

    @Test
    void deferredProfilesMatchSolvedWaterAndBanksForEitherSource() {
        for (boolean sides : new boolean[]{true, false}) {
            var form = crossing(true, sides);
            for (boolean lake : new boolean[]{true, false}) {
                // Bind exactly the same vectors to two different rasters.
                var raster = crossing(lake, sides);
                var source = raster.source();
                int[] heads = {0};
                TileSource counted = (tx, tz) -> {
                    if (tx == 0) heads[0]++;
                    return source.tile(tx, tz);
                };
                try (var solved = new FluvialReader(raster);
                     var lazy = FluvialReader.fromStored(form.header, counted, form.vectors, AdaptiveFacts.EMPTY)) {
                    assertEquals(0, heads[0]);
                    assertTrue(lazy.bytes() <= FluvialReader.actualReaderBytes(form.vectors, form.header.read, false));
                    // Its tables are only right together with the outlets it has yet to decide.
                    assertThrows(IllegalStateException.class, () -> lazy.over(form.vectors));
                    var expected = new BlockSample();
                    var actual = new BlockSample();
                    lazy.sample(1034, -40, 160, actual);
                    same(lake ? 149.1875 : 140.84375, actual.water);
                    for (int z = -55; z <= 24; z++) {
                        for (int x = 1026; x <= 1056; x++) {
                            solved.sample(x, z, 160, expected);
                            lazy.sample(x, z, 160, actual);
                            same(expected.water, actual.water);
                            same(expected.height, actual.height);
                            same(expected.floor, actual.floor);
                            same(expected.sideCut, actual.sideCut);
                            assertEquals(expected.landform, actual.landform);
                        }
                    }
                    assertEquals(1, heads[0]);
                }
            }
        }
    }

    private static FluvialReader reader(float[] lakeLevel, double bendInherit) {
        int n = EDGE * EDGE;
        byte[] flags = new byte[n];
        Arrays.fill(flags, (byte) OWNED);
        short[] zf = new short[n], lakes = new short[n];
        Arrays.fill(zf, (short) (160 / Z_QUANTUM));
        int head = (APRON_LO + 3) * EDGE + APRON_LO + 1;
        flags[head] |= LAKE;
        lakes[head] = 1;
        zf[head] = (short) (149 / Z_QUANTUM);
        var tile = new Tile(0, 0, new short[n], zf, flags, lakes);
        var rp = new ReadParameters();
        rp.bendInherit = bendInherit;
        var h = new Header(VERSION, -64, -64, 8, 16, 16, 63, rp);
        int[] offsets = new int[17], segments = new int[48];
        Arrays.setAll(offsets, i -> 3 * i);
        Arrays.setAll(segments, i -> i % 3);
        var vectors = ChannelVectors.of(new int[]{0, 4}, X, Z, WATER, new float[]{3, 3, 3, 3}, WIDTH, new int[]{1},
            new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN}, lakeLevel, new int[]{1}, -64, -64, 4, 4,
            offsets, segments);
        return new FluvialReader(new StoredForm(h, new Tile[]{tile}, vectors));
    }

    @Test
    void aStreamLeavingALakeKeepsTheLakeProfileUpToItsOutlet() {
        try (var outlet = reader(new float[]{150}, 1); var boundary = reader(new float[]{150}, 0);
             var ordinary = reader(new float[]{151}, 1); var revision4 = reader(new float[]{150}, -1)) {
            var out = new BlockSample();
            for (int x : new int[]{-50, -30, -25}) {
                double t = (x + 56) / 32.0;
                double kept = WATER[0] + t * (WATER[1] - WATER[0]);
                for (var reader : new FluvialReader[]{outlet, boundary}) {
                    reader.sample(x, -40, 160, out);
                    same(kept, out.water);
                }
                for (var reader : new FluvialReader[]{ordinary, revision4}) {
                    reader.sample(x, -40, 160, out);
                    same(x == -50 ? kept : 140.84375, out.water);
                }
            }
            // Below the outlet both take the bend run's level.
            for (var reader : new FluvialReader[]{outlet, ordinary}) {
                reader.sample(-24, -36, 160, out);
                same(140.84375, out.water);
            }
        }
    }

    @Test
    void onlyTheOutletsFirstSegmentLeavesTheRuns() {
        int[] start = {0, 4, 8};
        float[] water = twice(WATER);
        for (double inherit : new double[]{-1, 1}) {
            var rp = new ReadParameters();
            rp.bendInherit = inherit;
            var plain = FluvialReader.bendRuns(rp, start, twice(X), twice(Z), water, twice(WIDTH));
            var runs = FluvialReader.bendRuns(rp, start, twice(X), twice(Z), water, twice(WIDTH),
                new boolean[]{true, false});
            assertTrue(plain.effectiveLevel(0, 0, 0.8125) < 141);
            double last = Double.POSITIVE_INFINITY;
            for (int q = 0; q < 3; q++) {
                for (int i = 0; i <= 64; i++) {
                    double t = i / 64.0;
                    double level = runs.effectiveLevel(0, q, t);
                    same(q == 0 ? water[0] + t * (water[1] - water[0]) : plain.effectiveLevel(0, q, t), level);
                    assertTrue(level <= last);
                    last = level;
                    same(plain.effectiveLevel(1, q + 4, t), runs.effectiveLevel(1, q + 4, t));
                }
            }
        }
    }

    @Test
    void twoEqualLakesCannotClaimAnUnrelatedHeadAtTheirLevel() {
        int n = EDGE * EDGE;
        byte[] flags = new byte[n];
        short[] floor = new short[n], lakes = new short[n];
        Arrays.fill(flags, (byte) OWNED);
        Arrays.fill(floor, (short) (160 / Z_QUANTUM));
        int[] start = {0, 4, 8, 12}, offsets = new int[49], pieces = new int[48 * 9];
        float[] x = new float[12], z = new float[12], water = new float[12], depth = new float[12], width = new float[12];
        for (int s = 0; s < 3; s++) {
            for (int j = 0; j < 4; j++) {
                int at = start[s] + j;
                x[at] = X[j];
                z[at] = Z[j] + s * 128;
                water[at] = WATER[j];
                depth[at] = 3;
                width[at] = WIDTH[j];
            }
            if (s == 2) continue;
            int node = (APRON_LO + 3 + 16 * s) * EDGE + APRON_LO + 1;
            flags[node] |= LAKE;
            lakes[node] = (short) (s + 1);
            floor[node] = (short) (149 / Z_QUANTUM);
        }
        Arrays.setAll(offsets, i -> i * 9);
        Arrays.setAll(pieces, i -> i % 9 + i % 9 / 3);
        var rp = new ReadParameters();
        rp.bendInherit = 1;
        var header = new Header(VERSION, -64, -64, 8, 16, 48, 63, rp);
        var tile = new Tile(0, 0, new short[n], floor, flags, lakes);
        var vectors = ChannelVectors.of(start, x, z, water, depth, width, new int[]{1, 1, 1},
            new int[]{-1, -1, -1}, new byte[]{1, 1, 1}, new float[]{150, 150}, new int[]{1, 1},
            -64, -64, 4, 12, offsets, pieces);
        try (var reader = new FluvialReader(new StoredForm(header, new Tile[]{tile}, vectors))) {
            var out = new BlockSample();
            for (int s = 0; s < 3; s++) {
                reader.sample(-30, -40 + s * 128, 160, out);
                same(s < 2 ? 149.1875 : 140.84375, out.water);
                reader.sample(-24, -36 + s * 128, 160, out);
                same(140.84375, out.water);
            }
        }
        assertFalse(FluvialReader.outletAt(header, (tx, tz) -> null, vectors, 0));
        assertFalse(FluvialReader.lip(rp, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY));
        assertFalse(FluvialReader.lip(rp, 150, Float.NaN));
    }

    @Test
    void aCollinearControlCannotPullTheLakeDownBeforeTheFirstTurn() {
        // Seed 42: the second station is still on the same diagonal as the first.
        var rp = new ReadParameters();
        rp.bendInherit = 1;
        int[] start = {0, 5};
        float[] x = {7212, 7224, 7236, 7224, 7224}, z = {19728, 19740, 19752, 19764, 19776};
        float[] water = {202.43597f, 201.43597f, 200.464f, 179.37f, 179.25f};
        float[] width = {15.509f, 15.509f, 15.51f, 15.511f, 15.512f};
        var ordinary = FluvialReader.bendRuns(rp, start, x, z, water, width);
        var lake = FluvialReader.bendRuns(rp, start, x, z, water, width, new boolean[]{true});
        assertTrue(ordinary.effectiveLevel(0, 1, 0.75) < water[2]);
        for (int q = 0; q < 4; q++) {
            for (int k = 0; k <= 32; k++) {
                double t = k / 32.0;
                double level = q < 2 ? water[q] + t * (water[q + 1] - water[q]) : ordinary.effectiveLevel(0, q, t);
                same(level, lake.effectiveLevel(0, q, t));
            }
        }
        assertTrue(lake.effectiveLevel(0, 1, 1) >= lake.effectiveLevel(0, 2, 0));
    }
}
