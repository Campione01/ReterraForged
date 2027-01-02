package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable.Column;

/** The banks of a river as its table gives them, and the dry ground of a landmass with a table in both modes. */
class RiverSectionTest {
    @Test
    @ExtendWith(RiverLine.class)
    void aNeutralTableReadsLikeNone() {
        var plain = ReleasedReadingTest.landmass();
        var table = RiverTable.neutral(plain.vectors, plain.header.read.freeboard);
        try (var old = new FluvialReader(plain); var reader = new FluvialReader(plain.withRiverTable(table))) {
            var expected = new BlockSample();
            var actual = new BlockSample();
            for (var part : ReleasedReadingTest.PARTS) {
                for (int z = part.z(); z < part.z() + part.sizeZ(); z++) for (int x = part.x(); x < part.x() + part.sizeX(); x++) {
                    double ground = ReleasedReadingTest.ground(x, z);
                    expected.ringSegment = -1;
                    old.sample(x, z, ground, expected);
                    reader.sample(x, z, ground, actual);
                    projectSeal(old, x, z, expected);
                    String at = part.name() + " " + x + ", " + z;
                    assertEquals(expected.owned, actual.owned, at);
                    assertEquals(expected.absolute, actual.absolute, at);
                    assertEquals(expected.cliffBand, actual.cliffBand, at);
                    assertEquals(expected.landform, actual.landform, at);
                    assertEquals(expected.terraceLevel, actual.terraceLevel, at);
                    assertEquals(expected.stream, actual.stream, at);
                    if (x == 780 && z == 892) {
                        assertEquals(-1, actual.stream, at);
                        assertEquals(0, actual.columnClass, at);
                    }
                    assertEquals(expected.lake, actual.lake, at);
                    assertEquals(expected.entrenched, actual.entrenched, at);
                    assertEquals(expected.height, actual.height, at);
                    assertEquals(expected.water, actual.water, at);
                    assertEquals(expected.bed, actual.bed, at);
                    assertEquals(expected.channelWidth, actual.channelWidth, at);
                    assertEquals(expected.floor, actual.floor, at);
                    assertEquals(expected.distanceToWater, actual.distanceToWater, at);
                    assertEquals(expected.sideCut, actual.sideCut, at);
                    assertEquals(expected.alluvium, actual.alluvium, at);
                    expected.ringSegment = -1;
                    old.sampleBare(x, z, ground, expected);
                    reader.sampleBare(x, z, ground, actual);
                    projectSeal(old, x, z, expected);
                    assertEquals(expected.height, actual.height, at);
                }
            }
        }
    }

    // The released reader supplies the cardinal winner. Only a table uses its own edge instead of the nearest edge.
    private static void projectSeal(FluvialReader old, int x, int z, BlockSample point) {
        int q = point.ringSegment;
        if (q < 0 || !Double.isFinite(point.floor)) return;
        var v = old.v;
        var rp = old.rp;
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        double px = x - (double) v.x[q], pz = z - (double) v.z[q];
        double t = Math.clamp((px * dx + pz * dz) / (dx * dx + dz * dz), 0, 1);
        double width = v.width[q] + t * (v.width[q + 1] - v.width[q]);
        px -= t * dx;
        pz -= t * dz;
        double distance = Math.max(0, Math.sqrt(px * px + pz * pz) - Math.max(rp.minHalfWidth, width / 2));
        double zone = Math.max(rp.minBankBlocks, width * rp.bankBlendWidths);
        double water = old.effectiveLevel(q, point.ringParameter);
        double seal = Math.min(water + rp.freeboard, Math.max(water, old.referenceLevel(q, t, 0))
            + rp.freeboard * (1 - Math.min(1, distance / zone)));
        if (seal > point.relative) {
            point.stream = v.streamOf(q);
            point.channelWidth = width;
        }
        if (point.lake >= 0) {
            var tile = old.tiles.tile(0, 0);
            seal = Math.max(seal, LakeColumns.shoreFloor(old, x, z, point.relative, v.lakeLevel[point.lake], tile, point));
        }
        if (point.floor > point.relative || seal > point.relative) point.height = Math.max(seal, point.relative);
        point.floor = seal;
    }

    @Test
    void withATableQuickReadsDryGroundAsTheFullModeDoes() {
        readBothModes(false);
        readBothModes(true);
    }

    private static void readBothModes(boolean moved) {
        var full = ReleasedReadingTest.landmass();
        // Without floors and lakes, where the modes still differ.
        var parts = ReleasedReadingTest.PARTS;
        int differ = 0;
        var quick = ReleasedReadingTest.landmass();
        quick.header.read.c4Hydraulics = false;
        var table = RiverTable.neutral(quick.vectors, quick.header.read.freeboard);
        var marked = quick.withRiverTable(table);
        var complete = full.withRiverTable(RiverTable.neutral(full.vectors, full.header.read.freeboard));
        complete.header.read.softWaters = marked.header.read.softWaters = moved;
        var edges = new RiverEdges();
        // Read just the fixture's raster to get the ground entering the bank, including its correction.
        var empty = ChannelVectors.of(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], full.vectors.lakeLevel, full.vectors.lakeNodes, 0, 0, 1, 1, new int[2], new int[0]);
        try (var terrain = new FluvialReader(new StoredForm(full.header, full.tiles, empty));
             var fullReader = new FluvialReader(complete); var without = new FluvialReader(quick);
             var with = new FluvialReader(marked)) {
            BlockSample a = new BlockSample(), b = new BlockSample(), c = new BlockSample(), land = new BlockSample();
            for (int p : new int[] {0, 1, 2, 3, 5}) {
                var part = parts[p];
                for (int z = part.z(); z < part.z() + part.sizeZ(); z += 2) for (int x = part.x(); x < part.x() + part.sizeX(); x += 3) {
                    double ground = ReleasedReadingTest.ground(x, z);
                    fullReader.sample(x, z, ground, a);
                    without.sample(x, z, ground, b);
                    with.sample(x, z, ground, c);
                    String at = part.name() + " " + x + ", " + z;
                    assertEquals(a.height, c.height, at);
                    if (moved) {
                        terrain.sample(x, z, ground, land);
                        assertEquals(RiverEdgesTest.wetBank(fullReader, x, z, edges, land.height), Double.isFinite(a.water), at);
                    } else assertEquals(a.water, b.water, at);
                    assertEquals(a.water, c.water, at);
                    if (a.height != b.height) differ++;
                }
            }
        }
        assertTrue(differ > 1_000, "only " + differ + " blocks differ without a table");
    }

    @Test
    void banksRunEvenlyBetweenRowsAndKeepTheirSide() {
        // East for 6 blocks, then south for 8: rows at 0, 4, 8, 12 and 14.
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        assertEquals(1.0, flat.header.read.freeboard);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 298, 4).to(106, 200, 298, 4, 6).to(106, 208, 298, 4, 8));
        byte[][] columns = RiverTable.neutralColumns(5, 1.0);
        columns[Column.BANK_LEFT.ordinal()] = new byte[] {8, 24, 8, 0, 0};
        columns[Column.BANK_RIGHT.ordinal()] = new byte[] {16, 16, 0, (byte) RiverTable.BANK_AS_GROUND, 32};
        try (var r = new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table(v, columns)))) {
            // Seen downstream the right side lies to the south of the first segment and to the west of the second.
            assertEquals(300, RiverSection.bankTop(r, 0, 0.0, 103, 205, 298, 308));
            assertEquals(299, RiverSection.bankTop(r, 0, 0.0, 103, 195, 298, 308));
            assertEquals(300.5, RiverSection.bankTop(r, 0, 0.5, 103, 195, 298, 308));
            assertEquals(299, RiverSection.bankTop(r, 0, 1.0, 103, 205, 298, 308));
            assertEquals(300, RiverSection.bankTop(r, 0, 1.0, 103, 195, 298, 308));
            assertEquals(299, RiverSection.bankTop(r, 0, 1.0, 110, 200, 298, 308), "in line with the segment");
            assertEquals(299, RiverSection.bankTop(r, 1, 0.0, 100, 204, 298, 308), "the second segment goes on where the first one ends");
            assertEquals(300, RiverSection.bankTop(r, 1, 0.0, 112, 204, 298, 308));
            assertEquals(298, RiverSection.bankTop(r, 1, 0.25, 100, 204, 298, 308));
            assertEquals(303, RiverSection.bankTop(r, 1, 0.5, 100, 204, 298, 308));
            assertEquals(308, RiverSection.bankTop(r, 1, 0.75, 100, 204, 298, 308), "a bank left to the ground");
            assertEquals(305, RiverSection.bankTop(r, 1, 0.875, 100, 207, 298, 308));
            assertEquals(302, RiverSection.bankTop(r, 1, 1.0, 100, 208, 298, 308));
            assertEquals(298, RiverSection.bankTop(r, 1, 1.0, 112, 204, 298, 308));
        }
    }

    @Test
    void aOneBlockLastIntervalReachesBothBanksOfTheCap() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 90.5, 4).to(109, 200, 90.5, 4, 9));
        var table = RiverTable.neutral(v, 1);
        table.bankRight[2] = 0;
        table.bankLeft[3] = table.bankRight[3] = 0;
        try (var r = new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table))) {
            assertEquals(2, RiverSection.row(r.v, r.arcAt, 0, 0, 8.0 / 9));
            assertEquals(2.5, RiverSection.row(r.v, r.arcAt, 0, 0, 8.5 / 9));
            assertEquals(91.5, RiverSection.bankTop(r, 0, 8.0 / 9, 108, 198, 90.5, 100));
            assertEquals(91, RiverSection.bankTop(r, 0, 8.5 / 9, 109, 198, 90.5, 100));
            assertEquals(90.5, RiverSection.bankTop(r, 0, 1, 109, 198, 90.5, 100));
            assertEquals(90.5, RiverSection.bankTop(r, 0, 1, 109, 202, 90.5, 100));
        }
    }

    @Test
    void aGroundBankKeepsTheSurfaceAndSealsOnlyToWater() {
        checkGroundSeal(false);
        checkGroundSeal(true);
    }

    // These straight sections have no deposits. Locate the first dry column by
    // voting on all the original chords, independently of the window.
    private static int firstDry(FluvialReader r, int x, int axis, int side, int fixed) {
        if (!r.rp.softWaters) return axis + side * fixed;
        var edges = new RiverEdges();
        for (int d = 1; d <= fixed + 2; d++) {
            if (!RiverEdgesTest.wetBank(r, x, axis + side * d, edges)) return axis + side * d;
        }
        throw new AssertionError("no bank at " + x);
    }

    private static double gap(FluvialReader r, int x, int z) {
        var edge = RiverEdges.atArc(r, 0, x - 44, new BlockSample());
        return Math.max(0, edge.distance(z));
    }

    private static double rise(double gap) {
        return gap * (0.7 + 0.8 * gap / 8);
    }

    private static void checkGroundSeal(boolean moved) {
        var plain = sections(new float[] {0, 0}, new float[] {90, 90}, new float[] {4, 4});
        var table = RiverTable.neutral(plain.vectors, 1);
        java.util.Arrays.fill(table.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        var form = plain.withRiverTable(table);
        form.header.read.softWaters = moved;
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            int left = firstDry(reader, 80, 0, -1, 2);
            int right = firstDry(reader, 80, 0, 1, 2);
            reader.sample(80, left, 100, out);
            double height = 91 + rise(gap(reader, 80, left));
            assertEquals(height, out.height);
            assertEquals(100 - height, out.sideCut);
            for (double surface : new double[] {100, 85, 90.25, 170, 100}) {
                reader.sample(80, right, surface, out);
                assertTrue(Double.isNaN(out.water));
                assertEquals(Math.max(surface, 90), out.height);
                assertEquals(90, out.floor);
                assertEquals(0, out.sideCut);
                assertEquals(Math.max(surface, 90), out.highTop);
                assertEquals(Math.max(surface, 91), RiverSection.highestTop(reader, 0, surface));
                reader.sample(80, right + 1, surface, out);
                assertEquals(surface, out.height);
            }
        }
    }

    @Test
    void aGroundBankUsesTheComposedSurfaceBeforeTheBed() {
        checkComposedBank(false);
        checkComposedBank(true);
    }

    private static void checkComposedBank(boolean moved) {
        var plain = sections(new float[] {0, 0}, new float[] {90, 90}, new float[] {4, 4});
        java.util.Arrays.fill(plain.tiles[0].dz, (short) (3 / StoredForm.DZ_QUANTUM));
        var table = RiverTable.neutral(plain.vectors, 1);
        java.util.Arrays.fill(table.bankRight, (byte) RiverTable.BANK_AS_GROUND);
        var form = plain.withRiverTable(table);
        form.header.read.softWaters = moved;
        try (var reader = new FluvialReader(form); var detail = new FluvialReader.PointDetail()) {
            int right = firstDry(reader, 80, 0, 1, 2);
            reader.samplePoint(80, right - 1, 100, new Round6Contracts.PointFacts(), detail, null);
            assertEquals(90, detail.water);
            assertEquals(103, detail.bank, 1e-9);
            var out = new BlockSample();
            reader.sample(80, right, 100, out);
            assertEquals(detail.bank, out.height, 1e-9);
        }
    }

    @Test
    void blendedGroundBanksUseTheColumnHeightInEitherDirection() {
        checkBankBlend(false);
        checkBankBlend(true);
    }

    private static void checkBankBlend(boolean moved) {
        var plain = sections(new float[] {0, 0}, new float[] {90, 90}, new float[] {4, 4});
        var table = RiverTable.neutral(plain.vectors, 1);
        int row = (80 - 44) / RiverTable.ROW_BLOCKS;
        table.bankRight[row - 1] = table.bankRight[row + 1] = 32;
        table.bankRight[row] = (byte) RiverTable.BANK_AS_GROUND;
        var form = plain.withRiverTable(table);
        form.header.read.softWaters = moved;
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            for (int x : new int[] {78, 82}) {
                int right = firstDry(reader, x, 0, 1, 2);
                double d = gap(reader, x, right);
                reader.sample(x, right, 100, out);
                double height = 97 + rise(d);
                assertEquals(height, out.height);
                assertEquals(100 - height, out.sideCut);
                assertEquals(90 + 2 * (1 - d / 3), out.floor);
                reader.sample(x, right, 91, out);
                assertEquals(91, out.height);
                reader.sample(x, right, 85, out);
                assertEquals(90, out.height);
            }
            int right = firstDry(reader, 76, 0, 1, 2);
            reader.sample(76, right, 85, out);
            assertEquals(90 + 4 * (1 - gap(reader, 76, right) / 3), out.height, "the next row has no weight here");
        }
    }

    @Test
    @ExtendWith(RiverLine.class)
    void noBankLeavesTheExtremesOfItsSegment() {
        var plain = ReleasedReadingTest.landmass();
        var v = plain.vectors;
        var form = plain.withRiverTable(uneven(v));
        try (var r = new FluvialReader(form); var without = new FluvialReader(plain)) {
            int segments = 0;
            for (int s = 0; s < v.streamCount; s++) for (int q = v.start[s]; q + 1 < v.start[s + 1]; q++) {
                double lowest = RiverSection.lowestBank(r, q), highest = RiverSection.highestTop(r, q, v.water[q]);
                assertTrue(lowest >= 0 && highest <= v.water[q] + 3.0);
                for (int i = 0; i <= 8; i++) for (int side = -1; side <= 1; side++) {
                    int x = Math.round(v.x[q] - side * 9 * Math.signum(v.z[q + 1] - v.z[q]));
                    int z = Math.round(v.z[q] + side * 9 * Math.signum(v.x[q + 1] - v.x[q]));
                    double level = r.sectionLevel(q, i / 8.0);
                    double surface = level + 10 * side;
                    double bank = RiverSection.bankTop(r, q, i / 8.0, x, z, level, surface);
                    double top = RiverSection.highestTop(r, q, surface);
                    assertTrue(level + lowest <= bank && bank <= top, "segment " + q + ": " + bank + " outside " + (level + lowest) + " to " + top);
                }
                assertEquals(plain.header.read.freeboard, RiverSection.lowestBank(without, q));
                assertEquals(v.water[q] + plain.header.read.freeboard, RiverSection.highestTop(without, q, Double.POSITIVE_INFINITY));
                segments++;
            }
            assertTrue(segments > 500, segments + " segments");
            long extremes = 8L + AdaptiveLeaves.arrayBytes(2L * v.x.length);
            assertEquals(extremes, r.bytes() - without.bytes());
            for (boolean building : new boolean[] {false, true}) {
                assertEquals(extremes, FluvialReader.actualReaderBytes(form.vectors, form.header.read, building)
                    - FluvialReader.actualReaderBytes(v, plain.header.read, building));
            }
        }
    }

    @Test
    void aPlainBankIsAsHighAsAReaderTakesItByDefault() {
        assertEquals(new ReadParameters().freeboard, RiverSection.PLAIN_BANK_BLOCKS);
    }

    @Test
    void raisedRiverSealsItsNeighboursButQuickHasNoExactCrownBehindThem() {
        checkRaisedRiver(false);
        checkRaisedRiver(true);
    }

    private static void checkRaisedRiver(boolean moved) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "c4Hydraulics", "0");
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 200, 110, 8).to(180, 200, 110, 8, 4));
        var plain = new StoredForm(flat.header, flat.tiles, v);
        var form = plain.withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.softWaters = moved;
        try (var quick = new FluvialReader(form);
             var original = new FluvialReader(plain)) {
            var column = new BlockSample();
            for (int side : new int[] {-1, 1}) {
                int dry = firstDry(quick, 140, 200, side, 4);
                // The 14-block drop stops any advance at the original bank. The ring must still
                // cover the possible water of a higher neighbour, and stop where it did before.
                int first = 200 + side * Math.min(4, Math.abs(dry - 200));
                quick.sample(140, first - side, 96, column);
                assertEquals(110.0, column.water);
                for (int z = first; z != dry + side; z += side) {
                    quick.sample(140, z, 96, column);
                    assertTrue(Double.isNaN(column.water) && column.height >= 110 && column.height <= 111);
                }
                quick.sample(140, dry + side, 96, column);
                assertEquals(96.0, column.height);
                original.sample(140, 200 + 5 * side, 96, column);
                assertTrue(column.height >= 110);
            }
        }
    }

    /** Banks of 0 to 3 blocks that change from row to row and from side to side, some of them left to the ground. */
    static RiverTable uneven(ChannelVectors v) {
        int[] start = RiverTable.rowStarts(v.start, v.x, v.z);
        byte[][] columns = RiverTable.neutralColumns(start[start.length - 1], 1.0);
        var random = new Random(29);
        for (Column side : new Column[] {Column.BANK_LEFT, Column.BANK_RIGHT}) {
            byte[] banks = columns[side.ordinal()];
            for (int row = 0; row < banks.length; row++) {
                banks[row] = (byte) (random.nextInt(8) == 0 ? RiverTable.BANK_AS_GROUND : random.nextInt(25));
            }
        }
        return table(v, columns);
    }

    @Test
    void onlyTheWinningChannelKeepsItsClass() {
        var plain = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(plain, new GateFixtures.Drawn().at(100, 200, 40, 12).to(180, 200, 40, 12, 4));
        var data = RiverTable.neutral(v, 1);
        java.util.Arrays.fill(data.reach, (byte) ColumnClass.PLACE_BED);
        var delta = new DeltaColumns.Builder();
        delta.put(140, 200, DeltaColumns.encode(DeltaColumns.ARM, -2), 4);
        delta.put(141, 200, DeltaColumns.encode(DeltaColumns.LAND, 1), 0);
        var form = new StoredForm(plain.header, plain.tiles, v).withRiverTable(data).withDeltas(delta.build(), plain.tiles);
        int[] places = {ColumnClass.PLACE_BED, ColumnClass.PLACE_BAR, ColumnClass.PLACE_RIFFLE,
            ColumnClass.PLACE_POOL, ColumnClass.PLACE_STEP};
        for (int i = 0; i < places.length; i++) data.reach[i] = (byte) places[i];
        var out = new BlockSample();
        try (var reader = new FluvialReader(form)) {
            for (int i = 0; i < places.length; i++) {
                reader.sample(100 + i * RiverTable.ROW_BLOCKS, 200, 45, out);
                assertEquals(BlockSample.CHANNEL, out.landform);
                assertEquals(places[i], ColumnClass.place(out.columnClass));
            }
            reader.sample(140, 200, 45, out);
            assertEquals(BlockSample.DELTA_ARM, out.landform);
            assertEquals(0, out.columnClass);
            reader.sample(141, 200, 45, out);
            assertEquals(BlockSample.DELTA, out.landform);
            assertEquals(0, out.columnClass);
            var point = new Round6Contracts.PointFacts();
            var detail = new FluvialReader.PointDetail();
            reader.samplePoint(140, 200, 45, point, detail, null);
            assertEquals(Round6Contracts.WetKind.RIVER, PreviewProjection.water(point, detail));
            assertEquals(Round6Contracts.WetKind.DRY, point.wet, "the solver settles its columns before any arm");
            assertEquals(4.0, detail.channelWidth);
            reader.samplePoint(141, 200, 45, point, detail, null);
            assertEquals(Round6Contracts.WetKind.DRY, PreviewProjection.water(point, detail));
        }
    }

    @Test
    void roundingAtTheLastVertexCannotHideWaterFromTheWindow() {
        float z = 3 * 0x1p-21f;
        var plain = sections(new float[] {z, z}, new float[] {90, 90}, new float[] {24 + 0x1p-18f, 96});
        var v = plain.vectors;
        assertEquals(96.0, RiverSection.widest(v, 0));
        var form = plain.withRiverTable(RiverTable.neutral(v, 1));
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            double radius = RiverSection.halfWidth(RiverSection.widest(reader.v, 0), reader.rp.minHalfWidth);
            assertTrue(radius > 48.0 + z);
            assertEquals(90, ChannelBanks.channelWater(reader, 108, -48, out, true));
            reader.sample(108, -48, 94, out);
            assertEquals(BlockSample.CHANNEL, out.landform);
            var footprint = new WaterFootprint();
            reader.footprint(108, -48, 108, -48, footprint);
            assertTrue(footprint.channel);
        }
    }

    @Test
    void theHigherNeighbourSealsWithItsOwnEdge() {
        var plain = sections(new float[] {2.875f, 2.875f, -2, -2}, new float[] {90, 90, 80, 80}, new float[] {4, 4, 4, 4});
        var table = RiverTable.neutral(plain.vectors, 1);
        java.util.Arrays.fill(table.bankLeft, 0, table.start[1], (byte) 64);
        try (var reader = new FluvialReader(plain.withRiverTable(table))) {
            var out = new BlockSample();
            reader.sample(80, 0, 92, out);
            assertEquals(90 + 8 * (1 - 0.875 / 3), out.height, 1e-9);
            assertEquals(0, out.stream);
        }
    }

    private static StoredForm sections(float[] z, float[] levels, float[] widths) {
        var header = new StoredForm.Header(StoredForm.VERSION, 0, -64, 1, 128, 128, 40, new ReadParameters());
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        java.util.Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        int streams = widths.length / 2;
        int[] start = new int[streams + 1], order = new int[streams], receiving = new int[streams];
        byte[] ends = new byte[streams];
        float[] x = new float[z.length], depth = new float[z.length];
        for (int s = 0; s < streams; s++) {
            x[2 * s] = 44;
            x[2 * s + 1] = 108;
            start[s + 1] = 2 * (s + 1);
            order[s] = 1;
            receiving[s] = -1;
            ends[s] = ChannelVectors.END_OCEAN;
        }
        java.util.Arrays.fill(depth, 2);
        int[] cells = new int[17], segments = new int[16 * streams];
        for (int i = 0; i < cells.length; i++) cells[i] = streams * i;
        for (int i = 0; i < segments.length; i++) segments[i] = 2 * (i % streams);
        var vectors = ChannelVectors.of(start, x, z, levels, depth, widths, order, receiving, ends,
            new float[0], new int[0], 0, -64, 4, 4, cells, segments);
        return new StoredForm(header, new StoredForm.Tile[] {tile}, vectors);
    }

    private static RiverTable table(ChannelVectors v, byte[][] columns) {
        var types = RiverTypes.neutral(RiverTable.rowStarts(v.start, v.x, v.z));
        return RiverTable.of(v.start, v.x, v.z, columns, types.firstRow(), types.type(), types.strength());
    }
}
