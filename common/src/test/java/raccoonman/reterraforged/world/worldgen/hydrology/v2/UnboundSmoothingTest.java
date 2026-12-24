package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnboundSmoothingTest {
    private static final Lattice GRID = new Lattice(61, 61, 12);
    private static final int JOIN = 30 * GRID.width + 30;
    private static final float BANK = 75.25f;

    @Test
    void straightReachesFollowTheLowerBankAndKeepTheCertifiedJoinAcrossWorkers() {
        var one = network(1, 30);
        var many = network(4, 30);
        assertEquals(0, one.approachRefusedCount());
        assertEquals(0, many.approachRefusedCount());
        assertEquals(2, one.streams.size());
        assertEquals(2, one.smoothedSpans().stream().map(ChannelNetwork.SmoothSpan::stream).distinct().count());
        assertEquals(one.smoothingRejections(), many.smoothingRejections());
        for (int k = 0; k < one.streams.size(); k++) {
            var a = one.streams.get(k);
            var b = many.streams.get(k);
            assertEquals(a.receivingStream, b.receivingStream);
            assertEquals(a.joinStation, b.joinStation);
            for (int r = 0; r < 7; r++) assertArrayEquals(ChannelNetwork.profile(a)[r], ChannelNetwork.profile(b)[r]);
            if (a.receivingStream < 0) continue;
            var trunk = one.streams.get(a.receivingStream);
            assertEquals(JOIN, a.endNode);
            assertEquals(360, trunk.x[a.joinStation]);
            assertEquals(360, trunk.z[a.joinStation]);
            assertEquals(360, a.x[a.mouthVertex]);
            assertEquals(360, a.z[a.mouthVertex]);
            assertEquals(trunk.water[a.joinStation], a.water[a.mouthVertex]);
        }
        var wavelengths = new java.util.HashSet<Double>();
        for (var span : one.smoothedSpans()) {
            var s = one.streams.get(span.stream());
            assertTrue(span.toParam() < s.terminalRepairStart);
            int last = span.x().length - 1;
            assertTrue(span.maxOffset() > 0 && span.meanOffset() > 0);
            double peak = 0;
            for (int i = 0; i <= last; i++) {
                double dx = span.x()[i] - span.originalX()[i], dz = span.z()[i] - span.originalZ()[i];
                double shift = Math.hypot(dx, dz);
                double limit = 0.5 * Math.min(GRID.spacing, span.width()[i]);
                assertTrue(shift <= limit);
                peak = Math.max(peak, shift / limit);
                if (i < 2 || i > last - 2) assertEquals(0, shift);
                if (s.receivingStream < 0) {
                    assertEquals(0, dx);
                    assertTrue(dz <= 0);
                }
            }
            if (s.receivingStream < 0) {
                assertEquals(1, peak, 1e-12);
                wavelengths.add(span.toParam() - span.fromParam());
            }
        }
        assertTrue(wavelengths.size() > 1);
    }

    @Test
    void aHairpinCannotShortCircuitAcrossItsThreeDryColumns() {
        var network = parallelBanks(true).network();
        var s = network.streams.getFirst();
        assertEquals(21.0, s.width[0]);
        assertTrue(network.smoothingRejections().getOrDefault("selfContact", 0) > 0);
        assertTrue(network.smoothedSpans().isEmpty());
        for (int i = 0; i < s.x.length; i++) {
            if (s.x[i] < 54 * GRID.spacing) assertEquals(12, Math.abs(s.z[i] - 360));
        }
    }

    @Test
    void aQuarterBlockGapCanConnectFourNeighbourWaterColumns() {
        var bands = new WetBandIndex(0.75, 0);
        double[] x = {0, 12}, width = {17, 17};
        var original = bands.chord(0, 0, x, new double[] {0, 0}, width, 0, null);
        var far = bands.chord(0, 7, x, new double[] {24, 24}, new double[] {18.5, 18.5}, 0, null);
        bands.add(far, null);
        var moved = bands.chord(0, 0, x, new double[] {6, 6}, width, 0, original);
        assertFalse(moved.touches(far));
        assertTrue(moved.normalizedDistance(6, 14) < 1);
        assertTrue(far.normalizedDistance(6, 15) < 1);
        assertTrue(bands.createsContact(moved));

        // An edge exactly at z=14 is dry. The gap is still under a block, but there is no shortcut.
        var dry = bands.chord(0, 0, x, new double[] {5.5, 5.5}, width, 0, original);
        assertFalse(bands.createsContact(dry));
        var existing = bands.chord(0, 0, x, new double[] {6, 6}, width, 0, moved);
        assertFalse(bands.createsContact(existing));
    }

    @Test
    void aThirdStreamCanWidenWhenItsMiddleKnotIsThinned() {
        var fixture = parallelBanks(true);
        var network = fixture.network();
        var third = network.streams.getFirst();
        double[] widths = {12.02, 11.94, 12.02};
        ChannelNetwork.setProfile(third, new double[][] {
            {12, 24, 36}, {58, 58, 58}, {74, 74, 74}, {72, 72, 72}, widths, widths.clone(), {0, 1, 2}
        });
        third.mouthVertex = 2;
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        var bands = new WetBandIndex(read.minHalfWidth, 0);
        bands.replace(0, third);
        assertTrue(widths[1] / 2 < 6);
        var stored = ChannelVectors.build(network, fixture.state(), read, 0, 0);
        assertEquals(2, stored.start[1]);
        assertEquals(6.01, (stored.width[0] + stored.width[1]) / 4, 1e-6);
        assertTrue(bands.thirdStream(1, 2, 24, 90, 24, 64));
        assertFalse(bands.thirdStream(1, 2, 24, 90, 24, 65));
    }

    @Test
    void aBilinearLakeShoreCanReachIntoTheNearestDryCell() {
        // On the third column, the nearest node is dry but the signed level is 0.75 * 1 - 0.25 * 4.
        var network = parallelBanks(false).network();
        assertTrue(network.smoothingRejections().getOrDefault("bank.lake", 0) > 0);
        assertTrue(network.smoothedSpans().isEmpty());
        for (double z : network.streams.getFirst().z) assertEquals(360, z);
    }

    private record Fixture(ChannelNetwork network, ErosionState state) {}

    private static Fixture parallelBanks(boolean hairpin) {
        var params = new ChannelNetwork.Parameters();
        params.c4Hydraulics = true;
        params.areaChannel = GRID.cellArea();
        params.widthVariation = 0;
        byte[] owned = new byte[GRID.size];
        float[] datum = new float[GRID.size], drivers = new float[GRID.size];
        Arrays.fill(datum, BANK);
        Arrays.fill(owned, (byte) 1);
        Arrays.fill(drivers, 1);
        var state = new ErosionState(GRID, datum, owned, drivers, drivers, 62);
        state.floorRecord = new FloorRecord(GRID.size, 30);
        int outlet = hairpin ? 31 * GRID.width + 6 : 30 * GRID.width + 54;
        int lake = hairpin ? -1 : state.addLake(BANK - 1, -1);
        for (int n = 0; n < GRID.size; n++) {
            int z = n / GRID.width;
            state.z[n] = hairpin ? BANK + (Math.abs(z - 30) - 1) * 0.01f : BANK;
            if (!hairpin && z == 29) {
                state.lakeId.set(n, lake);
                state.flags[n] |= NodeFlags.LAKE;
                state.z[n] = BANK - 1;
                assertTrue(state.preserveSubmergedBed(n, BANK - 5, 0));
            }
            state.floorRecord.put(n, state.z[n], n, 30);
        }
        state.makeFixedOutlet(outlet, BANK);
        int[] basin = new int[GRID.size];
        Arrays.fill(basin, outlet);
        state.epochWriteMask = new EpochWriteMask();
        state.epochWriteMask.finish(basin);
        var flow = new FlowRouting(GRID);
        Arrays.fill(flow.receiver, -1);
        flow.stack[flow.stackSize++] = outlet;
        if (hairpin) {
            for (int x = 7; x <= 54; x++) link(flow, 31 * GRID.width + x, -1, 4_900_000);
            for (int z = 30; z >= 29; z--) link(flow, z * GRID.width + 54, GRID.width, 4_900_000);
        }
        int row = hairpin ? 29 : 30;
        for (int x = 53; x >= 6; x--) link(flow, row * GRID.width + x, 1, hairpin ? 4_900_000 : 200_000);
        var selected = ActiveChannelSelection.select(state, flow, 0, 0, params.areaChannel, SolveControl.NONE);
        var network = ChannelNetwork.extract(state, flow, params, 0, 0, 1, null, false, false, true, selected,
            null, null, (x, z) -> BANK, SolveControl.NONE);
        return new Fixture(network, state);
    }

    @Test
    void aFormerFloorKeepsOriginalChordsAndRecordsTheReason() {
        var net = network(1, 29);
        assertTrue(net.smoothedSpans().isEmpty());
        assertFalse(net.smoothingRejections().isEmpty());
        assertTrue(net.smoothingRejections().get("bank.terrace") > 0);
        assertEquals(0, net.approachRefusedCount());
        for (var s : net.streams) {
            if (s.receivingStream < 0) {
                for (double z : s.z) assertEquals(360, z);
            }
        }
    }

    private static ChannelNetwork network(int workers, int step) {
        var params = new ChannelNetwork.Parameters();
        params.c4Hydraulics = true;
        params.areaChannel = GRID.cellArea();
        params.seed = 42;
        float[] datum = new float[GRID.size], drivers = new float[GRID.size];
        byte[] owned = new byte[GRID.size];
        Arrays.fill(datum, BANK);
        Arrays.fill(drivers, 1);
        Arrays.fill(owned, (byte) 1);
        var state = new ErosionState(GRID, datum, owned, drivers, drivers, 62);
        state.floorRecord = new FloorRecord(GRID.size, 30);
        for (int i = 0; i < GRID.size; i++) {
            state.z[i] = BANK + (i / GRID.width - 30) * 0.01f;
            state.floorRecord.put(i, state.z[i], JOIN, step);
        }
        int outlet = JOIN + 24;
        state.makeFixedOutlet(outlet, BANK);
        int[] basin = new int[GRID.size];
        Arrays.fill(basin, outlet);
        state.epochWriteMask = new EpochWriteMask();
        state.epochWriteMask.finish(basin);
        var flow = new FlowRouting(GRID);
        Arrays.fill(flow.receiver, -1);
        flow.stack[flow.stackSize++] = outlet;
        for (int q = 23; q >= -24; q--) link(flow, JOIN + q, 1, q < 0 ? 800_000 : 1_200_000);
        int diagonal = GRID.width + 1;
        for (int q = 1; q <= 23; q++) link(flow, JOIN - q * diagonal, diagonal, 400_000);
        var selected = ActiveChannelSelection.select(state, flow, 0, 0, params.areaChannel, SolveControl.NONE);
        return ChannelNetwork.extract(state, flow, params, 0, 0, workers, null, false, false, true, selected,
            null, null, (x, z) -> BANK, SolveControl.NONE);
    }

    private static void link(FlowRouting flow, int node, int offset, float area) {
        for (byte d = 0; d < GRID.offset.length; d++) {
            if (GRID.offset[d] != offset) continue;
            flow.receiver[node] = node + offset;
            flow.direction[node] = d;
            flow.area[node] = area;
            flow.stack[flow.stackSize++] = node;
            return;
        }
        throw new AssertionError("Not a D8 link");
    }
}
