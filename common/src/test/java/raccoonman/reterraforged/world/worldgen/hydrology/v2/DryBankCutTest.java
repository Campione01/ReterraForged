package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DryBankCutTest {
    @Test
    void highGroundRisesFromTheFirstBlockAndLowGroundIsLevel() {
        for (int cause : new int[]{RiverTable.CAUSE_NONE, RiverTable.CAUSE_BAR}) {
            try (var old = strip(false, cause); var soft = strip(true, cause)) {
                int span = cause == RiverTable.CAUSE_BAR ? 7 : 6;
                var out = new BlockSample();
                for (int arc = 1; arc < 400; arc += 7) {
                    for (int d = 0; d <= 19; d++) {
                        String at = "cause " + cause + ", " + arc + " along, " + d + " from the water";
                        assertEquals(90 + Math.clamp(1 + d - span, 0, 3), back(old, arc, d, 93, out), at);
                        assertEquals(90 + Math.min(d, 3), back(soft, arc, d, 93, out), at);
                        assertEquals(d < span ? 90 : 91, back(soft, arc, d, 91, out), at);
                    }
                }
            }
        }
        try (var rock = strip(true, RiverTable.CAUSE_ROCK)) {
            assertEquals(93, back(rock, 123, 2, 93, new BlockSample()));
        }
    }

    private static FluvialReader strip(boolean soft, int cause) {
        var f = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var v = GateFixtures.drawnVectors(f, new GateFixtures.Drawn().at(100, 400, 90, 32).to(500, 400, 90, 32, 20));
        var table = RiverTable.neutral(v, 1);
        table.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(table.bankRight, (byte) 0);
        Arrays.fill(table.phase, (byte) 128);
        Arrays.fill(table.causes, (byte) (cause << RiverTable.CAUSE_RIGHT_SHIFT));
        if (cause == RiverTable.CAUSE_BAR) Arrays.fill(table.barRight, (byte) (15 / RiverTable.FINE_BLOCKS));
        var form = new StoredForm(f.header, f.tiles, v).withRiverTable(table);
        form.header.read.softWaters = soft;
        return new FluvialReader(form);
    }

    private static double back(FluvialReader r, int arc, int d, double ground, BlockSample out) {
        out.distanceToWater = 16;
        out.water = Double.NaN;
        out.bankFloor = 91;
        double result = DryBankCut.strip(r, 100 + arc, 416 + d, arc / 20, arc % 20 / 20.0, d, 32, ground, StoredForm.OWNED, out);
        assertTrue(Double.isNaN(out.water));
        assertEquals(91, out.bankFloor);
        return result;
    }

    @Test
    void aCommonBankUsesBothWingsAndRecoversItsOuterSlope() {
        assertSame(DryBankCut.SECTION, DryBankCut.parse("section"));
        double a = DryBankCut.upper(200, 150, 2, 16, 1);
        double b = DryBankCut.upper(200, 160, 1, 16, 1);
        assertEquals(150 + 100.0 / 15.5, a, 1e-10);
        assertTrue(a < b);
        assertEquals(200, DryBankCut.upper(200, 150, 16, 16, 1));
        assertEquals(200, DryBankCut.upper(200, 210, 3, 16, 1));
        assertTrue(200 - DryBankCut.upper(200, 150, 15.999, 16, 1) < 2e-6);
    }

    @Test
    void backingOffNearAMaskEdgeAlsoAppliesAtFullWeight() {
        int n = StoredForm.EDGE * StoredForm.EDGE, center = n / 2;
        byte[] f = new byte[n], support = new byte[n];
        java.util.Arrays.fill(f, (byte) StoredForm.OWNED);
        java.util.Arrays.fill(support, (byte) StoredForm.WRITE_SUPPORT);
        var tile = new StoredForm.Tile(0, 0, new short[n], new short[n], f, new short[n], null, null, support);
        support[center + 1] = 0;
        assertEquals(10.5, DryBankCut.supported(30, tile, center, 0, 0, 8));
        assertEquals(7.5, DryBankCut.supported(30, tile, center, 0.125, 0, 8));
        assertEquals(0.0, DryBankCut.supported(30, tile, center, 0.5, 0, 8));
    }

    @Test
    void deepBankCanUseTheBankZoneButNeverExceedsTheIndex() {
        assertEquals(16.0, DryBankCut.reach(12, 16, 23, 1.5));
        assertEquals(20.0, DryBankCut.reach(30, 16, 23, 1.5));
        assertEquals(23.0, DryBankCut.reach(90, 16, 23, 1.5));
    }

    @Test
    void defaultReaderAndExplicitModes() {
        assertSame(DryBankCut.SECTION, DryBankCut.MODE);
        assertSame(DryBankCut.LEGACY, DryBankCut.parse("legacy"));
        assertSame(DryBankCut.OFF, DryBankCut.parse("off"));
        assertSame(DryBankCut.BOUNDED, DryBankCut.parse("bounded"));
        assertThrows(IllegalArgumentException.class, () -> DryBankCut.parse("invalid"));
    }

    @Test
    void integratesRemainingRunAndMeetsTheRimTangentially() {
        assertEquals(0.7, DryBankCut.bounded(1e12, 4, 8, 16), 1e-11);
        assertEquals(0.7, DryBankCut.bounded(1e12, 4, 16, 8), 1e-11);
        assertEquals(0, DryBankCut.bounded(100, 8, 8, 16));
        assertEquals(0, DryBankCut.bounded(100, 9, 8, 16));
        assertEquals(0, DryBankCut.bounded(100, 0, 8, 0));
        assertTrue(DryBankCut.bounded(100, 7.999, 8, 16) < 5e-8);
        assertEquals(DryBankCut.bounded(3, 0, 8, 16), DryBankCut.bounded(3, -1, 8, 16));
    }

    @Test
    void saturatesWithoutReplacingSmallCutsOrClippingThemAtABreakpoint() {
        assertEquals(1.4, DryBankCut.bounded(2.8, 0, 8, 16), 1e-12);
        assertEquals(0, DryBankCut.bounded(0, 1, 8, 16));
        assertEquals(1e-8, DryBankCut.bounded(1e-8, 1, 8, 16), 1e-15);
        double prior = 0;
        for (double c : new double[]{0.1, 1, 2.8, 24, 96}) {
            double adjusted = DryBankCut.bounded(c, 0, 8, 16);
            assertTrue(adjusted > prior && adjusted < Math.min(c, 2.8));
            prior = adjusted;
        }
    }

    @Test
    void measuredInsideBendLimitsEachSegmentBeforeSelection() {
        double a = DryBankCut.bounded(9.1346792967, 7.6509579214, 8, 16);
        double b = DryBankCut.bounded(23.1365574439, 6.9225866795, 8, 16);
        assertEquals(1.705732, (202.325311 - a) - (200.664927 - b), 1e-6);
        assertTrue(DryBankCut.bounded(1, 1, 8, 16) > b);
    }
}
