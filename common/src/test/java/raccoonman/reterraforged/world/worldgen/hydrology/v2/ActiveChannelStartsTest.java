package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class ActiveChannelStartsTest {
    @Test void theThreeLimitsShareTheDensityAndBadlandsHillsKeepTheirOwnTerrain() {
        for (double d : new double[] {0.5, 1, 2}) {
            assertEquals(300_000 / d, ChannelStarts.threshold(0.14, 36, false, d), 1e-6);
            assertEquals(600_000 / d, ChannelStarts.threshold(0.14, 12, false, d), 1e-6);
            assertEquals(650_000 / d, ChannelStarts.threshold(0.02, 8, false, d), 1e-6);
            assertEquals(650_000 / d, ChannelStarts.threshold(0.35, 36, true, d), 1e-6);
            assertTrue(ChannelStarts.threshold(0.35, 13, false, d) >= 90_000 / d);
        }
    }

    static HydrologyInput input(ErosionState state, ChannelNetwork.Parameters network) {
        var grid = state.lattice;
        byte[] land = new byte[grid.size];
        Arrays.fill(land, HydrologyInput.LAND);
        return new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 62, state.z0, land, land, state.kRock, state.rain,
            ErosionParameters.builder().set("epochFlow", "true").build(), network, new ReadParameters(), SolveControl.NONE);
    }

    @Test void theSameNodesAreAdmittedSelectedAndDrawnWithANarrowHeadOnAFloor() {
        var valley = new SharedNetworkTest.Valley();
        var state = valley.state;
        var flow = valley.flow;
        var params = SharedNetworkTest.settings();
        params.areaChannel = 400_000;
        var in = input(state, params);
        int head = 20 * state.lattice.width + 4;
        state.flags[head] |= NodeFlags.FLOODPLAIN;
        String old = System.setProperty("rtf.fluvial.starts", "true");
        try {
            ChannelStarts.prepare(in, state, flow);
            var selected = ActiveChannelSelection.select(state, flow, 0, 0, params.areaChannel, SolveControl.NONE);
            int admitted = 0;
            for (int q = 0; q < state.lattice.size; q++) {
                if (ChannelStarts.eligible(state, flow, q, params.areaChannel)) admitted++;
            }
            assertEquals(40, admitted);
            assertEquals(admitted, selected.count());
            var net = SharedNetworkTest.extract(valley, params, 1, false);
            assertEquals(admitted, net.streams.stream().mapToInt(s -> s.nodes.length).sum());
            var s = net.streams.getFirst();
            assertEquals(head, s.nodes[0]);
            assertEquals(1.5, s.width[0]);
            assertEquals(1, s.water[0] - s.bed[0]);
            double run = ChannelNetwork.valueAt(ChannelNetwork.arc(ChannelNetwork.profile(s)), s.param, s.headTaperEnd);
            assertTrue(run >= 40 && run <= 60);
        } finally {
            restore(old);
        }
    }

    @Test void aCutBelowTheAreaLimitIsAChannelInThePackAndBothStatistics() {
        // The 362 cells drain through one node. At density 2 its area lies between the trunk threshold and the old limit.
        var grid = new Lattice(21, 22, 32);
        float[] base = new float[grid.size], ones = new float[grid.size];
        byte[] kind = new byte[grid.size], owned = new byte[grid.size];
        Arrays.fill(base, 256);
        Arrays.fill(ones, 1);
        Arrays.fill(kind, HydrologyInput.UNOWNED_LAND);
        int outlet = 20 * grid.width + 10;
        for (int i = 0; i < grid.size; i++) {
            int x = i % grid.width, z = i / grid.width;
            if (grid.onBorder(i) || z == 20 && i != outlet) continue;
            kind[i] = HydrologyInput.LAND;
            owned[i] = 1;
            base[i] = 80 + 4 * (20 - z) + 2 * Math.abs(x - 10);
        }
        kind[outlet + grid.width] = HydrologyInput.OCEAN;
        base[outlet + grid.width] = 63;
        var erosion = ErosionParameters.builder().set("steps", "2").set("sediment", "false").set("dither", "0")
            .set("areaFloodplain", "1.0e12").build();
        var network = new ChannelNetwork.Parameters();
        ChannelStarts.configure(network, 2, null, null);
        var in = new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 63, base, kind, owned, ones, ones, erosion,
            network, new ReadParameters(), SolveControl.NONE, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
        String old = System.setProperty("rtf.fluvial.starts", "true");
        try {
            var solved = HydrologySolver.solveDetailed(in);
            var flow = solved.solve.routing;
            assertTrue(flow.area[outlet] < network.areaChannel);
            assertNotEquals(0, solved.network.nodeOrder[outlet]);
            assertTrue(solved.state.z[outlet] < base[outlet] - 1);
            int index = (20 + StoredForm.APRON_LO) * StoredForm.EDGE + 10 + StoredForm.APRON_LO;
            assertEquals(StoredForm.CHANNEL, solved.result.stored.tiles[0].flags[index] & (StoredForm.CHANNEL | StoredForm.WALL));

            long[] links = new long[8];
            int walls = 0;
            for (int i = 0; i < grid.size; i++) {
                if (solved.network.nodeOrder[i] != 0) links[flow.direction[i]]++;
                else if (!NodeFlags.fixed(solved.state.flags[i]) && solved.state.z[i] - base[i] < -1f) walls++;
            }
            var stats = solved.result.statistics;
            assertArrayEquals(links, (long[]) GateFixtures.map(stats, "6_anisotropy").get("channelLinkDirections8"));
            assertEquals(walls, GateFixtures.map(stats, "7_wallSlopes").get("nodes"));
        } finally {
            restore(old);
        }
    }

    @Test void aShortTaperEndsBeforeTheJoinAndNoLaterThanHalfway() {
        // Before widths are laid out, the sixth row is the position along the node chain.
        var rows = new double[6][11];
        Arrays.setAll(rows[0], i -> 6.0 * i);
        Arrays.setAll(rows[5], i -> i);
        var stream = new ChannelNetwork.Stream();
        double[] arc = ChannelNetwork.arc(rows);
        assertEquals(30, ChannelStarts.headLength(rows, arc, stream, 12));
        stream.junctions.set(3);
        assertEquals(17, ChannelStarts.headLength(rows, arc, stream, 12));
    }

    @Test void theSameEpochGroundReachesTheNetworkWithEitherSwitchValue() {
        float[] before = epoch(false);
        assertArrayEquals(before, epoch(true));
    }

    private static float[] epoch(boolean enabled) {
        String old = System.setProperty("rtf.fluvial.starts", Boolean.toString(enabled));
        try {
            var grid = new Lattice(35, 29, 12);
            float[] base = new float[grid.size], ones = new float[grid.size];
            byte[] land = new byte[grid.size];
            Arrays.fill(ones, 1);
            for (int i = 0; i < grid.size; i++) {
                base[i] = 64 + (grid.width - i % grid.width) * 2 + Math.abs(i / grid.width - 14);
                if (!grid.onBorder(i)) land[i] = 1;
            }
            var state = new ErosionState(grid, base, land, ones, ones, 62);
            var in = input(state, new ChannelNetwork.Parameters());
            var result = ErosionSolver.run(state, in.erosion, null);
            ChannelStarts.prepare(in, state, result.routing);
            assertEquals(enabled, state.starts != null);
            return state.z;
        } finally {
            restore(old);
        }
    }

    private static void restore(String old) {
        if (old == null) System.clearProperty("rtf.fluvial.starts");
        else System.setProperty("rtf.fluvial.starts", old);
    }
}
