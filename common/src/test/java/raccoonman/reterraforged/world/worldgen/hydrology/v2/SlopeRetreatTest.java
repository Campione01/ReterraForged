package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SlopeRetreatTest {
    private static final int W = 11, CENTER = 5 * W + 5, EAST = CENTER + 1, SOUTH = CENTER + W;
    private final Lattice lattice = new Lattice(W, W, 16);
    private final FlowRouting flow = new FlowRouting(lattice);
    private final EpochWriteMask mask = new EpochWriteMask(lattice.size);
    private final ErosionParameters parameters = ErosionParameters.builder().build();
    private final ErosionState state;
    private final EpochDrainage topology;

    SlopeRetreatTest() {
        float[] z = new float[lattice.size], ones = new float[lattice.size];
        byte[] owned = new byte[lattice.size];
        Arrays.fill(z, 140);
        Arrays.fill(ones, 1);
        Arrays.fill(owned, (byte) 1);
        state = new ErosionState(lattice, z, owned, ones, ones, 62);
        state.epochWriteMask = mask;
        state.epochOwned = owned;
        state.supply = new float[lattice.size];
        state.alluvium = new float[lattice.size];
        Arrays.fill(state.alluvium, 2);
        topology = new EpochDrainage(state, flow);
        Arrays.fill(topology.basinLabels(), 7);
        Arrays.fill(flow.receiver, -1);
    }

    private void diagonal() {
        mask.begin(lattice.size);
        mask.prepare(state, topology, flow, parameters, SolveControl.NONE);
        mask.land().set(CENTER);
        flow.stack[0] = CENTER;
        flow.stackSize = 1;
        flow.direction[CENTER] = 1;
        flow.receiver[CENTER] = SOUTH + 1;
        flow.area[CENTER] = 40000;
        state.z[SOUTH + 1] = 130;
        state.z[CENTER] = 138;
        state.lastDrop[CENTER] = 2;
        state.supply[CENTER] = 2;
    }

    @Test
    void diagonalSupportCommitsOnlyReadAccessAndNoMaterial() {
        diagonal();
        float[] height = state.z.clone(), cover = state.alluvium.clone(), supply = state.supply.clone();
        SlopeRetreat.passage(state, flow, parameters, state.z0, SolveControl.NONE);
        assertTrue(mask.containsProposed(EAST));
        assertFalse(mask.supportsRead(EAST));
        mask.commit();
        for (int i : new int[]{EAST, SOUTH}) {
            assertTrue(mask.supportsRead(i));
            assertTrue(mask.passage(i));
            assertFalse(mask.transition(i));
            assertFalse(mask.containsCommitted(i));
            assertFalse(mask.historyAllowed(i));
            assertFalse(state.epochLandAllowed(i));
        }
        assertArrayEquals(height, state.z);
        assertArrayEquals(cover, state.alluvium);
        assertArrayEquals(supply, state.supply);
    }

    @Test
    void abortedOrUnpoweredPassageDoesNotPublish() {
        diagonal();
        SlopeRetreat.passage(state, flow, parameters, state.z0, SolveControl.NONE);
        mask.endEpoch();
        assertFalse(mask.containsProposed(EAST));
        flow.stackSize = 0;
        diagonal();
        state.lastDrop[CENTER] = 0;
        SlopeRetreat.passage(state, flow, parameters, state.z0, SolveControl.NONE);
        mask.commit();
        assertFalse(mask.supportsRead(EAST));
    }

    @Test
    void diagonalNeedsBothLegalShouldersInTheSameBasin() {
        diagonal();
        topology.basinLabels()[SOUTH] = 8;
        SlopeRetreat.passage(state, flow, parameters, state.z0, SolveControl.NONE);
        mask.commit();
        assertFalse(mask.supportsRead(EAST));
        assertFalse(mask.supportsRead(SOUTH));
    }

    private void project(float limit) {
        Arrays.fill(state.criticalSlope, limit);
        SlopeRetreat.transition(state, topology, new float[lattice.size], SolveControl.NONE);
    }

    @Test
    void lithologyControlsTheFadeWithoutChangingTheLedger() {
        mask.admitDrainage(CENTER);
        state.z[CENTER] -= 16;
        float[] height = state.z.clone(), cover = state.alluvium.clone(), supply = state.supply.clone();
        project(1.4f);
        assertFalse(mask.supportsRead(EAST));
        project(0.6f);
        assertTrue(mask.transition(EAST));
        assertTrue(mask.supportsRead(EAST));
        assertFalse(mask.containsCommitted(EAST));
        assertFalse(state.epochLandAllowed(EAST));
        assertFalse(mask.historyAllowed(EAST));
        assertArrayEquals(height, state.z);
        assertArrayEquals(cover, state.alluvium);
        assertArrayEquals(supply, state.supply);
    }

    @Test
    void wetCoastalAndForeignControlsRemainExcluded() {
        mask.admitDrainage(CENTER);
        state.z[CENTER] -= 64;
        state.lakeId[SOUTH] = 0;
        state.flags[SOUTH] |= NodeFlags.LAKE;
        state.epochOwned[CENTER - 1] = 0;
        state.flags[CENTER - W - 1] = NodeFlags.BASE;
        topology.basinLabels()[EAST] = 9;
        project(0.6f);
        assertFalse(mask.supportsRead(SOUTH));
        assertFalse(mask.supportsRead(CENTER - 1));
        assertFalse(mask.supportsRead(CENTER - W - 1));
        assertFalse(mask.supportsRead(EAST));
        assertTrue(mask.transition(CENTER - W));
    }
}
