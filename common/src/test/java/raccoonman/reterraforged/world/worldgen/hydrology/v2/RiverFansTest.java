package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A stream that comes east out of a steep valley onto a plain. */
class RiverFansTest {
    private static final int WIDTH = 140, HEIGHT = 81, MIDDLE = HEIGHT / 2, MOUTH = 60;
    private static final double SPACING = 8.0, STEEP = 0.1, LEVEL = 0.005;
    private static final ErosionParameters PARAMETERS = ErosionParameters.builder().set("dither", "0").build();

    private final Lattice lattice = new Lattice(WIDTH, HEIGHT, SPACING);
    private final ErosionState state;
    private final FlowRouting flow = new FlowRouting(lattice);
    private final ChannelNetwork.Parameters network = new ChannelNetwork.Parameters();

    RiverFansTest() {
        float[] height = new float[lattice.size], ones = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(ones, 1f);
        for (int i = 0; i < lattice.size; i++) {
            int x = i % WIDTH, z = i / WIDTH;
            double beside = Math.abs(z - MIDDLE) + (z > MIDDLE ? 0.01 : 0.0);
            double along = x < MOUTH ? (MOUTH - x) * STEEP : (MOUTH - x) * LEVEL;
            height[i] = (float) (100.0 + SPACING * (along + beside * (x < MOUTH ? 0.5 : 0.01)));
            land[i] = (byte) (lattice.onBorder(i) ? 0 : 1);
        }
        state = new ErosionState(lattice, height, land, ones, ones, 0);
        for (int i = 0; i < lattice.size; i++) if (lattice.onBorder(i) && i != node(WIDTH - 1, MIDDLE)) state.makeWall(i);
        state.alluvium = new float[lattice.size];
        state.deposited = new SparseColumn(lattice.size, 0f);
        network.areaChannel = 20_000;
        network.widthCoefficient = 0.015;
        route();
    }

    private static int node(int x, int z) { return z * WIDTH + x; }

    private void route() {
        try (var rows = new RowParallel(1)) {
            rows.forRows(HEIGHT, (from, to) -> flow.computeReceivers(state, PARAMETERS, null, from, to));
            flow.buildStack(state, rows);
            flow.accumulateArea(state, rows);
        }
    }

    private RiverFans.Report lay() { return RiverFans.lay(state, flow, network, PARAMETERS, 700, -900, SolveControl.NONE); }

    @Test void theStreamRunsOverAFanAndNothingIsClosed() {
        float[] before = state.z.clone();
        double width = network.baseWidth(flow.area[node(MOUTH, MIDDLE)]);
        assertTrue(width > 4 && width < 20, "stream of " + width);
        var report = lay();
        assertEquals(1, report.places);
        assertEquals(1, report.fans.size(), report.refused.toString());
        var fan = report.fans.get(0);
        int topX = fan.node() % WIDTH;
        assertEquals(MIDDLE, fan.node() / WIDTH);
        assertEquals(MOUTH, topX, 3);
        assertEquals(1.0, fan.directionX(), 0.05);
        assertTrue(fan.radius() >= Math.max(24, 3.5 * network.baseWidth(flow.area[fan.node()])) && fan.radius() <= 130);
        assertTrue(fan.height() > 1 && fan.height() <= 0.8 * STEEP * fan.radius() + 1e-6);
        assertEquals(before[fan.node()] + fan.height(), state.z[fan.node()], 0.01);

        // Thick at the top, thin at the rim and hollow between them.
        int half = topX + (int) Math.round(0.5 * fan.radius() / SPACING);
        float middle = state.z[node(half, MIDDLE)] - before[node(half, MIDDLE)];
        assertTrue(middle > 0.1 * fan.height() && middle < 0.5 * fan.height(), "half way " + middle + " of " + fan.height());
        int raised = 0;
        double laid = 0.0;
        for (int i = 0; i < before.length; i++) {
            if (!state.active(i)) continue;
            float rise = state.z[i] - before[i];
            assertTrue(rise >= 0f);
            assertEquals(rise, state.deposited.get(i));
            assertEquals(rise, state.alluvium[i]);
            if (rise > 0f) raised++;
            laid += rise * SPACING * SPACING;
            double far = SPACING * Math.hypot(i % WIDTH - topX, i / WIDTH - MIDDLE);
            if (i % WIDTH > topX && far > fan.radius() + 2 * SPACING) assertEquals(0f, rise, "beyond the rim at " + i);
        }
        assertEquals(raised, report.raisedNodes);
        var pits = PitCheck.check(state);
        assertEquals(0, pits.localPits);
        assertEquals(0, pits.floodRaised);
        assertEquals(laid, report.laidCubicBlocks, 1e-3 * laid);
        // The raised bed meets the old one up the valley.
        int x = topX;
        while (state.z[node(x, MIDDLE)] > before[node(x, MIDDLE)]) x--;
        assertTrue(SPACING * (topX - x) >= 0.7 * fan.height() / STEEP && SPACING * (topX - x) <= 250, "bed of " + SPACING * (topX - x));

        float discharge = flow.area[node(WIDTH - 1, MIDDLE)];
        flow.routeFans(state, PARAMETERS, SolveControl.NONE);
        int[] adjusted = flow.receiver.clone();
        route();
        assertArrayEquals(flow.receiver, adjusted, "the local reroute must find every changed link");
        assertEquals(discharge, flow.area[node(WIDTH - 1, MIDDLE)], 1e-3 * discharge);
        for (int i = 0; i < before.length; i++) {
            if (state.active(i)) assertTrue(flow.receiver[i] >= 0 && state.z[flow.receiver[i]] < state.z[i], "hollow at " + i);
        }
        int over = 0;
        for (int i = node(20, MIDDLE); state.active(i); i = flow.receiver[i]) {
            if (state.z[i] == before[i]) continue;
            over++;
            for (int offset : lattice.offset) {
                assertTrue(state.z[i + offset] >= state.z[i] - network.freeboard || i + offset == flow.receiver[i], "water over dry ground at " + i);
            }
        }
        assertTrue(over >= fan.radius() / SPACING, "the stream runs over " + over + " raised nodes");
    }

    @Test void anApronCannotCloseTheOnlyWayOffALakeOutlet() {
        network.widthCoefficient = 8.0 / Math.sqrt(flow.area[node(MOUTH, MIDDLE)]);
        double wave = ValueNoise.at(PARAMETERS.seed + 61, (700 + MOUTH * SPACING) / 64, (-900 + MIDDLE * SPACING) / 64);
        // Set the proposed bed two steps above the top at 100. Its bank reaches 100.4 at 16 blocks and 97.6 at 24.
        double rise = 0.8 * STEEP * (56 + 34 * wave) + 2 * 0.15 * STEEP * SPACING;
        for (int i = 0; i < lattice.size; i++) state.z[i] -= (float) rise;
        int outlet = node(MOUTH - 2, MIDDLE + 3);
        state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        state.z[outlet] = 100;
        for (int offset : lattice.offset) state.z[outlet + offset] = 101;
        state.z[outlet - WIDTH] = 99.9f;
        assertEquals(outlet - WIDTH, flow.receiver[outlet]);
        var before = state.z.clone();
        var report = lay();
        assertEquals(1, report.refused.get(RiverFans.Refusal.HOLLOW));
        assertArrayEquals(before, state.z);
    }

    @Test void newRunoffCannotBeSentToAnAlreadyClosedLake() {
        network.widthCoefficient = 8.0 / Math.sqrt(flow.area[node(MOUTH, MIDDLE)]);
        for (int i = 0; i < lattice.size; i++) state.z[i] -= 4;
        int donor = node(MOUTH - 2, MIDDLE + 4);
        state.z[donor] = 97;
        state.z[donor - WIDTH] = 96.2f;
        state.z[donor - 2 * WIDTH + 1] = 96.14f;
        flow.receiver[donor - WIDTH] = donor - 2 * WIDTH + 1;
        flow.direction[donor - WIDTH] = 7;
        assertEquals(donor - WIDTH, flow.receiver[donor]);
        // The two beds at 90 and 96 have already settled below their sill at 100. No spill link remains.
        int lake = state.addLake(96.37f, -1);
        for (int i = 1; i <= 2; i++) {
            int wet = donor + i * WIDTH;
            state.flags[wet] |= NodeFlags.LAKE;
            state.lakeId.set(wet, lake);
            state.z0[wet] = i == 1 ? 90 : 96;
            state.z[wet] = state.lakeLevel[lake];
            flow.receiver[wet] = flow.direction[wet] = -1;
        }
        var before = state.z.clone();
        var report = lay();
        assertEquals(1, report.refused.get(RiverFans.Refusal.CHANGED_RECEIVER));
        assertEquals(0, report.raisedNodes);
        assertArrayEquals(before, state.z);
        assertEquals(-1, state.lakeOutlet[lake]);
    }

    @Test void ditherCanChooseANeighbourThatWasNotTheReceiver() {
        var grid = new Lattice(256, 104, SPACING);
        var quick = ErosionParameters.builder().set("seed", "1").set("dither", "0.9").build();
        int node = 25700, east = node + 1, southEast = east + grid.width;
        float[] bed = new float[grid.size], ones = new float[grid.size];
        byte[] land = new byte[grid.size];
        Arrays.fill(ones, 1);
        Arrays.fill(bed, 101);
        land[node] = land[east] = land[southEast] = 1;
        bed[node] = 100;
        bed[east] = 99;
        bed[southEast] = 99.5f;
        bed[east + 1] = 97;
        var terrain = new ErosionState(grid, bed, land, ones, ones, 0);
        var local = new FlowRouting(grid);
        local.computeReceivers(terrain, quick, null, 0, grid.height);
        assertEquals(southEast, local.receiver[node]);
        terrain.z[east] = 99.75f;
        var raised = new java.util.BitSet();
        raised.set(east);
        local.routeFans(terrain, quick, SolveControl.NONE, raised);
        var all = new FlowRouting(grid);
        all.computeReceivers(terrain, quick, null, 0, grid.height);
        assertEquals(east, local.receiver[node]);
        assertArrayEquals(all.receiver, local.receiver);
        assertArrayEquals(all.direction, local.direction);
    }

    @Test void clippingCannotLeaveLessThanThreeAndAHalfWidths() {
        network.widthCoefficient = 16.0 / Math.sqrt(flow.area[node(MOUTH, MIDDLE)]);
        // Forty blocks fit in front of the stream, above the absolute minimum but below 56.
        state.flags[node(MOUTH + 7, MIDDLE - 1)] |= NodeFlags.LAKE;
        var before = state.z.clone();
        var report = lay();
        assertEquals(1, report.refused.get(RiverFans.Refusal.NO_ROOM));
        assertTrue(report.fans.isEmpty());
        assertArrayEquals(before, state.z);
    }

    @Test void nothingChangesWhereALakeLiesInTheWay() {
        // Its water lies within the smallest radius.
        for (int z = MIDDLE - 12; z <= MIDDLE - 1; z++) for (int x = MOUTH + 2; x < MOUTH + 9; x++) state.flags[node(x, z)] |= NodeFlags.LAKE;
        float[] before = state.z.clone();
        var report = lay();
        assertEquals(1, report.places);
        assertEquals(0, report.fans.size());
        assertEquals(1, report.refused.get(RiverFans.Refusal.NO_ROOM));
        assertEquals(0, report.raisedNodes);
        assertArrayEquals(before, state.z);
        assertEquals(0.0, state.deposited.get(node(MOUTH, MIDDLE)));
    }
}
