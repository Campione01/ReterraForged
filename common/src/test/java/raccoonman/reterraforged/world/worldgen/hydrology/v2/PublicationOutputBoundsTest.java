package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.*;

import org.junit.jupiter.api.Test;

class PublicationOutputBoundsTest {
    private static OutputDomain island42() { return new OutputDomain(15_190_321, 0, 724_886_627L, 9_604_161, 256); }
    private static OutputDomain island29() { return new OutputDomain(17_154_138, 0, 806_202_298L, 7_956_745, 256); }

    @Test
    void graphEnvelopeChargesTheFullWireDirectoryAndReservesOnlyTheBody() {
        var a = graphEnvelope(island42());
        var b = graphEnvelope(island29());
        assertEquals(1_606_847_136L, a.outputBytes());
        assertEquals(1_512_900_736L, b.outputBytes());
        // The assembly peak includes the packed rows, but direct geometry needs no material read cache alongside them.
        assertEquals(1_729_324_189_228L - BlockFacts.materialCacheBytes(columns(island42())), a.assemblyBytes());
        assertEquals(1_743_267_526_252L - BlockFacts.materialCacheBytes(columns(island29())), b.assemblyBytes());
        assertFalse(a.covered(1792L << 20, a.segmentBytes(), 0, 0));
        var spans = graphEnvelope(new OutputDomain(15_190_321, 100, 724_886_627L, 9_604_161, 256));
        assertTrue(spans.otherBytes() > a.otherBytes());
        assertFalse(aprioriOutputBytes(new OutputDomain(Integer.MAX_VALUE, 0, 1, 1, 128)).representable());
        graphEnvelope(new OutputDomain(10, 0, 10, 100, 128));
    }

    private static long room(OutputDomain d) {
        long runs = d.runs() == 0 ? 0 : Integer.BYTES + (long) BlockFacts.RUN_BYTES * d.runs();
        return AdaptiveFacts.aprioriEncodedBytes() - AdaptiveFacts.Head.CURRENT_BYTES
            - AdaptiveCoverage.encodedBytes(d.leaves()) - Integer.BYTES - runs;
    }

    private static int columns(OutputDomain d) {
        return Math.toIntExact(Math.min(d.owned(), room(d) / BlockFacts.COLUMN_BYTES));
    }

    private static OutputBytes graphEnvelope(OutputDomain d) {
        var graph = aprioriOutputBytes(d);
        int columns = columns(d);
        long parcels = Math.min(d.owned(), d.nodes() + 1L);
        long settlement = 80 + 2 * Lease.array(Integer.BYTES * parcels) + 2 * Lease.array(Double.BYTES * parcels);
        // Geometry goes straight into the final table, so only the runs and settlement survive beside it.
        assertEquals(0, graph.segmentBytes());
        assertTrue(graph.covered(graph.peakBytes(), 0, 0, 0));
        assertEquals(settlement + BlockFacts.runBound(d.runs()), graph.otherBytes());
        assertEquals(BlockFacts.packedBound(columns, room(d)), graph.outputBytes());

        // An external material table still has to fit the same wire directory and reserves only its row bodies.
        long body = Math.min(room(d), (long) BlockFacts.MAX_INPUT * columns);
        var rows = new Assembled(columns, 0, body, 0, true);
        assertEquals(body, actualOutputBytes(d, rows).segmentBytes());
        assertFalse(actualOutputBytes(d, new Assembled(columns, 0, body + 1, 0, true)).representable());
        return graph;
    }

    @Test
    void projectionsUseFrozenGeometryThenPlanThenTheOccupiedStations() {
        var d = island42();
        var g = new Geometry(32_089, 454, 456_615);
        var geo = actualOutputBytes(d, g);
        var plan = actualOutputBytes(d, new Planned(g, 8_048_389));
        var measured = actualOutputBytes(d, new Measured(g, 456_615, 4_100_096));
        assertEquals(20_341_083_216L, geo.profileBytes());
        assertEquals(269_612_592L, plan.profileBytes());
        assertEquals(159_060_320L, measured.profileBytes());
        assertTrue(geo.peakBytes() > plan.peakBytes());
        assertTrue(plan.peakBytes() > measured.peakBytes());
        assertEquals(48 + 32 + 44 * 1960 - 32 + 32 + 48 * 1959, measured.profileBytes() -
            actualOutputBytes(d, new Measured(g, 222 * 2048, 4_100_096)).profileBytes());
        var joint = actualOutputBytes(d, new Joint(32_089, 4096, 10, 2, 6, 4, 3, 2, 1));
        assertEquals(4096 + 80, joint.profileBytes());
        assertTrue(joint.assemblyBytes() > joint.profileBytes());
        assertFalse(actualOutputBytes(d, new Measured(g, 6, 5)).representable());
    }

    @Test
    void materialUpgradeRequiresTheActualDedicatedLeaseAndAllOutsideWork() {
        var d = island29();
        var rows = new Assembled(4_796_716, 4_710_465, 341_024_001, 102_055, true);
        var actual = actualOutputBytes(d, rows);
        assertEquals(341_024_001, actual.segmentBytes());
        assertEquals(0, actual.assemblyBytes());
        assertEquals(1_413_127_984L, actual.outputBytes());
        assertEquals(6_447_312, actual.otherBytes());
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
