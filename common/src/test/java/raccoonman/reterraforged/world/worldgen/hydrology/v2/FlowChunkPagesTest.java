package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

public class FlowChunkPagesTest {
    private static final Lattice GRID = new Lattice(516, 14, 8);
    // 2,096 uncompressed slots, 1,024 chunk lengths and 64 band lengths. Each page has two links.
    private static final long DIRECTORY = 16_800 + 4_128 + 288, PAGE = 1_072;

    @Test
    void preGuaranteeIncludesBothStacksDirectoriesHeadersAndPartialPages() {
        assertThrows(IllegalArgumentException.class, () -> FlowRouting.stackGrowthBytes(-1));
        assertEquals(0, FlowRouting.stackGrowthBytes(0));
        assertEquals(86_912, FlowRouting.stackGrowthBytes(81));
        assertEquals(DIRECTORY + 2_096 * PAGE, FlowRouting.stackGrowthBytes(GRID.size));
        assertEquals(83_242_208, FlowRouting.stackGrowthBytes(9_604_161));
        assertEquals(69_342_608, FlowRouting.stackGrowthBytes(7_956_745));
        assertEquals(18_121_598_768L, FlowRouting.stackGrowthBytes(Integer.MAX_VALUE));
    }

    @Test
    void onlyActualPushesGrowPendingAcrossPageBoundaries() {
        var ledger = new Ledger();
        var flow = new FlowRouting(GRID, ledger);
        try (var rows = new RowParallel(1)) {
            for (int peak : new int[]{255, 256, 257, 512, 513, 256}) {
                Arrays.fill(flow.receiver, -1);
                comb(flow, 1, peak - 1);
                int length = 2 * peak - 1;
                check(flow, rows, ledger, Math.ceilDiv(length, 256) + Math.ceilDiv(peak, 256));
                assertEquals(length, flow.stackSize);
            }
            assertEquals(DIRECTORY + 8 * PAGE, ledger.peak);
            assertEquals(5 * PAGE, ledger.retired);
        }
    }

    @Test
    void aFinishedStackHoldsNoPageAndTheNextBuildPaysOnlyForMore() {
        var ledger = new Ledger();
        int[] made = {0};
        var flow = new FlowRouting(GRID, ledger, length -> {
            if (length == 258) made[0]++;
            return new int[length];
        });
        Arrays.fill(flow.receiver, -1);
        comb(flow, 1, 256);
        try (var rows = new RowParallel(1)) {
            check(flow, rows, ledger, 5);
            assertEquals(5, made[0]);
            check(flow, rows, ledger, 5);
            assertEquals(10, made[0], "a page outlived its build");
            assertEquals(ledger.live, ledger.peak);
            assertEquals(0, ledger.retired);
        }
    }

    @Test
    void changingChunkOwnersReusesPagesAndReturnsUnusedTails() {
        var ledger = new Ledger();
        var flow = new FlowRouting(GRID, ledger);
        try (var rows = new RowParallel(4)) {
            Arrays.fill(flow.receiver, -1);
            for (int z = 1; z <= 7; z += 2) comb(flow, z, 512);
            pairs(flow, 9);
            // Four large chunks, followed by small chunks. The last chunk contains two roots.
            check(flow, rows, ledger, 4 * 8 + 1_020 * 2);
            assertEquals(1_025, flow.outletCount);
            long first = ledger.live;

            Arrays.fill(flow.receiver, -1);
            pairs(flow, 1);
            for (int z = 5; z <= 11; z += 2) comb(flow, z, 512);
            // The last two combs now share nine output pages and reuse three pending pages.
            check(flow, rows, ledger, 1_021 * 2 + 2 * 8 + 9 + 3);
            assertEquals(first, ledger.peak);
            assertEquals(2 * PAGE, ledger.retired);

            Arrays.fill(flow.receiver, -1);
            int center = 2 * GRID.width + 3;
            for (int offset : GRID.offset) flow.receiver[center + offset] = center;
            check(flow, rows, ledger, 2);
            assertEquals(first - ledger.live, ledger.retired);

            Arrays.fill(flow.receiver, -1);
            check(flow, rows, ledger, 0);
            assertEquals(first, ledger.retired);
        }
    }

    @Test
    void overflowReservationPrecedesAllocationAndReleaseIsIdempotent() {
        var ledger = new Ledger();
        var flow = new FlowRouting(GRID, ledger);
        long permanent = 3L * 28_928 + 7_264 + 4_144;
        assertEquals(permanent, flow.bytes());
        Arrays.fill(flow.receiver, -1);
        int root = GRID.width;
        for (int i = 1; i <= 255; i++) flow.receiver[root + i] = root + i - 1;
        try (var rows = new RowParallel(1)) {
            check(flow, rows, ledger, 2);
            flow.receiver[root + 256] = root + 255;
            FlowLinks.directions(flow, GRID);
            ledger.limit = ledger.live + PAGE - 1;
            assertThrows(Refused.class, () -> flow.buildStack(state(), rows));
            assertEquals(DIRECTORY + 2 * PAGE, flow.retainedStackScratchBytes());
            assertEquals(permanent + DIRECTORY + 2 * PAGE, flow.bytes());
            ledger.limit++;
            check(flow, rows, ledger, 3);
            flow.releaseStackScratch();
            flow.releaseStackScratch();
            assertEquals(0, flow.retainedStackScratchBytes());
            assertEquals(permanent, flow.bytes());
            assertEquals(0, ledger.live);
            assertEquals(ledger.limit, ledger.retired);
            assertEquals(root + 256, flow.stack[256]);
        }
    }

    @Test
    void secondPageFailureReturnsTheWholeBatchAndRetiresOnlyTheDirectory() {
        var grid = new Lattice(9, 9, 8);
        var state = new ErosionState(grid, new float[81], new byte[81], new float[81], new float[81], 0);
        var ledger = new Ledger();
        var failure = new OutOfMemoryError("second page");
        int[] pages = {0};
        var flow = new FlowRouting(grid, ledger, length -> {
            if (length == 258 && ++pages[0] == 2) throw failure;
            return new int[length];
        });
        Arrays.fill(flow.receiver, -1);
        flow.receiver[41] = 40;
        FlowLinks.directions(flow, grid);
        try (var rows = new RowParallel(1)) {
            assertSame(failure, assertThrows(OutOfMemoryError.class, () -> {
                try {
                    flow.buildStack(state, rows);
                } finally {
                    flow.releaseStackScratch();
                }
            }));
            flow.releaseStackScratch();
            assertEquals(2 * PAGE, ledger.cancelled);
            assertEquals(1_152, ledger.retired);
            assertEquals(0, ledger.live);
            assertEquals(0, ledger.reserved);
            assertEquals(0, flow.retainedStackScratchBytes());
        }
    }

    @Test
    void failedDirectoryReturnsItsGrantAndPreservesTheAllocationError() {
        var ledger = new Ledger();
        ledger.cancelFailure = new Refused();
        var failure = new OutOfMemoryError("chunk lengths");
        var flow = new FlowRouting(GRID, ledger, length -> {
            if (length == FlowRouting.CHUNKS) throw failure;
            return new int[length];
        });
        try (var rows = new RowParallel(1)) {
            assertSame(failure, assertThrows(OutOfMemoryError.class, () -> flow.buildStack(state(), rows)));
            assertArrayEquals(new Throwable[]{ledger.cancelFailure}, failure.getSuppressed());
            flow.releaseStackScratch();
            assertEquals(DIRECTORY, ledger.cancelled);
            assertEquals(0, ledger.retired);
            assertEquals(0, ledger.live);
            assertEquals(0, ledger.reserved);
        }
    }

    @Test
    void partialGrowthKeepsThePaidPrefixForRetry() {
        var ledger = new Ledger();
        var failure = new OutOfMemoryError("second additional page");
        int[] pages = {0};
        var flow = new FlowRouting(GRID, ledger, length -> {
            if (length == 258 && ++pages[0] == 4) throw failure;
            return new int[length];
        });
        Arrays.fill(flow.receiver, -1);
        int root = GRID.width + 1;
        flow.receiver[root + 1] = root;
        try (var rows = new RowParallel(1)) {
            check(flow, rows, ledger, 2);
            flow.receiver[root + 3] = root + 2;
            FlowLinks.directions(flow, GRID);
            assertSame(failure, assertThrows(OutOfMemoryError.class, () -> flow.buildStack(state(), rows)));
            assertEquals(2 * PAGE, ledger.cancelled);
            assertEquals(DIRECTORY + 2 * PAGE, flow.retainedStackScratchBytes());
            assertEquals(flow.retainedStackScratchBytes(), ledger.live);
            check(flow, rows, ledger, 4);
            flow.releaseStackScratch();
            assertEquals(DIRECTORY + 4 * PAGE, ledger.retired);
            assertEquals(0, ledger.live);
        }
    }

    // The east spine is visited before any southeast tooth. Pending depth reaches teeth + 1.
    private static void comb(FlowRouting flow, int z, int teeth) {
        for (int x = 0; x < teeth; x++) {
            int parent = z * GRID.width + x;
            flow.receiver[parent + 1] = parent;
            flow.receiver[parent + GRID.width + 1] = parent;
        }
    }

    private static void pairs(FlowRouting flow, int z) {
        for (int i = 0; i < 1_021; i++) {
            int root = (z + i / 257) * GRID.width + 1 + 2 * (i % 257);
            flow.receiver[root + 1] = root;
        }
    }

    private static ErosionState state() {
        float[] driver = new float[GRID.size];
        return new ErosionState(GRID, new float[GRID.size], new byte[GRID.size], driver, driver, 0);
    }

    private static void check(FlowRouting flow, RowParallel rows, Ledger ledger, int pages) {
        var expected = oldWalk(flow.receiver);
        FlowLinks.directions(flow, GRID);
        flow.buildStack(state(), rows);
        assertEquals(expected.roots, flow.outletCount);
        assertEquals(expected.starts.length - 1, flow.chunkCount);
        assertEquals(expected.nodes.length, flow.stackSize);
        assertArrayEquals(expected.starts, Arrays.copyOf(flow.chunkStart, flow.chunkCount + 1));
        assertArrayEquals(expected.nodes, Arrays.copyOf(flow.stack, flow.stackSize));
        assertEquals(pages == 0 ? 0 : DIRECTORY + pages * PAGE, flow.retainedStackScratchBytes());
        assertEquals(flow.retainedStackScratchBytes(), ledger.live);
        assertEquals(0, ledger.reserved);
    }

    private record Walk(int roots, int[] starts, int[] nodes) {}

    /** The former flat pending stack and reverse D8 push, independent of page links and worker ownership. */
    private static Walk oldWalk(int[] receiver) {
        boolean[] outlet = new boolean[GRID.size];
        for (int r : receiver) if (r >= 0 && receiver[r] < 0) outlet[r] = true;
        int[] roots = new int[GRID.size], nodes = new int[GRID.size];
        int count = 0, length = 0;
        for (int i = 0; i < outlet.length; i++) if (outlet[i]) roots[count++] = i;
        int chunks = Math.max(1, Math.min(1_024, count));
        int[] starts = new int[chunks + 1];
        for (int c = 0; c < chunks; c++) {
            int[] pending = new int[64];
            for (int q = count * c / chunks; q < count * (c + 1) / chunks; q++) {
                int top = 0;
                pending[top++] = roots[q];
                while (top > 0) {
                    int node = pending[--top];
                    nodes[length++] = node;
                    if (top + 8 > pending.length) pending = Arrays.copyOf(pending, pending.length * 2);
                    for (int k = 7; k >= 0; k--) {
                        int x = node % GRID.width + Lattice.DX[k], z = node / GRID.width + Lattice.DZ[k];
                        if (x < 0 || z < 0 || x >= GRID.width || z >= GRID.height) continue;
                        int donor = z * GRID.width + x;
                        if (receiver[donor] == node) pending[top++] = donor;
                    }
                }
            }
            starts[c + 1] = length;
        }
        return new Walk(count, starts, Arrays.copyOf(nodes, length));
    }

    private static final class Refused extends RuntimeException {}

    private static final class Ledger implements FlowRouting.Lease {
        long live, peak, retired, reserved, cancelled;
        Refused cancelFailure;
        long limit = FlowRouting.stackGrowthBytes(GRID.size);

        @Override public void reserveRequired(long bytes) {
            assertEquals(0, reserved);
            assertTrue(bytes > 0);
            if (live + bytes > limit) throw new Refused();
            reserved = bytes;
        }

        @Override public void cancelReservation(long bytes) {
            assertEquals(reserved, bytes);
            reserved = 0;
            cancelled += bytes;
            if (cancelFailure != null) throw cancelFailure;
        }

        @Override public void allocated(long bytes) {
            assertEquals(reserved, bytes);
            reserved = 0;
            live += bytes;
            peak = Math.max(peak, live);
        }

        @Override public void retire(long bytes) {
            assertEquals(0, reserved);
            assertTrue(bytes > 0 && bytes <= live);
            live -= bytes;
            retired += bytes;
        }
    }
}
