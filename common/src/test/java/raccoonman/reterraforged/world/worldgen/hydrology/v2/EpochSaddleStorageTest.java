package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage.SaddleBuilder;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage.SaddleRun;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Saddle;

import static org.junit.jupiter.api.Assertions.*;

class EpochSaddleStorageTest {
    private static final int PAGE = EpochDrainage.SADDLE_PAGE;
    private static final int NODES = 64 * PAGE;
    private static final long BUILDER = 256 + 128 * (64 + 128) + array(64 * 8) + array(128 * 8) + array(16 * 8);
    private static final EpochKey START = new EpochKey("saddle", 15, 0);
    private static final EpochKey NEXT = new EpochKey("saddle", 15, 1);

    private static long array(long bytes) { return 32 + ((bytes + 15) & ~15L); }
    private static long table(int n) { return array(8L * n) + 3 * array(4L * n); }

    @Test
    void duplicateAtHalfCapacityNeedsBothTablesBeforeRehash() {
        var lease = new Lease(1);
        try (var work = SaddleBuilder.open(NODES, lease)) {
            long fixed = lease.live;
            assertEquals(BUILDER, fixed);
            var band = work.band(17);
            for (int k = 1; k <= 128; k++) band.offer(0, k, 7, k, 4f);
            assertEquals(fixed + table(256), lease.live);
            long overlap = fixed + table(256) + table(512);
            lease.limit = overlap - 1;
            assertSame(lease.refusal, assertThrows(IllegalStateException.class, () -> band.offer(0, 1, 1, 9, 4f)));
            assertEquals(fixed + table(256), lease.live);
            lease.limit = overlap;
            band.offer(0, 1, 1, 9, 4f);
            assertEquals(overlap, lease.peak);
            assertEquals(fixed + table(512), lease.live);
            lease.limit = Long.MAX_VALUE;
            try (var rows = work.finish(SolveControl.NONE)) {
                assertEquals(128, rows.size());
                assertEquals(1, rows.get(0).firstNode());
                assertEquals(160 + array(8) + array(256 * 8) + array(128 * 20), rows.bytes());
                assertEquals(fixed + table(512) + array(128 * 4) + rows.bytes(), lease.live);
            }
        }
        lease.empty();
    }

    @Test
    void signedLongOrderAndBothNodeTieBreaksMatchTheFormerPutInAllBands() {
        var expected = new OldPasses();
        var lease = new Lease(1);
        try (var work = SaddleBuilder.open(NODES, lease)) {
            for (int b = 0; b < 64; b++) {
                expected.offer(work, b, 0, 9, 128 - b, b, 3f);
                expected.offer(work, b, 9, 0, 120 - b, 128 - b, 3f);
                expected.offer(work, b, 21, 31, 8, 200 - b, 15f);
                expected.offer(work, b, Integer.MAX_VALUE, b, b + 17, b, Math.nextUp(1f));
                expected.offer(work, b, 7, 11, 2, 6, b == 0 ? -0f : +0f);
                expected.offer(work, b, 3, 5, 1, 2, 7f);
                expected.offer(work, b, 3, 5, 8, 9, 6f);
                expected.offer(work, b, 3, 5, 0, 0, 9f);
            }
            expected.offer(work, 63, Integer.MAX_VALUE - 1, Integer.MAX_VALUE, 10, 4, -Float.MAX_VALUE);
            try (var rows = work.finish(SolveControl.NONE)) {
                expected.check(rows.size(), rows::get);
                assertThrows(IndexOutOfBoundsException.class, () -> rows.get(rows.size()));
                assertThrows(IndexOutOfBoundsException.class, () -> rows.get(-1));
                assertEquals(0, lease.opens);
            }
        }
        lease.empty();
    }

    @Test
    void lastTableSlotAndFirstRunKeepIdenticalRawZeroAndBoundaryMinima() {
        for (int count : new int[]{0, PAGE - 1, PAGE, PAGE + 1}) {
            var lease = new Lease(1);
            var expected = new OldPasses();
            try (var work = SaddleBuilder.open(NODES, lease)) {
                for (int k = 1; k <= count; k++) expected.offer(work, 0, k, 0, 7, 6, -0f);
                if (count > PAGE) {
                    expected.offer(work, 0, 0, 1, 6, 7, +0f);
                    expected.offer(work, 0, 0, 2, 3, 19, +0f);
                    expected.offer(work, 0, 0, 3, 6, 2, +0f);
                    expected.offer(work, 1, 0, 4, 9, 9, -3.125f);
                }
                try (var rows = work.finish(SolveControl.NONE)) {
                    expected.check(rows.size(), rows::get);
                    assertEquals(count > PAGE ? 1 : 0, lease.opens);
                    assertEquals(count > PAGE ? 1 : 0, lease.writes);
                    assertEquals(count > PAGE ? 1 : 0, lease.reads);
                }
            }
            lease.empty();
        }
    }

    @Test
    void externalRunsHaveFixedFanInAndOnlyReadAndWriteOverflowPages() {
        int full = 17, total = PAGE * full + 1;
        int nodes = total * 16;
        var lease = new Lease(1);
        lease.limit = EpochDrainage.saddlePeakBytes(nodes, 1);
        var expected = new OldPasses();
        try (var work = SaddleBuilder.open(nodes, lease)) {
            for (int i = total; i > 0; i--) expected.offer(work, 0, i, 0, i, i + 1, Math.nextDown((float) i));
            try (var rows = work.finish(SolveControl.NONE)) {
                expected.check(rows.size(), rows::get);
                // One input, two 16-way merge passes, one result. The first page of each stays resident.
                assertEquals(4, lease.opens);
                assertEquals(3 * (full - 1) + full, lease.writes);
                assertEquals(lease.writes, lease.reads);
                assertEquals(2 * full - 1, lease.highPages);
                assertEquals(PAGE + 1, rows.get(PAGE).secondBasin());
                assertEquals(total, rows.get(total - 1).secondBasin());
                assertEquals(lease.writes + 2, lease.reads);
                assertTrue(lease.highPages * 20L * PAGE <= EpochDrainage.saddleExternalBytes(nodes, 1));
                checkPageScan(rows, lease, expected);
            }
        }
        lease.empty();
        assertEquals(0, EpochDrainage.saddleExternalBytes(PAGE / 4, 1));
        assertEquals(3L * PAGE * 20, EpochDrainage.saddleExternalBytes(PAGE / 4 + 1, 1));
        assertEquals(3L * 20 * PAGE * Math.ceilDiv(4L * Integer.MAX_VALUE, PAGE),
            EpochDrainage.saddleExternalBytes(Integer.MAX_VALUE, 0));
        assertTrue(EpochDrainage.saddlePeakBytes(Integer.MAX_VALUE, Integer.MAX_VALUE) > Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> EpochDrainage.saddlePeakBytes(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> EpochDrainage.saddleExternalBytes(1, -1));
    }

    private static void checkPageScan(EpochDrainage.SaddleRows rows, Lease lease, OldPasses expected) {
        int before = lease.reads;
        var ordered = expected.rows.values().iterator();
        var probe = new SolveControl() {
            int at, checks, external;

            @Override public boolean cancelled() {
                assertEquals(256 * checks++, at);
                boolean start = at % PAGE == 0;
                assertEquals(at >= PAGE && !start, Thread.holdsLock(rows));
                if (at >= PAGE && start) {
                    assertEquals(before + external, lease.reads);
                    external++;
                }
                return false;
            }

            @Override public void progress(String stage, double fraction) {}

            void visit(Saddle row) {
                assertEquals(at >= PAGE, Thread.holdsLock(rows));
                assertEquals(ordered.next(), row);
                at++;
            }
        };
        rows.scan(probe, probe::visit);
        assertFalse(ordered.hasNext());
        assertEquals(17 * PAGE + 1, probe.at);
        assertEquals(273, probe.checks);
        assertEquals(17, probe.external);
        assertEquals(before + 17, lease.reads);
    }

    @Test
    void captureChecksBeforeReadingTheNextPageAndVisitsBothDirections() {
        var state = dense();
        state.supply = new SparseColumn(state.lattice.size, 0f);
        var flow = new FlowRouting(state.lattice);
        var lease = new Lease(0);
        var topology = new EpochDrainage(state, flow, lease);
        var parameters = ErosionParameters.builder().set("captureVictimArea", "1").set("captureHeadArea", "1").build();
        var probe = new SolveControl() {
            int checks;
            @Override public boolean cancelled() { return ++checks == PAGE / 256 + 1; }
            @Override public void progress(String stage, double fraction) {}
        };
        try (var workers = new RowParallel(1)) {
            topology.rebuild(NEXT, workers, SolveControl.NONE, new StageTimer(), 1.0);
            int count = topology.saddleCount(), before = lease.reads;
            assertTrue(count > PAGE);
            assertThrows(CancellationException.class, () -> CaptureEpoch.apply(state, flow, topology, parameters, 1.0,
                null, workers, probe, new StageTimer(), () -> false, event -> false));
            assertEquals(before + 1, lease.reads);
            int priorChecks = probe.checks;
            var result = CaptureEpoch.apply(state, flow, topology, parameters, 1.0, null, workers, probe,
                new StageTimer(), () -> false, event -> false);
            assertEquals(Math.ceilDiv(count, 256), probe.checks - priorChecks);
            assertEquals(before + Math.ceilDiv(count, PAGE), lease.reads);
            assertEquals(2 * count, result.count().candidates);
            assertEquals(2 * count, result.count().rejectedDrop);
        } finally {
            topology.releaseSaddles();
        }
        lease.empty();
    }

    @Test
    void bandRefusalReachesBothExecutorsBeforeAnotherCheckpoint() {
        for (boolean shared : new boolean[]{false, true}) {
            var state = dense();
            var lease = new Lease(1);
            lease.limit = BUILDER;
            var topology = new EpochDrainage(state, new FlowRouting(state.lattice), lease);
            var control = new LiveSolveControl() {
                int lateChecks;
                @Override public int checkpoint(boolean await) {
                    // Only the refusing lane can trigger cancellation, independently of coordinator timing.
                    if (Thread.currentThread() == lease.refusedBy) {
                        lateChecks++;
                        throw new CancellationException("checkpoint after refusal");
                    }
                    return 1;
                }
                @Override public int threadPriority() { return Thread.currentThread().getPriority(); }
                @Override public boolean cancelled() { return false; }
                @Override public void progress(String stage, double fraction) {}
            };
            var factory = shared ? SharedRowBatches.factory(control, null) : null;
            try (var workers = new RowParallel(1, factory, control)) {
                assertSame(lease.refusal, assertThrows(IllegalStateException.class,
                    () -> topology.rebuild(START, workers, control, new StageTimer(), 1.0)));
                assertNotNull(lease.refusedBy);
                assertEquals(shared, lease.refusedBy != Thread.currentThread());
                assertEquals(0, control.lateChecks);
                assertNull(topology.key());
                assertEquals(0, topology.saddleBytes());
            } finally {
                topology.releaseSaddles();
            }
            lease.empty();
        }
    }

    @Test
    void bandRefusalSurvivesExecutorCancellationAndReleaseFailure() {
        var state = dense();
        var lease = new Lease(1);
        lease.limit = BUILDER;
        lease.releaseFailure = new IllegalStateException("builder release");
        var topology = new EpochDrainage(state, new FlowRouting(state.lattice), lease);
        var cancelled = new CancellationException("cancelled while draining");
        var factory = new RowParallel.BatchFactory() {
            @Override public Thread newThread(Runnable task) { throw new AssertionError(); }
            @Override public RowParallel.BatchExecutor batches(int threads, SolveControl control) {
                return new RowParallel.BatchExecutor() {
                    @Override public void forRows(int rows, RowParallel.RowTask task) { task.run(0, rows); }
                    @Override public void forTasks(int count, IntConsumer task) {
                        try {
                            for (int index = 0; index < count; index++) task.accept(index);
                        } catch (IllegalStateException failure) {
                            assertSame(lease.refusal, failure);
                            throw cancelled;
                        }
                    }
                    @Override public void forLanes(int lanes, int count, RowParallel.LaneTask task) {
                        forTasks(count, index -> task.run(0, index));
                    }
                    @Override public void close() {}
                };
            }
        };
        try (var workers = new RowParallel(1, factory, SolveControl.NONE)) {
            var thrown = assertThrows(IllegalStateException.class,
                () -> topology.rebuild(START, workers, SolveControl.NONE, new StageTimer(), 1.0));
            assertSame(lease.refusal, thrown);
            assertArrayEquals(new Throwable[]{cancelled, lease.releaseFailure}, thrown.getSuppressed());
        } finally {
            topology.releaseSaddles();
        }
        lease.empty();
    }

    @Test
    void exactTiesOnExternalPagesOneAndSeventeenKeepTheFirstRawZeroThroughBothMerges() {
        int total = 17 * PAGE + 1;
        var lease = new Lease(0);
        var expected = new OldPasses();
        try (var work = SaddleBuilder.open(total * 16, lease)) {
            for (int page = 1; page <= 17; page++) {
                // The tied pages are in different groups in the first 16-way merge.
                boolean tied = page == 1 || page == 17;
                if (tied) {
                    expected.offer(work, 0, 0, 1, 6, 7, page == 1 ? -0f : +0f);
                    expected.offer(work, 0, 0, 2, 8, 9, page == 1 ? +0f : -0f);
                }
                for (int slot = tied ? 3 : 1; slot <= PAGE; slot++) {
                    expected.offer(work, 0, 0, (page - 1) * PAGE + slot, 6, 7, 1f);
                }
            }
            expected.offer(work, 0, 0, total, 6, 7, 1f); // Flush page 17.
            try (var rows = work.finish(SolveControl.NONE)) {
                assertEquals(4, lease.opens);
                assertEquals(4 * 17, lease.writes);
                assertEquals(total - 2, rows.size());
                assertEquals(0x80000000, Float.floatToRawIntBits(rows.get(0).passHeight()));
                assertEquals(0, Float.floatToRawIntBits(rows.get(1).passHeight()));
                expected.check(rows.size(), rows::get);
                assertEquals(lease.writes, lease.reads);
            }
        }
        lease.empty();
    }

    @Test
    void failedExternalReadDiscardsThePartiallyPublishedRun() {
        var lease = new Lease(0);
        try (var work = SaddleBuilder.open(NODES, lease)) {
            for (int key = 1; key <= 3 * PAGE + 1; key++) work.band(0).offer(0, key, 6, 7, 1f);
            // Three reads for reduction. The third read of the final merge follows one complete output page.
            lease.failReadAt = 6;
            assertSame(lease.refusal, assertThrows(IllegalStateException.class, () -> work.finish(SolveControl.NONE)));
            assertEquals(6, lease.reads);
            assertEquals(7, lease.writes);
            assertEquals(3, lease.opens);
            assertEquals(2, lease.closed);
            assertEquals(3, lease.pages);
        }
        lease.empty();
    }

    @Test
    void failedScanAndIndexedReadsInvalidateBothPageIdentitiesBeforeRetry() {
        var lease = new Lease(0);
        try (var work = SaddleBuilder.open(NODES, lease)) {
            for (int key = 1; key <= PAGE + 2; key++) work.band(0).offer(0, key, 6, 7, 1f);
            try (var rows = work.finish(SolveControl.NONE)) {
                assertEquals(1, rows.get(0).secondBasin());
                int before = lease.reads;
                int[] visited = {0};
                lease.failReadAt = before + 1;
                assertSame(lease.refusal, assertThrows(IllegalStateException.class,
                    () -> rows.scan(SolveControl.NONE, row -> visited[0]++)));
                assertEquals(PAGE, visited[0]);
                lease.failReadAt = before + 2;
                assertSame(lease.refusal, assertThrows(IllegalStateException.class, () -> rows.get(PAGE)));
                assertEquals(1, rows.get(0).secondBasin());
                assertEquals(PAGE + 1, rows.get(PAGE).secondBasin());
                assertEquals(before + 4, lease.reads);

                visited[0] = 0;
                rows.scan(SolveControl.NONE, row -> {
                    assertEquals(++visited[0], row.secondBasin());
                    if (visited[0] == 1) assertEquals(PAGE + 2, rows.get(PAGE + 1).secondBasin());
                });
                assertEquals(PAGE + 2, visited[0]);
            }
        }
        lease.empty();
    }

    @Test
    void refusalKeepsItsIdentityWhenExternalCleanupAlsoFails() {
        for (boolean same : new boolean[]{false, true}) {
            var lease = new Lease(0);
            lease.failWrite = true;
            lease.closeFailure = same ? lease.refusal : new IllegalStateException("segment close");
            try (var work = SaddleBuilder.open(64, lease)) {
                work.band(0).offer(0, 1, 7, 8, 3f);
                var thrown = assertThrows(IllegalStateException.class, () -> work.finish(SolveControl.NONE));
                assertSame(lease.refusal, thrown);
                assertEquals(same ? 0 : 1, thrown.getSuppressed().length);
                if (!same) assertSame(lease.closeFailure, thrown.getSuppressed()[0]);
            }
            lease.empty();
        }
    }

    @Test
    void denseForwardEdgesSurviveFailedPublicationAndRealTransactionRollback() {
        var state = dense();
        var lease = new Lease(1);
        lease.limit = EpochDrainage.saddlePeakBytes(state.lattice.size, 1);
        var topology = new EpochDrainage(state, new FlowRouting(state.lattice), lease);
        var proposal = new EpochTransaction(state, topology, ErosionParameters.builder().build(), SolveControl.NONE, null);
        try (var workers = new RowParallel(4)) {
            topology.rebuild(START, workers, SolveControl.NONE, new StageTimer(), 1.0);
            var expected = new OldPasses();
            int edges = 0;
            long bands = 0;
            for (int i = 0; i < state.lattice.size; i++) {
                if (!state.active(i)) continue;
                for (int dir = 0; dir < 4; dir++) {
                    int j = i + state.lattice.offset[dir];
                    if (!state.active(j) || topology.basinKey(i) == topology.basinKey(j)) continue;
                    int band = (int) (((i + 1L) * 64 - 1) / state.lattice.size);
                    bands |= 1L << band;
                    edges++;
                    expected.put((int) topology.basinKey(i), (int) topology.basinKey(j), i, j,
                        Math.max(state.groundAt(i), state.groundAt(j)));
                }
            }
            assertEquals(-1L, bands);
            assertEquals(edges, topology.divideEdges());
            assertTrue(topology.saddleCount() > PAGE);
            expected.check(topology.saddleCount(), topology::saddle);
            long retained = topology.saddleBytes();
            assertEquals(retained, lease.live);
            int retainedPages = lease.pages;
            proposal.begin(NEXT, new SedimentTransport.Report(), false);
            proposal.stage(Round6Contracts.Stage.FLOW);
            for (int i = 0; i < state.z.length; i++) if (state.active(i)) state.z[i] *= 2;
            lease.failWrite = true;
            assertSame(lease.refusal, assertThrows(IllegalStateException.class,
                () -> topology.rebuild(NEXT, workers, SolveControl.NONE, new StageTimer(), 1.0)));
            assertEquals(START, topology.key());
            expected.check(topology.saddleCount(), topology::saddle);
            assertEquals(retained, lease.live);
            assertEquals(retainedPages, lease.pages);
            lease.failWrite = false;
            topology.rebuild(NEXT, workers, SolveControl.NONE, new StageTimer(), 1.0);
            assertEquals(2f, topology.saddle(0).passHeight());
            assertEquals(2 * retainedPages, lease.highPages);
            proposal.rollback();
            assertEquals(START, topology.key());
            assertEquals(retained, lease.live);
            assertEquals(retainedPages, lease.pages);
            expected.check(topology.saddleCount(), topology::saddle);
        } finally {
            topology.releaseSaddles();
        }
        assertEquals(0, topology.saddleBytes());
        topology.releaseSaddles();
        lease.empty();
    }

    private static ErosionState dense() {
        var lattice = new Lattice(129, 129, 8);
        var land = new byte[lattice.size];
        var heights = new float[lattice.size];
        var rain = new float[lattice.size];
        Arrays.fill(rain, 1f);
        for (int i = 0; i < lattice.size; i++) {
            if (!lattice.onBorder(i) && ((i % lattice.width | i / lattice.width) & 1) != 0) {
                land[i] = 1;
                heights[i] = 1;
            }
        }
        return new ErosionState(lattice, heights, land, rain, rain, 0);
    }

    /** Independent copy of the previous key, orientation and rejection rule in signed long order. */
    private static final class OldPasses {
        private final TreeMap<Long, Saddle> rows = new TreeMap<>();

        void offer(SaddleBuilder work, int band, int a, int b, int i, int j, float height) {
            work.band(band).offer(a, b, i, j, height);
            put(a, b, i, j, height);
        }

        void put(int a, int b, int i, int j, float h) {
            long key = ((long) Math.min(a, b) << 32) | Math.max(a, b);
            int first = a < b ? i : j;
            int second = a < b ? j : i;
            Saddle old = rows.get(key);
            if (old != null && (h > old.passHeight() || (h == old.passHeight()
                    && (first > old.firstNode() || first == old.firstNode() && second >= old.secondNode())))) return;
            rows.put(key, new Saddle(key >>> 32, (int) key, first, second, h));
        }

        void check(int count, IntFunction<Saddle> actual) {
            assertEquals(rows.size(), count);
            int at = 0;
            for (Saddle expected : rows.values()) {
                Saddle row = actual.apply(at++);
                assertEquals(expected.firstBasin(), row.firstBasin());
                assertEquals(expected.secondBasin(), row.secondBasin());
                assertEquals(expected.firstNode(), row.firstNode());
                assertEquals(expected.secondNode(), row.secondNode());
                assertEquals(Float.floatToRawIntBits(expected.passHeight()), Float.floatToRawIntBits(row.passHeight()));
            }
        }
    }

    /** Bounded stand-in for the caller's external storage. Every write copies a whole page. */
    private static final class Lease implements EpochDrainage.SaddleLease {
        private final int cap;
        private final IllegalStateException refusal = new IllegalStateException("saddle reservation rejected");
        private long limit = Long.MAX_VALUE, live, peak;
        private int opens, closed, reads, writes, pages, highPages, failReadAt;
        private boolean failWrite;
        private volatile Thread refusedBy;
        private IllegalStateException closeFailure, releaseFailure;

        Lease(int cap) { this.cap = cap; }
        @Override public int inMemoryPages() { return cap; }

        @Override public void reserve(long bytes) {
            if (live + bytes > limit) {
                refusedBy = Thread.currentThread();
                throw refusal;
            }
            live += bytes;
            peak = Math.max(peak, live);
        }

        @Override public void release(long bytes) {
            assertTrue(bytes <= live);
            live -= bytes;
            if (releaseFailure != null) throw releaseFailure;
        }

        @Override public SaddleRun openRun() {
            opens++;
            return new SaddleRun() {
                final int[][] storage = new int[32][];
                int length;

                @Override public void write(int page, int[] words) {
                    if (failWrite) throw refusal;
                    assertEquals(length++, page);
                    assertEquals(5 * PAGE, words.length);
                    storage[page] = words.clone();
                    writes++;
                    highPages = Math.max(highPages, ++pages);
                }

                @Override public void read(int page, int[] words) {
                    assertTrue(page >= 0 && page < length);
                    System.arraycopy(storage[page], 0, words, 0, words.length);
                    // A failed transfer may already have overwritten the caller's buffer.
                    if (++reads == failReadAt) throw refusal;
                }

                @Override public void close() {
                    pages -= length;
                    closed++;
                    if (closeFailure != null) throw closeFailure;
                }
            };
        }

        void empty() {
            assertEquals(0, live);
            assertEquals(0, pages);
            assertEquals(opens, closed);
        }
    }
}
