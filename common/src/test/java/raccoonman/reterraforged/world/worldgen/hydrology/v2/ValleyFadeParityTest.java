package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ValleyFadeParityTest {
    private static final int WIDTH = 37, CENTER = 17 * WIDTH + 18;

    @Test void simultaneousSweepsMatchTheFullScanAtEveryWorkerCount() {
        for (int spacing : new int[]{6, 7, 12, 16}) {
            var reference = new FadeFixture(spacing);
            reference.run(0);
            assertTrue(reference.history.size() >= 3, "expected at least two expanding sweeps");
            assertTrue(reference.mask.transition(CENTER + 2));
            assertFalse(reference.mask.transition(CENTER + WIDTH));
            assertFalse(reference.mask.transition(CENTER - 1));
            for (int workers : new int[]{1, 2, 4, 8, 16}) {
                var actual = new FadeFixture(spacing);
                actual.run(workers);
                reference.compare(actual, "spacing=" + spacing + " workers=" + workers);
            }
        }
    }

    @Test void offGridCoordinatesRetainTheGeneralScan() {
        for (double spacing : new double[]{4, 8, 12.5}) {
            var reference = new FadeFixture(spacing);
            var actual = new FadeFixture(spacing);
            if (spacing == 8) reference.state.epochOriginZ = actual.state.epochOriginZ = -345.25;
            reference.run(0);
            actual.run(4);
            reference.compare(actual, "spacing=" + spacing);
        }
    }

    @Test void cancellationBeforePublicationDiscardsAllPendingOffersAndAllowsReuse() {
        var run = new FadeFixture(12);
        Thread owner = Thread.currentThread();
        var control = new SolveControl() {
            @Override public boolean cancelled() {
                assertSame(owner, Thread.currentThread());
                return !run.mask.transitionScratch().isEmpty();
            }
            @Override public void progress(String stage, double fraction) { fail(); }
        };
        try (var pool = new RowParallel(4, null, control)) {
            assertThrows(CancellationException.class,
                () -> SlopeRetreat.transition(run.state, run.topology, run.lakes, pool, control));
        }
        run.assertClean();
        assertTrue(run.transitions().isEmpty());
        var reference = new FadeFixture(12);
        reference.run(0);
        run.run(4);
        reference.compare(run, "resumed");
    }

    @Test void aCancelledWorkerDrainsBeforeTheBorrowedMaskIsReleased() {
        var run = new FadeFixture(16);
        Thread owner = Thread.currentThread();
        var visited = new AtomicBoolean();
        var control = new LiveSolveControl() {
            @Override public int checkpoint(boolean await) {
                if (Thread.currentThread() != owner) {
                    assertFalse(await);
                    if (visited.compareAndSet(false, true)) throw new CancellationException("fade worker");
                }
                return 4;
            }
            @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
            @Override public boolean cancelled() { throw new AssertionError(); }
            @Override public void progress(String stage, double fraction) { fail(); }
        };
        // Keep executor admission separate so the worker can fail only inside the fade sweep.
        try (var pool = new RowParallel(4)) {
            assertThrows(CancellationException.class,
                () -> SlopeRetreat.transition(run.state, run.topology, run.lakes, pool, control));
        }
        assertTrue(visited.get());
        run.assertClean();
        assertTrue(run.transitions().isEmpty());
    }

    private static final class FadeFixture {
        final ErosionState state;
        final EpochDrainage topology;
        final EpochWriteMask mask;
        final LakeEvolution lakes;
        final List<BitSet> history = new ArrayList<>();

        FadeFixture(double spacing) {
            var grid = new Lattice(WIDTH, 35, spacing);
            float[] raw = new float[grid.size], ones = new float[grid.size];
            byte[] land = new byte[grid.size];
            Arrays.fill(raw, 160);
            Arrays.fill(ones, 1);
            Arrays.fill(land, (byte) 1);
            state = new ErosionState(grid, raw, land, ones, ones, 62);
            state.epochOriginX = -10176;
            state.epochOriginZ = -18624;
            state.epochOwned = land;
            state.floorRecord = new FloorRecord(grid.size, 30);
            topology = new EpochDrainage(state, new FlowRouting(grid));
            Arrays.fill(topology.basinLabels(), 7);
            lakes = new LakeEvolution(grid);
            Arrays.fill(lakes.scratchNodes(), -55);
            mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            mask.land().set(CENTER);
            state.z[CENTER] -= 96;
            // Keep the east path open for several sweeps. Protect the other faces by
            // distinct predicates, including a basin divide and an earlier floor.
            topology.basinLabels()[CENTER - 1] = 9;
            state.floorRecord.put(CENTER + WIDTH, 160, CENTER, 4);
            state.epochOwned[CENTER - WIDTH] = 0;
            state.flags[CENTER + WIDTH + 1] |= NodeFlags.FILLED;
            state.lakeId.set(CENTER - WIDTH - 1, 0);
            state.z[CENTER + WIDTH - 1] -= 0.125f;
            // Differing support rights, opposing signs and overlapping stencils, including
            // both borders, exercise the zero apron and corners of adjacent row lanes.
            for (int row = 1; row < grid.height - 1; row++) {
                int left = row * WIDTH + 1, right = left + WIDTH - 3;
                mask.admitRetreat(left, EpochWriteMask.Retreat.PASSAGE);
                mask.admitCollapse(right);
                state.z[left] -= (row % 5) * 6.125f;
                state.z[right] += (row % 7) * 4.0625f;
            }
            mask.commit();
            state.kRock = new float[grid.size];
            CriticalSlopes.rule(state, 1, 0.05, 0.001);
            for (int i = 0; i < grid.size; i++) {
                state.kRock[i] = 0.3f + (i % 11) * 0.07f;
                if (Math.abs(i % WIDTH - CENTER % WIDTH) <= 4 && Math.abs(i / WIDTH - CENTER / WIDTH) <= 4) {
                    state.kRock[i] = 3;
                } else if (i % 29 == 0 && state.active(i)) {
                    mask.admitDrainage(i);
                    state.z[i] -= (i % 9) * 3.015625f;
                }
            }
        }

        void run(int workers) {
            Thread owner = Thread.currentThread();
            var control = new SolveControl() {
                @Override public boolean cancelled() {
                    assertSame(owner, Thread.currentThread());
                    BitSet committed = transitions();
                    if (history.isEmpty() || !history.getLast().equals(committed)) history.add(committed);
                    return false;
                }
                @Override public void progress(String stage, double fraction) { fail(); }
            };
            int[] before = bits(state.z);
            if (workers == 0) SlopeRetreat.transition(state, topology, lakes.scratchHeights(), control);
            else try (var pool = new RowParallel(workers, null, control)) {
                SlopeRetreat.transition(state, topology, lakes, pool, control);
            }
            assertArrayEquals(before, bits(state.z));
            assertClean();
        }

        BitSet transitions() {
            BitSet result = new BitSet(state.lattice.size);
            for (int i = 0; i < state.lattice.size; i++) if (mask.transition(i)) result.set(i);
            return result;
        }

        void assertClean() {
            assertTrue(mask.transitionScratch().isEmpty());
            assertArrayEquals(new byte[state.lattice.size], lakes.scratchMarks());
        }

        void compare(FadeFixture other, String label) {
            assertEquals(history, other.history, label);
            assertEquals(transitions(), other.transitions(), label);
            assertArrayEquals(bits(lakes.scratchHeights()), bits(other.lakes.scratchHeights()), label);
            for (int i = 0; i < state.lattice.size; i++) {
                assertEquals(mask.supportsRead(i), other.mask.supportsRead(i), label);
                assertEquals(mask.historyAllowed(i), other.mask.historyAllowed(i), label);
                assertEquals(mask.containsCommitted(i), other.mask.containsCommitted(i), label);
                assertEquals(mask.passage(i), other.mask.passage(i), label);
            }
        }

        private static int[] bits(float[] values) {
            int[] bits = new int[values.length];
            for (int i = 0; i < bits.length; i++) bits[i] = Float.floatToRawIntBits(values[i]);
            return bits;
        }
    }
}
