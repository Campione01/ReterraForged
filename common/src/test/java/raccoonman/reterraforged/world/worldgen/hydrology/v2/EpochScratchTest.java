package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EpochScratchTest {
    private static final int WIDTH = 13;
    private static final int CENTER = WIDTH * WIDTH / 2;
    private static final ErosionParameters PARAMETERS = ErosionParameters.builder().build();

    @Test
    void planationAndLakeUpdatesReturnClearMarksAndOverwriteTheNodeList() {
        var lattice = new Lattice(WIDTH, WIDTH, 1);
        var lakes = new LakeEvolution(lattice);
        var shared = new LateralPlanation(lattice, true, lakes);
        var separate = new LateralPlanation(lattice, true);
        assertEquals(5, ErosionSolver.SHARED_SCRATCH_BYTES_PER_NODE);
        assertEquals(ErosionSolver.SHARED_SCRATCH_BYTES_PER_NODE, shared.sharedScratchBytesPerNode(lakes));
        assertEquals(0, separate.sharedScratchBytesPerNode(lakes));
        Arrays.fill(lakes.scratchNodes(), -1);
        Arrays.fill(lakes.scratchHeights(), Float.NaN);
        for (int threads : new int[] {1, 3}) {
            try (var rows = new RowParallel(threads)) {
                var expected = planeAndDrain(lattice, separate, new LakeEvolution(lattice), rows);
                var actual = planeAndDrain(lattice, shared, lakes, rows);
                assertArrayEquals(expected.z, actual.z);
                assertArrayEquals(expected.flags, actual.flags);
                assertArrayEquals(expected.lakeId, actual.lakeId);
                assertArrayEquals(expected.lakeLevel, actual.lakeLevel);
                assertArrayEquals(expected.lakeOutlet, actual.lakeOutlet);
                assertEquals(CENTER + 1, lakes.scratchNodes()[CENTER]);
                assertArrayEquals(new byte[lattice.size], lakes.scratchMarks());
            }
        }
    }

    private static ErosionState planeAndDrain(Lattice lattice, LateralPlanation planation, LakeEvolution lakes, RowParallel rows) {
        float[] base = new float[lattice.size];
        Arrays.fill(base, 11f);
        base[CENTER] = 9f;
        base[CENTER + 1] = 8.99f;
        var state = state(lattice, base);
        var flow = new FlowRouting(lattice);
        flow.chunkCount = 1;
        flow.chunkStart[1] = flow.stackSize = 1;
        flow.stack[0] = CENTER;
        flow.receiver[CENTER] = CENTER + 1;
        flow.area[CENTER] = 1_000_000f;
        var report = planation.apply(state, flow, PARAMETERS, new LateralPlanation.Report(), rows);
        assertEquals(1, report.sources);
        assertTrue(report.lowered > 0);
        assertArrayEquals(new byte[lattice.size], lakes.scratchMarks());
        state.lakeId[CENTER] = state.addLake(14f, CENTER + 1);
        state.z[CENTER] = 14f;
        state.flags[CENTER] |= NodeFlags.LAKE;
        state.flags[CENTER + 1] |= NodeFlags.LAKE_OUTLET;
        assertEquals(1, lakes.update(state, PARAMETERS));
        return state;
    }

    @Test
    void everyQueuedBorderNodeCanSeedTheHeapInItsOwnSlot() {
        var lattice = new Lattice(WIDTH, WIDTH, 1);
        var lakes = new LakeEvolution(lattice);
        Arrays.fill(lakes.scratchNodes(), -1);
        Arrays.fill(lakes.scratchHeights(), Float.NaN);
        var base = new float[lattice.size];
        for (int i = 0; i < base.length; i++) base[i] = lattice.onBorder(i) ? 8f : 1f;
        var terrain = state(lattice, base);
        boolean[] touched = new boolean[lattice.size], footprint = new boolean[lattice.size];
        try (var rows = new RowParallel(3)) {
            assertEquals(terrain.activeCount, ErosionSolver.unpit(terrain, PARAMETERS, rows, touched, footprint, lakes));
        }
        for (int i = 0; i < lattice.size; i++) {
            int x = i % WIDTH, z = i / WIDTH;
            int depth = Math.min(Math.min(x, WIDTH - 1 - x), Math.min(z, WIDTH - 1 - z));
            assertEquals(Float.floatToRawIntBits(8f) + depth, Float.floatToRawIntBits(terrain.z[i]));
            assertEquals(depth > 0, touched[i]);
        }
        assertArrayEquals(touched, footprint);
        // The unique deepest cell is popped last. Both heap columns must belong to the lake workspace.
        assertEquals(CENTER, lakes.scratchNodes()[0]);
        assertEquals(terrain.z[CENTER], lakes.scratchHeights()[0]);
    }

    private static ErosionState state(Lattice lattice, float[] base) {
        byte[] land = new byte[lattice.size];
        float[] rain = new float[lattice.size];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(rain, 1f);
        return new ErosionState(lattice, base, land, rain, rain, 0);
    }
}
