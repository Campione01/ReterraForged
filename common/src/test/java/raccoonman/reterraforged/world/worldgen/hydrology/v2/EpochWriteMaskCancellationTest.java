package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EpochWriteMaskCancellationTest {
    // One small outlet followed by a tree just larger than 64K. The first source can also
    // cover the entire interior in one bank window, before the second source is visited.
    private final Lattice grid = new Lattice(259, 259, 1);
    private final int first = grid.width + 1, last = grid.size - grid.width - 2;
    private final ErosionParameters p = ErosionParameters.builder()
        .set("hillslopeZoneMargin", "400").set("areaFloodplain", "1000000").build();
    private final FlowRouting flow = new FlowRouting(grid);
    private final LakeEvolution lakes = new LakeEvolution(grid);
    private final EpochWriteMask mask = new EpochWriteMask(grid.size);
    private final ErosionState state;
    private final EpochDrainage topology;

    EpochWriteMaskCancellationTest() {
        byte[] land = new byte[grid.size];
        float[] ones = new float[grid.size];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(ones, 1f);
        state = new ErosionState(grid, ones, land, ones, ones, 0);
        topology = new EpochDrainage(state, flow);
        int other = 2 * grid.width - 2;
        flow.chunkCount = 2;
        flow.stack[flow.stackSize++] = other - grid.width;
        flow.stack[flow.stackSize++] = other;
        flow.chunkStart[1] = flow.stackSize;
        flow.stack[flow.stackSize++] = first - 1;
        Arrays.fill(topology.basinLabels(), first - 1);
        topology.basinLabels()[other] = other - grid.width;
        flow.receiver[other] = other - grid.width;
        for (int node = first; node <= last; node++) {
            if (!state.active(node) || node == other) continue;
            flow.stack[flow.stackSize++] = node;
            flow.receiver[node] = node != first && node % grid.width == 1 ? node - grid.width : node - 1;
        }
        flow.chunkStart[2] = flow.stackSize;
        flow.area[first] = flow.area[last] = (float) p.channelHeadArea;
    }

    @Test
    void checksSkippedStackEntriesBeforeTheLastSource() {
        cancelDuringCollection(false);
    }

    @Test
    void checksInsideASingleBankWindow() {
        flow.area[first] = (float) p.areaHillslopeMax;
        cancelDuringCollection(true);
    }

    private void cancelDuringCollection(boolean banks) {
        var cancelled = new CancellationException("inside collection");
        var control = workerProbe(() -> {
            assertNotEquals(0, lakes.scratchMarks()[first]);
            assertEquals(banks, lakes.scratchMarks()[first + 1] != 0);
            assertEquals(0, lakes.scratchMarks()[last]);
            throw cancelled;
        });
        assertSame(cancelled, assertThrows(CancellationException.class, () -> prepare(control)));
        assertTrue(mask.land().isEmpty());
        assertArrayEquals(new byte[grid.size], lakes.scratchMarks());
    }

    @Test
    void anInterruptStopsTheWorkerBeforeItsNextLiveProbe() {
        flow.area[first] = (float) p.areaHillslopeMax;
        var control = workerProbe(() -> {
            assertFalse(Thread.currentThread().isInterrupted());
            Thread.currentThread().interrupt();
        });
        assertThrows(CancellationException.class, () -> prepare(control));
        assertTrue(mask.land().isEmpty());
        assertArrayEquals(new byte[grid.size], lakes.scratchMarks());
    }

    @Test
    void zeroAllowanceFinishesTheAdmittedChunkAndOrdinaryCallbacksStayOnCoordinator() {
        flow.area[first] = (float) p.areaHillslopeMax;
        var serial = new EpochWriteMask(grid.size);
        serial.prepare(state, topology, flow, p, SolveControl.NONE);
        assertEquals(state.activeCount - 1, serial.land().cardinality());
        var polls = new AtomicInteger();
        prepare(workerProbe(polls::incrementAndGet));
        assertEquals(2, polls.get());
        assertEquals(serial.land(), mask.land());
        Thread coordinator = Thread.currentThread();
        prepare(new SolveControl() {
            @Override public boolean cancelled() { assertSame(coordinator, Thread.currentThread()); return false; }
            @Override public void progress(String stage, double fraction) { fail(); }
        });
        assertEquals(serial.land(), mask.land());
        assertArrayEquals(new byte[grid.size], lakes.scratchMarks());
    }

    // Keep executor admission probes separate so only calls from the collection itself can cancel.
    private void prepare(SolveControl control) {
        try (var workers = new RowParallel(2)) {
            mask.prepare(state, topology, flow, p, control, workers, lakes);
        }
    }

    private static LiveSolveControl workerProbe(Runnable onVisit) {
        Thread coordinator = Thread.currentThread();
        return new LiveSolveControl() {
            @Override public int checkpoint(boolean await) {
                if (Thread.currentThread() == coordinator) return 2;
                assertFalse(await, "a worker cannot wait for admission");
                onVisit.run();
                return 0;
            }
            @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
            @Override public boolean cancelled() { throw new AssertionError(); }
            @Override public void progress(String stage, double fraction) { fail(); }
        };
    }
}
