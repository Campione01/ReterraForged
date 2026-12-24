package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;

class RegularFloodCancellationTest {
    private static final int BAND = 4096;
    private static final int BANDS = 16;
    private static final int WIDTH = BANDS * BAND + 3;
    private static final EpochKey KEY = new EpochKey("strip", 30, 30);

    @Test void workerStopsInsideMergeFill() {
        var data = cancelInside(RegularFloodTiles.class, "merge", "fill");
        // Only the right pair has an exit. After 1024 pops the next node is queued.
        assertTrue(data.rank[(BANDS - 1) * BAND - 1024] >= 0);
        assertTrue(data.rank[(BANDS - 1) * BAND - 1026] < 0);
    }

    @Test void workerStopsInsideOneOutletTree() {
        var data = cancelInside(RegularAccumulation.class, "trees");
        assertEquals(1025L, data.area[1024]);
        assertEquals(1L, data.area[2048]);
    }

    @Test void ordinaryControlStaysOnCoordinator() {
        var coordinator = Thread.currentThread();
        var control = new SolveControl() {
            @Override public boolean cancelled() {
                assertSame(coordinator, Thread.currentThread());
                return false;
            }
            @Override public void progress(String stage, double fraction) {}
        };
        var grid = strip(control);
        try (var rows = new RowParallel(4, null, control)) {
            var flow = grid.route(KEY, false, rows);
            assertEquals(BANDS * BAND, flow.unresolved);
            assertEquals(WIDTH - 2, flow.area[flow.n - 1]);
        }
    }

    private static RegularFlow.Storage cancelInside(Class<?> owner, String... methods) {
        var coordinator = Thread.currentThread();
        var stop = new CancellationException("inside worker loop");
        var control = new LiveSolveControl() {
            final AtomicInteger probes = new AtomicInteger();
            volatile Thread stopped;
            @Override public int checkpoint(boolean await) {
                if (Thread.currentThread() != coordinator) {
                    assertFalse(await, "worker attempted to wait");
                    // Exclude task admission and batch boundaries. Only one worker has
                    // any heap entries in the pair merge or any donors in the tree.
                    var calls = StackWalker.getInstance().walk(frames -> frames
                        .filter(frame -> frame.getClassName().equals(owner.getName()))
                        .map(StackWalker.StackFrame::getMethodName).toList());
                    if (calls.containsAll(List.of(methods)) && probes.incrementAndGet() == 2) {
                        stopped = Thread.currentThread();
                        throw stop;
                    }
                }
                return 4;
            }
            @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
        };
        var grid = strip(control);
        try (var rows = new RowParallel(4, null, control)) {
            assertSame(stop, assertThrows(CancellationException.class, () -> grid.route(KEY, false, rows)));
            assertFalse(control.stopped.isAlive());
        }
        return grid.work;
    }

    // One row of level land between walls. The cell next to the sole eastern
    // outlet drains directly, leaving equal bands of undecided nodes, four for each of the four workers.
    private static RegularGrid strip(SolveControl control) {
        var lattice = new Lattice(WIDTH, 3, 1);
        var land = new byte[lattice.size];
        var height = new float[lattice.size];
        var rain = new float[lattice.size];
        Arrays.fill(land, WIDTH + 1, 2 * WIDTH - 1, (byte) 1);
        Arrays.fill(height, WIDTH + 1, 2 * WIDTH - 1, 12f);
        Arrays.fill(rain, 1f);
        var state = new ErosionState(lattice, height, land, rain, rain, 0);
        for (int i = 0; i < lattice.size; i++) {
            if (lattice.onBorder(i) && i != 2 * WIDTH - 1) state.makeWall(i);
        }
        var source = new AdaptiveDrainage.Source() {
            @Override public Coverage coverage(Bounds box) {
                int length = Math.max(0, Math.min(WIDTH - 1, box.x1()) - Math.max(1, box.x0()));
                int owned = box.z0() <= 1 && box.z1() > 1 ? length : 0;
                return new Coverage(owned, 0, 0, box.area() - owned);
            }
            @Override public Site exactSample(int x, int z) { throw new AssertionError(); }
            @Override public Crossing crossing(Leaf from, Leaf to) { throw new AssertionError(); }
        };
        var domain = new AdaptiveDrainage.Domain(new Bounds(0, 0, WIDTH, 3),
            new AdaptiveDrainage.Profile(128, 32, 4), source, lattice.size);
        var input = new AdaptiveEpochInput(KEY.domain(), domain, (st, flow) -> leaf -> leaf.site().base(), null, 16);
        var grid = new RegularGrid(state, new EpochDrainage(state, new FlowRouting(lattice)), input, control);
        grid.work = new RegularFlow.Storage(grid);
        return grid;
    }
}
