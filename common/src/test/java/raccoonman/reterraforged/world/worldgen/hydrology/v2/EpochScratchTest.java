package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test
    void wetSelectionChecksInsideSparseBandsWithoutWaitingOnWorkers() {
        var grid = new Lattice(513, 513, 1);
        var terrain = state(grid, new float[grid.size]);
        int first = grid.width + 1;
        terrain.lakeId[first] = terrain.addLake(1f, first + 1);
        terrain.flags[first] |= NodeFlags.LAKE;
        terrain.z0[first] = 2f;
        terrain.z[first] = 1f;
        var owner = Thread.currentThread();
        var probes = new AtomicInteger();
        var cancelled = new CancellationException("wet selection");
        var control = new LiveSolveControl() {
            @Override public int checkpoint(boolean await) {
                if (Thread.currentThread() == owner) return 2;
                assertFalse(await);
                // A probe at each band's entry alone cannot reach this cancellation.
                if (probes.incrementAndGet() > LakeEvolution.bands(grid.size)) throw cancelled;
                return 0;
            }
            @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
            @Override public boolean cancelled() { throw new AssertionError("use checkpoint"); }
            @Override public void progress(String stage, double fraction) {}
        };
        terrain.epochWriteMask = new EpochWriteMask(grid.size);
        terrain.epochWriteMask.begin(grid.size, control);
        // Keep executor admission probes out of the count.
        try (var rows = new RowParallel(2)) {
            var lakes = new LakeEvolution(grid);
            assertSame(cancelled, assertThrows(CancellationException.class,
                () -> lakes.relevel(terrain, null, null, rows)));
        }
        assertEquals(0, terrain.lakeId[first]);
        assertEquals(1f, terrain.z[first]);
    }

    @Test
    void cancellationAcrossDroppedBandsRestoresTheEpochAndSubmergedBed() {
        var grid = new Lattice(99, 99, 1);
        var base = new float[grid.size];
        Arrays.fill(base, 2f);
        var terrain = state(grid, base);
        int first = grid.width + 1;
        int lake = terrain.addLake(1f, 1);
        for (int i = 0; i < grid.size; i++) {
            if (!terrain.active(i)) continue;
            terrain.lakeId[i] = lake;
            terrain.flags[i] |= NodeFlags.LAKE;
            terrain.z[i] = 1f;
        }
        assertTrue(terrain.preserveSubmergedBed(first, 3f, 0f));
        var heights = terrain.z.clone();
        var flags = terrain.flags.clone();
        var members = terrain.lakeId.clone();
        var touched = new boolean[grid.size];
        var owner = Thread.currentThread();
        var control = new SolveControl() {
            @Override public boolean cancelled() {
                assertSame(owner, Thread.currentThread());
                return touched[first];
            }
            @Override public void progress(String stage, double fraction) {}
        };
        terrain.epochWriteMask = new EpochWriteMask(grid.size);
        var flow = new FlowRouting(grid);
        var tx = new EpochTransaction(terrain, new EpochDrainage(terrain, flow), PARAMETERS, control, touched);
        tx.begin(new Round6Contracts.EpochKey("wet", 15, 1), new SedimentTransport.Report(), false);
        try (var rows = new RowParallel(2, null, control)) {
            var lakes = new LakeEvolution(grid);
            var failure = assertThrows(CancellationException.class, () -> lakes.relevel(terrain, touched, flow, rows));
            int dropped = 0;
            for (boolean changed : touched) if (changed) dropped++;
            assertTrue(dropped > 0 && dropped <= 4096);
            assertEquals(-1, terrain.lakeId[first]);
            assertEquals(3f, terrain.z[first]);
            assertEquals(2f, terrain.bed()[first]);
            tx.abort(failure);
            assertEquals(0, failure.getSuppressed().length);
        }
        assertArrayEquals(heights, terrain.z);
        assertArrayEquals(flags, terrain.flags);
        assertArrayEquals(members, terrain.lakeId);
        assertArrayEquals(new boolean[grid.size], touched);
        assertEquals(3f, terrain.bed()[first]);
        assertSame(SolveControl.NONE, terrain.epochWriteMask.epochControl());
    }

    private static ErosionState state(Lattice lattice, float[] base) {
        byte[] land = new byte[lattice.size];
        float[] rain = new float[lattice.size];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(rain, 1f);
        return new ErosionState(lattice, base, land, rain, rain, 0);
    }
}
