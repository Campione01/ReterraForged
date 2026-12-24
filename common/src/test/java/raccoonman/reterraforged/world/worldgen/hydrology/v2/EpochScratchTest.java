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
        Arrays.fill(lakes.scratchNodes(), -1);
        Arrays.fill(lakes.scratchHeights(), Float.NaN);
        // The id of the first knob pass. A stamp left by another step would hide a knob.
        Arrays.fill(lakes.columns.ids(), 1);
        for (int threads : new int[] {1, 3}) {
            try (var rows = new RowParallel(threads)) {
                var expected = planeAndDrain(lattice, separate, new LakeEvolution(lattice), rows);
                var actual = planeAndDrain(lattice, shared, lakes, rows);
                assertArrayEquals(expected.z, actual.z);
                assertArrayEquals(expected.flags, actual.flags);
                assertArrayEquals(SparseColumns.plain(expected.lakeId), SparseColumns.plain(actual.lakeId));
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
        state.lakeId.set(CENTER, state.addLake(14f, CENTER + 1));
        state.z[CENTER] = 14f;
        state.flags[CENTER] |= NodeFlags.LAKE;
        state.flags[CENTER + 1] |= NodeFlags.LAKE_OUTLET;
        assertEquals(1, lakes.update(state, PARAMETERS));
        return state;
    }

    @Test
    void whatTheKernelsKeepBetweenTheStepsIsCounted() {
        var lattice = new Lattice(WIDTH, WIDTH, 1);
        var columns = new EpochColumns(lattice.size, false);
        var work = new EpochWork();
        work.lakes = new LakeEvolution(lattice, columns);
        work.planation = new LateralPlanation(lattice, true, work.lakes);
        work.diffusion = new CorrectionDiffusion(lattice);
        work.valley = new EpochSlopeRelaxation(lattice, true, null);
        work.sediment = new SedimentTransport(lattice, columns);
        work.capture = new RiverCapture(lattice);
        try (var rows = new RowParallel(3)) {
            var state = planeAndDrain(lattice, work.planation, work.lakes, rows);
            work.diffusion.prepare(state, PARAMETERS);
            // The second pass meets a sea that has its shoals already, and allocates its marks for them.
            var river = riverToTheSea(lattice);
            for (int pass = 0; pass < 2; pass++) carry(river, work.sediment, rows);
        }
        var held = new HeldArrays(columns, columns.heights(), columns.shape(), columns.nodes(), columns.ids(), columns.marks()).from(work);
        assertEquals(held.bytes(), work.heldBytes(HeapRegions.NONE), held::toString);
    }

    @Test
    void transportIgnoresWhatOtherStepsLeftInItsColumns() {
        var lattice = new Lattice(WIDTH, WIDTH, 1);
        for (int threads : new int[] {1, 3}) {
            try (var rows = new RowParallel(threads)) {
                var expected = riverToTheSea(lattice);
                var separate = new SedimentTransport(lattice);
                var actual = riverToTheSea(lattice);
                var columns = new EpochColumns(lattice.size, false);
                var shared = new SedimentTransport(lattice, columns);
                for (int pass = 0; pass < 2; pass++) {
                    Arrays.fill(columns.heights(), Float.NaN);
                    Arrays.fill(columns.shape(), Float.NaN);
                    var before = carry(expected, separate, rows);
                    var after = carry(actual, shared, rows);
                    if (pass == 0) assertTrue(before.lakeFill > 0 && before.seaShoal > 0 && before.deposited > 0);
                    assertEquals(before.asMap(1), after.asMap(1));
                    assertArrayEquals(expected.z, actual.z);
                    assertArrayEquals(SparseColumns.plain(expected.supply), SparseColumns.plain(actual.supply));
                    assertArrayEquals(expected.alluvium, actual.alluvium);
                    assertArrayEquals(SparseColumns.plain(expected.deposited), SparseColumns.plain(actual.deposited));
                    assertArrayEquals(SparseColumns.plain(expected.lakeBedFill), SparseColumns.plain(actual.lakeBedFill));
                    assertArrayEquals(SparseColumns.plain(expected.seaFill), SparseColumns.plain(actual.seaFill));
                }
                long marks = 3L * Long.BYTES * Math.ceilDiv(lattice.size, Long.SIZE);
                // The list of a shoal, the room of the one lake and the nodes that it holds.
                long lists = 256L * Integer.BYTES + (Integer.BYTES + 4L * Double.BYTES) + (Double.BYTES + (3L + 16) * Integer.BYTES);
                assertEquals(marks + lists, shared.retainedTransportScratchBytes(), "the shared columns have another owner");
                assertEquals(2L * Float.BYTES * lattice.size + marks + lists, separate.retainedTransportScratchBytes());
            }
        }
    }

    // One river along the middle row, through a square lake, into a sea that surrounds the land.
    private static ErosionState riverToTheSea(Lattice lattice) {
        float[] base = new float[lattice.size], ones = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(ones, 1f);
        for (int i = 0; i < lattice.size; i++) {
            land[i] = (byte) (lattice.onBorder(i) ? 0 : 1);
            base[i] = lattice.onBorder(i) ? -8f : 1 + 0.5f * (i % WIDTH);
        }
        for (int i : lakeNodes()) base[i] = 0.5f;
        var state = new ErosionState(lattice, base, land, ones, ones, 0);
        int outlet = CENTER - 2, lake = state.addLake(4f, outlet);
        for (int i : lakeNodes()) {
            state.lakeId.set(i, lake);
            state.flags[i] |= NodeFlags.LAKE;
            state.z[i] = 4f + 0.001f * (i % WIDTH);
        }
        state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        state.supply = new SparseColumn(lattice.size, 0f);
        state.alluvium = new float[lattice.size];
        state.deposited = new SparseColumn(lattice.size, 0f);
        state.lakeBedFill = new SparseColumn(lattice.size, 0f);
        state.seaFill = new SparseColumn(lattice.size, 0f);
        state.lakesChanged = true;
        return state;
    }

    private static int[] lakeNodes() {
        int[] nodes = new int[9];
        for (int k = 0; k < 9; k++) nodes[k] = CENTER + (k / 3 - 1) * WIDTH + k % 3 - 1;
        return nodes;
    }

    private static SedimentTransport.Report carry(ErosionState state, SedimentTransport transport, RowParallel rows) {
        var flow = new FlowRouting(state.lattice);
        int mouth = CENTER - WIDTH / 2;
        for (int x = 0; x < WIDTH - 1; x++) {
            int i = flow.stack[x] = mouth + x;
            flow.receiver[i] = x == 0 ? -1 : i - 1;
            flow.direction[i] = 4;
            // The headwater cannot carry the load below, the river can.
            flow.area[i] = x > WIDTH - 5 ? 10f : 1_000_000f;
        }
        flow.chunkCount = 1;
        flow.chunkStart[1] = flow.stackSize = WIDTH - 1;
        state.supply.set(mouth + WIDTH - 3, 500f);
        var report = new SedimentTransport.Report();
        transport.apply(state, flow, PARAMETERS, report, rows);
        return report;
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
        terrain.lakeId.set(first, terrain.addLake(1f, first + 1));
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
        assertEquals(0, terrain.lakeId.get(first));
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
            terrain.lakeId.set(i, lake);
            terrain.flags[i] |= NodeFlags.LAKE;
            terrain.z[i] = 1f;
        }
        assertTrue(terrain.preserveSubmergedBed(first, 3f, 0f));
        var heights = terrain.z.clone();
        var flags = terrain.flags.clone();
        var members = SparseColumns.plain(terrain.lakeId);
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
            assertEquals(-1, terrain.lakeId.get(first));
            assertEquals(3f, terrain.z[first]);
            assertEquals(2f, terrain.bed()[first]);
            tx.abort(failure);
            assertEquals(0, failure.getSuppressed().length);
        }
        assertArrayEquals(heights, terrain.z);
        assertArrayEquals(flags, terrain.flags);
        assertArrayEquals(members, SparseColumns.plain(terrain.lakeId));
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
