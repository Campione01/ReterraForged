package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ScratchTestAdapter;

import static org.junit.jupiter.api.Assertions.*;

class EpochRollbackLayerTest {
    private static long emptyLogs(int nodes) {
        long directory = AdaptiveLeaves.arrayBytes(Long.BYTES * Math.ceilDiv((long) nodes, 16_384));
        return 3 * (32 + directory) + 64 + directory;
    }

    @Test
    void transactionChargesDirectoriesOnlyForPresentLayers() {
        var grid = new Lattice(9, 9, 1);
        int n = grid.size;
        try (var parallel = new RowParallel(2, null, SolveControl.NONE)) {
            for (var workers : new RowParallel[]{null, parallel}) {
                var state = new ErosionState(grid, new float[n], new byte[n], new float[n], new float[n], 0);
                var tx = new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(grid)),
                    ErosionParameters.builder().build(), SolveControl.NONE, null, workers, new double[3]);
                var key = new Round6Contracts.EpochKey("directories", 15, 1);
                var report = new SedimentTransport.Report();
                tx.begin(key, report, false);
                long ground = 4L * n + Long.BYTES;
                assertEquals(ground, tx.retainedRollbackBytes());
                tx.commit();
                state.lakeBedFill = new float[n];
                state.seaFill = new float[n];
                state.minElevation = new float[n];
                Arrays.fill(state.minElevation, Float.NEGATIVE_INFINITY);
                state.floorRecord = new FloorRecord(n, 15);
                tx.begin(key, report, false);
                assertEquals(ground + 352, tx.retainedRollbackBytes());
                tx.commit();
                state.lakeBedFill = state.seaFill = state.minElevation = null;
                state.floorRecord = null;
                tx.begin(key, report, false);
                assertEquals(ground, tx.retainedRollbackBytes());
                tx.rollback();
                assertEquals(0, tx.retainedRollbackBytes());
            }
        }
    }

    @Test
    void emptyAndClearedLogsKeepTheirDirectoriesAndOnlyLivePagesAreCharged() {
        int n = 16_777_216;
        var sparse = new EpochRollbackPages.SparseLayer(n, 0f);
        var floors = new EpochRollbackPages(n);
        assertEquals(33_056, 3 * sparse.retainedBytes() + floors.retainedBytes());

        // One full page and a single-slot tail. Count the page objects and the
        // aligned arrays at allocated capacity even after all but one entry goes away.
        n = 16_385;
        sparse = new EpochRollbackPages.SparseLayer(n, 0f);
        floors = new EpochRollbackPages(n);
        var layer = new float[n];
        Arrays.fill(layer, 1);
        var record = new FloorRecord(n, 1);
        for (int i = 0; i < n; i++) record.put(i, 1, i, 1);
        sparse.save(layer, SolveControl.NONE);
        floors.save(record, SolveControl.NONE);
        assertEquals(EpochRollbackPages.maximumBytes(n), 3 * sparse.retainedBytes() + floors.retainedBytes());
        Arrays.fill(layer, 1, n, 0);
        for (int i = 1; i < n; i++) record.put(i, 0, 0, 0);
        sparse.save(layer, SolveControl.NONE);
        floors.save(record, SolveControl.NONE);
        assertEquals(emptyLogs(n) + 37L * 16_384 + 464, 3 * sparse.retainedBytes() + floors.retainedBytes());
        sparse.clear();
        floors.clear();
        assertEquals(emptyLogs(n), 3 * sparse.retainedBytes() + floors.retainedBytes());
    }

    @Test
    void interruptDuringFirstColdPageRestoresTheEntireTransaction(@TempDir Path dir) throws IOException {
        var grid = new Lattice(749, 749, 1);
        int n = grid.size; // 32 resident pages, two complete disk pages, gaps and a partial tail.
        var state = new ErosionState(grid, new float[n], new byte[n], new float[n], new float[n], 0);
        var floors = state.floorRecord = new FloorRecord(n, 255);
        for (int i = 0; i < n; i++) {
            if (i % 749 != 0) floors.put(i, Float.intBitsToFloat(0x80000000 + i), n - i, i % 255 + 1);
        }
        var owner = Thread.currentThread();
        var frames = new AtomicInteger();
        var control = ScratchTestAdapter.rollback(dir, offset -> {
            frames.incrementAndGet();
            if (offset == 0) {
                assertEquals(n - 1, floors.floorSource[1], "resident pages already restored");
                assertEquals(-1, floors.floorSource[n - 1], "tail still pending");
                // The next channel.read must not start until interrupt() has returned.
                CompletableFuture.runAsync(owner::interrupt, Thread::startVirtualThread).join();
            }
        });
        var tx = new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(grid)),
            ErosionParameters.builder().build(), control, null);
        tx.begin(new Round6Contracts.EpochKey("cold", 15, 1), new SedimentTransport.Report(), false);
        assertEquals(1, ScratchTestAdapter.openings(control));
        Arrays.fill(state.z, 7f);
        for (int i = 0; i < n; i++) floors.put(i, 2f, -1, 2);
        try {
            tx.rollback();
            assertTrue(owner.isInterrupted(), "return the cancellation to the coordinator");
        } finally {
            Thread.interrupted();
        }
        assertEquals(2, frames.get());
        assertEquals(0, tx.retainedRollbackBytes());
        for (int i = 0; i < n; i++) {
            boolean present = i % 749 != 0;
            assertEquals(0f, state.z[i]);
            assertEquals(present ? n - i : 0, floors.floorSource[i]);
            assertEquals(present ? i % 255 + 1 : 0, floors.step(i));
            assertEquals(present ? 0x80000000 + i : 0, Float.floatToRawIntBits(floors.floorZ[i]));
        }
        try (var files = Files.newDirectoryStream(dir.resolve("cache/reterraforged/hydrology-scratch"), "*.frames")) {
            assertFalse(files.iterator().hasNext());
        }
    }

    @Test
    void rollbackRestoresZeroBlocksAndEveryNonzeroBitPatternAcrossSaves() {
        float[] source = new float[33_027];
        Arrays.fill(source, 0, 16_384, 1.25f);
        source[16_384 + 511] = -0f;
        source[source.length - 1] = Float.intBitsToFloat(0x7fc01234);
        var backup = new EpochRollbackLayer(source.length);
        float[] expected = source.clone();
        backup.save(source);
        long initial = backup.payloadBytes();
        Arrays.fill(source, 7f);
        backup.restore(source);
        for (int i = 0; i < source.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(source[i]));
        }
        Arrays.fill(source, 0f);
        backup.save(source);
        assertTrue(backup.payloadBytes() < initial);
        Arrays.fill(source, -0f);
        backup.restore(source);
        for (float value : source) assertEquals(0, Float.floatToRawIntBits(value));
    }
}
