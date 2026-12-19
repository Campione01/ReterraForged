package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;

class AdaptiveMaterialRoutingTest {
    private static final int SIDE = 35;

    private static final class Slope implements Source {
        @Override public Coverage coverage(Bounds box) {
            int w = Math.min(SIDE - 1, box.x1()) - Math.max(1, box.x0());
            int h = Math.min(SIDE - 1, box.z1()) - Math.max(1, box.z0());
            return new Coverage(w * h, 0, 0, box.area() - w * h);
        }

        @Override public Site exactSample(int x, int z) { throw new AssertionError("unaligned donor"); }
        @Override public Crossing crossing(Leaf from, Leaf to) { throw new AssertionError("native crossing"); }
    }

    private static final class Account implements SolveControl, AdaptiveMaterialRouting.Lease {
        final int cancelAfter;
        int pages;
        long reserved, allocated, retired;

        Account(int cancelAfter) { this.cancelAfter = cancelAfter; }
        @Override public boolean cancelled() { return pages >= cancelAfter; }
        @Override public void progress(String stage, double fraction) {}
        @Override public void reserveRequired(long bytes) { reserved += bytes; }
        @Override public void allocated(long bytes) { allocated += bytes; pages++; }
        @Override public void retire(long bytes) { retired += bytes; }
    }

    @Test
    void cancellationRetiresPartialAndCompleteReservationsBeforeReceiverCommit() {
        var lattice = new Lattice(SIDE, SIDE, 1);
        var flow = new FlowRouting(lattice);
        var land = new byte[lattice.size];
        var height = new float[lattice.size];
        var rain = new float[lattice.size];
        Arrays.fill(rain, 1);
        for (int i = 0; i < lattice.size; i++) {
            height[i] = SIDE - i % SIDE;
            if (!lattice.onBorder(i)) land[i] = 1;
            flow.receiver[i] = land[i] == 0 ? -1 : i + 1;
        }
        // An eastward port at x=3 would straighten this detour within the same outlet tree.
        int donor = SIDE + 3, bend = donor + SIDE + 1;
        flow.receiver[donor] = bend;
        flow.direction[donor] = 1;
        flow.receiver[bend] = donor + 2;
        flow.direction[bend] = 7;
        var state = new ErosionState(lattice, height, land, rain, rain, 0);
        state.regularEvolution = true;
        var source = new Slope();
        var domain = new Domain(new Bounds(0, 0, SIDE, SIDE), new Profile(128, 32, 4), source, lattice.size);
        var input = new AdaptiveEpochInput("slope", domain, (s, f) -> leaf -> leaf.site().base(), null, 16);
        try (var rows = new RowParallel(1)) {
            flow.buildStack(state, rows);
            // Borrow ports only after the engine has attached the solve control to the snapshot.
            var topology = new EpochDrainage(state, flow);
            var engine = new RegularDrainage(input, 0, state, topology, height, rows, SolveControl.NONE);
            var key = new Round6Contracts.EpochKey("slope", 30, 30);
            var snapshot = engine.solve(key, input.surface().bind(state, topology), rows, 0);
            // Eight crossings per interior row need two 256-row pages.
            int ports = snapshot.ports().size();
            assertEquals(8 * (SIDE - 2), ports);
            int[] history = new int[lattice.size];
            Arrays.fill(history, -1);
            var regular = RegularPorts.borrow(snapshot, state, flow, rows, new int[flow.chunkCount], history);
            assertNotNull(regular);
            var receivers = flow.receiver.clone();
            var directions = flow.direction.clone();
            var previous = history.clone();
            for (int page = 1; page <= 2; page++) {
                var account = new Account(page);
                assertThrows(CancellationException.class, () -> AdaptiveMaterialRouting.project(
                    snapshot, source, state, flow, state.z, account, account, regular));
                assertEquals(page, account.pages);
                assertEquals(AdaptiveMaterialRouting.projectionBytes(lattice.size, Math.min(page * 256, ports)),
                    account.allocated);
                assertEquals(account.allocated, account.reserved);
                assertEquals(account.allocated, account.retired);
                assertArrayEquals(receivers, flow.receiver);
                assertArrayEquals(directions, flow.direction);
                assertArrayEquals(previous, history);
            }
            var projection = AdaptiveMaterialRouting.project(snapshot, source, state, flow, state.z,
                SolveControl.NONE, AdaptiveMaterialRouting.Lease.NONE, regular);
            assertEquals(ports, projection.size());
            assertEquals(donor + 1, flow.receiver[donor]);
            projection.retire();
        }
    }
}
