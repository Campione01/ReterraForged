package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RiverBedReliefTest {
    @Test void rollingCornersGiveTheScalarWorldFieldInEitherDirection() {
        for (int scale : new int[]{9, 14, 24, 28}) {
            int salt = scale == 9 ? 43 : 41;
            var field = new RiverBedRelief.Field(salt, scale);
            for (int row = 0; row < 16; row++) for (int col = 0; col < 128; col++) {
                int x = -86_528 + ((row & 1) == 0 ? col : 127 - col), z = 22_528 + row;
                double a = 0.866 * x + 0.5 * z, b = 0.866 * z - 0.5 * x;
                assertEquals(ShoreCurve.noise(salt, a, b, scale), field.at(a, b));
            }
        }
    }

    @Test void aWideningBedAtSixtyThousandHasOnlyTheConstantPhaseStepAndItsOwnWidthChange() {
        var form = widening();
        try (var r = RiverEdgesTest.reader(form, true, true); var old = RiverEdgesTest.reader(form, false, true)) {
            var scratch = new BlockSample();
            int changed = 0, displaced = 0;
            for (int offset = -5; offset <= 5; offset++) {
                double previous = 0;
                for (int i = 0; i <= 50; i++) {
                    double width = 20 + 6 * i / 50.0;
                    int x = 60_000 + i, z = 30_000 + offset;
                    double ratio = 2 * offset / width;
                    double bed = RiverSection.bed(r, 1, i / 50.0, 100, ratio * ratio, x, z, scratch);
                    if (ChannelWindow.edges(scratch).bedShift != 0) displaced++;
                    double straight = RiverSection.bed(old, 1, i / 50.0, 100, ratio * ratio, x, z, scratch);
                    assertEquals(100 - (1 + 5 * (1 - Math.pow(ratio, 4))), straight, 1e-10);
                    assertTrue(bed >= 94 && bed <= 99);
                    if (Math.abs(bed - straight) > 0.125) changed++;
                    double fixed = fixedBed(i, offset, width);
                    assertEquals(fixed, bed, 1e-9);
                    if (i > 0) {
                        double atPrevious = fixedBed(i - 1, offset, width);
                        double widening = atPrevious - previous;
                        assertTrue(Math.abs(widening) < 0.2);
                        assertEquals(fixed - atPrevious, bed - previous - widening, 1e-9);
                    }
                    previous = bed;
                }
            }
            assertTrue(changed > 0);
            System.out.println("Widening bed: " + displaced + " displaced stations in 561 columns");
        }
    }

    private static StoredForm widening() {
        var read = new ReadParameters();
        read.riverTable = true;
        var h = new StoredForm.Header(StoredForm.VERSION, 59_600, 29_488, 8, StoredForm.TILE, StoredForm.TILE, 63, read);
        int n = h.width * h.height;
        var flags = new byte[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tiles = StoredForm.buildTiles(h, new float[n], new float[n], flags, new short[n], new byte[n]);
        int[] start = {0, 4};
        float[] x = {59_744, 60_000, 60_050, 60_560}, z = {30_000, 30_000, 30_000, 30_000};
        int cells = 1 + (int) Math.ceil((h.width - 1) * h.spacing / ChannelVectors.INDEX_CELL);
        var v = ChannelVectors.index(read, start, x, z, new float[]{100, 100, 100, 100}, new float[]{6, 6, 6, 6},
            new float[]{20, 20, 26, 26}, new int[]{1}, new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN},
            null, null, null, new float[0], new int[0], h.originX, h.originZ, cells, cells, null, true, null,
            RiverEdgesTest.meander(start, x, z));
        return new StoredForm(h, tiles, v);
    }

    // The axis is straight, so its projected station is exactly x - 59744.
    // No shoals, depth offsets or shelf in these rows. The bank is also the foot.
    // Read the three fields directly, without interpolating coordinates or rolling corners.
    private static double fixedBed(int i, int offset, double width) {
        int arc = 256 + i;
        double f = (width - 8) / 40, g = 1 - f;
        int key = (59_744 * 73856093 ^ 30_000 * 19349663) >> 16;
        double h = width / 2, b = offset;
        double m = Math.clamp(0.5 + 0.8 * RiverEdgesTest.fixed(b < 0 ? 51 : 52, arc, key, f, 18, 34), 0, 1);
        double wave = RiverEdgesTest.fixed(b < 0 ? 21 : 22, arc, key, f, 13, 19);
        // Shoals of 20 by 6 and of 40 by 12 blocks along the current, small ones of 12 by 4. A bed without a grain of its own is
        // four fifths as uneven as sand.
        double broad = (g * ShoreCurve.noise(key, arc / 20.0, b / 6, 1) + f * ShoreCurve.noise(key, arc / 40.0, b / 12, 1)) / Math.hypot(g, f);
        double n = 1.4 * (0.68 * broad + 0.32 * ShoreCurve.noise(key + 1, arc / 12.0, b / 4, 1));
        double p = 0.8 * n / (1 + 0.35 * Math.abs(n));
        b = RiverBedRelief.wall(b, h, false, 6, m, wave, 0.8 * Planform.smooth((width - 24) / 16));
        double u = Math.min(1, Math.abs(b / h));
        double base = 6 - 5 * (m * u * u + (1 - m) * Math.pow(u, 4));
        double up = Math.min(1.7, 0.9 * (base - 1)) * (0.45 + 0.55 * Planform.smooth(u / 0.35));
        double amount = p > 0 ? Math.min(up, 6 - base) : up;
        return 100 - Math.clamp(base + Planform.smooth((h - Math.abs(b)) / 2.5) * p * amount, 1, 6);
    }

    // The bed of a straight river, by blocks along it and across it from six left of its line to six right.
    private static double[][] bed(double turn, int grain, int type) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        double dx = Math.cos(turn), dz = Math.sin(turn);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(500 - 300 * dx, 500 - 300 * dz, 90, 24)
            .to(500 + 300 * dx, 500 + 300 * dz, 90, 24, 8));
        Arrays.fill(v.depth, 7);
        var rows = RiverTable.of(v.start, v.x, v.z, RiverTable.neutralColumns(RiverTable.rowStarts(v.start, v.x, v.z)[1], 1),
            new int[]{0}, new byte[]{(byte) type}, new byte[1]);
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_BED);
        Arrays.fill(rows.grain, (byte) grain);
        double[][] bed = new double[480][13];
        try (var r = RiverEdgesTest.reader(RiverEdgesTest.river(flat, v, rows), true, true)) {
            var out = new BlockSample();
            for (int d = 0; d < 13; d++) {
                for (int s = 0; s < 480; s++) {
                    double along = s - 240, across = d - 6;
                    r.sampleForPlacement((int) Math.round(500 + along * dx - across * dz), (int) Math.round(500 + along * dz + across * dx), 120, out);
                    assertEquals(90, out.water);
                    bed[s][d] = out.bed;
                }
            }
        }
        return bed;
    }

    // How far a block stands off the middle of the four that lie three away, beyond what its lane does anyway. The slow swing of the
    // banks drops out of this.
    private static double uneven(double[][] bed) {
        double sum = 0;
        for (int d = 3; d < 10; d++) {
            double mean = 0, square = 0;
            for (int s = 3; s < 477; s++) {
                double off = bed[s][d] - .25 * (bed[s - 3][d] + bed[s + 3][d] + bed[s][d - 3] + bed[s][d + 3]);
                mean += off / 474;
                square += off * off / 474;
            }
            sum += (square - mean * mean) / 7;
        }
        return Math.sqrt(sum);
    }

    @Test void theCurrentDrawsTheShoalsOutAndTheGrainSaysHowHighTheyStand() {
        for (double turn : new double[]{0, 2.07, 4.1}) {
            double[][] sand = bed(turn, ColumnClass.GRAIN_FINE_SAND, RiverTypes.MEANDERING), rock = bed(turn, ColumnClass.GRAIN_ROCK, RiverTypes.BEDROCK);
            double down = 0, over = 0;
            for (int s = 0; s < 474; s++) {
                for (int d = 0; d < 7; d++) {
                    // The same banks and the same section stand under both. What is left are the shoals of the sand.
                    double here = sand[s][d] - rock[s][d];
                    down += Math.abs(sand[s + 6][d] - rock[s + 6][d] - here) / (474 * 7);
                    over += Math.abs(sand[s][d + 6] - rock[s][d + 6] - here) / (474 * 7);
                }
            }
            double high = uneven(sand), low = uneven(rock), gravel = uneven(bed(turn, ColumnClass.GRAIN_COARSE_GRAVEL, RiverTypes.POOL_RIFFLE)),
                spring = uneven(bed(turn, ColumnClass.GRAIN_GRAVEL_SAND, RiverTypes.KARST));
            String seen = String.format(java.util.Locale.ROOT, "heading %.2f, uneven by %.3f in sand, %.3f in gravel, %.3f in rock, %.3f in a spring river; "
                + "shoals of sand change over six blocks by %.2f along and %.2f across", turn, high, gravel, low, spring, down, over);
            System.out.println(seen);
            // On a slanting river the blocks of a lane lie up to half a block off it, which shows on every slope.
            if (turn == 0) assertTrue(high > 1.3 * gravel && gravel > 1.3 * low && gravel > 1.3 * spring, seen);
            assertTrue(over > .3 && down < .7 * over, seen);
        }
    }

    @Test void theWallKeepsItsFootAndHeadAndTheShelfMovesWithTheWave() {
        double previous = -1;
        for (int i = 0; i <= 200; i++) {
            double d = i * 0.125;
            double next = RiverBedRelief.wall(d, 25, true, 9, 1, 0.5, 1);
            assertTrue(next >= previous && next <= 25);
            if (d <= 1 || d == 25) assertEquals(d, next);
            previous = next;
        }
        double shelf = RiverBedRelief.wall(16, 25, true, 9, 1, 0.5, 1);
        assertEquals(shelf, RiverBedRelief.wall(18, 25, true, 9, 1, 0.5, 1));
        assertTrue(shelf > RiverBedRelief.wall(16, 25, true, 9, 1, -0.5, 1));
    }

    @Test void aWidePoolRunsOutOnTheSameBedForTheColumnAndTheSection() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, 400, 90, 80).at(960, 400, 90, 80));
        var table = RiverEdgesTest.meander(v.start, v.x, v.z);
        Arrays.fill(table.reach, (byte) ColumnClass.PLACE_POOL);
        Arrays.fill(table.deepBy, 0, 96, (byte) 40);
        Arrays.fill(table.deepBy, 96, table.rows(), (byte) 24);
        // The deep water crosses from the right to the left where the bed rises.
        for (int i = 0; i < table.rows(); i++) table.deepAt[i] = (byte) Math.clamp(4 * (96 - i), -48, 48);
        try (var r = RiverEdgesTest.reader(RiverEdgesTest.river(flat, v, table), true, true)) {
            var out = new BlockSample();
            for (int dz = -30; dz <= 30; ++dz) {
                r.sampleForPlacement(446, 400 + dz, 120, out);
                assertEquals(90, out.water);
                double bed = RiverSection.bed(r, 0, (446 - 64) / 896.0, 90, dz * dz / 1600.0, 446, 400 + dz, out);
                assertEquals(out.bed, bed, 1e-9);
            }
        }
    }

    @Test void aShoalKeepsItsShallowSlotAndBothTheOldAndNewDepthCaps() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(64, 400, 90, 24).at(960, 400, 90, 24));
        var rows = RiverEdgesTest.meander(v.start, v.x, v.z);
        Arrays.fill(rows.deepAt, (byte) 64);
        Arrays.fill(rows.deepBy, (byte) 48);
        Arrays.fill(rows.islandHalf, (byte) 12);
        Arrays.fill(rows.islandTop, (byte) 8);
        Arrays.fill(rows.barRight, (byte) 56);
        var form = RiverEdgesTest.river(flat, v, rows);
        try (var r = RiverEdgesTest.reader(form, true, true)) {
            var out = new BlockSample();
            int wet = 0;
            var reference = new RiverEdges();
            for (int x = 160; x < 800; x++) {
                double cap = 5.5;
                for (int dz = -15; dz < -3; dz++) {
                    r.sampleForPlacement(x, 400 + dz, 110, out);
                    if (!RiverEdgesTest.wetBank(r, x, 400 + dz, reference)) {
                        assertTrue(Double.isNaN(out.water));
                        continue;
                    }
                    if (RiverBedTest.onIsland(r, x, 400 + dz, out)) continue;
                    assertEquals(90, out.water);
                    assertTrue(out.bed <= 89 && out.bed >= 90 - cap - 1e-10);
                }
                r.sampleForPlacement(x, 404, 110, out);
                if (RiverBedTest.onIsland(r, x, 404, out)) continue;
                assertEquals(90, out.water);
                assertEquals(89, out.bed);
                wet++;
            }
            assertTrue(wet > 0);
        }
    }
}
