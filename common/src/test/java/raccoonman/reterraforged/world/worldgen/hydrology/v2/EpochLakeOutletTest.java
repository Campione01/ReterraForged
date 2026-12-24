package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EpochLakeOutletTest {
    private static final int WIDTH = 13;
    private static final int CENTER = 6 * WIDTH + 6;
    private static final int NORTH = CENTER - 2 * WIDTH;
    private static final int EAST = CENTER + 2;
    private static final int WEST = CENTER - 2;
    private static final int LOW_CORNER = NORTH - 2;

    @Test
    void firstRebuildBreaksEqualSpillsInRowMajorOrderWithoutHistory() {
        for (int workerCount : new int[] {1, 3}) {
            var state = ringLake(5f, EAST);
            register(state, CENTER);
            var topology = new EpochDrainage(state, new FlowRouting(state.lattice));
            try (var workers = new RowParallel(workerCount)) {
                rebuild(topology, workers, 5);
                assertEquals(5f, topology.spill(NORTH));
                assertEquals(5f, topology.spill(EAST));
                assertEquals(5f, topology.spill(WEST));
                assertEquals(NORTH, state.lakeOutlet[0]);
                assertConnected(state, topology, NORTH);
            }
        }
    }

    @Test
    void newTopologyKeepsThePreviousCrossingOfReusedRouting() {
        var state = ringLake(5f, WEST);
        var flow = new FlowRouting(state.lattice);
        try (var workers = new RowParallel(1)) {
            rebuild(new EpochDrainage(state, flow), workers, 5);
            register(state, CENTER);
            var topology = new EpochDrainage(state, flow);
            rebuild(topology, workers, 6);
            assertEquals(WEST, state.lakeOutlet[0]);
            assertConnected(state, topology, WEST);
        }
    }

    @Test
    void previousCrossingWinsEqualCertifiedSpills() {
        verifyEnclosedOutlet(5f, EAST, EAST, 1);
    }

    @Test
    void previousCrossingWinsInEveryDirection() {
        // A west crossing is not the first lattice direction, so the history must hold the real D8 step.
        verifyEnclosedOutlet(5f, WEST, WEST, 1);
        verifyEnclosedOutlet(5f, WEST, WEST, 3);
    }

    @Test
    void lowerCertifiedSpillWinsBeforeHistoryAndEqualSpillsUseRowMajorOrder() {
        verifyEnclosedOutlet(12f, EAST, NORTH, 1);
        verifyEnclosedOutlet(12f, EAST, NORTH, 3);
    }

    private static void verifyEnclosedOutlet(float previousSpill, int previous, int expected, int workerCount) {
        var state = ringLake(previousSpill, previous);
        var topology = new EpochDrainage(state, new FlowRouting(state.lattice));
        try (var workers = new RowParallel(workerCount)) {
            byte[] healthyFlags = state.flags.clone();
            rebuild(topology, workers, 5);
            assertEquals(previous, state.lakeOutlet[0]);
            assertArrayEquals(healthyFlags, state.flags);
            assertEquals(previous, topology.receiver(CENTER + (previous - CENTER) / 2));
            assertEquals(previousSpill, topology.spill(previous));
            assertEquals(5f, topology.spill(NORTH));
            assertEquals(5f, topology.spill(previous == EAST ? WEST : EAST));
            assertTrue(state.z[LOW_CORNER] < state.z[NORTH]);
            assertEquals(Math.min(9f, previousSpill), topology.spill(LOW_CORNER));
            assertConnected(state, topology, previous);

            register(state, CENTER);
            byte[] expectedFlags = state.flags.clone();
            expectedFlags[CENTER] &= ~NodeFlags.LAKE_OUTLET;
            expectedFlags[expected] |= NodeFlags.LAKE_OUTLET;
            int[] members = SparseColumns.plain(state.lakeId);
            state.lakesChanged = false;
            rebuild(topology, workers, 6);
            assertEquals(expected, state.lakeOutlet[0]);
            assertArrayEquals(expectedFlags, state.flags);
            assertArrayEquals(members, SparseColumns.plain(state.lakeId));
            assertTrue(state.lakesChanged);
            assertEquals(5f, topology.spill(CENTER + 1));
            assertConnected(state, topology, expected);
        }
    }

    @Test
    void anOutletOnAnIslandOfSeveralNodesMovesToTheLowestCertifiedSpill() {
        var state = ringLake(12f, EAST);
        // The node south of the centre rises out of the lake, which reaches round it.
        int south = CENTER + WIDTH;
        state.lakeId.set(south, -1);
        state.flags[south] &= ~NodeFlags.LAKE;
        for (int member = south + WIDTH - 1; member <= south + WIDTH + 1; member++) {
            state.lakeId.set(member, 0);
            state.flags[member] |= NodeFlags.LAKE;
            state.z[member] = 2f;
        }
        var topology = new EpochDrainage(state, new FlowRouting(state.lattice));
        try (var workers = new RowParallel(3)) {
            rebuild(topology, workers, 5);
            assertEquals(EAST, state.lakeOutlet[0]);
            register(state, CENTER);
            rebuild(topology, workers, 6);
            assertEquals(NORTH, state.lakeOutlet[0]);
            assertTrue((state.flags[NORTH] & NodeFlags.LAKE_OUTLET) != 0 && (state.flags[CENTER] & NodeFlags.LAKE_OUTLET) == 0);
            assertTrue(state.lakesChanged);
            assertEquals(5f, topology.spill(south));
            assertConnected(state, topology, NORTH);
        }
    }

    @Test
    void aLakeRoundItsOwnOutletOnTheIslandOfAnotherLakeDoesNotStopTheRepairOfTheOuterOne() {
        for (int workerCount : new int[] {1, 3}) {
            var state = ringLake(9f, EAST);
            register(state, CENTER);
            // A second lake four nodes from the centre leaves to the dry ring inside of it, where the first one lies.
            int outer = state.addLake(3f, NORTH - 1);
            state.flags[NORTH - 1] |= NodeFlags.LAKE_OUTLET;
            for (int dz = -4; dz <= 4; dz++) for (int dx = -4; dx <= 4; dx++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != 4) continue;
                int member = CENTER + dz * WIDTH + dx;
                state.lakeId.set(member, outer);
                state.flags[member] |= NodeFlags.LAKE;
                state.z[member] = 2f;
            }
            // The lowest shore on its outer side: north and west of the centre, and north comes first.
            int shore = CENTER - 5 * WIDTH;
            assertEquals(state.z[CENTER - 5], state.z[shore]);
            var topology = new EpochDrainage(state, new FlowRouting(state.lattice));
            try (var workers = new RowParallel(workerCount)) {
                rebuild(topology, workers, 5);
                assertEquals(shore, state.lakeOutlet[outer]);
                assertTrue(state.lakeOutlet[0] != CENTER && (state.flags[CENTER] & NodeFlags.LAKE_OUTLET) == 0);
                assertConnected(state, topology, state.lakeOutlet[0], shore);
            }
        }
    }

    @Test
    void remoteRegistrationOutsideTheLakeStillRejectsTheEpoch() {
        var state = ringLake(5f, EAST);
        var topology = new EpochDrainage(state, new FlowRouting(state.lattice));
        try (var workers = new RowParallel(1)) {
            rebuild(topology, workers, 5);
            int remote = WIDTH + 1;
            register(state, remote);
            byte[] flags = state.flags.clone();
            var failure = assertThrows(IllegalStateException.class, () -> rebuild(topology, workers, 6));
            assertTrue(failure.getMessage().contains("no legal outlet"));
            assertTrue(failure.getMessage().endsWith("registered outlet " + remote));
            assertEquals(remote, state.lakeOutlet[0]);
            assertArrayEquals(flags, state.flags);
        }
    }

    private static ErosionState ringLake(float previousSpill, int outlet) {
        var lattice = new Lattice(WIDTH, WIDTH, 1);
        float[] ground = new float[lattice.size];
        float[] rain = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(rain, 1f);
        for (int i = 0; i < lattice.size; i++) {
            if (!lattice.onBorder(i)) {
                land[i] = 1;
                ground[i] = 25f;
            }
        }
        // Three shore nodes have clear paths to the border. The lower corner lies behind a higher pass.
        for (int step = 2; step < 6; step++) {
            ground[CENTER - step * WIDTH] = ground[CENTER - step] = ground[CENTER + step] = 7 - step;
            ground[CENTER - step * (WIDTH + 1)] = 12 - step;
        }
        ground[outlet] = previousSpill;
        ground[LOW_CORNER] = 0.25f;
        ground[CENTER] = 0.5f;
        for (int offset : lattice.offset) ground[CENTER + offset] = 1f;
        var state = new ErosionState(lattice, ground, land, rain, rain, 0);
        int lake = state.addLake(2f, outlet);
        for (int offset : lattice.offset) {
            int member = CENTER + offset;
            state.lakeId.set(member, lake);
            state.flags[member] |= NodeFlags.LAKE;
            state.z[member] = 2f;
        }
        state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        state.flags[CENTER] |= NodeFlags.CHANNEL;
        return state;
    }

    private static void register(ErosionState state, int outlet) {
        state.flags[state.lakeOutlet[0]] &= ~NodeFlags.LAKE_OUTLET;
        state.lakeOutlet[0] = outlet;
        state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
    }

    private static void rebuild(EpochDrainage topology, RowParallel workers, int epoch) {
        topology.rebuild(new Round6Contracts.EpochKey("enclosed-outlet", 30, epoch),
            workers, SolveControl.NONE, new StageTimer(), 1.0);
    }

    private static void assertConnected(ErosionState state, EpochDrainage topology, int... outlets) {
        for (int start = 0; start < state.lattice.size; start++) {
            int node = start;
            int hops = 0;
            while (state.active(node)) {
                assertTrue(++hops <= state.activeCount, "receiver cycle from " + start);
                int next = topology.receiver(node);
                assertTrue(next >= 0 && next < state.lattice.size);
                assertEquals(1, Math.max(Math.abs(node % WIDTH - next % WIDTH),
                    Math.abs(node / WIDTH - next / WIDTH)));
                if (state.lakeId.get(node) >= 0 && state.lakeId.get(next) < 0) {
                    assertEquals(outlets[state.lakeId.get(node)], next, "lake member " + node + " leaves through " + next);
                }
                node = next;
            }
            assertEquals(Round6Contracts.Terminal.AUTHORIZED_PARTITION, topology.terminal(node));
        }
    }
}
