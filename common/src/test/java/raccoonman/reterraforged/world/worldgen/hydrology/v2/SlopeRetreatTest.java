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
        state.supply = new SparseColumn(lattice.size, 0f);
        state.alluvium = new float[lattice.size];
        Arrays.fill(state.alluvium, 2);
        topology = new EpochDrainage(state, flow);
        Arrays.fill(topology.basinLabels(), 7);
        Arrays.fill(flow.receiver, -1);
    }

    @Test
    void shoulderOnlyGivesContinuousDrySupportAndNeverCrossesALakeOrDivide() {
        mask.begin(lattice.size);
        mask.land().set(CENTER);
        mask.commit();
        state.epochRead = new ReadParameters();
        state.placedChannelParameters = new ChannelNetwork.Parameters();
        state.placedChannelParameters.c4Hydraulics = true;
        flow.stack[0] = CENTER;
        flow.stackSize = 1;
        flow.area[CENTER] = 400000;
        state.z[CENTER] -= 48;
        state.lakeId.set(SOUTH, 0);
        topology.basinLabels()[CENTER - 1] = 9;
        var original = state.z.clone();
        SlopeRetreat.reserveShoulders(state, topology, SolveControl.NONE);
        assertTrue(mask.transition(EAST));
        assertFalse(mask.land().get(EAST));
        assertFalse(mask.transition(CENTER - 1));
        assertFalse(mask.transition(SOUTH));
        assertFalse(mask.transition(SOUTH + 1));
        assertTrue(mask.transitionScratch().isEmpty());
        assertArrayEquals(original, state.z);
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
        state.lastDrop.set(CENTER, 2);
        state.supply.set(CENTER, 2);
    }

    @Test
    void compactPassageRetainsTheEnteringDonorAfterAnEmptyChunk() {
        diagonal();
        flow.stack[0] = EAST;
        flow.stack[1] = CENTER;
        flow.stackSize = 2;
        flow.chunkCount = 2;
        flow.chunkStart[1] = 1;
        flow.chunkStart[2] = 2;
        var lakes = new LakeEvolution(lattice);
        float[] entering = state.z.clone();
        try (var workers = new RowParallel(4)) {
            int count = StreamPowerIncision.apply(state, flow, parameters,
                new StreamPowerIncision.Report(), workers, lakes);
            assertTrue(count == 1 && lakes.scratchNodes()[0] == CENTER);
            SlopeRetreat.passage(state, flow, parameters, entering, SolveControl.NONE,
                lakes.scratchNodes(), count);
        }
        assertTrue(mask.containsProposed(EAST));
        assertTrue(mask.containsProposed(SOUTH));
        assertFalse(mask.supportsRead(EAST));
    }

    @Test
    void diagonalSupportCommitsOnlyReadAccessAndNoMaterial() {
        diagonal();
        float[] height = state.z.clone(), cover = state.alluvium.clone(), supply = SparseColumns.plain(state.supply);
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
        assertArrayEquals(supply, SparseColumns.plain(state.supply));
    }

    @Test
    void abortedOrUnpoweredPassageDoesNotPublish() {
        diagonal();
        SlopeRetreat.passage(state, flow, parameters, state.z0, SolveControl.NONE);
        mask.endEpoch();
        assertFalse(mask.containsProposed(EAST));
        flow.stackSize = 0;
        diagonal();
        state.lastDrop.set(CENTER, 0);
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
        CriticalSlopes.hold(state, limit);
        SlopeRetreat.transition(state, topology, new float[lattice.size], SolveControl.NONE);
    }

    @Test
    void lithologyControlsTheFadeWithoutChangingTheLedger() {
        mask.admitDrainage(CENTER);
        state.z[CENTER] -= 16;
        float[] height = state.z.clone(), cover = state.alluvium.clone(), supply = SparseColumns.plain(state.supply);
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
        assertArrayEquals(supply, SparseColumns.plain(state.supply));
    }

    @Test
    void wetCoastalAndForeignControlsRemainExcluded() {
        mask.admitDrainage(CENTER);
        state.z[CENTER] -= 64;
        state.lakeId.set(SOUTH, 0);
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

    @Test
    void aSlopeOnlyDropInStoneDoesNotQualifyAsAChannelPassage() {
        var geo = StreamPowerIncision.Geology.create(14L, state.z0);
        var column = new StreamPowerIncision.Profile();
        // Bare threshold grade 0.65, ordinary stone 1.0; slope failure at 0.7.
        var p = ErosionParameters.builder().set("streamPowerThreshold", "130").build();
        for (int x = -4096; x <= 4096; x += 64) {
            state.epochOriginX = x;
            column.load(geo, state, CENTER);
            column.at(3);
            if (column.material != 1) continue;
            for (int fall : new int[]{20, 26}) {
                diagonal();
                state.z[CENTER] = 137;
                state.z[SOUTH + 1] = 137 - fall;
                CriticalSlopes.hold(state, 0.7);
                float[] entering = state.z.clone();
                flow.chunkCount = 1;
                flow.chunkStart[1] = 1;
                var lakes = new LakeEvolution(lattice);
                try (var parallel = new RowParallel(1)) {
                    int count = StreamPowerIncision.apply(state, flow, p, new StreamPowerIncision.Report(),
                        parallel, lakes, null, geo);
                    assertTrue(count == 1 && state.lastDrop.get(CENTER) > 0);
                    SlopeRetreat.passage(state, flow, p, entering, SolveControl.NONE, lakes.scratchNodes(), count, geo);
                }
                assertTrue(mask.containsProposed(EAST) == (fall == 26));
                assertTrue(mask.containsProposed(SOUTH) == (fall == 26));
                mask.endEpoch();
            }
            return;
        }
        throw new AssertionError("no native stone under the cover");
    }
}
