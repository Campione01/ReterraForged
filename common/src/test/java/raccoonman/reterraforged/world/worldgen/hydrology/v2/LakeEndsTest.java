package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

class LakeEndsTest {
    private static final float LEVEL = 299.75f;
    private static final double BED = 276;
    private static final int X = 344, Z = 480;
    private static final int[] BROAD = {40, 40, 80, 80};

    @Test
    void aRepeatedInletPinNeitherAddsACapNorHidesTheNextChord() {
        for (boolean marked : new boolean[]{false, true}) {
            var flat = GateFixtures.flatForm(0, BROAD, 99, 100, "lakeEnds", "1",
                "sameLakeInletBed", "1", "softWaters", marked ? "1" : "0");
            var inlet = new GateFixtures.Drawn().at(X - 128, Z, 102, 16).at(X - 64, Z, 100, 16)
                .at(X, Z, 100, 16).at(X, Z, 100, 16).at(X + 8, Z, 100, 16);
            var v = GateFixtures.drawnVectors(flat, inlet);
            java.util.Arrays.fill(v.depth, 5);
            v.end[0] = ChannelVectors.END_LAKE;
            try (var reader = new FluvialReader(new StoredForm(flat.header, flat.tiles, v))) {
                // Four blocks from the mouth only the last chord grades 99 toward 95 by smooth(4 / 16).
                double bed = LakeColumns.sameLakeInletBed(reader, X + 4, Z, 0, 100, 99, null);
                assertEquals(marked ? 98.375 : 96.951171875, bed, 1e-9);
            }
        }
    }

    @Test
    void aTileReusesTheWholeRowAtTwoOutletsOfASmallLake() {
        var flat = GateFixtures.flatForm(0, new int[]{40, 40, 47, 47}, BED, LEVEL);
        var lines = GateFixtures.drawnVectors(flat,
            new GateFixtures.Drawn().at(320, 352, LEVEL, 8).to(280, 352, LEVEL - 1, 8, 8),
            new GateFixtures.Drawn().at(376, 352, LEVEL, 8).to(416, 352, LEVEL - 1, 8, 8));
        var table = RiverTable.neutral(lines, 1);
        table.reach[table.start[0]] = table.reach[table.start[1]] = ColumnClass.PLACE_ROCK;
        var h = flat.header;
        var read = h.read.copy();
        read.lakeEnds = read.riverTable = true;
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        var form = new StoredForm(header, flat.tiles, lines.withTable(table));
        try (var reader = FluvialReader.fromStored(header, form.source(), form.vectors, AdaptiveFacts.EMPTY);
             var other = FluvialReader.fromStored(header, form.source(), form.vectors, AdaptiveFacts.EMPTY)) {
            var out = new BlockSample();
            SideSteps.tile(out, new Cell[192 * 192], 192, 224, 224, 256);
            var row = new LakeBasin.Surface[6];
            for (int z = 352; z <= 353; z++) {
                for (int i = 0; i < row.length; i++) {
                    LakeBasin.locate(reader, form.tiles[0], 224 + i * 32, z, null, out);
                    if (z == 352) row[i] = out.basin.surface;
                    else assertSame(row[i], out.basin.surface);
                }
            }
            assertEquals(2, reader.derived().lakeEnds().length);
            // Move down a whole band. The lane may refill its six squares
            // but a point reader must keep the original, published survey.
            var point = new BlockSample();
            LakeBasin.locate(reader, form.tiles[0], 320, 352, null, point);
            var original = point.basin.surface;
            assertNotSame(original, row[3]);
            for (int i = 0; i < row.length; i++) {
                int x = 224 + i * 32;
                LakeBasin.locate(reader, form.tiles[0], x, 384, null, out);
                LakeBasin.locate(other, form.tiles[0], x, 384, null, point);
                assertSame(row[i], out.basin.surface);
                assertArrayEquals(point.basin.surface.raster, row[i].raster);
                assertArrayEquals(point.basin.surface.lake, row[i].lake);
                assertArrayEquals(point.basin.surface.depth, row[i].depth);
                assertArrayEquals(point.basin.surface.outlet, row[i].outlet);
            }
            assertSame(original, LakeBasin.raster(reader, 320, 352, null));
            assertTrue(original.matches(304, 336, null));
            LakeBasin.locate(reader, form.tiles[0], 320, 385, RillPlan.EMPTY, out);
            assertNotSame(row[3], out.basin.surface);
            LakeBasin.locate(other, form.tiles[0], 352, 385, null, out);
            assertNotSame(row[4], out.basin.surface);
            SideSteps.finish(out);
            assertNull(out.steps);
        }
    }

    @Test
    void armsAreSubmergedAtTheHighLakesOwnLevel() {
        for (int width : new int[] {12, 20}) {
            // Even the 12-wide test river crosses land in the last two widths.
            var form = lake(new int[]{42, 40, 82, 80}, LEVEL, width, 0.25, true);
            assertTrue(LEVEL - form.header.seaLevel > 127);
            assertNull(form.vectors.deltas);
            try (var reader = new FluvialReader(form)) {
                assertEquals(1, reader.derived().lakeEnds().length);
                var out = new BlockSample();
                int arms = 0;
                boolean deep = false;
                int shoals = 0;
                for (int dz = -width; dz <= width; dz++) {
                    reader.sample(X + width / 2, Z + dz, 300, out);
                    assertEquals(BlockSample.LAKE, out.landform);
                    assertEquals(0, out.lake);
                    assertEquals(LEVEL, out.water);
                    assertEquals(out.height, out.bed);
                    double depth = out.water - out.bed;
                    assertTrue(Math.floor(out.water) > Math.floor(out.bed));
                    if (depth >= 0.5 && depth <= 1) shoals++;
                    boolean channel = depth > 3.5 && depth <= 5;
                    if (channel && !deep) arms++;
                    deep = channel;
                }
                assertEquals(width == 12 ? 2 : 3, arms);
                assertTrue(shoals > 0);
                reader.sample(X, Z, 300, out);
                assertEquals(LEVEL, out.water);
                assertTrue(out.bed <= LEVEL - 2);
            }
        }
    }

    @Test
    void theWetArmContinuesAcrossTheLastRiverFace() {
        var form = lake(new int[]{43, 40, 82, 80}, LEVEL, 40, 0.25, true);
        form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var river = new BlockSample();
            var lake = new BlockSample();
            int x = X;
            reader.sampleForPlacement(x, Z, 300, river);
            while (x > X - 40 && river.landform == BlockSample.LAKE) {
                reader.sampleForPlacement(--x, Z, 300, river);
            }
            reader.sampleForPlacement(x + 1, Z, 300, lake);
            assertEquals(BlockSample.CHANNEL, river.landform);
            assertEquals(BlockSample.LAKE, lake.landform);
            assertEquals(Math.floor(river.water), Math.floor(lake.water));
            assertTrue(lake.water - lake.bed > 3);
            assertTrue(Math.abs(lake.bed - river.bed) < 1.5, x + " " + river.bed + " to " + lake.bed);
        }
    }

    @Test
    void widthGradeAndAreaAreInclusiveAndRequireTheStoredOption() {
        // 45 nodes at eight-block spacing give exactly 20 W². A quarter block in 125 is the limiting grade.
        int[] enough = {42, 58, 50, 62};
        double inlet = depth(lake(enough, LEVEL, 12, 0.25, true), X, Z);
        assertTrue(inlet >= 2 && inlet <= 5);
        assertTrue(depth(lake(enough, LEVEL, 11, 0, true), X + 6, Z + 1) > 5);
        assertTrue(depth(lake(enough, LEVEL, 12, 0.5, true), X + 6, Z + 1) > 5);
        assertTrue(depth(lake(new int[] {42, 58, 49, 62}, LEVEL, 12, 0, true), X + 6, Z + 1) > 5);
        assertTrue(depth(lake(enough, LEVEL, 12, 0.25, false), X + 6, Z + 1) > 5);
    }

    @Test
    void aLowFlatBreaksTheSurfaceOnlyBetweenTheArms() {
        var form = lake(BROAD, LEVEL, 20, 0, true);
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            int dry = 0;
            for (int dx = 12; dx <= 44; dx++) for (int dz = -24; dz <= 24; dz++) {
                reader.sample(X + dx, Z + dz, 300, out);
                if (Double.isFinite(out.water)) {
                    assertEquals(LEVEL, out.water);
                    assertTrue(Math.floor(out.water) > Math.floor(out.bed));
                } else {
                    assertEquals(ColumnClass.PLACE_BAR, ColumnClass.place(out.columnClass));
                    assertTrue(out.height >= LEVEL && out.height <= LEVEL + 1);
                    dry++;
                }
            }
            assertTrue(dry > 0);
        }
    }

    @Test
    void anExactShoreKeepsItsBedInsideTheSedimentFan() {
        var wet = new LakeShoreRefinement.WetColumn(X + 10, Z, 293.75, 293.75, LEVEL, 0);
        var form = lake(BROAD, LEVEL, 20, 0, true);
        var shore = new LakeShoreRefinement(java.util.List.of(wet));
        try (var r = new FluvialReader(form.withAdaptiveFacts(shore, java.util.List.of()))) {
            var out = new BlockSample();
            r.sampleBeforeShore(wet.x(), wet.z(), wet.base(), out);
            assertTrue(out.bed > wet.bed());
            r.sample(wet.x(), wet.z(), wet.base(), out);
            assertEquals(wet.bed(), out.bed);
            assertEquals(wet.lake(), out.lake);
            assertEquals(wet.level(), out.water);
            r.sampleForPlacement(wet.x(), wet.z(), 300, out);
            assertEquals(wet.bed(), out.height);
            assertEquals(wet.level(), out.water);
        }
    }

    @Test
    void anEquallyHighBasinAcrossANarrowDivideGetsNoArm() {
        var source = lake(BROAD, LEVEL, 20, 0, true);
        var h = source.header;
        var v = source.vectors;
        int n = h.width * h.height;
        byte[] flags = new byte[n];
        short[] ids = new short[n];
        float[] heights = new float[n];
        int[] nodes = new int[2];
        for (int i = 0; i < n; i++) {
            int x = i % h.width, z = i / h.width;
            flags[i] = StoredForm.OWNED;
            heights[i] = 300;
            if (x < 40 || x > 80 || z < 40 || z > 80 || x == 44) continue;
            int lake = x < 44 ? 0 : 1;
            nodes[lake]++;
            ids[i] = (short) (lake + 1);
            flags[i] |= StoredForm.LAKE;
            heights[i] = (float) BED;
        }
        var tiles = StoredForm.buildTiles(h, new float[n], heights, flags, ids, new byte[n]);
        var lines = ChannelVectors.of(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end,
            new float[] {LEVEL, LEVEL}, nodes, v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
        var divided = new StoredForm(h, tiles, lines.withTable(v.table));
        assertTrue(depth(divided, X, Z) <= 5);
        assertTrue(depth(source, X + 26, Z) <= 5);
        assertEquals(LEVEL - BED, depth(divided, X + 26, Z), 1e-9);
    }

    @Test
    void onlyLinksWithBothPinsInTheSameWaterBlockKeepTheLakeFloor() {
        var flat = GateFixtures.flatForm(0, BROAD, BED, LEVEL);
        var h = flat.header;
        int count = h.width * h.height;
        var flags = new byte[count];
        var ids = new short[count];
        var ground = new float[count];
        int[] nodes = new int[2];
        for (int p = 0; p < count; p++) {
            int x = p % h.width, z = p / h.width;
            flags[p] = StoredForm.OWNED;
            ground[p] = 300;
            if (x < 40 || x > 80 || z < 40 || z > 80 || x == 57) continue;
            int lake = x < 57 ? 0 : 1;
            flags[p] |= StoredForm.LAKE;
            ids[p] = (short) (lake + 1);
            nodes[lake]++;
            ground[p] = (float) BED;
        }
        var v = GateFixtures.drawnVectors(flat,
            new GateFixtures.Drawn().at(384, Z, LEVEL + 0.125, 20).to(480, Z, LEVEL, 20, 8),
            new GateFixtures.Drawn().at(624, 560, LEVEL, 20).to(544, 560, LEVEL, 20, 80),
            new GateFixtures.Drawn().at(704, 400, LEVEL, 20).to(544, 400, LEVEL, 20, 160));
        java.util.Arrays.fill(v.end, ChannelVectors.END_LAKE);
        var lines = ChannelVectors.of(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end,
            new float[]{LEVEL + 0.125f, LEVEL}, nodes, v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
        var table = RiverTable.neutral(lines, 1);
        table.reach[0] = ColumnClass.PLACE_ROCK;
        var read = h.read.copy();
        read.lakeEnds = read.sameLakeInletBed = read.riverTable = true;
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        var tiles = StoredForm.buildTiles(header, new float[count], ground, flags, ids, new byte[count]);
        try (var r = new FluvialReader(new StoredForm(header, tiles, lines.withTable(table)))) {
            var out = new BlockSample();
            for (int s = 0; s < 2; s++) {
                assertTrue(LakeEnds.drowned(r, s));
                int last = lines.start[s + 1] - 1;
                for (int d = 0; d <= 40; d++) {
                    int x = (int) lines.x[last] + (s == 0 ? d : -d);
                    int z = (int) lines.z[last];
                    r.sampleForPlacement(x, z, BED, out);
                    assertEquals(LEVEL, out.water);
                    assertEquals(BED, out.bed, 1e-9);
                }
            }
            r.sampleForPlacement(384, Z, BED, out);
            assertEquals(BED, out.bed, 1e-9);
            // The last two widths are submerged but the first pin is on land.
            assertEquals(-1, r.latticeLakeAt(704, 400));
            assertEquals(1, r.latticeLakeAt(584, 400));
            assertFalse(LakeEnds.drowned(r, 2));
            r.sampleForPlacement(544, 400, BED, out);
            assertEquals(LEVEL, out.water);
            assertTrue(out.bed >= LEVEL - 5 && out.bed <= LEVEL - 2);
        }
    }

    @Test
    void removingTheRimPreservesTheOutlineAndSealsLowGround() {
        try (var before = new FluvialReader(lake(BROAD, LEVEL, 0, 0, false));
             var after = new FluvialReader(lake(BROAD, LEVEL, 0, 0, true))) {
            var a = new BlockSample();
            var b = new BlockSample();
            for (int x = 304; x <= 656; x++) {
                before.sample(x, Z, 301, a);
                after.sample(x, Z, 301, b);
                assertEquals(a.water, b.water);
                if (Double.isFinite(b.water)) assertTrue(b.bed <= b.water - 1);
            }
            for (int x : new int[] {312, 648}) {
                before.sample(x, Z, 301, a);
                assertTrue(a.height > LEVEL);
                for (double ground : new double[] {301, LEVEL + 0.25, LEVEL - 8}) {
                    after.sample(x, Z, ground, b);
                    assertTrue(Double.isNaN(b.water));
                    assertEquals(LEVEL, b.height);
                    assertEquals(LEVEL, b.floor);
                }
            }
        }
    }

    @Test
    void aShelteredShelfExtendsFartherThanAnOpenOrSteepOne() {
        int[] small = {40, 40, 47, 47};
        double sheltered = depth(lake(small, LEVEL, 0, 0, true), 318, 352);
        double open = depth(lake(BROAD, LEVEL, 0, 0, true), 318, 352);
        double steep = depth(lake(BROAD, 292, 0, 0, true), 318, 352);
        assertEquals(1, sheltered);
        assertTrue(sheltered < open && open < steep);
        assertEquals(LEVEL - BED, depth(lake(BROAD, LEVEL, 0, 0, true), 480, Z), 1e-9);
    }

    @Test
    void aDeepShelfUsesTheWholeRunBeforeTheToeWithoutMovingShoalsOrCliffs() {
        double bed = LEVEL - 15;
        double previous = LEVEL - 1;
        for (int d = 2; d <= 10; d++) {
            double bank = LEVEL - 1 - 0.85 * (d - 1);
            double shelf = bed + (bank - bed) * Planform.smooth((10 - d) / 6.0);
            double floor = LakeBasin.descent(d, LEVEL, bed, shelf);
            assertTrue(floor < previous && previous - floor <= 2, "face at " + d);
            if (d == 10) assertTrue(previous - floor <= 1, "last step onto the level survey");
            assertEquals(bank, LakeBasin.descent(d, LEVEL, LEVEL - 8, bank));
            assertEquals(shelf, LakeBasin.descent(d, LEVEL, LEVEL - 30, shelf));
            previous = floor;
        }
        assertEquals(bed, previous, 1e-9);
    }

    @Test
    void shelfReliefCrossesTheSurveyedFloorAndKeepsTheFirstWetBlock() {
        var form = lake(BROAD, LEVEL, 0, 0, true);
        form.header.read.softWaters = true;
        try (var direct = new FluvialReader(form);
             var cached = FluvialReader.fromStored(form.header, form.source(), form.vectors, AdaptiveFacts.EMPTY)) {
            var a = new BlockSample();
            var b = new BlockSample();
            int high = 0, low = 0, first = 0, deep = 0, hollows = 0, flats = 0;
            for (int z = 360; z < 600; z++) {
                for (int x = 296; x <= 352; x++) {
                    direct.sampleForPlacement(x, z, 300, a);
                    cached.sampleForPlacement(x, z, 300, b);
                    assertEquals(a.water, b.water);
                    assertEquals(a.bed, b.bed);
                    if (b.basinCell < 0 || b.landform != BlockSample.LAKE) continue;
                    assertNull(a.basin.surface);
                    var s = b.basin.surface;
                    int p = b.basinCell;
                    double d = s.depth[p];
                    double old = b.basin.shelf(p, LEVEL, BED);
                    double bed = b.basin.shelf(cached, form.tiles[0], x, z, p, LEVEL, BED);
                    assertEquals(a.basin.shelf(direct, form.tiles[0], x, z, a.basinCell, LEVEL, BED), bed);
                    assertTrue(bed <= LEVEL - 1 && Math.abs(bed - old) <= 2);
                    if (d >= 0 && d <= 1.5) {
                        assertEquals(old, bed);
                        first++;
                    }
                    if (Math.floor(bed) > Math.floor(old)) high++;
                    if (Math.floor(bed) < Math.floor(old)) low++;
                    if (d < 0 && Math.abs(bed - old) > 1) deep++;
                    double flat = b.basin.shelf(cached, form.tiles[0], x, z, p, LEVEL, LEVEL - 1);
                    int depth = (int) LEVEL - (int) Math.floor(flat);
                    assertTrue(depth >= 1 && depth <= 3);
                    if (depth > 1) hollows++;
                    else flats++;
                }
            }
            assertTrue(high > 0 && low > 0 && first > 0 && deep > 0);
            assertTrue(hollows > 0 && flats > 0);
        }
    }

    @Test
    void rollingWavesMatchScalarCornersAndKeepShallowCrestsCurved() {
        var form = lake(BROAD, LEVEL, 0, 0, true);
        form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form)) {
            var waves = new LakeShallows();
            int rising = 0, falling = 0;
            for (int z = 448; z < 480; z++) {
                for (int x = 448; x < 480; x++) {
                    double a = ShoreCurve.noise(2711, 0.8660254037844386 * x - 0.5 * z, 0.8660254037844386 * z + 0.5 * x, 45);
                    double b = ShoreCurve.noise(2713, 0.8 * x + 0.6 * z, 0.8 * z - 0.6 * x, 20);
                    double c = ShoreCurve.noise(2717, 0.6 * x - 0.8 * z, 0.6 * z + 0.8 * x, 9);
                    double wave = 2 * Planform.smooth(0.5 + 0.54 * a + 0.36 * b + 0.22 * c) - 1;
                    assertEquals(wave, waves.wave(x, z, 0));
                    if (wave > 0) rising++;
                    if (wave < 0) falling++;
                    for (int depth = 1; depth <= 5; depth++) {
                        double shelf = LEVEL - depth;
                        double scale = 1.35 + 0.65 * Planform.smooth((depth - 1) / 4.0);
                        if (wave > 0) scale = depth == 1 ? 0 : 0.4 * depth;
                        double slope = waves.floor(reader, form.tiles[0], x, z, LEVEL, 5.5, shelf, 1);
                        assertEquals(Math.floor(shelf + wave * scale), Math.floor(slope));
                        if (wave > 0 && depth <= 3) assertTrue(slope <= shelf + 0.4 * depth && slope <= LEVEL - 1);

                        double flat = Planform.smooth(3.5 - depth);
                        double sand = ShoreCurve.noise(2719, 0.96 * x + 0.28 * z, 2.4 * z - 0.7 * x, 70);
                        double broad = 2 * Planform.smooth(0.5 + (0.54 - 0.08 * flat) * a
                            + (0.36 - 0.15 * flat) * b + 0.22 * (1 - flat) * c + 0.45 * flat * sand) - 1;
                        double floor = waves.floor(reader, form.tiles[0], x, z, LEVEL, -1, shelf, 1);
                        // The share of the relief grows with the distance from a river.
                        assertEquals(shelf, waves.floor(reader, form.tiles[0], x, z, LEVEL, -1, shelf, 0));
                        assertEquals(broad, waves.wave(x, z, flat));
                        if (depth >= 4) assertEquals(slope, floor);
                        if (depth == 1) assertTrue(floor <= shelf);
                    }
                }
            }
            assertTrue(rising > 0 && falling > 0);
        }
    }

    @Test
    void onlyTheWetFanCarriesHalfTheWave() {
        var form = lake(BROAD, LEVEL, 20, 0.25, true);
        form.header.read.softWaters = true;
        try (var reader = new FluvialReader(form);
             var control = new FluvialReader(lake(BROAD, LEVEL, 20, 0.25, true))) {
            assertEquals(1, reader.derived().lakeEnds().length);
            var a = new BlockSample();
            var b = new BlockSample();
            int half = 0, beyond = 0, bars = 0;
            for (int dz = -40; dz <= 40; dz++) for (int dx = 0; dx <= 70; dx++) {
                int x = X + dx, z = Z + dz;
                reader.sampleForPlacement(x, z, 300, a);
                control.sampleForPlacement(x, z, 300, b);
                assertEquals(b.water, a.water);
                if (!Double.isFinite(a.water)) {
                    assertEquals(b.height, a.height);
                    bars++;
                } else if (a.basin.fanCover == 1) {
                    assertTrue(Math.abs(a.bed - b.bed) <= 1);
                    if (Math.floor(a.bed) != Math.floor(b.bed)) half++;
                } else if (dx >= 60 && a.basin.fanCover == 0 && Math.abs(a.bed - b.bed) > 1) beyond++;
            }
            assertTrue(half > 0 && beyond > 0 && bars > 0);
        }
    }

    private static double depth(StoredForm form, int x, int z) {
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            reader.sample(x, z, 300, out);
            assertEquals(BlockSample.LAKE, out.landform);
            return out.water - out.bed;
        }
    }

    private static StoredForm lake(int[] rect, float level, int width, double drop, boolean enabled) {
        var flat = GateFixtures.flatForm(0, rect, BED, level);
        var lines = flat.vectors;
        if (width > 0) {
            lines = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(X - 125, Z, level + drop, width)
                .to(X, Z, level, width, 125));
            lines.end[0] = ChannelVectors.END_LAKE;
        }
        var h = flat.header;
        var read = h.read.copy();
        read.riverTable = true;
        read.sameLakeInletBed = true;
        read.lakeEnds = enabled;
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        return new StoredForm(header, flat.tiles, lines.withTable(RiverTable.neutral(lines, read.freeboard)));
    }
}
