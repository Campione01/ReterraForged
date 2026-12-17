package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;

class EpochWorkspaceLeaseTest {
    private static final int WIDTH = 69, HEIGHT = 9, NODES = WIDTH * HEIGHT;
    private static final long PROJECTION = AdaptiveMaterialRouting.projectionBytes(NODES, 1);
    private static final long RECEIPT = AdaptiveMaterialRouting.sedimentBytes(1);
    private static final long COLUMN = 2_528;

    // The two selected interfaces lead to another owned leaf at x=32 and to
    // the sea at x=64. Only the first can project onto the eastward slope.
    private static final class Strip implements Source {
        @Override public Coverage coverage(Bounds box) {
            long sea = (long) Math.max(0, box.x1() - Math.max(64, box.x0())) * (box.z1() - box.z0());
            return new Coverage(box.area() - sea, sea, 0, 0);
        }
        @Override public boolean needsRefinement(Bounds box, int spacing, Coverage coverage) { return spacing > 4; }
        @Override public Site exactSample(int x, int z) {
            if (x >= 64) return new Site(x, z, new Sample(0, 0), Kind.SEA, Round6Contracts.Terminal.SEA, 1);
            return new Site(x, z, new Sample(64 - x, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
        }
        @Override public Crossing crossing(Leaf from, Leaf to) {
            int x = to.bounds().x0();
            return x < from.bounds().x0() ? null : new Crossing(x - 1, 4, x, 4, 0, true);
        }
    }

    private static HydrologyInput input(Owner owner) {
        var strip = new Strip();
        var domain = new Domain(new Bounds(0, 4, 68, 8), new Profile(128, 32, 4), strip, 128, owner);
        var adaptive = new AdaptiveEpochInput("lease", domain, (state, topology) -> {
            if (topology.key().epoch() == 0) owner.bootstrap = (EpochDrainage) topology;
            if (owner.builds == 2) assertEquals(5 * COLUMN, owner.overlap, "previous surface survives until bind");
            return leaf -> leaf.site().base();
        }, null, 16);
        var parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
            .set("strength", "0").set("diffusion", "0").set("sediment", "false").set("alluviumMax", "0")
            .set("captureBudget", "0").set("hillslopeRhoMax", "0").build();
        float[] base = new float[NODES], driver = new float[NODES];
        byte[] kind = new byte[NODES], owned = new byte[NODES];
        Arrays.fill(driver, 1f);
        for (int z = 1; z < HEIGHT - 1; z++) {
            for (int x = 1; x < WIDTH - 1; x++) {
                int node = z * WIDTH + x;
                base[node] = WIDTH - x;
                kind[node] = HydrologyInput.LAND;
                owned[node] = 1;
            }
        }
        return new HydrologyInput(0, 0, 1, WIDTH, HEIGHT, 0, base, kind, owned, driver, driver, parameters,
            new ChannelNetwork.Parameters(), new ReadParameters(), owner).withAdaptiveEpoch(adaptive);
    }

    private static ErosionSolver.Result solve(HydrologyInput input) {
        var state = new ErosionState(new Lattice(WIDTH, HEIGHT, 1), input.baseElevation.clone(), input.owned,
            input.erodibility, input.rain, 0);
        state.configureEpoch(input, input.nodeKind);
        return ErosionSolver.run(state, input.erosion, null, input.control, null, true, 0, input.adaptiveEpoch,
            null, false, 0);
    }

    private static final class Refused extends RuntimeException {}

    private static final class Owner implements SolveControl, ErosionSolver.MaterialLease, StagedAdmission {
        final Refused refusal = new Refused();
        boolean failReservation, failRebuild, rebuilding, restored, declineBelt;
        int opened, closed, resumes, validations, builds;
        long stack, saddles, material, overlap, belt, firstGraph;
        EpochDrainage bootstrap;
        ErosionSolver.ProposalBudget held;

        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {
            if (!stage.equals("erosion") || fraction != 0) return;
            // A loaded entry forces begin() to allocate a snapshot. The first
            // reservation must still see the projection alone.
            var entry = bootstrap.materialPorts();
            assertEquals(1, entry.size());
            entry.transfer(entry.donor(0), entry.receiver(0), 0.125);
            bootstrap = null;
        }
        @Override public int donorBound(int nodes) { return 1; }

        @Override public void reserveTopology(long bytes) {
            assertEquals(0, overlap);
            assertEquals(1, builds);
            assertEquals(PROJECTION + RECEIPT, material);
            overlap = bytes;
        }

        @Override public void releaseTopology() {
            assertEquals(5 * COLUMN, overlap);
            overlap = 0;
        }

        @Override public FlowRouting.Lease stackLease() {
            return new FlowRouting.Lease() {
                @Override public void allocated(long bytes) { stack += bytes; }
                @Override public void retire(long bytes) { stack -= bytes; }
            };
        }

        @Override public EpochDrainage.SaddleLease saddleLease() {
            return new EpochDrainage.SaddleLease() {
                @Override public int inMemoryPages() { return 1; }
                @Override public void reserve(long bytes) {
                    if (held != null && failRebuild && !rebuilding) {
                        rebuilding = true;
                        throw refusal;
                    }
                    if (rebuilding) {
                        assertNotNull(held, "rollback released before rebuilding");
                        restored = true;
                    }
                    if (saddles == 0) builds++;
                    saddles += bytes;
                    if (held != null) assertTrue(saddles <= held.saddles());
                }
                @Override public void release(long bytes) {
                    saddles -= bytes;
                    assertTrue(saddles >= 0);
                }
            };
        }

        @Override public void allocated(long bytes) { material += bytes; }
        @Override public void retire(long bytes) { material -= bytes; }

        @Override public void admitStage(long total, long resident, long live, Allocation allocation, long increment, IndexCost index) {
            assertEquals(0, overlap);
            if (held != null) {
                assertEquals(held.previous() + held.snapshot(), material);
                if (opened == 1) {
                    if (firstGraph == 0) firstGraph = live;
                    assertEquals(firstGraph, live);
                } else {
                    // No terrain changes. All reusable columns have reached
                    // capacity, and only the first epoch had a nonzero load.
                    assertEquals(held.live() + held.bankLive() + stack + material, live);
                    assertEquals(firstGraph - 48, live);
                }
            }
            if (allocation != Allocation.RESUME) return;
            resumes++;
            if (builds == 2) {
                assertEquals(RECEIPT, material);
                belt = Math.addExact(stack, increment);
                if (declineBelt) throw refusal;
                return;
            }
            if (increment != Long.MAX_VALUE) {
                assertNotNull(held);
                assertEquals(ErosionSolver.validationIncrement(NODES, 0, held.pits() > 0)
                    + PROJECTION + held.sediment() - stack, increment);
                validations++;
            }
        }

        @Override public void reserveRollback(ErosionSolver.ProposalBudget budget) {
            assertNull(held);
            if (opened == 0) assertEquals(3, resumes, "construction, base and bootstrap must have returned");
            assertTrue(stack > 0 && saddles > 0);
            assertEquals(PROJECTION, material);
            assertEquals(material, budget.previous());
            assertEquals(PROJECTION, budget.replacement());
            assertEquals(opened == 0 ? 48 : 0, budget.snapshot());
            assertEquals(FlowRouting.stackGrowthBytes(NODES), budget.stack());
            assertEquals(EpochDrainage.saddlePeakBytes(NODES, 1), budget.saddles());
            assertEquals(opened == 14 ? RECEIPT : 0, budget.sediment());
            assertEquals(opened == 14 ? PitCheck.workspace(NODES) : 0, budget.pits());
            assertTrue(budget.rollback() >= budget.bankLive());
            assertEquals(budget.stack() + budget.saddles() + budget.flood() + budget.restore(), budget.abortBytes());
            assertTrue(budget.increment() >= budget.abortBytes() + budget.rollback() + PROJECTION);
            assertEquals(budget.live() + budget.increment(), budget.total());
            if (failReservation) throw refusal;
            held = budget;
            opened++;
        }

        @Override public void releaseRollback() {
            assertNotNull(held);
            assertTrue(saddles > 0 && stack > 0);
            assertEquals(PROJECTION + held.sediment(), material);
            if (failRebuild) assertTrue(restored);
            held = null;
            closed++;
        }

        void assertReleased() {
            assertNull(held);
            assertEquals(opened, closed);
            assertEquals(0, stack);
            assertEquals(0, saddles);
            assertEquals(0, material);
            assertEquals(0, overlap);
        }
    }

    @Test
    void captureCoversDensePagesSparseTailsAndThePreviousDatum() {
        var grid = new Lattice(129, 129, 1);
        int n = grid.size; // one full rollback page and a 257-node tail
        var state = new ErosionState(grid, new float[n], new byte[n], new float[n], new float[n], 0);
        state.epochWriteMask = new EpochWriteMask();
        state.floorRecord = new FloorRecord(n, 15);
        state.corridor = new byte[n];
        state.alluvium = new float[n];
        state.supply = new float[n];
        state.deposited = new float[n];
        state.lakeBedFill = new float[n];
        state.seaFill = new float[n];
        state.minElevation = new float[n];
        for (int i = 0; i < n; i++) {
            state.lakeBedFill[i] = state.seaFill[i] = state.minElevation[i] = 1;
            state.lastDrop[i] = state.alluvium[i] = state.supply[i] = state.deposited[i] = 1;
            state.floorRecord.put(i, 1, i, 1);
            assertTrue(state.preserveSubmergedBed(i, 1, 0));
        }
        var bank = new AdaptiveMemoryProjection.RollbackBank(true);
        var tx = new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(grid)),
            ErosionParameters.builder().build(), SolveControl.NONE, new boolean[n]);
        var first = bank.budget(state, tx, null, 0, 0, 1, true, false, false);
        assertEquals(1_167_990, first.rollback());
        assertEquals(586_476_224L, AdaptiveMemoryProjection.rollbackArrays(9_604_161));
        assertEquals(485_914_256L, AdaptiveMemoryProjection.rollbackArrays(7_956_745));
        assertEquals(298_448_720L, 654_312_112L - (4 * 48L + EpochRollbackPages.maximumBytes(9_604_161)));
        assertEquals(356_704, first.flood());
        assertEquals(66_608, first.restore());
        assertEquals(26_064, first.masks());
        assertEquals(0, first.pits());
        tx.begin(new Round6Contracts.EpochKey("dense", 15, 1), new SedimentTransport.Report(), true);
        assertTrue(tx.retainedRollbackBytes() > first.bankLive());
        assertTrue(tx.retainedRollbackBytes() < first.rollback());
        tx.commit();
        var next = bank.budget(state, tx, null, 0, 0, 1, false, false, false);
        assertEquals(tx.retainedRollbackBytes(), next.bankLive());
        assertEquals(first.rollback() + 2 * 66_608, next.rollback(), "old substrate still live while copying the new one");
    }

    private static final int PAGE = 16_384, FRAME = 13 * PAGE + 12;
    private static final int FLOOR_NODES = 769 * 769;
    private static final long SAVED_GROUND = 4L * FLOOR_NODES + 37 * Long.BYTES;
    private static final Round6Contracts.EpochKey KEY = new Round6Contracts.EpochKey("pages", 15, 1);

    private static int rawHeight(int i) {
        return switch (i % 4) {
            case 0 -> Integer.MIN_VALUE; // negative zero
            case 1 -> 0x7fc00001 | i; // noncanonical quiet NaN
            case 2 -> i + 1; // subnormal
            default -> 0x7f800000;
        };
    }

    @Test
    void sparsePagesSearchAndRestoreOnlyLiveRawBits() {
        int n = 2 * PAGE + 37;
        for (float empty : new float[]{0f, Float.NEGATIVE_INFINITY}) {
            var sparse = new EpochRollbackPages.SparseLayer(n, empty);
            float[] source = new float[n], restored = new float[n];
            Arrays.fill(source, empty);
            sparse.save(source, SolveControl.NONE);
            assertEquals(0, sparse.payload());
            for (int i = 0; i < n; i++) {
                if (i % (PAGE / 2) != 0) source[i] = Float.intBitsToFloat(rawHeight(i));
            }
            for (int pass = 0; pass < 2; pass++) {
                sparse.save(source, SolveControl.NONE);
                assertEquals(8L * (pass == 0 ? n : PAGE), sparse.payload());
                sparse.restore(restored);
                for (int i = 0; i < n; i++) {
                    int bits = Float.floatToRawIntBits(source[i]);
                    assertEquals(bits, Float.floatToRawIntBits(sparse.at(i)));
                    assertEquals(bits, Float.floatToRawIntBits(restored[i]));
                }
                Arrays.fill(source, empty);
                source[n - 1] = -0f;
            }
            sparse.save(null, SolveControl.NONE);
            assertEquals(0, sparse.payload());
            assertEquals(empty, sparse.at(n - 1));
        }
    }

    private static final class Store implements SolveControl, EpochRollbackPages.Provider {
        long requested;
        int offers, closes, reads, writes;
        int corrupt = -1, cancelAfter = -1;
        boolean unavailable, cancelled, truncate;
        RuntimeException writeFailure, readFailure, closeFailure;

        @Override public boolean cancelled() { return cancelled; }
        @Override public void progress(String stage, double fraction) {}

        @Override public EpochRollbackPages.Segment openRollback(long bytes) {
            offers++;
            requested = bytes;
            if (unavailable) return null;
            return new EpochRollbackPages.Segment() {
                final byte[] file = new byte[Math.toIntExact(bytes)];
                boolean closed;

                @Override public void write(long offset, ByteBuffer data) {
                    assertFalse(closed);
                    assertEquals(FRAME, data.remaining());
                    if (++writes == 2 && writeFailure != null) throw writeFailure;
                    data.get(file, Math.toIntExact(offset), FRAME);
                    if (writes == cancelAfter) cancelled = true;
                }

                @Override public void read(long offset, ByteBuffer data) {
                    assertFalse(closed);
                    assertFalse(Thread.currentThread().isInterrupted());
                    reads++;
                    if (readFailure != null) throw readFailure;
                    if (corrupt >= 0) file[corrupt] ^= 1;
                    data.put(file, Math.toIntExact(offset), truncate ? FRAME - 1 : FRAME);
                }

                @Override public void close() {
                    assertFalse(closed);
                    closed = true;
                    closes++;
                    if (closeFailure != null) throw closeFailure;
                }
            };
        }
    }

    private static ErosionState floors() {
        var grid = new Lattice(769, 769, 1);
        int n = grid.size;
        var state = new ErosionState(grid, new float[n], new byte[n], new float[n], new float[n], 0);
        state.floorRecord = new FloorRecord(n, 255);
        // 32 hot pages, four cold pages, gaps across boundaries and 768 tail entries.
        for (int i = 0; i < n; i++) {
            if (i % 769 != 0) state.floorRecord.put(i, Float.intBitsToFloat(rawHeight(i)), n - i, i % 255 + 1);
        }
        return state;
    }

    private static EpochTransaction transaction(ErosionState state, SolveControl control) {
        return new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(state.lattice)),
            ErosionParameters.builder().build(), control, null);
    }

    private static void verifyFloors(FloorRecord floors) {
        for (int i = 0; i < FLOOR_NODES; i++) {
            boolean present = i % 769 != 0;
            assertEquals(present ? i % 255 + 1 : 0, floors.step(i));
            assertEquals(present ? FLOOR_NODES - i : 0, floors.floorSource[i]);
            assertEquals(present ? rawHeight(i) : 0, Float.floatToRawIntBits(floors.floorZ[i]));
        }
    }

    @Test
    void cancelledEpochRestoresEveryFloorAndGapWithOrWithoutTheLease() {
        for (boolean unavailable : new boolean[]{true, false}) {
            var store = new Store();
            store.unavailable = unavailable;
            var state = floors();
            var tx = transaction(state, store);
            tx.begin(KEY, new SedimentTransport.Report(), false);
            assertEquals(1, store.offers);
            assertEquals(4L * FRAME, store.requested);
            assertEquals(unavailable ? 0 : 4, store.writes);
            assertEquals(SAVED_GROUND + (unavailable ? 13L * FLOOR_NODES : 33L * 13 * PAGE + FRAME), tx.retainedRollbackBytes());
            for (int i = 0; i < FLOOR_NODES; i++) state.floorRecord.put(i, 2f, -1, 2);
            store.cancelled = true;
            var primary = assertThrows(CancellationException.class, tx::commit);
            Thread.currentThread().interrupt();
            try {
                tx.abort(primary);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
            assertEquals(0, primary.getSuppressed().length);
            assertEquals(unavailable ? 0 : 4, store.reads);
            assertEquals(unavailable ? 0 : 1, store.closes);
            assertEquals(0, tx.retainedRollbackBytes());
            verifyFloors(state.floorRecord);
        }
    }

    @Test
    void onlyAFullColdPageOpensTheLeaseAndCommitNeverReadsIt() {
        var store = new Store();
        var state = floors();
        var full = state.floorRecord;
        state.floorRecord = new FloorRecord(FLOOR_NODES, 15);
        for (int i = 0; i < 33 * PAGE - 1; i++) state.floorRecord.put(i, 1, i, 1);
        var tx = transaction(state, store);
        tx.begin(KEY, new SedimentTransport.Report(), false);
        tx.commit();
        assertEquals(0, store.offers);
        state.floorRecord.put(33 * PAGE - 1, 1, 7, 1);
        tx.begin(KEY, new SedimentTransport.Report(), false);
        assertEquals(1, store.writes);
        tx.commit();
        assertEquals(1, store.closes);
        state.floorRecord = full;
        tx.begin(KEY, new SedimentTransport.Report(), false);
        tx.commit();
        assertEquals(2, store.closes);
        assertEquals(0, store.reads);
        assertEquals(SAVED_GROUND + 33L * 13 * PAGE, tx.retainedRollbackBytes());
        state.floorRecord = null;
        tx.begin(KEY, new SedimentTransport.Report(), false);
        assertEquals(SAVED_GROUND, tx.retainedRollbackBytes());
        tx.commit();
    }

    @Test
    void partialCaptureCancellationOrFailureClosesWithoutReplaying() {
        for (int mode = 0; mode < 3; mode++) {
            var store = new Store();
            var state = floors();
            var tx = transaction(state, store);
            if (mode == 0) store.cancelAfter = 1;
            else {
                store.writeFailure = new Refused();
                store.closeFailure = mode == 1 ? new Refused() : store.writeFailure;
            }
            var failure = assertThrows(RuntimeException.class, () -> tx.begin(KEY, new SedimentTransport.Report(), false));
            if (mode == 0) assertInstanceOf(CancellationException.class, failure);
            else assertSame(store.writeFailure, failure);
            assertEquals(mode == 1 ? 1 : 0, failure.getSuppressed().length);
            if (mode == 1) assertSame(store.closeFailure, failure.getSuppressed()[0]);
            tx.abort(failure);
            assertEquals(mode == 0 ? 1 : 2, store.writes);
            assertEquals(0, store.reads);
            assertEquals(1, store.closes);
            assertEquals(0, tx.retainedRollbackBytes());
            verifyFloors(state.floorRecord);
            store.cancelled = false;
            store.closeFailure = null;
            tx.begin(KEY, new SedimentTransport.Report(), false);
            tx.commit();
            assertEquals(2, store.closes);
        }
    }

    @Test
    void corruptOrShortFloorPagesAreRejectedAndClosed() {
        for (int offset : new int[]{0, 4, 8, 12, FRAME - 1, -1}) {
            var store = new Store();
            var tx = transaction(floors(), store);
            tx.begin(KEY, new SedimentTransport.Report(), false);
            store.corrupt = offset;
            store.truncate = offset < 0;
            var failure = assertThrows(IllegalStateException.class, tx::rollback);
            assertEquals("invalid rollback page 1", failure.getMessage());
            assertEquals(1, store.closes);
            assertEquals(0, tx.retainedRollbackBytes());
        }
    }

    @Test
    void abortKeepsReadAndCloseFailuresUnderTheInitiatingFailure() {
        var store = new Store();
        var tx = transaction(floors(), store);
        tx.begin(KEY, new SedimentTransport.Report(), false);
        store.readFailure = new Refused();
        store.closeFailure = new Refused();
        var primary = new CancellationException();
        tx.abort(primary);
        assertArrayEquals(new Throwable[]{store.readFailure}, primary.getSuppressed());
        assertArrayEquals(new Throwable[]{store.closeFailure}, store.readFailure.getSuppressed());
        assertEquals(1, store.closes);
        assertEquals(0, tx.retainedRollbackBytes());
        tx.begin(KEY, new SedimentTransport.Report(), false);
        assertSame(store.closeFailure, assertThrows(Refused.class, tx::commit));
        tx.rollback();
        assertEquals(2, store.closes);
    }

    @Test
    void beltRebuildStartsAfterThePriorSaddlesRetireAndKeepsTheDetachedReceipt() {
        var owner = new Owner();
        var in = input(owner);
        var result = solve(in);
        assertEquals(15, owner.closed);
        assertEquals(15, owner.validations);
        assertEquals(0, owner.saddles);
        assertEquals(1, owner.builds);
        assertEquals(1, result.adaptiveSediment.size());
        assertEquals(PROJECTION + RECEIPT, owner.material);
        ErosionSolver.routeAfterBelt(result, in.erosion, in, false);
        assertEquals(2, owner.builds);
        assertEquals(FlowRouting.stackGrowthBytes(NODES) + PROJECTION + COLUMN, owner.belt);
        assertEquals(0, owner.saddles);
        assertEquals(PROJECTION + RECEIPT, owner.material);
        result.releaseMaterial();
        result.releaseMaterial();
        assertTrue(result.adaptiveSediment.isEmpty());
        assertNull(result.routing.materialPorts);
        owner.assertReleased();
    }

    @Test
    void beltAdmitsTheSecondPitCheckBeforeReplacingTheProjection() {
        var owner = new Owner();
        var in = input(owner);
        var result = solve(in);
        owner.declineBelt = true;
        assertSame(owner.refusal, assertThrows(Refused.class, () -> ErosionSolver.routeAfterBelt(result, in.erosion, in, true)));
        assertEquals(527_536, PitCheck.workspace(NODES));
        assertEquals(FlowRouting.stackGrowthBytes(NODES) + PROJECTION + 527_536, owner.belt);
        owner.assertReleased();
    }

    @Test
    void publicationReturnsAllColumnsAfterTheChannelReader() {
        var owner = new Owner();
        var published = HydrologySolver.solveForPublication(input(owner));
        assertEquals(15, owner.validations);
        assertTrue(published.solve.adaptiveSediment.isEmpty());
        assertNull(published.solve.routing.materialPorts);
        owner.assertReleased();
    }

    @Test
    void declinedReservationNeverOpensOrReturnsAProposal() {
        var owner = new Owner();
        owner.failReservation = true;
        assertSame(owner.refusal, assertThrows(Refused.class, () -> solve(input(owner))));
        assertEquals(0, owner.opened);
        owner.assertReleased();
    }

    @Test
    void failedRebuildKeepsItsReservationThroughRollback() {
        var owner = new Owner();
        owner.failRebuild = true;
        assertSame(owner.refusal, assertThrows(Refused.class, () -> solve(input(owner))));
        assertTrue(owner.restored);
        assertEquals(1, owner.closed);
        owner.assertReleased();
    }
}
