package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ValleyWallRetreatTest {
    private static final int WIDTH = 35, CENTER = 17 * WIDTH + 17;
    private final Lattice grid = new Lattice(WIDTH, WIDTH, 8);
    private final ErosionParameters p = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15").build();
    private final FlowRouting flow = new FlowRouting(grid);
    private final LakeEvolution scratch = new LakeEvolution(grid);
    private final EpochWriteMask mask = new EpochWriteMask(grid.size);
    private final ErosionState state;
    private final EpochDrainage topology;

    ValleyWallRetreatTest() {
        float[] base = new float[grid.size], ones = new float[grid.size];
        byte[] land = new byte[grid.size];
        Arrays.fill(base, 180);
        Arrays.fill(ones, 1);
        Arrays.fill(land, (byte) 1);
        state = new ErosionState(grid, base, land, ones, ones, 62);
        state.epochOwned = land;
        state.epochWriteMask = mask;
        state.supply = new SparseColumn(grid.size, 0f);
        state.alluvium = new float[grid.size];
        state.deposited = new SparseColumn(grid.size, 0f);
        CriticalSlopes.hold(state, 1);
        topology = new EpochDrainage(state, flow);
        Arrays.fill(topology.basinLabels(), 10);
        Arrays.fill(flow.receiver, -1);
        flow.stackSize = 1;
        flow.stack[0] = CENTER;
        flow.receiver[CENTER] = CENTER - 1;
        state.z[CENTER] = 100;
        for (int x = 1; x <= 14; x++) flow.receiver[CENTER + x] = CENTER + x - 1;
    }

    private ValleyWallRetreat.Report run() {
        mask.prepare(state, topology, flow, p, SolveControl.NONE);
        mask.land().set(CENTER);
        return ValleyWallRetreat.apply(state, flow, p, state.z0, scratch, SolveControl.NONE);
    }

    @Test
    void closesTheSectionAndSettlesIntoTheDryToeOnce() {
        mask.begin(grid.size);
        state.supply.set(CENTER + 1, 1);
        state.alluvium[CENTER + 1] = 4;
        state.deposited.set(CENTER + 1, 2);
        var result = run();
        assertTrue(result.cells() >= 4);
        assertEquals(result.cells() - 1, result.outside());
        assertEquals(4 * 64, result.cover());
        assertEquals(result.volume(), result.fill());
        assertEquals(result.volume(), result.deposited());
        assertEquals(1f, state.supply.get(CENTER + 1));
        assertEquals(0f, state.alluvium[CENTER + 1]);
        assertEquals(0f, state.deposited.get(CENTER + 1));
        assertEquals(state.z[CENTER] - 100, state.deposited.get(CENTER));
        double cut = 0;
        for (int x = 0; x <= 14; x++) {
            int i = CENTER + x;
            cut += state.z0[i] - state.z[i];
            assertTrue(state.z[i] <= state.z0[i]);
            assertTrue(Math.abs(state.z[i + 1] - state.z[i]) < 8 + 2 * StoredForm.DZ_QUANTUM);
            assertEquals(0f, state.lastDrop.get(i));
        }
        assertEquals(80, cut);
        assertFalse(mask.supportsRead(CENTER + 1));
        assertTrue(mask.containsProposed(CENTER + 1));
        mask.commit();
        assertTrue(mask.supportsRead(CENTER + 1));
        assertFalse(mask.containsCommittedLand(CENTER + 1));
        assertFalse(mask.historyAllowed(CENTER + 1));
        assertFalse(state.epochLandAllowed(CENTER + 1));
    }

    @Test
    void divideEndsTheFront() {
        mask.begin(grid.size);
        topology.basinLabels()[CENTER + 3] = 9;
        run();
        assertTrue(state.z[CENTER + 2] < 180);
        assertEquals(180f, state.z[CENTER + 3]);
        assertEquals(180f, state.z[CENTER + 4]);
    }

    @Test
    void nativePlateauIsPreserved() {
        mask.begin(grid.size);
        state.z0[CENTER + 4 + WIDTH] += 40;
        run();
        assertEquals(180f, state.z[CENTER + 4]);
    }

    @Test
    void shoreAndUnownedNodesStopRetreat() {
        mask.begin(grid.size);
        state.epochOwned[CENTER + 4] = 0;
        state.lakeId.set(CENTER + 3 + WIDTH, 0);
        run();
        assertEquals(144f, state.z[CENTER + 1]);
        assertEquals(180f, state.z[CENTER + 2]);
        assertEquals(180f, state.z[CENTER + 4]);
    }

    @Test
    void weakerRockWidensTheSection() {
        mask.begin(grid.size);
        CriticalSlopes.hold(state, 0.75);
        assertTrue(run().cells() >= 5);
        assertTrue(state.z[CENTER + 4] < 180);
    }

    @Test
    void realChannelsCannotReceiveUnbudgetedFill() {
        mask.begin(grid.size);
        flow.area[CENTER] = 1000000;
        assertEquals(0, run().cells());
        assertEquals(100, state.z[CENTER]);
    }

    @Test
    void rollbackRestoresMaterialAndRevokesSlopeRights() {
        var transaction = new EpochTransaction(state, topology, p, SolveControl.NONE, null);
        transaction.begin(new Round6Contracts.EpochKey("wall", 15, 1), new SedimentTransport.Report(), false);
        transaction.stage(Round6Contracts.Stage.SLOPE_RELAXATION);
        transaction.beginWallExchange();
        transaction.recordWallExchange(run());
        assertTrue(state.deposited.get(CENTER) > 0);
        transaction.rollback();
        assertEquals(180f, state.z[CENTER + 1]);
        assertEquals(0f, state.supply.get(CENTER + 1));
        assertEquals(0f, state.deposited.get(CENTER));
        assertFalse(mask.containsProposed(CENTER + 1));
        assertArrayEquals(new byte[grid.size], scratch.scratchMarks());
    }
}
