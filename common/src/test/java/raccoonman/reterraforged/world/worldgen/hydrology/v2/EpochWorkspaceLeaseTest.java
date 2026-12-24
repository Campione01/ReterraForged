package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;

@NativeEvolutionFixture
class EpochWorkspaceLeaseTest {
    private static final int WIDTH = 69, HEIGHT = 9, NODES = WIDTH * HEIGHT;
    private static final long PROJECTION = AdaptiveMaterialRouting.projectionBytes(NODES, 1);
    private static final long RECEIPT = AdaptiveMaterialRouting.sedimentBytes(1);
    private static final long COLUMN = 2_528, MASK = 112;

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
                // The pit check of the last epoch comes when the bank has gone.
                assertEquals(held.stack() + Math.max(COLUMN + 5 * MASK, held.pits() == 0 ? 0 : held.pits() - held.bankLive())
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
            assertEquals(FlowRouting.stackGrowthBytes(NODES, 3), budget.stack());
            assertEquals(EpochDrainage.saddlePeakBytes(NODES, 1), budget.saddles());
            assertEquals(opened == 14 ? RECEIPT : 0, budget.sediment());
            assertEquals(opened == 14 ? PitCheck.workspace(NODES) : 0, budget.pits());
            assertTrue(budget.rollback() >= budget.bankLive());
            assertEquals(budget.stack() + budget.saddles() + budget.flood(), budget.abortBytes());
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
        state.supply = new SparseColumn(n, 0f);
        state.deposited = new SparseColumn(n, 0f);
        state.lakeBedFill = new SparseColumn(n, 0f);
        state.seaFill = new SparseColumn(n, 0f);
        state.minElevation = new SparseColumn(n, Float.NEGATIVE_INFINITY);
        for (int i = 0; i < n; i++) {
            state.lakeBedFill.set(i, 1);
            state.seaFill.set(i, 1);
            state.minElevation.set(i, 1);
            state.alluvium[i] = 1;
            for (var layer : new SparseColumn[] {state.lastDrop, state.supply, state.deposited}) layer.set(i, 1);
            state.floorRecord.put(i, 1, i, 1);
            assertTrue(state.preserveSubmergedBed(i, 1, 0));
        }
        var bank = new AdaptiveMemoryProjection.RollbackBank(state);
        assertEquals(0, bank.reach);
        assertEquals(0, bank.land);
        var topology = new EpochDrainage(state, new FlowRouting(grid));
        var tx = new EpochTransaction(state, topology, ErosionParameters.builder().build(), SolveControl.NONE, new boolean[n]);
        var first = bank.budget(tx, topology, null, 0, 0, 1, 1, true, false, false);
        // Every column with all its pages, beside the lake ids, which have none.
        assertEquals(1_186_407, first.rollback());
        assertEquals(587_841_448L, AdaptiveMemoryProjection.rollbackArrays(9_604_161));
        assertEquals(487_043_176L, AdaptiveMemoryProjection.rollbackArrays(7_956_745));
        assertEquals(298_448_720L, 654_312_112L - (4 * 48L + EpochRollbackPages.maximumBytes(9_604_161)));
        // The labels of the chunks, no lake, and of the heap of 1,024 entries only what an account of its columns leaves out.
        assertEquals(3 * 4_128 + 2 * 8_224 + 3 * 32 + 2 * 32, first.flood());
        assertEquals(16_688, first.marks());
        assertEquals(0, first.pits());
        tx.begin(new Round6Contracts.EpochKey("dense", 15, 1), new SedimentTransport.Report(), true);
        assertTrue(tx.retainedRollbackBytes() > first.bankLive());
        assertTrue(tx.retainedRollbackBytes() < first.rollback());
        tx.commit();
        var next = bank.budget(tx, topology, null, 0, 0, 1, 1, false, false, false);
        assertEquals(tx.retainedRollbackBytes(), next.bankLive());
        assertEquals(first.rollback() + 2 * 66_608, next.rollback(), "old substrate still live while copying the new one");
    }

    private static final int PAGE = 16_384, FRAME = 13 * PAGE + 12;
    private static final int FLOOR_NODES = 769 * 769;
    private static final long FLOOR_DIRECTORY = 64 + AdaptiveLeaves.arrayBytes(37L * Long.BYTES);
    // z and the two bitmaps of the empty lastDrop and lake id backups.
    private static final long SAVED_GROUND = 4L * FLOOR_NODES + 4 * 37 * Long.BYTES;
    private static final long FULL_FLOOR_PAGE = 48 + 4 * 32 + 13L * PAGE;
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
            var source = new SparseColumn(n, empty);
            var restored = SparseColumns.of(empty, new float[n]);
            sparse.save(source, SolveControl.NONE);
            long emptyLog = 32 + AdaptiveLeaves.arrayBytes(3L * Long.BYTES);
            assertEquals(emptyLog, sparse.retainedBytes());
            for (int i = 0; i < n; i++) {
                if (i % (PAGE / 2) != 0) source.set(i, Float.intBitsToFloat(rawHeight(i)));
            }
            for (int pass = 0; pass < 2; pass++) {
                sparse.save(source, SolveControl.NONE);
                long full = 32 + 2 * AdaptiveLeaves.arrayBytes(4L * PAGE);
                long tail = 32 + 2 * AdaptiveLeaves.arrayBytes(4L * 37);
                assertEquals(emptyLog + (pass == 0 ? 2 * full + tail : full), sparse.retainedBytes());
                sparse.restore(restored);
                for (int i = 0; i < n; i++) {
                    int bits = Float.floatToRawIntBits(source.get(i));
                    assertEquals(bits, Float.floatToRawIntBits(sparse.at(i)));
                    assertEquals(bits, Float.floatToRawIntBits(restored.get(i)));
                }
                source.clear();
                source.set(n - 1, -0f);
            }
            sparse.save(null, SolveControl.NONE);
            assertEquals(emptyLog, sparse.retainedBytes());
            assertEquals(empty, sparse.at(n - 1));
        }
    }

    private static final class Store implements SolveControl, EpochRollbackPages.Provider, AdaptiveMaterialRouting.Lease {
        long requested, material;
        int offers, closes, reads, writes;
        int corrupt = -1, cancelAfter = -1;
        boolean unavailable, cancelled, truncate;
        RuntimeException writeFailure, readFailure, closeFailure;
        Runnable closing = () -> {};
        int receiptRetirements, snapshotRetirements;
        RuntimeException refundFailure, unpinFailure;

        @Override public boolean cancelled() { return cancelled; }
        @Override public void progress(String stage, double fraction) {}
        @Override public void allocated(long bytes) { material += bytes; }
        @Override public void retire(long bytes) {
            material -= bytes;
            if (bytes == RECEIPT) {
                receiptRetirements++;
                if (refundFailure != null) throw refundFailure;
            }
            if (bytes == AdaptiveMaterialRouting.snapshotBytes(1)) snapshotRetirements++;
            if (bytes == AdaptiveMaterialRouting.projectionBytes(FLOOR_NODES, 1) && unpinFailure != null) throw unpinFailure;
        }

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
                    closing.run();
                    if (closeFailure != null) throw closeFailure;
                }
            };
        }
    }

    private static ErosionState floors(int... active) {
        var grid = new Lattice(769, 769, 1);
        int n = grid.size;
        var land = new byte[n];
        var driver = new float[n];
        for (int node : active) {
            land[node] = 1;
            driver[node] = 1;
        }
        var state = new ErosionState(grid, new float[n], land, driver, driver, 0);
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
            assertEquals(present ? FLOOR_NODES - i : 0, floors.source(i));
            assertEquals(present ? rawHeight(i) : 0, Float.floatToRawIntBits(floors.height(i)));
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
            int tail = FLOOR_NODES % PAGE;
            long last = 48 + 3 * AdaptiveLeaves.arrayBytes(4L * tail) + AdaptiveLeaves.arrayBytes(tail);
            assertEquals(SAVED_GROUND + FLOOR_DIRECTORY + (unavailable ? 36 * FULL_FLOOR_PAGE + last
                : 33 * FULL_FLOOR_PAGE + AdaptiveLeaves.arrayBytes(FRAME)), tx.retainedRollbackBytes());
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
        assertEquals(SAVED_GROUND + FLOOR_DIRECTORY + 33 * FULL_FLOOR_PAGE, tx.retainedRollbackBytes());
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
        var state = floors();
        var tx = transaction(state, store);
        tx.begin(KEY, new SedimentTransport.Report(), false);
        state.lastDrop.set(1, 3f);
        state.floorRecord.put(1, 2f, 7, 12);
        store.readFailure = new Refused();
        store.closeFailure = new Refused();
        var primary = new CancellationException();
        tx.abort(primary);
        assertArrayEquals(new Throwable[]{store.readFailure}, primary.getSuppressed());
        assertArrayEquals(new Throwable[]{store.closeFailure}, store.readFailure.getSuppressed());
        assertEquals(0f, state.lastDrop.get(1));
        assertEquals(rawHeight(1), Float.floatToRawIntBits(state.floorRecord.height(1)));
        assertEquals(FLOOR_NODES - 1, state.floorRecord.source(1));
        assertEquals(2, state.floorRecord.step(1));
        assertEquals(1, store.closes);
        assertEquals(0, tx.retainedRollbackBytes());
        // The production caller abandons the failed solve. Check the independent
        // post-commit close on a new transaction, not on incompletely restored floors.
        var next = floors();
        var fresh = transaction(next, store);
        fresh.begin(KEY, new SedimentTransport.Report(), false);
        next.lastDrop.set(1, 4f);
        next.floorRecord.put(1, 5f, 8, 13);
        assertDoesNotThrow(() -> fresh.commit());
        fresh.rollback();
        assertEquals(4f, next.lastDrop.get(1));
        assertEquals(5f, next.floorRecord.height(1));
        assertEquals(8, next.floorRecord.source(1));
        assertEquals(13, next.floorRecord.step(1));
        assertEquals(1, store.reads);
        assertEquals(2, store.closes);
    }

    @Test
    void failedColdRestoreCannotSupplyTheNextSolve() {
        var store = new Store();
        var input = ProposalRenewalTest.input(store);
        var states = new ArrayList<ErosionState>();
        var cancellation = new CancellationException("cancel inside epoch");
        var nextAttempt = new Refused();
        store.readFailure = new UncheckedIOException(new IOException("cold segment lost"));
        var adaptive = ProposalRenewalTest.adaptive((total, resident, material, allocation, increment, index) -> {},
            (state, topology) -> {
                if (topology.key().epoch() == 0) {
                    states.add(state);
                    if (states.size() > 1) throw nextAttempt; // Stop as soon as the new state is observable.
                    // Force 33 populated pages at bootstrap, before the actual proposal captures them.
                    state.floorRecord = new FloorRecord(FLOOR_NODES, 15);
                    for (int i = 0; i < 33 * PAGE; i++) state.floorRecord.put(i, 1f, i, 1);
                    return;
                }
                assertEquals(1, topology.key().epoch());
                state.floorRecord.put(0, 2f, 0, 2);
                state.floorRecord.put(32 * PAGE, 2f, 0, 2);
                throw cancellation;
            });
        float[] ground = new float[FLOOR_NODES], driver = new float[FLOOR_NODES];
        byte[] kinds = new byte[FLOOR_NODES], owned = new byte[FLOOR_NODES];
        int active = 4 * 769 + 4;
        ground[active] = driver[active] = 1;
        kinds[active] = HydrologyInput.LAND;
        owned[active] = 1;
        kinds[0] = HydrologyInput.UNOWNED_LAND;
        var request = new HydrologyInput(0, 0, 8, 769, 769, 0, ground, kinds, owned, driver, driver,
            input.erosion, input.network, input.read, store, null, input.boundaryMode).withAdaptiveEpoch(adaptive);
        var stopped = assertThrows(ErosionSolver.EpochCancelled.class, () -> HydrologySolver.solveForPreparation(request));
        assertSame(cancellation, stopped.getCause());
        assertArrayEquals(new Throwable[]{store.readFailure}, cancellation.getSuppressed());
        assertEquals(0, stopped.completed);
        assertEquals(1, states.size());
        var failed = states.getFirst();
        assertEquals(1f, failed.floorRecord.height(0));
        assertEquals(2f, failed.floorRecord.height(32 * PAGE), "the cold page was not recovered");
        assertEquals(1, store.reads);
        assertEquals(1, store.closes);
        assertSame(nextAttempt, assertThrows(Refused.class, () -> HydrologySolver.solveForPreparation(request)));
        assertEquals(2, states.size());
        var fresh = states.getLast();
        assertNotSame(failed, fresh);
        assertNotSame(failed.floorRecord, fresh.floorRecord);
        assertTrue(fresh.floorRecord == null || fresh.floorRecord.step(32 * PAGE) == 0);
    }

    private record TerminalProposal(Store store, ErosionState state, EpochTransaction tx, ErosionSolver.Result result,
                                    AdaptiveMaterialRouting ports, int donor, int receiver) {}

    private static TerminalProposal terminal(boolean snapshot) {
        var store = new Store();
        // The strip's first crossing remains unlocked amidst enough floors to spill.
        int donor = 4 * 769 + 31, receiver = donor + 1;
        var state = floors(donor, receiver);
        state.floorRecord.put(donor, 0, 0, 0);
        state.floorRecord.put(receiver, 0, 0, 0);
        state.z[donor] = 3f;
        state.z[receiver] = 2f;
        state.epochWriteMask = new EpochWriteMask();
        state.alluvium = new float[FLOOR_NODES];
        state.supply = new SparseColumn(FLOOR_NODES, 0f);
        state.supply.set(donor, 0.25f);
        var flow = new FlowRouting(state.lattice);
        flow.receiver[donor] = receiver;
        flow.receiver[receiver] = receiver + 1;
        for (int i = receiver + 1; i >= donor; i--) flow.stack[flow.stackSize++] = i;
        var strip = new Strip();
        var domain = new Domain(new Bounds(0, 4, 68, 8), new Profile(128, 32, 4), strip, 128);
        var base = new AdaptiveDrainage(domain, store).solveBase(new Round6Contracts.EpochKey("pages", 15, 0));
        var ports = flow.materialPorts = AdaptiveMaterialRouting.project(base, strip, state, flow, i -> state.z[i], store);
        assertEquals(1, ports.size());
        var topology = new EpochDrainage(state, flow);
        var tx = new EpochTransaction(state, topology, ErosionParameters.builder().build(), store, null);
        var result = new ErosionSolver.Result();
        if (snapshot) ports.transfer(donor, receiver, 0.125);
        tx.begin(new Round6Contracts.EpochKey("pages", 15, 15), result.sediment, false);
        if (snapshot) ports.zero();
        state.epochWriteMask.land().set(donor, receiver + 1);
        tx.adjustMobile(donor, -0.25);
        tx.putLayers(receiver, 2f, 0.25f);
        result.sediment.deposited = 0.25;
        ports.transfer(donor, receiver, 0.25);
        topology.restorePorts(null, false); // only the entry pin still owns the projection
        assertFalse(state.epochWriteMask.containsCommittedLand(receiver));
        return new TerminalProposal(store, state, tx, result, ports, donor, receiver);
    }

    private static void assertPublished(TerminalProposal p, List<ErosionSolver.PortSediment> atClose) {
        var store = p.store;
        var state = p.state;
        var tx = p.tx;
        var result = p.result;
        int donor = p.donor, receiver = p.receiver;
        tx.rollback();
        assertSame(atClose, result.adaptiveSediment);
        assertEquals(0, store.receiptRetirements);
        assertEquals(1, store.closes);
        assertEquals(0, store.reads);
        assertEquals(0f, state.supply.get(donor));
        assertEquals(2.25f, state.z[receiver]);
        assertEquals(0.25f, state.alluvium[receiver]);
        assertTrue(state.epochWriteMask.containsCommittedLand(receiver));
        assertFalse(tx.writeAllowed(receiver));
        assertEquals(0, p.ports.bytes());
        assertEquals(RECEIPT, store.material);
        assertEquals(1, result.adaptiveSediment.size());
        var receipt = result.adaptiveSediment.getFirst();
        assertEquals(donor, receipt.donor());
        assertEquals(receiver, receipt.receiver());
        assertEquals(0.25, receipt.cubicBlocks());
        AdaptiveMaterialRouting.retireSediment(result.adaptiveSediment, store);
        assertEquals(1, store.receiptRetirements);
        assertEquals(0, store.material);
    }

    @Test
    void terminalCommitKeepsMaterialMaskAndReceiptWhenCloseFails() {
        var p = terminal(false);
        var atClose = new ArrayList<List<ErosionSolver.PortSediment>>();
        p.store.closing = () -> atClose.add(p.result.adaptiveSediment);
        p.store.closeFailure = new UncheckedIOException(new IOException("floor close"));
        assertDoesNotThrow(() -> p.tx.commit(p.result, true));
        assertPublished(p, atClose.getFirst());
    }

    @Test
    void assertionFromCloseIsReportedAfterReceiptHandoff() {
        var p = terminal(false);
        var close = new AssertionError("floor close");
        var seen = new ArrayList<Throwable>();
        var atClose = new ArrayList<List<ErosionSolver.PortSediment>>();
        p.store.closing = () -> {
            atClose.add(p.result.adaptiveSediment);
            throw close;
        };
        p.tx.commit(p.result, true, (epoch, failure) -> seen.add(failure));
        assertEquals(List.of(close), seen);
        assertPublished(p, atClose.getFirst());
    }

    @Test
    void loggerErrorCannotRejectAnAlreadyCommittedReceipt() {
        var p = terminal(false);
        var atClose = new ArrayList<List<ErosionSolver.PortSediment>>();
        p.store.closing = () -> atClose.add(p.result.adaptiveSediment);
        p.store.closeFailure = new Refused();
        var logging = new AssertionError("logger unavailable");
        p.tx.commit(p.result, true, (epoch, failure) -> { throw logging; });
        assertArrayEquals(new Throwable[]{logging}, p.store.closeFailure.getSuppressed());
        assertPublished(p, atClose.getFirst());
    }

    @Test
    void fatalCloseEscapesTheOuterAbortUnchangedWithoutRefund() {
        var p = terminal(false);
        var fatal = new VirtualMachineError("injected fatal close") {};
        var atClose = new ArrayList<List<ErosionSolver.PortSediment>>();
        p.store.closing = () -> {
            atClose.add(p.result.adaptiveSediment);
            throw fatal;
        };
        var thrown = assertThrows(VirtualMachineError.class, () -> {
            try {
                p.tx.commit(p.result, true);
            } catch (RuntimeException | Error failure) {
                throw ErosionSolver.abortEpoch(p.tx, null, failure, 14, Round6Contracts.Stage.INCISION);
            }
        });
        assertSame(fatal, thrown);
        assertTrue(p.tx.retainedRollbackBytes() > 0, "outer abort did not discard a committed bank");
        assertPublished(p, atClose.getFirst());
    }

    @Test
    void projectionRetirementFailureStillReturnsSnapshotAndClosesSegment() {
        var p = terminal(true);
        var atClose = new ArrayList<List<ErosionSolver.PortSediment>>();
        p.store.closing = () -> atClose.add(p.result.adaptiveSediment);
        p.store.unpinFailure = new Refused();
        p.store.closeFailure = new Refused();
        var seen = new ArrayList<Throwable>();
        p.tx.commit(p.result, true, (epoch, failure) -> seen.add(failure));
        assertEquals(List.of(p.store.unpinFailure), seen);
        assertArrayEquals(new Throwable[]{p.store.closeFailure}, p.store.unpinFailure.getSuppressed());
        assertEquals(1, p.store.snapshotRetirements);
        assertPublished(p, atClose.getFirst());
    }

    @Test
    void failedReceiptRefundDoesNotReplaceCancellation() {
        var p = terminal(false);
        p.store.cancelled = true;
        p.store.refundFailure = new Refused();
        var primary = assertThrows(CancellationException.class, () -> p.tx.commit(p.result, true));
        assertArrayEquals(new Throwable[]{p.store.refundFailure}, primary.getSuppressed());
        assertTrue(p.result.adaptiveSediment.isEmpty());
        p.tx.abort(primary);
        assertEquals(1, p.store.receiptRetirements);
        assertEquals(1, p.store.closes);
        assertFalse(p.state.epochWriteMask.containsCommittedLand(p.receiver));
        assertEquals(2f, p.state.z[p.receiver]);
        assertEquals(0.25f, p.state.supply.get(p.donor));
        p.ports.retire();
        assertEquals(0, p.store.material);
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
