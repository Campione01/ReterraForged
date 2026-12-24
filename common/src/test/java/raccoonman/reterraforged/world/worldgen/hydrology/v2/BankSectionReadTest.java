package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.*;

class BankSectionReadTest {
    private static Tile tile(int missing) {
        int n = EDGE * EDGE;
        byte[] flags = new byte[n], support = new byte[n];
        Arrays.fill(flags, (byte) OWNED);
        Arrays.fill(support, (byte) WRITE_SUPPORT);
        if (missing >= 0) support[missing] = 0;
        return new Tile(0, 0, new short[n], null, flags, null, null, null, support);
    }

    private static FluvialReader reader(ReadParameters rp) {
        var h = new Header(VERSION, -64, -64, 8, 16, 16, 63, rp);
        int[] offsets = new int[17], pairs = new int[32];
        Arrays.setAll(offsets, i -> 2 * i);
        Arrays.setAll(pairs, i -> i % 2 * 2);
        var vectors = ChannelVectors.of(new int[]{0, 2, 4}, new float[]{-48, 16, -48, 16},
            new float[]{-21, -21, -22, -22}, new float[]{145, 145, 99, 99}, new float[]{3, 3, 3, 3},
            new float[]{12, 12, 12, 12}, new int[]{1, 1}, new int[]{-1, -1},
            new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN}, new float[0], new int[0],
            -64, -64, 4, 4, offsets, pairs);
        return new FluvialReader(new StoredForm(h, new Tile[]{tile(-1)}, vectors));
    }

    @Test
    void theNearestShallowSegmentCannotSwitchOffTheSecondStrip() {
        var rp = new ReadParameters();
        rp.sideWallSlope = 1.5;
        var out = new BlockSample();
        for (double e : new double[]{15, 16, 17}) {
            DryBankCut.begin(out, 150);
            DryBankCut.include(out, rp, 0, 0.5, e - 1, 150, 146, 25);
            DryBankCut.include(out, rp, 2, 0.5, e, 150, 100, 25);
            assertEquals(2, out.highSegment);
            assertEquals(DryBankCut.upper(150, 100, e, 25, 1.5), out.highBound);
        }
    }

    @Test
    void adjacentCellsShareTheDeepStripAcrossTheOldCutoff() {
        assertEquals(DryBankCut.SECTION, DryBankCut.MODE);
        var rp = new ReadParameters();
        rp.c4Hydraulics = rp.confinedTerrainWrites = true;
        rp.sideWallSlope = 1.5;
        rp.cliffSlope = 4;
        try (var reader = reader(rp)) {
            var out = new BlockSample();
            // Across both a 32-block index boundary and the old 16-block gate.
            // The closer high segment is present on both sides but cannot supply the cut.
            for (int z : new int[]{-1, 0, 1, 0, -1, 8, 9}) {
                reader.sample(-1, z, 150, out);
                assertTrue(out.owned && Double.isNaN(out.water));
                assertEquals(z == 9 ? -1 : 2, out.highSegment, "upper owner at " + z);
                double high = DryBankCut.upper(150, 100, z + 16, 25, 1.5);
                assertEquals(Double.doubleToRawLongBits(150 - high), Double.doubleToRawLongBits(out.sideCut));
                assertEquals(150 - (150 - high), out.height);
            }
            reader.sampleForPlacement(-1, 0, 150, out);
            assertEquals(2, out.highSegment);
            assertTrue(out.sideCut > 10);
        }
    }

    @Test
    void supportCertificateRespectsTheFiniteCapAndBothAprons() {
        var out = new BlockSample();
        var complete = tile(-1);
        for (int z : new int[]{APRON_LO, EDGE - 3}) for (int x : new int[]{APRON_LO, EDGE - 3}) {
            int i = z * EDGE + x;
            int offset = (z == APRON_LO ? -2 : 2) * EDGE + (x == APRON_LO ? -2 : 2);
            var partial = tile(i + offset);
            for (var tile : new Tile[]{complete, partial, partial, complete}) {
                for (double f : new double[]{-0.5, 0, 0.375}) {
                    double direct = DryBankCut.supported(80, tile, i, f, -f, 8);
                    assertEquals(direct, DryBankCut.supported(out, 80, tile, i, f, -f, 8));
                    assertEquals(tile == complete, out.completeSupport);
                    double dx = Math.abs((x == APRON_LO ? -2 : 2) - f);
                    double dz = Math.abs((z == APRON_LO ? -2 : 2) + f);
                    double distance = (Math.max(dx, dz) - 0.5) * 8;
                    assertEquals(tile == complete ? 46.5 : 3 * (distance - 0.5), direct);
                }
            }
        }
    }

    @Test
    void aWaterSealCanStillChangeWhichConstraintBinds() {
        var rp = new ReadParameters();
        rp.sideWallSlope = 1.5;
        rp.cliffSlope = 4;
        var out = new BlockSample();
        double[] y = new double[2];
        for (int i = 0; i < 2; i++) {
            DryBankCut.begin(out, 150);
            DryBankCut.include(out, rp, 0, 0, 0.9 + i, 150, 100, 23);
            DryBankCut.include(out, rp, 2, 0, 2 + i, 150, 130, 16);
            assertEquals(0, out.highSegment);
            assertEquals(2, out.lowSegment);
            y[i] = Math.max(out.highBound, DryBankCut.lower(out, i == 0 ? 99 : Double.NEGATIVE_INFINITY, rp));
        }
        assertEquals(102, y[0], 1e-10);
        assertEquals(130 - 192.0 / 13, y[1], 1e-10);
        assertTrue(y[1] - y[0] > 13);
    }

    @Test
    void higherReachUsesTheConfiguredReverseCliffSlope() {
        var rp = new ReadParameters();
        var out = new BlockSample();
        for (double slope : new double[]{4, 8}) {
            rp.cliffSlope = slope;
            DryBankCut.begin(out, 150);
            DryBankCut.include(out, rp, 0, 0, 2, 150, 100, 23);
            DryBankCut.include(out, rp, 2, 0, 3, 150, 130, 16);
            assertEquals(0, out.highSegment);
            assertEquals(2, out.lowSegment);
            double reverse = 130 - slope * 3 * 16 / 13;
            assertEquals(reverse, DryBankCut.lower(out, Double.NEGATIVE_INFINITY, rp));
            assertEquals(slope == 4, reverse > out.highBound);
        }
    }

    @Test
    void aZeroRadiusIsLegalOnlyWhenSidesAreDisabled() {
        var rp = new ReadParameters();
        rp.sideRadius = 0;
        assertThrows(IllegalArgumentException.class, () -> reader(rp));
        rp.sideReach = 0;
        try (var reader = reader(rp)) {
            var out = new BlockSample();
            reader.sample(-1, 0, 150, out);
            assertTrue(Double.isFinite(out.height));
        }
    }

    @Test
    void aWaterContactFollowsItsOwnSurfaceAndVanishesAtTheOuterEdge() {
        var rp = new ReadParameters();
        var out = new BlockSample();
        DryBankCut.begin(out, 81);
        DryBankCut.include(out, rp, 0, 0, 0.25, 81, 63, 20);
        assertEquals(17.625, DryBankCut.toe(out, rp, 81, 62));
        assertEquals(0, DryBankCut.toe(out, rp, 81, 82));
        assertEquals(0, DryBankCut.contact(110, 63, 16, 16, 1.5));
        assertEquals(0.1875, DryBankCut.contact(110, 63, 15.5, 16, 1.5));
    }

    @Test
    void theShoreHasAnUphillAndAnOffshoreLimit() {
        assertEquals(8.25, DryBankCut.contact(179, 166, 0, 6, 1.5));
        assertEquals(0, DryBankCut.contact(165, 166, 0, 6, 1.5));
        assertEquals(0, DryBankCut.contact(192, 166, 6, 6, 1.5));
    }

    @Test
    void theOuterShoulderCannotDiscardTheCloserToe() {
        var rp = new ReadParameters();
        var out = new BlockSample();
        DryBankCut.begin(out, 120);
        DryBankCut.include(out, rp, 0, 0, 1, 120, 105, 20);
        DryBankCut.include(out, rp, 1, 0, 14, 120, 45, 25);
        assertEquals(1, out.highSegment);
        assertEquals(13.5, DryBankCut.toe(out, rp, 120, 104));
    }

    @Test
    void aCompleteApronIsNotTheBoundaryOfTheValley() {
        var rp = new ReadParameters();
        rp.confinedTerrainWrites = true;
        var header = new Header(VERSION, 0, 0, 8, 256, 128, 63, rp);
        var complete = tile(-1);
        int e = (64 + APRON_LO) * EDGE + 126 + APRON_LO;
        var out = new BlockSample();
        DryBankCut.begin(out, 160);
        DryBankCut.include(out, rp, 0, 0, 0, 160, 100, 24);
        assertEquals(60, DryBankCut.section(out, rp, 160, 1, 99, complete, e, 0, 0, 8, header, (x,z) -> complete));
        // The first missing cell is across a tile seam, offset three. The
        // edge of its nearest-cell square is 2.5 mesh spacings from here.
        int adjacent = (64 + APRON_LO) * EDGE + 1 + APRON_LO;
        var boundary = tile(adjacent);
        assertEquals(58.5, DryBankCut.section(out, rp, 160, 1, 99, complete, e, 0, 0, 8, header, (x,z) -> boundary));
    }

    @Test
    void aMissingNodeExactlyOnTheApronEdgeStillBoundsTheCut() {
        var rp = new ReadParameters();
        rp.confinedTerrainWrites = true;
        var header = new Header(VERSION, 0, 0, 8, 256, 128, 63, rp);
        int e = (64 + APRON_LO) * EDGE + 64 + APRON_LO;
        var partial = tile(e + 2);
        var out = new BlockSample();
        DryBankCut.begin(out, 160);
        DryBankCut.include(out, rp, 0, 0, 0, 160, 100, 24);
        // Half a cell off the node, the missing square begins two spacings away.
        assertEquals(46.5, DryBankCut.section(out, rp, 160, 1, 99, partial, e, -0.5, 0, 8, header, (x, z) -> partial));
    }

    @Test
    void aHighWallCannotSupplyTheWholeFloodplainLift() {
        var rp = new ReadParameters();
        rp.c4Hydraulics = rp.confinedTerrainWrites = true;
        int n = EDGE * EDGE;
        byte[] flags = new byte[n], writes = new byte[n];
        short[] surface = new short[n], dz = new short[n];
        Arrays.fill(flags, (byte) OWNED);
        Arrays.fill(writes, (byte) WRITE_SUPPORT);
        Arrays.fill(surface, (short) (350 / Z_QUANTUM));
        Arrays.fill(dz, (short) (-8 / DZ_QUANTUM));
        for (int j = 0; j < EDGE; j++) {
            int row = j * EDGE + APRON_LO;
            flags[row + 8] |= FLOODPLAIN;
            surface[row + 9] = (short) (380 / Z_QUANTUM);
            flags[row + 3] |= FILLED;
            surface[row + 4] = (short) (380 / Z_QUANTUM);
        }
        var tile = new Tile(0, 0, dz, surface, flags, null, null, null, writes);
        var h = new Header(VERSION, -64, -64, 8, 16, 16, 63, rp);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0],
            new float[0], new float[0], new int[0], new int[0], new byte[0], new float[0],
            new int[0], -64, -64, 4, 4, new int[17], new int[0]);
        try (var reader = new FluvialReader(new StoredForm(h, new Tile[]{tile}, vectors))) {
            var out = new BlockSample();
            // The floor owns 2/3 at 350. The complete stencil is at 355.
            reader.sample(0, 0, 358, out);
            assertEquals(350 + 5.0 / 3 - rp.floorHollowDepth, out.height, 1e-9);
            assertEquals(0, out.sideCut);
            assertTrue(Double.isNaN(out.water));
            double plane = 350 + 5.0 / 3;
            reader.sample(0, 0, 361, out);
            assertEquals(353 + (plane - 353) * (1 - rp.floorDetailKeep), out.height, 1e-9);
            reader.sample(0, 0, 368, out);
            assertEquals(360 + (plane - 360) * (1 - rp.floorDetailKeep), out.height, 1e-9,
                "a sill above the plane must use the same reference as its foot");
            reader.sample(-40, 0, 358, out);
            assertEquals(355 - rp.floorHollowDepth, out.height, 1e-9, "conditioned fill retains its datum");
        }
    }
}
