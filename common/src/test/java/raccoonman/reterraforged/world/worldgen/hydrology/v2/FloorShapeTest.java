package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Floors beside a river that runs east through a wide lattice, along a row or down a staircase of links. */
class FloorShapeTest {
    private static final int WIDTH = 700, HEIGHT = 161, MIDDLE = HEIGHT / 2;
    private static final double SPACING = 12.0;

    private final Lattice lattice = new Lattice(WIDTH, HEIGHT, SPACING);
    private final float[] ground = new float[lattice.size], rock = new float[lattice.size];
    private final FlowRouting flow = new FlowRouting(lattice);
    private final int[] river = new int[WIDTH - 2];

    FloorShapeTest() {
        Arrays.fill(rock, 1f);
        Arrays.fill(flow.receiver, -1);
    }

    /** The river falls by one row each {@code run} columns, 0 for never. */
    private FloorShape.Reach river(double blocks, int run) {
        double root = blocks / 6.0;
        for (int i = 0; i < river.length; i++) {
            river[i] = (MIDDLE - (run == 0 ? 0 : river.length / run / 2) + (run == 0 ? 0 : i / run)) * WIDTH + i + 1;
            flow.area[river[i]] = (float) (root * root * 400_000.0);
            if (i > 0) flow.receiver[river[i - 1]] = river[i];
        }
        var widths = new ChannelNetwork.Parameters();
        widths.c4Hydraulics = true;
        assertEquals(blocks, widths.baseWidth(flow.area[river[0]]), 1e-3);
        return new FloorShape(lattice, ground, rock, flow, new FloorShape.Rule(widths, -5000, 300), ErosionParameters.builder().build()).new Reach();
    }

    private void raise(boolean north, float blocks) {
        for (int i = 0; i < lattice.size; i++) if (north ? i / WIDTH < MIDDLE : i / WIDTH > MIDDLE) ground[i] = blocks;
    }

    @Test void aGradedQuickFloorStopsAtSixteenBlocks() {
        var onePass = ErosionParameters.builder().set("reachHeight", "8").set("gradedDrop", "15").build();
        assertEquals(116.0, LateralPlanation.cutCeiling(100, onePass, true, true));
        assertEquals(108.0, LateralPlanation.cutCeiling(100, onePass, false, true));
        assertEquals(123.0, LateralPlanation.cutCeiling(100, onePass, true, false));
    }

    @Test void neitherKnobsNorRampsExtendTheQuickCut() {
        var grid = new Lattice(WIDTH, HEIGHT, 8);
        var routing = new FlowRouting(grid);
        int source = WIDTH * MIDDLE + 350, knob = source - WIDTH;
        Arrays.fill(routing.receiver, -1);
        routing.receiver[source] = source + 1;
        routing.area[source] = (float) (400_000.0 * 40 * 40 / 36);
        routing.chunkCount = 1;
        routing.stackSize = routing.chunkStart[1] = 1;
        routing.stack[0] = source;
        var widths = new ChannelNetwork.Parameters();
        widths.c4Hydraulics = true;
        var land = new byte[grid.size];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(ground, 101f);
        ground[source] = ground[source + 1] = 100;
        ground[knob] = 120;
        var state = new ErosionState(grid, ground, land, rock, rock, 0);
        state.floorRule = new FloorShape.Rule(widths, -5000, 300);
        var p = ErosionParameters.builder().set("gradedDrop", "15").set("lateralPerStep", "90").build();
        var side = FloorShape.of(state, routing, p).new Reach();
        assertTrue(side.aim(source));
        int ramp = -1;
        for (int dz = 1; dz <= side.farthest(); dz++) {
            int node = source + dz * WIDTH;
            double over = side.beyond(node, 0, dz);
            if (Double.isFinite(over) && side.ramp(node, over) > 1) {
                ramp = node;
                break;
            }
        }
        assertTrue(ramp >= 0);
        state.z[ramp] = 117;
        try (var rows = new RowParallel(1)) {
            var report = LateralPlanation.ofOneStep(grid, bytes -> {}).apply(state, routing, p, new LateralPlanation.Report(), rows);
            assertEquals(1, report.sources);
        }
        for (int offset : grid.offset) assertNotEquals(0, state.flags[knob + offset] & NodeFlags.FLOODPLAIN);
        assertEquals(120, state.z[knob]);
        assertEquals(0, state.flags[knob] & NodeFlags.FLOODPLAIN);
        assertEquals(117, state.z[ramp]);
    }

    @Test void theLowSideIsTheBroadOne() {
        for (boolean north : new boolean[] {true, false}) {
            Arrays.fill(ground, 0f);
            raise(north, 20f);
            for (double blocks : new double[] {10, 30, 60}) {
                var reach = river(blocks, 0);
                for (int node : river) {
                    reach.aim(node);
                    double high = reach.room(north), low = reach.room(!north);
                    assertTrue(low > 2.0 * high, "river " + blocks + " at " + node + ": " + low + " on the low side, " + high + " on the high one");
                    assertTrue(high >= 0.5 * blocks && low <= 8.0 * 1.2 * blocks);
                }
            }
        }
    }

    @Test void onLevelGroundTheSidesDifferAndChangeSlowly() {
        for (double blocks : new double[] {10, 30, 60}) {
            var reach = river(blocks, 0);
            double[] ratio = new double[river.length];
            double[] floor = new double[river.length];
            double step = 0.0;
            for (int i = 0; i < river.length; i++) {
                reach.aim(river[i]);
                double left = reach.room(true), right = reach.room(false);
                ratio[i] = Math.max(left, right) / Math.min(left, right);
                floor[i] = (left + right) / blocks;
                if (i > 0) step = Math.max(step, Math.abs(floor[i] - floor[i - 1]));
            }
            Arrays.sort(ratio);
            Arrays.sort(floor);
            double middle = floor[floor.length / 2];
            assertTrue(ratio[ratio.length / 2] >= 2.0, "river " + blocks + ", middle ratio " + ratio[ratio.length / 2]);
            assertTrue(blocks < 14 ? middle > 3.5 && middle < 8 : middle > 7 && middle < 11, "river " + blocks + ", middle floor " + middle);
            // A node is more than a width of the narrow river.
            assertTrue(step * blocks <= 2.0 * SPACING, "river " + blocks + ", greatest step " + step * blocks);
        }
    }

    @Test void hardRockNarrowsTheFloorAndItOpensAgainBehind() {
        for (int i = 0; i < lattice.size; i++) if (i % WIDTH >= 300 && i % WIDTH < 340) rock[i] = 0.25f;
        var reach = river(30, 0);
        for (int at : new int[] {200, 320, 440}) {
            reach.aim(river[at]);
            double floor = (reach.room(true) + reach.room(false)) / 30;
            assertTrue(at == 320 ? floor >= 1 && floor <= 2.5 : floor > 5, "floor of " + floor + " at " + at);
        }
    }

    @Test void aStaircaseOfLinksDoesNotThrowTheSidesAbout() {
        var reach = river(30, 7);
        double left = 0;
        for (int i = 20; i < river.length - 20; i++) {
            reach.aim(river[i]);
            double now = reach.room(true);
            if (i > 20) assertEquals(left, now, 3.0 * SPACING, "at " + i);
            left = now;
        }
    }

    @Test void everySecondNodePlanesTheFloorOfAll() {
        var reach = river(30, 0);
        boolean[] all = new boolean[lattice.size], sparse = new boolean[lattice.size];
        int sources = 0;
        for (int node : river) {
            boolean source = reach.aim(node);
            if (source) sources++;
            int span = (int) Math.ceil(reach.farthest());
            for (int dz = -span; dz <= span; dz++) {
                for (int dx = -span; dx <= span; dx++) {
                    int x = node % WIDTH + dx, z = node / WIDTH + dz;
                    if (x < 0 || z < 0 || x >= WIDTH || z >= HEIGHT || reach.beyond(z * WIDTH + x, dx, dz) > 0.0) continue;
                    all[z * WIDTH + x] = true;
                    sparse[z * WIDTH + x] |= source;
                }
            }
        }
        assertEquals(river.length / 2.0, sources, 1);
        int floor = 0, missing = 0;
        for (int i = 0; i < all.length; i++) {
            if (all[i]) floor++;
            if (all[i] && !sparse[i]) missing++;
        }
        assertTrue(floor > 10 * river.length && missing < floor / 100, missing + " of " + floor);
        for (int node : river) assertTrue(sparse[node]);
        var narrow = river(15, 0);
        for (int node : river) assertTrue(narrow.aim(node));
    }
}
