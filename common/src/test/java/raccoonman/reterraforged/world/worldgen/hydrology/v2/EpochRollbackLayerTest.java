package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.SplittableRandom;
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
                // The saved z and the two bitmap words of the empty lastDrop and lake id backups.
                long ground = 4L * n + 4L * Long.BYTES;
                assertEquals(ground, tx.retainedRollbackBytes());
                tx.commit();
                state.lakeBedFill = new SparseColumn(n, 0f);
                state.seaFill = new SparseColumn(n, 0f);
                state.minElevation = new SparseColumn(n, Float.NEGATIVE_INFINITY);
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
        var layer = new SparseColumn(n, 0f);
        for (int i = 0; i < n; i++) layer.set(i, 1);
        var record = new FloorRecord(n, 1);
        for (int i = 0; i < n; i++) record.put(i, 1, i, 1);
        sparse.save(layer, SolveControl.NONE);
        floors.save(record, SolveControl.NONE);
        assertEquals(EpochRollbackPages.maximumBytes(n), 3 * sparse.retainedBytes() + floors.retainedBytes());
        for (int i = 1; i < n; i++) layer.set(i, 0);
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
                assertEquals(n - 1, floors.source(1), "resident pages already restored");
                assertEquals(-1, floors.source(n - 1), "tail still pending");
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
            assertEquals(present ? n - i : 0, floors.source(i));
            assertEquals(present ? i % 255 + 1 : 0, floors.step(i));
            assertEquals(present ? 0x80000000 + i : 0, Float.floatToRawIntBits(floors.height(i)));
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
        var backup = new EpochRollbackLayer(source.length, 0);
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

    @Test
    void everyPartKeepsItsSparseAndFullBlocksWhicheverWorkerSavesIt() {
        // Two whole parts and a tail that ends inside a block. The packed blocks have random lengths and so also cross pages.
        int n = (2 << 20) + 777;
        var random = new SplittableRandom(20261222);
        var heights = new float[n];
        var ids = new SparseIds(n, -1);
        int changed = 0;
        for (int from = 0; from < n; from += 256) {
            int kind = random.nextInt(4); // empty, a few values, nearly full, full
            for (int i = from; i < Math.min(n, from + 256); i++) {
                boolean set = kind == 3 || kind == 2 && random.nextInt(50) != 0 || kind == 1 && random.nextInt(50) == 0;
                if (!set) continue;
                heights[i] = i % 7 == 0 ? -0f : Float.intBitsToFloat(random.nextInt());
                ids.set(i, random.nextInt(1 << 20));
                changed++;
            }
        }
        var alone = new EpochRollbackLayer(n, 0);
        var floats = new EpochRollbackLayer(n, 0);
        var ints = new EpochRollbackLayer(n, -1);
        alone.save(heights);
        int parts = EpochRollbackLayer.parts(n);
        assertEquals(3, parts);
        try (var workers = new RowParallel(16)) {
            workers.forTasks(2 * parts, task -> {
                int part = parts - 1 - task / 2;
                if (task % 2 == 0) floats.save(heights, part);
                else ints.save(ids, part);
            });
        }
        assertEquals(alone.payloadBytes(), floats.payloadBytes());
        // Half of the blocks are full or nearly so. The empty and the sparse half cost a mask and one started page per part.
        assertTrue(floats.payloadBytes() < 4L * n * 0.6, () -> floats.payloadBytes() + " bytes");
        var heightsBack = new float[n];
        var idsBack = new SparseIds(n, -1);
        for (int i = 0; i < n; i += 100) idsBack.set(i, 3);
        Arrays.fill(heightsBack, 3f);
        floats.restore(heightsBack);
        ints.restore(idsBack);
        for (int i = 0; i < n; i++) {
            if (Float.floatToRawIntBits(heights[i]) != Float.floatToRawIntBits(heightsBack[i])) fail("height at " + i);
        }
        assertArrayEquals(SparseColumns.plain(ids), SparseColumns.plain(idsBack));
        int[] seen = {0, -1};
        ints.forEachSaved((node, id) -> {
            if (node <= seen[1] || id != ids.get(node)) fail("saved id at " + node);
            seen[0]++;
            seen[1] = node;
        });
        assertEquals(changed, seen[0]);
    }

    @Test
    void theBudgetOfAnEpochCoversItsBankAndThePagesThatItsLayersOpen() {
        // Two parts: the pages that one of them has kept do not serve the other.
        var grid = new Lattice(1_100, 1_000, 8);
        int n = grid.size;
        var random = new SplittableRandom(20261223);
        var land = new byte[n];
        var ones = new float[n];
        Arrays.fill(ones, 1f);
        for (int i = 0; i < n; i++) land[i] = (byte) (grid.onBorder(i) || i / 7_777 % 3 == 0 ? 0 : 1);
        var state = new ErosionState(grid, new float[n], land, ones, ones, 0);
        state.alluvium = new float[n];
        state.supply = new SparseColumn(n, 0f);
        state.deposited = new SparseColumn(n, 0f);
        state.lakeBedFill = new SparseColumn(n, 0f);
        state.minElevation = new SparseColumn(n, Float.NEGATIVE_INFINITY);
        state.floorRecord = new FloorRecord(n, 15);
        var layers = new SparseColumn[] {state.lastDrop, state.supply, state.deposited, state.lakeBedFill, state.minElevation};
        var topology = new EpochDrainage(state, new FlowRouting(grid));
        var bank = new AdaptiveMemoryProjection.RollbackBank(state);
        var touched = new boolean[n];
        var tx = new EpochTransaction(state, topology, ErosionParameters.builder().build(), SolveControl.NONE, touched);
        for (int epoch = 1; epoch <= 6; epoch++) {
            boolean datum = epoch % 3 == 1;
            var budget = bank.budget(tx, topology, null, state.heldBytes(), 0, 1, 1, datum, false, false);
            long most = EpochTransaction.maximumBank(n, bank.land, state.lakeCount, state.ownBeds(), HeapRegions.NONE);
            assertTrue(budget.rollback() <= most, () -> budget + " " + most);
            tx.begin(new Round6Contracts.EpochKey("bank", 15, epoch), new SedimentTransport.Report(), datum);
            // The marks and the shape reference belong to the frame of the solver.
            long saved = new HeldArrays(topology, touched).from(state, tx).bytes() - new HeldArrays(topology, touched).from(state).bytes() - 5L * n;
            assertTrue(saved > 4L * n && saved <= budget.rollback(), () -> saved + " " + budget);
            tx.commit();
            for (var layer : layers) {
                if (random.nextInt(4) == 0) layer.clear();
                // Nearly every node of one stretch, one in a hundred of the next.
                for (int i = random.nextInt(n); i < n; i += random.nextInt(i / 50_000 % 2 == 0 ? 3 : 200) + 1) {
                    if (state.active(i)) layer.set(i, 1 + i % 9);
                }
            }
            for (int i = random.nextInt(n); i < n; i += 5) if (state.active(i)) state.floorRecord.put(i, 1, i, 1);
            assertTrue(state.heldBytes() <= budget.live() + budget.growth(), () -> state.heldBytes() + " " + budget);
        }
    }

    @Test
    void theBaseLevelIsRestoredFromTheOriginalTerrainAsFromItsCopy() {
        var grid = new Lattice(40, 40, 8);
        int n = grid.size;
        double sea = 63, from = 0.35, to = 0.35 + 0.65 / 20;
        for (int threads : new int[]{0, 1, 16}) {
            long[] retained = new long[2];
            for (int arm = 0; arm < 2; arm++) {
                var random = new SplittableRandom(7);
                var land = new byte[n];
                var driver = new float[n];
                var terrain = new float[n];
                for (int i = 0; i < n; i++) {
                    land[i] = (byte) (random.nextInt(10) == 0 ? 0 : 1);
                    driver[i] = 1;
                    terrain[i] = 63 + (float) random.nextDouble(-20, 180);
                }
                var state = new ErosionState(grid, terrain, land, driver, driver, sea);
                // As ErosionSolver.run prepares them: the terrain of active nodes, the outlet height of all others.
                var rtf = new float[n];
                var touched = new boolean[n];
                for (int i = 0; i < n; i++) {
                    if (state.active(i)) {
                        rtf[i] = state.z0[i];
                        state.z0[i] = state.z[i] = ErosionSolver.baseAt(rtf[i], sea, from);
                        touched[i] = random.nextInt(3) == 0;
                        if (random.nextInt(5) == 0) state.lakeId.set(i, 0);
                        state.lastDrop.set(i, random.nextInt(4) == 0 ? -0f : 0f);
                    } else {
                        rtf[i] = state.z[i] + 9;
                    }
                }
                state.addLake(70, 1);
                state.adaptiveDatumScale = from;
                float[] base = state.z0.clone(), z = state.z.clone(), drop = SparseColumns.plain(state.lastDrop);
                int[] lakes = SparseColumns.plain(state.lakeId);
                boolean[] zone = touched.clone();
                try (var workers = threads == 0 ? null : new RowParallel(threads)) {
                    var tx = new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(grid)),
                        ErosionParameters.builder().build(), SolveControl.NONE, touched, workers, new double[3], arm == 0 ? null : rtf);
                    tx.begin(new Round6Contracts.EpochKey("datum", 30, 3), new SedimentTransport.Report(), true);
                    retained[arm] = tx.retainedRollbackBytes();
                    for (int i = 0; i < n; i++) {
                        state.lakeId.set(i, i % 3 - 1);
                        state.lastDrop.set(i, i);
                        if (!state.active(i)) continue;
                        state.z0[i] = ErosionSolver.baseAt(rtf[i], sea, to);
                        state.z[i] = -i;
                        touched[i] = true;
                    }
                    state.adaptiveDatumScale = to;
                    tx.rollback();
                }
                for (int i = 0; i < n; i++) {
                    assertEquals(Float.floatToRawIntBits(base[i]), Float.floatToRawIntBits(state.z0[i]));
                    assertEquals(Float.floatToRawIntBits(z[i]), Float.floatToRawIntBits(state.z[i]));
                    assertEquals(Float.floatToRawIntBits(drop[i]), Float.floatToRawIntBits(state.lastDrop.get(i)));
                }
                assertArrayEquals(lakes, SparseColumns.plain(state.lakeId));
                assertArrayEquals(zone, touched);
                assertEquals(from, state.adaptiveDatumScale);
            }
            assertEquals(4L * n, retained[0] - retained[1], "only the copy of the base level goes away");
        }
    }

    @Test
    void coverOfDrainedLakesLeavesTheStockOnceForAnyWorkerCount() {
        var grid = new Lattice(70, 70, 4);
        int n = grid.size, source = 2 * grid.width + 2;
        for (int threads : new int[]{0, 1, 16}) {
            var land = new byte[n];
            var driver = new float[n];
            Arrays.fill(land, (byte) 1);
            Arrays.fill(driver, 1f);
            var state = new ErosionState(grid, new float[n], land, driver, driver, 0);
            state.supply = new SparseColumn(n, 0f);
            state.alluvium = new float[n];
            state.supply.set(source, 4096);
            state.addLake(1, 1);
            for (int i = 0; i < n; i++) {
                if (!state.active(i) || i % 5 == 0) continue;
                state.lakeId.set(i, 0);
                state.alluvium[i] = (i % 97) / 64f; // Exact in every order of the sum.
            }
            try (var workers = threads == 0 ? null : new RowParallel(threads)) {
                var tx = new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(grid)),
                    ErosionParameters.builder().build(), SolveControl.NONE, null, workers, new double[3]);
                tx.begin(new Round6Contracts.EpochKey("drained", 15, 1), new SedimentTransport.Report(), false);
                float drained = 0;
                for (int i = 0; i < n; i++) {
                    if (state.lakeId.get(i) < 0 || i % 3 != 0) continue;
                    state.lakeId.set(i, -1);
                    drained += state.alluvium[i];
                }
                assertTrue(drained > 0);
                state.supply.add(source, -drained);
                tx.stage(Round6Contracts.Stage.SLOPE_RELAXATION);
                tx.beginOptionalShape(new LakeEvolution(grid));
                state.endOptionalShape();
                tx.commit();
                assertEquals(0.0, tx.balanceResidual());
            }
        }
    }
}
