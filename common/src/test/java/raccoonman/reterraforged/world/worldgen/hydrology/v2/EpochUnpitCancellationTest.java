package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EpochUnpitCancellationTest {
    // One minimum per bowl, but over 128K cells to visit. Adjacent bowls
    // have distinct columns of base nodes so their floods run as separate tasks.
    private static final int WIDTH = 513, HEIGHT = 257, SIZE = WIDTH * HEIGHT;
    private static final int ROOT = SIZE / 2, RIM = 2 * (WIDTH + HEIGHT - 2);

    private static ErosionState bowls(int count) {
        var grid = new Lattice(WIDTH * count, HEIGHT, 8);
        byte[] land = new byte[grid.size];
        float[] z = new float[grid.size], drivers = new float[grid.size];
        Arrays.fill(drivers, 1f);
        for (int i = 0; i < grid.size; i++) {
            int x = i % WIDTH, y = i / grid.width;
            if (x == 0 || x == WIDTH - 1 || y == 0 || y == HEIGHT - 1) {
                z[i] = 500f;
            } else {
                land[i] = 1;
                z[i] = Math.abs(x - WIDTH / 2) + Math.abs(y - HEIGHT / 2);
            }
        }
        var state = new ErosionState(grid, z, land, drivers, drivers, 0);
        state.alluvium = new float[grid.size];
        return state;
    }

    private static SolveControl cancelWhen(BooleanSupplier ready) {
        var owner = Thread.currentThread();
        return new SolveControl() {
            @Override public boolean cancelled() {
                assertSame(owner, Thread.currentThread());
                return ready.getAsBoolean();
            }
            @Override public void progress(String stage, double fraction) {}
        };
    }

    private static void cancelBeforeWrites(BiPredicate<byte[], float[]> ready) {
        var state = bowls(1);
        var lakes = new LakeEvolution(state.lattice);
        Arrays.fill(lakes.scratchHeights(), Float.NaN);
        var touched = new boolean[SIZE];
        var control = cancelWhen(() -> ready.test(lakes.scratchMarks(), lakes.scratchHeights()));
        state.epochWriteMask = new EpochWriteMask(SIZE);
        state.epochWriteMask.begin(SIZE, control);
        try (var rows = new RowParallel(1, null, control)) {
            assertThrows(CancellationException.class, () -> EpochUnpit.attempt(state, touched, lakes, rows));
        }
        assertArrayEquals(state.z0, state.z);
        assertArrayEquals(new float[SIZE], state.alluvium);
        assertArrayEquals(new boolean[SIZE], touched);
        assertArrayEquals(new byte[SIZE], lakes.scratchMarks());
    }

    @Test void classificationCanStopInsideAnInlineBand() {
        cancelBeforeWrites((marks, heap) -> marks[65535] > 0 && marks[65536] == 0 && marks[SIZE - 1] == 0);
    }

    @Test void seamPropagationCanStopBetweenTheNearAndFarRows() {
        // The root is on the north seam of its band. The row above can
        // lose its last lower neighbour only after all bands have joined.
        cancelBeforeWrites((marks, heap) -> marks[SIZE - 1] < 0 && marks[ROOT - WIDTH] == 0 && marks[WIDTH + 1] > 0);
    }

    @Test void componentCanStopBeforeReachingTheWestEdge() {
        cancelBeforeWrites((marks, heap) -> marks[ROOT - 1] < 0 && marks[ROOT - WIDTH / 2 + 1] == 0);
    }

    @Test void singleFloodCanStopWhileSeedingTheRim() {
        cancelBeforeWrites((marks, heap) -> !Float.isNaN(heap[0]) && Float.isNaN(heap[RIM - 1]));
    }

    @Test void singleFloodCanStopWithOnlyAPartialEditList() {
        // Popped edits grow down from the high end. The live heap contains
        // at most two thin rim layers and cannot reach the middle of the slice.
        cancelBeforeWrites((marks, heap) -> !Float.isNaN(heap[SIZE - 1]) && Float.isNaN(heap[SIZE / 3]));
    }

    @Test void cancellationDuringApplicationRollsBackTheWholeProposal() {
        var state = bowls(1);
        state.epochWriteMask = new EpochWriteMask(SIZE);
        var lakes = new LakeEvolution(state.lattice);
        var touched = new boolean[SIZE];
        // The deepest cells are popped last and applied first.
        var control = cancelWhen(() -> touched[ROOT]);
        var tx = new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(state.lattice)),
            ErosionParameters.builder().build(), control, touched);
        tx.begin(new Round6Contracts.EpochKey("unpit", 15, 1), new SedimentTransport.Report(), false);
        try (var rows = new RowParallel(1, null, control)) {
            var failure = assertThrows(CancellationException.class, () -> EpochUnpit.attempt(state, touched, lakes, rows));
            int applied = 0;
            for (boolean changed : touched) if (changed) applied++;
            assertTrue(applied > 0 && applied <= 65536 && applied < state.activeCount);
            assertTrue(state.epochWriteMask.containsProposed(ROOT));
            tx.abort(failure);
            assertEquals(0, failure.getSuppressed().length);
            assertSame(SolveControl.NONE, state.epochWriteMask.epochControl());
        }
        assertArrayEquals(state.z0, state.z);
        assertArrayEquals(new float[SIZE], state.alluvium);
        assertArrayEquals(new boolean[SIZE], touched);
        assertFalse(state.epochWriteMask.containsProposed(ROOT));
        assertArrayEquals(new byte[SIZE], lakes.scratchMarks());
    }

    @Test void parallelFloodCancellationUsesOnlyNonblockingWorkerProbes() {
        var state = bowls(2);
        var lakes = new LakeEvolution(state.lattice);
        var touched = new boolean[state.lattice.size];
        var owner = Thread.currentThread();
        var cancelled = new CancellationException("worker flood");
        var control = new LiveSolveControl() {
            @Override public int checkpoint(boolean await) {
                if (Thread.currentThread() != owner) {
                    assertFalse(await);
                    // Distinguish in-task probes from the executor's admission
                    // probes without racing either worker's scratch writes.
                    if (StackWalker.getInstance().walk(frames -> frames.anyMatch(f ->
                            f.getClassName().equals(EpochUnpit.class.getName()) && f.getMethodName().equals("flood")))) {
                        throw cancelled;
                    }
                }
                return 2;
            }
            @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
            @Override public boolean cancelled() { throw new AssertionError("use checkpoint"); }
            @Override public void progress(String stage, double fraction) {}
        };
        state.epochWriteMask = new EpochWriteMask(state.lattice.size);
        state.epochWriteMask.begin(state.lattice.size, control);
        try (var rows = new RowParallel(2, null, control)) {
            assertSame(cancelled, assertThrows(CancellationException.class,
                () -> EpochUnpit.attempt(state, touched, lakes, rows)));
        }
        assertArrayEquals(state.z0, state.z);
        assertArrayEquals(new boolean[touched.length], touched);
        assertArrayEquals(new byte[touched.length], lakes.scratchMarks());
    }
}
