package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.*;

import org.junit.jupiter.api.Test;

class PublicationOutputBoundsTest {
    private static OutputDomain island42() { return new OutputDomain(15_190_321, 0, 724_886_627L, 9_604_161, 256); }
    private static OutputDomain island29() { return new OutputDomain(17_154_138, 0, 806_202_298L, 7_956_745, 256); }

    @Test
    void graphEnvelopeChargesTheFullWireDirectoryAndReservesOnlyTheBody() {
        OutputBytes a = aprioriOutputBytes(island42()), b = aprioriOutputBytes(island29());
        assertEquals(1_479_109_463L, a.segmentBytes());
        assertEquals(1_392_701_515L, b.segmentBytes());
        assertEquals(1_606_847_136L, a.outputBytes());
        assertEquals(1_512_900_736L, b.outputBytes());
        assertEquals(234_881_104L, a.otherBytes());
        assertEquals(195_307_216L, b.otherBytes());
        assertEquals(1_806_297_259_532L, a.assemblyBytes());
        assertEquals(1_828_842_486_332L, b.assemblyBytes());
        assertFalse(a.covered(1792L << 20, a.segmentBytes(), 0, 0));
        var spans = aprioriOutputBytes(new OutputDomain(15_190_321, 100, 724_886_627L, 9_604_161, 256));
        assertEquals(a.segmentBytes() - 1204, spans.segmentBytes());
        assertTrue(spans.otherBytes() > a.otherBytes());
        assertFalse(aprioriOutputBytes(new OutputDomain(Integer.MAX_VALUE, 0, 1, 1, 128)).representable());
        assertEquals(225L * 10, aprioriOutputBytes(new OutputDomain(10, 0, 10, 100, 128)).segmentBytes());
    }

    @Test
    void projectionsUseFrozenGeometryThenPlanThenTheLargestWholeTree() {
        var d = island42();
        var g = new Geometry(32_089, 454, 456_615);
        var geo = actualOutputBytes(d, g);
        var plan = actualOutputBytes(d, new Planned(g, 8_048_389));
        var measured = actualOutputBytes(d, new Measured(g, 456_615, 456_615, 4_100_096));
        assertEquals(26_176_718_768L, geo.profileBytes());
        assertEquals(370_542_256L, plan.profileBytes());
        assertEquals(228_403_616L, measured.profileBytes());
        assertTrue(geo.peakBytes() > plan.peakBytes());
        assertTrue(plan.peakBytes() > measured.peakBytes());
        assertEquals(44L * 1024, measured.profileBytes() -
            actualOutputBytes(d, new Measured(g, 456_615, 455_591, 4_100_096)).profileBytes());
        var joint = actualOutputBytes(d, new Joint(32_089, 4096, 10, 5, 2, 6, 4, 3, 2, 1));
        assertEquals(4096 + 80, joint.profileBytes());
        assertTrue(joint.assemblyBytes() > joint.profileBytes());
        assertFalse(actualOutputBytes(d, new Measured(g, 5, 6, 5)).representable());
    }

    @Test
    void materialUpgradeRequiresTheActualDedicatedLeaseAndAllOutsideWork() {
        var d = island29();
        var rows = new Assembled(4_796_716, 4_710_465, 341_024_001, 102_055, true);
        var actual = actualOutputBytes(d, rows);
        assertEquals(341_024_001, actual.segmentBytes());
        assertEquals(0, actual.assemblyBytes());
        assertEquals(1_413_127_984L, actual.outputBytes());
        assertEquals(6_309_584, actual.otherBytes());
        long extra = (256L << 20) - actual.otherBytes();
        long total = actual.materialBytes() + extra;
        assertTrue(actual.covered(total, rows.rowBytes(), 0, extra));
        assertFalse(actual.covered(total - 1, rows.rowBytes(), 0, extra));
        assertFalse(actual.covered(total, rows.rowBytes() - 1, 0, extra));
        assertFalse(actual.covered(Long.MAX_VALUE, rows.rowBytes(), 0, extra + 1));
        assertFalse(actual.covered(Long.MAX_VALUE, rows.rowBytes(), 0, -1));
        var resident = actualOutputBytes(d, new Assembled(rows.columns(), rows.sections(), rows.rowBytes(), rows.parcels(), false));
        assertTrue(resident.materialBytes() > actual.materialBytes());
        assertFalse(resident.covered(Long.MAX_VALUE, Long.MAX_VALUE, 0, 0));
        var finished = actualOutputBytes(d, new Finished(rows, 441_018_992));
        assertEquals(441_018_992, finished.outputBytes());
        assertEquals(2_449_552, finished.otherBytes());
        assertFalse(actualOutputBytes(d, new Assembled(1, 1, 70, 1, true)).representable());
    }
}
