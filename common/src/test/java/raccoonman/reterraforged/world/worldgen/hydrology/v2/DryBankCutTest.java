package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DryBankCutTest {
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
