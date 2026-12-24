package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.Column;

class EpochDryLakeHeadsTest {
    @Test void interleavedLakesKeepLegacyChargeProtectionAndOutletHistory() {
        var old = D288BSettlementFixtures.dryLakeHead(new D288BMaterialGrid(14, 12, 4), 160, 0, () -> true);
        var f = new Fixture();
        var heads = f.heads;
        // Enter in reverse order. 88 shares the receiver just dried by 74. The last inlet
        // reselects the original lake after the small lake's unsuccessful proposal.
        heads.hold(102, 103, 0, 9.5);
        heads.hold(88, 75, 0, 13);
        heads.hold(82, 81, f.other, 7.5);
        heads.hold(74, 75, 0, 160);
        var refunds = new ArrayList<LateralPlanation.RingRefund>();
        assertEquals(old.patch().cubicBlocks(), heads.settle(refunds));
        assertEquals(List.of(old.refund(), new LateralPlanation.RingRefund(82, 81, 7.5),
            new LateralPlanation.RingRefund(88, 75, 13), new LateralPlanation.RingRefund(102, 103, 9.5)), refunds);
        assertEquals(List.of(20.0, 21.0, 20.0), f.levels);
        assertEquals(1, heads.checked);
        assertEquals(0, heads.rejected);
        assertEquals(240, heads.availableAfterDry(0));
        heads.bookWet(0, 16.5);
        assertEquals(223.5, heads.availableAfterDry(0));
        assertEquals(20, heads.availableAfterDry(f.other));
        assertEquals(-1, f.state.lakeId.get(75));
        assertEquals(21f, f.state.z[75]);
        f.proposal.commit();
        var receipts = new ArrayList<Q4PlacementGate.Admission>();
        heads.afterCommit(receipts);
        assertEquals(1, receipts.size());
        assertEquals(Set.of(new Column(0, 0), new Column(20, 4), new Column(20, 8), new Column(24, 8)),
            receipts.getFirst().protectedBlocks().keySet());
        assertEquals(old.patch().cubicBlocks(), receipts.getFirst().paidVolume());
        assertEquals(Double.POSITIVE_INFINITY, heads.availableAfterDry(0));

        int renamed = f.state.addLake(20, 108);
        for (int node = 0; node < f.state.lakeId.size(); node++) {
            if (f.state.lakeId.get(node) == 0) f.state.lakeId.set(node, renamed);
        }
        f.begin(2);
        heads.hold(102, 103, renamed, 160);
        refunds.clear();
        assertEquals(0, heads.settle(refunds));
        assertEquals(List.of(new LateralPlanation.RingRefund(102, 103, 160)), refunds);
        // The original 20 supports had 320 blocks of room. 80 were charged to this outlet.
        assertEquals(240, heads.availableAfterDry(renamed));
        f.proposal.rollback();
        heads.abort();
        assertEquals(1, receipts.size());
    }

    @Test void concurrentHoldsPreserveDuplicateFailureAndFirstCancelledRefund() throws Exception {
        var f = new Fixture();
        var heads = f.heads;
        f.state.adaptiveDatumScale = 0.9;
        assertEquals(0, heads.hold(74, 75, 0, 160));
        f.state.adaptiveDatumScale = 1;
        try (var workers = Executors.newFixedThreadPool(3)) {
            var first = workers.submit(() -> heads.hold(514, 513, -1, Math.nextUp(3.0)));
            var second = workers.submit(() -> heads.hold(257, 258, -1, Math.nextUp(2.0)));
            var third = workers.submit(() -> heads.hold(255, 254, -1, Math.nextUp(1.0)));
            var peer = workers.submit(() -> heads.hold(258, 259, -1, 4));
            assertEquals(4, peer.get().doubleValue());
            assertEquals(Math.nextUp(3.0), first.get().doubleValue());
            assertEquals(Math.nextUp(2.0), second.get().doubleValue());
            assertEquals(Math.nextUp(1.0), third.get().doubleValue());
        }
        var duplicate = assertThrows(IllegalStateException.class, () -> heads.hold(257, 5, -1, 42));
        assertEquals("duplicate lake-head hold at 257", duplicate.getMessage());
        // One collection check at rank zero, then one check before each sorted inlet.
        f.cancelAt = f.checks + 4;
        var refunds = new ArrayList<LateralPlanation.RingRefund>();
        assertThrows(CancellationException.class, () -> heads.settle(refunds));
        assertEquals(f.cancelAt, f.checks);
        assertEquals(List.of(new LateralPlanation.RingRefund(255, 254, Math.nextUp(1.0)),
            new LateralPlanation.RingRefund(257, 258, Math.nextUp(2.0))), refunds);
        assertEquals(0, heads.settle(refunds));
        assertEquals(Q4LakePlacement.actualPendingDirectoryBytes(0), heads.pendingBytes());
        f.proposal.rollback();
    }

    @Test void boundsCountEveryPageTheWetCloneAndTheRetainedHistory() {
        assertEquals(432, EpochDryLakeHeads.aprioriDryLakeHeadsBytes(513, 0));
        assertEquals(26_304, EpochDryLakeHeads.actualDryLakeHeadsBytes(513, 2, 1, 20, 20, 1));
        assertEquals(7_824, EpochDryLakeHeads.actualDryLakeHeadsBytes(513, 0, 0, 0, 0, 1));
        assertEquals(312_234_248L, EpochDryLakeHeads.aprioriDryLakeHeadsBytes(9_604_161, 5_034_017, 10));
        assertEquals(205_741_108L, EpochDryLakeHeads.aprioriDryLakeHeadsBytes(7_956_745, 3_149_144, 10));
        assertEquals(13_440, EpochDryLakeHeads.actualSettledLakeHeadsBytes(513, 2, 1, 1));
        assertEquals(7_824, EpochDryLakeHeads.actualSettledLakeHeadsBytes(513, 0, 0, 1));
        assertTrue(EpochDryLakeHeads.aprioriSettledLakeHeadsBytes(513, 30, 1) >= 13_440);
        // An extra row touches a fresh lake page. The same four inlet pages were already possible.
        long first = EpochDryLakeHeads.actualDryLakeHeadsBytes(769, 257, 256, 512, 3, 10);
        long tail = EpochDryLakeHeads.actualDryLakeHeadsBytes(769, 257, 257, 512, 3, 10);
        assertEquals(12_704, tail - first);
        assertTrue(tail <= EpochDryLakeHeads.aprioriDryLakeHeadsBytes(769, 1));
        assertThrows(IllegalArgumentException.class, () -> EpochDryLakeHeads.aprioriDryLakeHeadsBytes(1, -1));
        assertThrows(IllegalArgumentException.class, () -> EpochDryLakeHeads.aprioriDryLakeHeadsBytes(10, 11, 1));
        assertThrows(ArithmeticException.class, () -> EpochDryLakeHeads.aprioriDryLakeHeadsBytes(Long.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () ->
            EpochDryLakeHeads.actualDryLakeHeadsBytes(513, 2, 2, 20, 9, 0));
    }

    @Test void originalTransactionsMatchAtTheFirstRealLakePageBoundary() {
        var old = new Fixture(255);
        var fresh = new Fixture(255);
        var expected = new ArrayList<LateralPlanation.RingRefund>();
        var actual = new ArrayList<LateralPlanation.RingRefund>();
        old.offer(old.legacy);
        fresh.offer(fresh.heads);
        assertEquals(80, old.legacy.settle(expected));
        assertEquals(80, fresh.heads.settle(actual));
        assertEquals(255 + 4, actual.size());
        assertEquals(expected, actual);
        assertEquals(old.levels, fresh.levels);
        assertEquals(old.checks, fresh.checks);
        assertArrayEquals(SparseColumns.plain(old.state.lakeId), SparseColumns.plain(fresh.state.lakeId));
        for (int i = 0; i < fresh.state.z.length; i++) {
            assertEquals(Float.floatToRawIntBits(old.state.z[i]), Float.floatToRawIntBits(fresh.state.z[i]));
        }
        for (int id = 0; id < fresh.state.lakeCount; id++) {
            assertEquals(Double.doubleToRawLongBits(old.legacy.availableAfterDry(id)),
                Double.doubleToRawLongBits(fresh.heads.availableAfterDry(id)));
        }
        var prior = new ArrayList<Q4PlacementGate.Admission>();
        var next = new ArrayList<Q4PlacementGate.Admission>();
        old.proposal.commit();
        fresh.proposal.commit();
        old.legacy.afterCommit(prior);
        fresh.heads.afterCommit(next);
        var a = prior.getFirst();
        var b = next.getFirst();
        assertEquals(a.paidBlocks(), b.paidBlocks());
        assertEquals(a.protectedBlocks(), b.protectedBlocks());
        assertEquals(a.retainedWet(), b.retainedWet());
        assertEquals(a.refundedVolume(), b.refundedVolume());
        assertEquals(a.paidVolume(), b.paidVolume());
        long retained = Q4LakePlacement.actualEpochReceiptsBytes(1, 1, b.bytes());
        assertEquals(retained, fresh.charge);
        fresh.begin(2);
        fresh.heads.abort();
        assertEquals(retained, fresh.charge);
        fresh.proposal.rollback();
    }

    @Test void lakesInScatteredRunsMatchTheWalkOverAllRanks() {
        for (int threads : new int[]{1, 16}) {
            try (var rows = new RowParallel(threads)) {
                var old = new Fixture(600, null);
                var fresh = new Fixture(600, rows);
                var expected = new ArrayList<LateralPlanation.RingRefund>();
                var actual = new ArrayList<LateralPlanation.RingRefund>();
                int lake = old.scatterBroadLake(old.legacy);
                assertEquals(lake, fresh.scatterBroadLake(fresh.heads));
                old.offer(old.legacy);
                fresh.offer(fresh.heads);
                assertEquals(old.legacy.settle(expected), fresh.heads.settle(actual));
                // The placement of the fixture knows one lake only. Loads into the broad one end there or at a protected cell.
                int offered = fresh.heads.checked, held = expected.size() - 600 - 4;
                assertTrue(offered > 10 && offered < held - 10, offered + " of " + held + " loads reach the placement");
                assertEquals(old.legacy.checked, offered);
                assertEquals(old.legacy.rejected, fresh.heads.rejected);
                assertEquals(expected, actual);
                assertEquals(old.levels, fresh.levels);
                assertEquals(old.checks, fresh.checks);
                assertArrayEquals(SparseColumns.plain(old.state.lakeId), SparseColumns.plain(fresh.state.lakeId));
                assertArrayEquals(old.state.z, fresh.state.z);
                assertArrayEquals(SparseColumns.plain(old.state.lakeBedFill), SparseColumns.plain(fresh.state.lakeBedFill));
                for (int id = 0; id < fresh.state.lakeCount; id++) {
                    assertEquals(old.legacy.availableAfterDry(id), fresh.heads.availableAfterDry(id));
                }
                assertNotEquals(0, fresh.heads.availableAfterDry(lake));
            }
        }
    }

    @Test void cancellationAfterDebitRestoresTheOutletBeforeRetry() {
        var f = new Fixture();
        var refunds = new ArrayList<LateralPlanation.RingRefund>();
        f.offer(f.heads);
        f.stopAfterDebit = true;
        assertThrows(CancellationException.class, () -> f.heads.settle(refunds));
        assertEquals(1, refunds.size());
        assertEquals(80, refunds.getFirst().cubicBlocks());
        assertEquals(-1, f.state.lakeId.get(75));
        assertEquals(Q4LakePlacement.actualEpochReceiptsBytes(0, 1, 0), f.charge);
        f.stopAfterDebit = false;
        f.proposal.rollback();
        f.begin(1);
        f.offer(f.heads);
        refunds.clear();
        assertEquals(80, f.heads.settle(refunds));
        assertEquals(240, f.heads.availableAfterDry(0));
        assertEquals(80, refunds.getFirst().cubicBlocks());
        f.proposal.commit();
        var admissions = new ArrayList<Q4PlacementGate.Admission>();
        f.heads.afterCommit(admissions);
        assertEquals(1, admissions.size());
    }

    @Test void receiptGrantFailsBeforeTheFirstPrivateDebit() {
        var f = new Fixture();
        f.offer(f.heads);
        f.refusal = new IllegalStateException("no receipt capacity");
        assertSame(f.refusal, assertThrows(IllegalStateException.class, () -> f.heads.settle(new ArrayList<>())));
        assertEquals(0, f.state.lakeId.get(75));
        assertEquals(0, f.charge);
        f.proposal.rollback();
    }

    @Test void sparseLakeIdCollisionsRetainOriginalRowNumbers() {
        int[] ids = {0,5,10,26,31,47,52,68,73,89,94,110,115,131,136,152};
        var rows = new EpochDryLakeHeads.Lakes(ids.length);
        for (int id : ids) rows.register(id);
        for (int i = ids.length - 1; i >= 0; i--) {
            rows.register(ids[i]);
            assertEquals(i, rows.find(ids[i]));
        }
        assertEquals(-1, rows.find(32));
        assertEquals(ids.length, rows.size);
    }

    /** The legacy 20-cell lake and production proposal with one extra lake and a new ID at the same spill. */
    private static final class Fixture implements Q4PlacementGate, Round6Contracts.Quantizer, SolveControl, Q4LakePlacement.WorkspaceGrant {
        final LegacyDryLakeHeads legacy;
        final int extra;
        boolean stopAfterDebit;
        long charge;
        RuntimeException refusal;

        public void readers(long bytes) {}
        public void resize(long bytes) {}
        public void receipts(long bytes) {
            if (refusal != null && bytes > 0) throw refusal;
            charge = bytes;
        }
        final List<Double> levels = new ArrayList<>();
        final ErosionState state;
        final EpochTransaction proposal;
        final EpochDryLakeHeads heads;
        final int other;
        int checks, cancelAt, opened;

        final FlowRouting routing;

        Fixture() { this(0); }

        Fixture(int extra) { this(extra, null); }

        Fixture(int extra, RowParallel rows) {
            this.extra = extra;
            var grid = new Lattice(14, 40 + extra, 4);
            var land = new byte[grid.size];
            var heights = new float[grid.size];
            Arrays.fill(land, (byte) 1);
            Arrays.fill(heights, 16);
            state = new ErosionState(grid, heights, land, heights, heights, 0);
            state.epochOriginX = -16;
            state.epochOriginZ = -20;
            state.epochOwned = land;
            state.epochRead = new ReadParameters();
            state.deposited = new SparseColumn(grid.size, 0f);
            state.alluvium = new float[grid.size];
            state.lakeBedFill = new SparseColumn(grid.size, 0f);
            state.addLake(20, 108);
            for (int id = 1; id < 600; id++) state.addLake(0, -1);
            other = state.addLake(21, 80);
            state.q4Placement = new HydrologyInput.Q4Placement(this, null,
                (reader, epoch, control) -> Q4CertificateTest.view((opened++ & 1) != 0, null), 0, () -> {});
            var mask = new EpochWriteMask();
            mask.land().set(0, grid.size);
            state.epochWriteMask = mask;
            routing = new FlowRouting(grid);
            Arrays.fill(routing.receiver, -1);
            state.makeFixedOutlet(108, 22);
            state.makeFixedOutlet(80, 22);
            for (int z = 7; z >= 4; z--) {
                for (int x = 9; x >= 5; x--) {
                    int node = z * grid.width + x;
                    state.lakeId.set(node, 0);
                    state.flags[node] = NodeFlags.LAKE;
                    routing.stack[routing.stackSize++] = node;
                    routing.receiver[node] = x < 9 ? node + 1 : z < 7 ? node + 14 : 108;
                }
            }
            state.lakeId.set(81, other);
            state.flags[81] = NodeFlags.LAKE;
            routing.receiver[81] = 80;
            routing.stack[routing.stackSize++] = 81;
            for (int inlet : new int[]{74, 82, 88, 102}) state.z[inlet] = 22;
            routing.receiver[74] = routing.receiver[88] = 75;
            routing.receiver[82] = 81;
            routing.receiver[102] = 103;
            for (int i = 0; i < extra; i++) {
                int wet = (36 + i) * grid.width + 5;
                state.lakeId.set(wet, state.addLake(20, wet + 1));
                state.flags[wet] = NodeFlags.LAKE;
                state.z[wet - 1] = 22;
                state.makeFixedOutlet(wet + 1, 22);
                routing.stack[routing.stackSize++] = wet;
                routing.receiver[wet] = wet + 1;
                routing.receiver[wet - 1] = wet;
            }
            var flow = new EpochDrainage(state, routing);
            Arrays.fill(flow.basinLabels(), 108);
            flow.basinLabels()[81] = flow.basinLabels()[82] = 80;
            var params = ErosionParameters.builder().build();
            proposal = new EpochTransaction(state, flow, params, this, null, rows, new double[grid.size]);
            heads = new EpochDryLakeHeads(state, flow, proposal, params, new EpochSlopeRelaxation(grid, false, mask));
            legacy = new LegacyDryLakeHeads(state, flow, proposal, params, new EpochSlopeRelaxation(grid, false, mask));
            begin(1);
        }

        /** Five columns beside the small lakes, on uneven ground. All lakes then follow each other in a random order. */
        int scatterBroadLake(SedimentTransport.LakeHeadBudget budget) {
            var random = new java.util.Random(5);
            int width = state.lattice.width, outlet = 36 * width + 13, lake = state.addLake(20, outlet);
            int[] labels = ((EpochDrainage) proposal.entryFlow()).basinLabels();
            state.makeFixedOutlet(outlet, 22);
            labels[outlet] = outlet;
            routing.exitScratch = new int[state.lattice.size];
            for (int row = 36; row < 36 + extra; row++) {
                for (int node = row * width + 8; node < row * width + 13; node++) {
                    labels[node] = outlet;
                    if (node % width == 8 && random.nextBoolean()) continue;
                    state.lakeId.set(node, lake);
                    state.flags[node] = NodeFlags.LAKE;
                    state.z[node] = 14 + 4 * random.nextFloat();
                    state.lakeBedFill.set(node, random.nextFloat() / 16);
                    routing.stack[routing.stackSize++] = node;
                    routing.receiver[node] = node % width < 12 || row == 36 ? node + 1 : node - width;
                }
                int inlet = row * width + 7;
                labels[inlet] = outlet;
                state.z[inlet] = 22;
                routing.receiver[inlet] = inlet + 1;
                if (row % 8 == 0 && state.lakeId.get(inlet + 1) == lake) budget.hold(inlet, inlet + 1, lake, 200);
            }
            for (int at = routing.stackSize; at > 1; at--) {
                int other = random.nextInt(at), node = routing.stack[at - 1];
                routing.stack[at - 1] = routing.stack[other];
                routing.stack[other] = node;
            }
            return lake;
        }

        void offer(SedimentTransport.LakeHeadBudget budget) {
            for (int i = extra - 1; i >= 0; i--) {
                int wet = (36 + i) * state.lattice.width + 5;
                budget.hold(wet - 1, wet, state.lakeId.get(wet), Math.nextUp(2.0));
            }
            budget.hold(102, 103, 0, 9.5);
            budget.hold(88, 75, 0, 13);
            budget.hold(82, 81, other, 7.5);
            budget.hold(74, 75, 0, 160);
        }

        void begin(int epoch) {
            proposal.begin(new Round6Contracts.EpochKey("heads", 30, epoch), new SedimentTransport.Report(), false);
            proposal.stage(Round6Contracts.Stage.SETTLEMENT);
            heads.begin();
            legacy.begin();
        }

        public boolean cancelled() { return ++checks == cancelAt || stopAfterDebit && state.lakeId.get(75) < 0; }
        public void progress(String stage, double fraction) {}
        public Round6Contracts.Quantizer quantizer() { return this; }
        public int solidTopY(double ground) { return (int) Math.floor(ground); }
        public int waterTopY(double water) { return (int) Math.floor(water); }
        public float dryHeadGround(double water) {
            levels.add(water);
            return (float) water + 1;
        }
        public boolean retainFrame() { return false; }
        public Result verify(TerraceDrainage.BlockBase base, Trial trial, SolveControl control) {
            throw new AssertionError();
        }
        public Result verifyNative(FilteredBase before, FilteredBase after, Trial trial, SolveControl control) {
            return new Result(20, 21, 0, trial.retainedWet().size(), null);
        }
    }
}
