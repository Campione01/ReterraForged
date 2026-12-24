package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;

class MaterialProjectionStorageTest {
    private static final int DONORS = 257, WEST = -32 * (DONORS + 1), NORTH = -4;
    private static final int WIDTH = 2 - WEST, NODES = WIDTH * 4;
    private static final Round6Contracts.EpochKey START = new Round6Contracts.EpochKey("projection", 15, 0);
    private static final Strip CHANNEL = new Strip(WEST, 0, false);

    // Every eighth four-block leaf ends at a port. The final port leads to a terminal. When mixed, every other port, from the
    // first one on, leaves from the second row of blocks.
    private record Strip(int west, int sea, boolean separate, boolean mixed) implements Source {
        Strip(int west, int sea, boolean separate) { this(west, sea, separate, false); }

        AdaptiveDrainage drainage() {
            var bounds = new Bounds(west, NORTH, sea + 4, NORTH + 4);
            return new AdaptiveDrainage(new Domain(bounds, new Profile(128, 32, 4), this, 4096), SolveControl.NONE);
        }

        private boolean water(int x) { return x >= sea || separate && (x & 31) < 4; }

        @Override public Coverage coverage(Bounds box) {
            long wet = 0;
            for (int x = box.x0(); x < box.x1(); x++) {
                if (water(x)) wet += box.z1() - box.z0();
            }
            return new Coverage(box.area() - wet, wet, 0, 0);
        }

        @Override public boolean needsRefinement(Bounds box, int spacing, Coverage coverage) { return spacing > 4; }

        @Override public Site exactSample(int x, int z) {
            if (water(x)) {
                long outlet = (1L << 57) + (x - west) / 4;
                return new Site(x, z, new Sample(0f, 0), Kind.SEA, Terminal.SEA, outlet);
            }
            return new Site(x, z, new Sample(sea - x, 1.0 / (2 - x)), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            int x = to.bounds().x0();
            if (x < from.bounds().x0()) return null;
            int cut = (x - west) / 32;
            boolean fixed = (cut & 1) == 0 || to.site().terminal() != Terminal.NONE;
            int row = mixed && (cut & 1) != 0 ? NORTH + 1 : NORTH;
            return new Crossing(x - 1, row, x, NORTH + (cut % 3 == 2 ? 0 : 1), fixed ? -0.0f : 0.25f, fixed);
        }
    }

    private static final class Grid {
        final FlowRouting flow;
        final ErosionState state;

        Grid() {
            var lattice = new Lattice(WIDTH, 4, 1);
            flow = new FlowRouting(lattice);
            flow.exitScratch = new int[NODES];
            var land = new byte[NODES];
            var ground = new float[NODES];
            var driver = new float[NODES];
            Arrays.fill(driver, 1);
            int root = 2 * WIDTH - 1;
            flow.stack[flow.stackSize++] = root;
            flow.receiver[root] = -1;
            for (int col = WIDTH - 2; col >= 1; col--) {
                int node = WIDTH + col;
                land[node] = land[node + WIDTH] = 1;
                ground[node] = ground[node + WIDTH] = WIDTH - col;
                // At every third cut the diagonal fails the strict descent check.
                if ((col - 1) % 96 == 0) ground[node + WIDTH] += 1;
                flow.receiver[node] = flow.receiver[node + WIDTH] = node + 1;
                flow.direction[node + WIDTH] = 7;
                flow.stack[flow.stackSize++] = node;
                flow.stack[flow.stackSize++] = node + WIDTH;
            }
            state = new ErosionState(lattice, ground, land, driver, driver, 0);
            state.epochOriginX = WEST - 1;
            state.epochOriginZ = NORTH - 1;
        }

        AdaptiveMaterialRouting project(Snapshot snapshot, Strip source, SolveControl control) {
            return AdaptiveMaterialRouting.project(snapshot, source, state, flow, i -> state.z[i], control);
        }
    }

    private static final class Account implements SolveControl, AdaptiveMaterialRouting.Lease {
        long pending, live, peak;
        boolean refuseGrowth, cancel;

        @Override public boolean cancelled() { return cancel && live > 0; }
        @Override public void progress(String stage, double fraction) {}

        @Override public void reserveRequired(long bytes) {
            assertTrue(bytes > 0);
            assertEquals(0, pending);
            if (refuseGrowth && live > 0) throw new IllegalStateException("page refused");
            pending = bytes;
        }

        @Override public void allocated(long bytes) {
            assertEquals(pending, bytes);
            pending = 0;
            live += bytes;
            peak = Math.max(peak, live);
        }

        @Override public void retire(long bytes) {
            assertTrue(bytes > 0 && bytes <= live);
            live -= bytes;
        }
    }

    private static void assertBits(double expected, double actual) {
        assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
    }

    private static void assertPort(Port expected, Port actual) {
        assertEquals(expected, actual);
        assertEquals(Float.floatToRawIntBits(expected.crossing().elevation()), Float.floatToRawIntBits(actual.crossing().elevation()));
        assertEquals(Float.floatToRawIntBits(expected.passHeight()), Float.floatToRawIntBits(actual.passHeight()));
        assertBits(expected.weightedArea(), actual.weightedArea());
    }

    @Test
    void orderedRowsAndPublishedSedimentMatchTheOriginalPortsAndTransferArithmetic() {
        var account = new Account();
        var snapshot = CHANNEL.drainage().solveBase(START);
        var grid = new Grid();
        var ports = grid.project(snapshot, CHANNEL, account);
        assertEquals(DONORS + 1, snapshot.ports().size());
        assertEquals(DONORS, ports.size());
        assertEquals(86, ports.changed());
        assertEquals(1, ports.fallback());
        assertNull(ports.snapshot(account));
        var emptyLoads = ports.transfers();
        var expected = new double[DONORS];
        double total = 0;
        for (int row = 0; row < DONORS; row++) {
            // In this forest each port has exactly one candidate donor. The old ordered list
            // selected the nearest admissible east or southeast receiver, then accumulated in place.
            int cut = row + 1;
            int donor = WIDTH + cut * 32;
            int direction = cut % 3 == 1 ? 1 : 0;
            int receiver = donor + 1 + direction * WIDTH;
            var port = snapshot.ports().get(row);
            assertEquals(WEST + cut * 32, port.crossing().toX());
            assertPort(port, ports.transfer(row).port());
            assertEquals(donor, ports.donor(row));
            assertEquals(receiver, ports.receiver(row));
            assertEquals(direction, ports.direction(row));
            assertBits(cut % 3 == 0 ? 1 : 0, ports.distance(row));
            assertEquals(receiver, grid.flow.receiver[donor]);
            assertEquals(direction, grid.flow.direction[donor]);
            ports.transfer(donor, receiver + 1, Double.MAX_VALUE);
            for (double delta : new double[]{cut / 7.0, 0.125, -0.1}) {
                ports.transfer(donor, receiver, delta);
                expected[row] += delta;
            }
            total += expected[row];
        }
        ports.transfer(-1, 0, 1);
        ports.transfer(NODES, 0, 1);
        assertBits(total, ports.transported());
        var saved = ports.snapshot(account);
        var published = ports.sediment(account);
        var transfers = ports.transfers();
        assertThrows(UnsupportedOperationException.class, published::clear);
        assertThrows(UnsupportedOperationException.class, transfers::clear);
        assertEquals(DONORS, saved.length);
        ports.zero();
        assertBits(0.0, ports.transported());
        ports.transfer(ports.donor(0), ports.receiver(0), 1.25);
        ports.restore(saved);
        assertBits(total, ports.transported());
        for (int row = 0; row < DONORS; row++) {
            assertBits(0.0, emptyLoads.get(row).cubicBlocks());
            assertBits(expected[row], saved[row]);
            assertBits(expected[row], ports.transfer(row).cubicBlocks());
        }
        ports.restore(null);
        assertBits(0.0, ports.transported());
        ports.retire();
        for (int row = 0; row < DONORS; row++) {
            var result = published.get(row);
            var old = transfers.get(row);
            assertPort(snapshot.ports().get(row), result.port());
            assertPort(result.port(), old.port());
            assertEquals(old.donor(), result.donor());
            assertEquals(old.receiver(), result.receiver());
            assertBits(expected[row], result.cubicBlocks());
            assertBits(expected[row], old.cubicBlocks());
        }
        AdaptiveMaterialRouting.retireSnapshot(saved, account);
        AdaptiveMaterialRouting.retireSediment(published, account);
        assertEquals(0, account.live);
    }

    @Test
    void everyLoadReachesTheRowOfItsDonorAlsoWhenALaterPortHasTheSmallerDonor() {
        var account = new Account();
        var source = new Strip(WEST, 0, false, true);
        var ports = new Grid().project(source.drainage().solveBase(START), source, account);
        assertEquals(DONORS, ports.size());
        int smaller = 0;
        for (int row = 0; row < DONORS; row++) {
            if (row > 0 && ports.donor(row) < ports.donor(row - 1)) smaller++;
            ports.transfer(ports.donor(row), ports.receiver(row), row + 1);
        }
        assertEquals(DONORS / 2, smaller);
        for (int row = 0; row < DONORS; row++) assertBits(row + 1, ports.transfer(row).cubicBlocks());
        ports.retire();
        assertEquals(0, account.live);
    }

    @Test
    void previousDonorsSurviveZeroPortsTerminalOnlyAndASecondSolve() {
        var account = new Account();
        var drainage = CHANNEL.drainage();
        var base = drainage.solveBase(START);
        var grid = new Grid();
        var old = grid.project(base, CHANNEL, account);
        old.transfer(old.donor(256), old.receiver(256), 0.125);
        var saved = old.snapshot(account);
        var published = old.sediment(account);
        // The index of 517 words and the rows of two pages, 130 eight-byte references, and two full pages including the unused tail.
        long projection = 32L + 6_240L + 2_080L + 1_072L + 2 * 22_560L;
        long snapshot = 2_096L, sediment = 48L + 20_512L + 112L;
        assertEquals(projection, old.bytes());
        assertEquals(projection, AdaptiveMaterialRouting.projectionBytes(NODES, DONORS));
        assertEquals(snapshot, AdaptiveMaterialRouting.snapshotBytes(DONORS));
        assertEquals(sediment, AdaptiveMaterialRouting.sedimentBytes(published));
        for (var source : new Strip[]{new Strip(-24, -4, false), new Strip(WEST, 0, true)}) {
            var current = source.drainage().solveBase(START);
            int count = source.separate() ? DONORS + 1 : 0;
            assertEquals(count, current.ports().size());
            for (var port : current.ports()) assertEquals(Terminal.SEA, current.terminal(port.to()));
            var none = grid.project(current, source, account);
            assertEquals(count, none.fallback());
            assertEquals(0, none.size());
            assertEquals(0L, none.bytes());
            assertTrue(none.sediment(account).isEmpty());
            none.retire();
            assertEquals(projection + snapshot + sediment, account.live);
        }
        var next = drainage.solve(new Round6Contracts.EpochKey("projection", 15, 1), new Surface() {
            @Override public Sample sample(Leaf leaf) {
                var base = leaf.site().base();
                return new Sample(base.elevation() + 1, base.runoff() * 1.25);
            }
            @Override public float passHeight(Leaf from, Leaf to, Crossing crossing) { return 0.5f; }
        });
        var replacement = grid.project(next, CHANNEL, account);
        assertEquals(DONORS, replacement.size());
        assertEquals(2 * projection + snapshot + sediment, account.peak);
        assertEquals(account.live, account.peak);
        assertNotEquals(old.transfer(0).port().weightedArea(), replacement.transfer(0).port().weightedArea());
        assertPort(next.ports().get(0), replacement.transfer(0).port());
        assertPort(base.ports().get(0), published.get(0).port());
        replacement.retire();
        old.restore(saved);
        assertBits(0.125, old.transported());
        old.retire();
        AdaptiveMaterialRouting.retireSnapshot(saved, account);
        AdaptiveMaterialRouting.retireSediment(published, account);
        assertEquals(0, account.live);
    }

    @Test
    void captureUsesTheGrantedSnapshotDecisionAndKeepsExactCancellation() {
        var owner = new Account();
        var grid = new Grid();
        var ports = grid.flow.materialPorts = grid.project(CHANNEL.drainage().solveBase(START), CHANNEL, owner);
        var topology = new EpochDrainage(grid.state, grid.flow);
        var tx = new EpochTransaction(grid.state, topology, ErosionParameters.builder().build(), owner, null);
        var bank = new AdaptiveMemoryProjection.RollbackBank(grid.state);
        var key = new Round6Contracts.EpochKey("projection", 15, 1);
        ports.transfer(ports.donor(0), ports.receiver(0), 0.125);
        var loaded = bank.budget(tx, topology, ports, 0, DONORS, 1, 1, false, false, false);
        assertEquals(2_096, loaded.snapshot());
        tx.begin(key, new SedimentTransport.Report(), false, loaded);
        assertEquals(ports.bytes() + loaded.snapshot(), owner.live);
        ports.transfer(ports.donor(256), ports.receiver(256), -0.125);
        tx.commit();

        var cancelled = bank.budget(tx, topology, ports, 0, DONORS, 1, 1, false, false, false);
        assertEquals(0, cancelled.snapshot());
        tx.begin(key, new SedimentTransport.Report(), false, cancelled);
        assertEquals(ports.bytes(), owner.live);
        tx.commit();

        // Force a positive grant for the same cancelling rows. A second sum
        // inside capture would skip the authorised copy and lose both loads.
        tx.begin(key, new SedimentTransport.Report(), false, loaded);
        assertEquals(ports.bytes() + loaded.snapshot(), owner.live);
        tx.rollback();
        assertBits(0.125, ports.transfer(0).cubicBlocks());
        assertBits(-0.125, ports.transfer(256).cubicBlocks());
        ports.retire();
        assertEquals(0, owner.live);
    }

    @Test
    void validationCountsTheEntryBankEvenWithoutAnyNewDonors() {
        var account = new Account();
        var grid = new Grid();
        var flow = new EpochDrainage(grid.state, grid.flow);
        var old = grid.flow.materialPorts = grid.project(CHANNEL.drainage().solveBase(START), CHANNEL, account);
        old.transfer(old.donor(256), old.receiver(256), 0.125);
        var proposal = new EpochTransaction(grid.state, flow, ErosionParameters.builder().build(), account, null);
        var next = new Round6Contracts.EpochKey("projection", 15, 1);
        long projection = 54_544L, saved = 2_096L, receipt = 20_672L;
        long scratch = FlowRouting.stackGrowthBytes(NODES) + 132_160L + 5L * 4_176;
        // A refused volume snapshot leaves no partial borrow and does not retire the entry.
        account.refuseGrowth = true;
        assertThrows(IllegalStateException.class, () -> proposal.begin(next, new SedimentTransport.Report(), false));
        assertEquals(projection, account.live);
        account.refuseGrowth = false;
        proposal.begin(next, new SedimentTransport.Report(), false);
        assertEquals(projection + saved, account.live);
        assertEquals(scratch + projection + saved, ErosionSolver.validationIncrement(NODES, NODES, 0, DONORS, false, false, proposal));
        assertEquals(scratch + projection + saved + receipt,
            ErosionSolver.validationIncrement(NODES, NODES, 258, 0, false, true, proposal));
        assertEquals(scratch + 2 * projection + saved + receipt,
            ErosionSolver.validationIncrement(NODES, NODES, 258, DONORS, false, true, proposal));
        assertEquals(scratch + projection + saved + 30_960,
            ErosionSolver.validationIncrement(NODES, NODES, 1, DONORS, false, false, proposal));
        assertEquals(131_856, ErosionSolver.materialBound(NODES, DONORS, true));
        assertEquals(241_284_816, ErosionSolver.materialBound(9_604_161, 870_175, true));
        assertEquals(88_757_136, ErosionSolver.materialBound(7_956_745, 312_958, true));

        var result = new ErosionSolver.Result();
        old.transfer(old.donor(256), old.receiver(256), 1.0);
        account.refuseGrowth = true;
        assertThrows(IllegalStateException.class, () -> proposal.commit(result, true));
        assertTrue(result.adaptiveSediment.isEmpty());
        proposal.rollback();
        assertEquals(projection, account.live);
        assertBits(0.125, old.transported());

        account.refuseGrowth = false;
        proposal.begin(next, new SedimentTransport.Report(), false);
        proposal.commit(result, true);
        assertEquals(projection + receipt, account.live);
        old.retire();
        assertBits(0.125, result.adaptiveSediment.getLast().cubicBlocks());
        AdaptiveMaterialRouting.retireSediment(result.adaptiveSediment, account);
        assertEquals(0, account.live);
    }

    @Test
    void rejectedGrowthAndCancellationRetireOnlyLivePagesBeforeChangingReceivers() {
        var snapshot = CHANNEL.drainage().solveBase(START);
        for (boolean cancel : new boolean[]{false, true}) {
            var grid = new Grid();
            var before = grid.flow.receiver.clone();
            var account = new Account();
            account.cancel = cancel;
            account.refuseGrowth = !cancel;
            if (cancel) {
                assertThrows(CancellationException.class, () -> grid.project(snapshot, CHANNEL, account));
            } else {
                var failure = assertThrows(IllegalStateException.class, () -> grid.project(snapshot, CHANNEL, account));
                assertEquals("page refused", failure.getMessage());
            }
            assertEquals(AdaptiveMaterialRouting.projectionBytes(NODES, 256), account.peak);
            assertEquals(0, account.pending);
            assertEquals(0, account.live);
            assertArrayEquals(before, grid.flow.receiver);
        }
    }
}
