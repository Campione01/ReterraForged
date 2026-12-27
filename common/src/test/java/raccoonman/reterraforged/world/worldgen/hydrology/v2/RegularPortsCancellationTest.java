package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;

class RegularPortsCancellationTest {
    @Test void workerCanCancelPartwayThroughOneOutletTree() {
        var lattice = new Lattice(66, 66, 1);
        var land = new byte[lattice.size];
        var height = new float[lattice.size];
        var rain = new float[lattice.size];
        var flow = new FlowRouting(lattice);
        // All 4096 donors drain west and then north to the same outlet.
        Arrays.fill(flow.receiver, -1);
        for (int i = 0; i < lattice.size; i++) {
            if (lattice.onBorder(i)) continue;
            land[i] = 1;
            height[i] = i % lattice.width + i / lattice.width;
            rain[i] = 1;
            flow.receiver[i] = i % lattice.width == 1 ? i - lattice.width : i - 1;
        }
        FlowLinks.directions(flow, lattice);
        var state = new ErosionState(lattice, height, land, rain, rain, 0);
        state.regularEvolution = true;
        try (var rows = new RowParallel(1)) {
            flow.buildStack(state, rows);
        }
        assertEquals(1, flow.chunkCount);
        assertTrue(flow.stackSize > 4096);
        int first = flow.stack[0], last = flow.stack[flow.stackSize - 1];
        var source = new AdaptiveDrainage.Source() {
            @Override public Coverage coverage(Bounds b) {
                int w = Math.min(65, b.x1()) - Math.max(1, b.x0());
                int h = Math.min(65, b.z1()) - Math.max(1, b.z0());
                return new Coverage(w * h, 0, 0, b.area() - w * h);
            }
            @Override public Site exactSample(int x, int z) { throw new AssertionError(); }
            @Override public Crossing crossing(Leaf from, Leaf to) { throw new AssertionError(); }
        };
        var domain = new AdaptiveDrainage.Domain(new Bounds(0, 0, 66, 66),
            new AdaptiveDrainage.Profile(128, 32, 4), source, 5000);
        var input = new AdaptiveEpochInput("ports", domain, (st, topology) -> leaf -> leaf.site().base(), null, 16);
        var topology = new EpochDrainage(state, flow);
        var exits = new int[lattice.size];
        Arrays.fill(exits, -1);
        flow.exitScratch = exits;
        var coordinator = Thread.currentThread();
        var cancelled = new CancellationException("unfinished outlet tree");
        var control = new LiveSolveControl() {
            @Override public int checkpoint(boolean await) {
                if (Thread.currentThread() != coordinator && exits[first] >= 0 && exits[last] < 0) {
                    assertFalse(await);
                    throw cancelled;
                }
                return 2;
            }
            @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
        };
        // Dispatch the single chunk on a worker. Scheduler probes must not trigger the test's cancellation.
        try (var rows = new RowParallel(2, null, SolveControl.NONE)) {
            var engine = new RegularDrainage(input, 0, state, topology, height, rows, control);
            var key = new Round6Contracts.EpochKey("ports", 30, 30);
            var snapshot = engine.solve(key, input.surface().bind(state, topology), rows, 0);
            var regular = RegularPorts.borrow(snapshot, state, flow, rows, new int[FlowRouting.CHUNKS]);
            assertNotNull(regular);
            assertSame(cancelled, assertThrows(CancellationException.class, () ->
                AdaptiveMaterialRouting.project(snapshot, source, state, flow, i -> height[i], control,
                    AdaptiveMaterialRouting.Lease.NONE, regular)));
            assertEquals(first, exits[first]);
            assertEquals(-1, exits[last]);
        }
    }
}
