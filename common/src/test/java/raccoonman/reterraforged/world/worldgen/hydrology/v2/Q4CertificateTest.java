package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.*;

public class Q4CertificateTest {
    private static final Column PAID = new Column(1, 0);

    public static FilteredBase view(boolean after, Column missing) {
        return new FilteredBase() {
            public double height(int x, int z) { return 16; }
            public boolean sample(int x, int z, BlockSample out) {
                var point = new Column(x, z);
                if (point.equals(missing)) return false;
                boolean paid = after && point.equals(PAID);
                boolean wet = !paid && x >= 1 && x <= 21 && z >= -4 && z <= 8;
                out.owned = true;
                out.height = wet ? 16 : paid ? 21 : 22;
                out.bed = out.height;
                out.landform = wet ? BlockSample.LAKE : BlockSample.FLOODPLAIN;
                out.lake = wet ? 0 : -1;
                out.water = wet ? 20 : Double.NaN;
                return true;
            }
            public void close() {}
        };
    }

    private static final class Gate implements Q4PlacementGate, Round6Contracts.Quantizer, Q4LakePlacement.WorkspaceGrant {
        final List<Long> readers = new ArrayList<>();
        final List<Long> proposals = new ArrayList<>();
        final List<Long> workspace = new ArrayList<>();
        final List<Long> receipts = new ArrayList<>();
        PackedRefusal refusal;
        RuntimeException trialFailure;
        Q4LakePlacement.Pricing prices;
        public Q4LakePlacement.Pricing pricing() { return prices; }
        public void readers(long bytes) { readers.add(bytes); }
        public void resize(long bytes) { workspace.add(bytes); }
        public void proposal(long bytes) { proposals.add(bytes); }
        public void receipts(long bytes) { receipts.add(bytes); }
        public void verifyFinalNative(FilteredBase placed, Admission site, SolveControl control) {
            if (refusal != null) throw refusal;
        }
        Trial seen;
        public boolean retainFrame() { return false; }
        public Round6Contracts.Quantizer quantizer() { return this; }
        public int solidTopY(double ground) { return (int) Math.floor(ground); }
        public int waterTopY(double water) { return (int) Math.floor(water); }
        public float dryHeadGround(double water) { return 21; }
        public Result verify(TerraceDrainage.BlockBase base, Trial trial, SolveControl control) {
            throw new AssertionError();
        }
        public Result verifyNative(FilteredBase before, FilteredBase after, Trial trial, SolveControl control) {
            if (trialFailure != null) throw trialFailure;
            seen = trial;
            return new Result(20, 21, 0, trial.retainedWet().size(), null);
        }
    }

    public static Admission receipt() {
        return receipt(new Gate());
    }

    /** The state of a 14 by 12 grid with the lake of {@link #view}, which no node of the state carries. */
    private static ErosionState state(Gate gate, D288BMaterialGrid grid, FilteredBaseFactory views) {
        var lattice = grid.lattice;
        var land = new byte[lattice.size];
        var height = new float[lattice.size];
        Arrays.fill(land, (byte) 1);
        Arrays.fill(height, 16);
        var st = new ErosionState(lattice, height, land, height, height, 0);
        st.epochOriginX = -16;
        st.epochOriginZ = -20;
        st.epochOwned = land;
        st.epochRead = new ReadParameters();
        st.deposited = new SparseColumn(lattice.size, 0f);
        st.lakeBedFill = new SparseColumn(lattice.size, 0f);
        st.addLake(20, 108);
        st.q4Placement = new HydrologyInput.Q4Placement(gate, null, views, 0, () -> {});
        return st;
    }

    private static SedimentTransport.DryLakeSettlement settle(Gate gate, D288BMaterialGrid grid, ErosionState st, List<Admission> receipts) {
        var flow = new FlowRouting(st.lattice);
        Arrays.fill(flow.receiver, -1);
        var topology = new EpochDrainage(st, flow);
        Arrays.fill(topology.basinLabels(), 108);
        var proposal = new EpochTransaction(st, topology, ErosionParameters.builder().build(), SolveControl.NONE, null);
        proposal.begin(new Round6Contracts.EpochKey("certificate", 30, 1), new SedimentTransport.Report(), false);
        return D288BSettlementFixtures.dryLakeHead(grid, 160, 0, (load, head, patch) -> {
            var receipt = Q4LakePlacement.check(st, proposal, load, head, patch, 0, gate::receipts);
            if (receipt != null) receipts.add(receipt);
            return receipt != null;
        });
    }

    private static Admission receipt(Gate gate) {
        var grid = new D288BMaterialGrid(14, 12, 4);
        var opened = new int[1];
        var st = state(gate, grid, (reader, epoch, control) -> view(opened[0]++ != 0, null));
        var receipts = new ArrayList<Admission>();
        var settled = settle(gate, grid, st, receipts);
        assertEquals(80, settled.patch().cubicBlocks());
        assertEquals(80, settled.refund().cubicBlocks());
        long first = Q4LakePlacement.readerPeak(14, 12, 1, true);
        assertEquals(first, gate.readers.get(0));
        assertEquals(first + gate.readers.get(1), gate.readers.get(2));
        long area = StoredForm.EDGE * StoredForm.EDGE;
        // The proposed floodplain also retains zFinal, flags2 and its support mask.
        long extra = AdaptiveLeaves.arrayBytes(2 * area) + 2 * AdaptiveLeaves.arrayBytes(area);
        assertEquals(2 * gate.readers.get(1) + extra, gate.readers.get(3));
        assertEquals(0L, gate.readers.getLast());
        var a = receipts.getFirst();
        assertEquals(settled.patch().cubicBlocks(), a.paidVolume());
        assertEquals(settled.refund().cubicBlocks(), a.refundedVolume());
        // The gate verifies the pages of the receipt themselves, in the order of the scan.
        assertSame(a.retainedWet(), gate.seen.retainedWet());
        assertSame(a.paidBlocks(), gate.seen.paidColumns());
        assertEquals(List.copyOf(a.protectedBlocks().keySet()), List.copyOf(gate.seen.protectedColumns()));
        assertEquals(List.of(new Column(0, 0), new Column(20, 8), new Column(24, 8)), List.copyOf(gate.seen.protectedColumns()));
        return a;
    }

    @Test void theLatticeAloneNamesTheLakeOfEveryTrialColumn() {
        var gate = new Gate();
        var grid = new D288BMaterialGrid(14, 12, 4);
        var opened = new int[1];
        var columns = new int[2][2];
        var st = state(gate, grid, (reader, epoch, control) -> {
            int side = opened[0]++;
            var sample = new BlockSample();
            for (int z = -24; z <= 28; z++) for (int x = -20; x <= 40; x++) for (double base : new double[]{3, 19, 90}) {
                reader.sample(x, z, base, sample);
                int lake = sample.landform == BlockSample.LAKE ? sample.lake : -1;
                assertEquals(lake, reader.latticeLakeAt(x, z), "column " + x + ", " + z + " on " + base);
                columns[side][lake + 1]++;
            }
            return view(side != 0, null);
        });
        for (int z = 4; z <= 7; z++) for (int x = 5; x <= 9; x++) {
            st.lakeId.set(z * 14 + x, 0);
            st.flags[z * 14 + x] = NodeFlags.LAKE;
        }
        settle(gate, grid, st, new ArrayList<>());
        assertTrue(columns[1][1] > 0 && columns[1][1] < columns[0][1], "the patch dries a part of the lake");
        assertTrue(columns[0][0] > 0);
    }

    private record Flaw(String name, int x, int z, boolean covered, java.util.function.Consumer<BlockSample> after) {}

    @Test void aColumnThatThePatchCanChangeRefusesTheTrialBeforeItsLakeIsRead() {
        java.util.function.Consumer<BlockSample> dries = out -> {
            out.landform = BlockSample.FLOODPLAIN;
            out.lake = -1;
            out.height = 21;
            out.water = Double.NaN;
        };
        for (var flaw : List.of(
            new Flaw("a dry column gets wet", 0, 1, true, out -> {
                out.landform = BlockSample.LAKE;
                out.lake = 0;
                out.height = 16;
                out.water = 20;
            }),
            new Flaw("a column dries too far from the inlet", 8, 4, true, dries),
            new Flaw("a dried column is a bank", 1, 0, true, out -> out.landform = BlockSample.BANK),
            new Flaw("a dried column has another top", 1, 0, true, out -> out.height = 22),
            new Flaw("the bed beside the patch moves", 3, 5, true, out -> out.height = 17),
            new Flaw("the terrain of the lake has no certificate", 1, 0, false, out -> {}))) {
            assertTrue(refuses(flaw, true), flaw.name);
        }
        // Outside the reach of the patch only the scan of the lake can find a change.
        assertTrue(refuses(new Flaw("the bed moves at the other end", 20, 4, true, out -> out.height = 17), false));
        assertFalse(refuses(new Flaw("nothing is wrong", 1, 0, true, out -> {}), false));
    }

    /** @param near whether a read beyond two nodes around the patched one, which is at (4, 0), is an error */
    private static boolean refuses(Flaw flaw, boolean near) {
        var gate = new Gate();
        var grid = new D288BMaterialGrid(14, 12, 4);
        var opened = new int[1];
        var st = state(gate, grid, (reader, epoch, control) -> {
            boolean after = opened[0]++ != 0;
            var plain = view(after, null);
            return new FilteredBase() {
                public double height(int x, int z) { return plain.height(x, z); }
                public boolean covers(int minX, int minZ, int maxX, int maxZ) { return flaw.covered; }
                public boolean sample(int x, int z, BlockSample out) {
                    if (near && (x < -4 || x > 12 || z < -8 || z > 8)) throw new AssertionError("read " + x + ", " + z + ": " + flaw.name);
                    boolean certified = plain.sample(x, z, out);
                    if (after && x == flaw.x && z == flaw.z) flaw.after.accept(out);
                    return certified;
                }
                public void close() {}
            };
        });
        var receipts = new ArrayList<Admission>();
        var settled = settle(gate, grid, st, receipts);
        assertEquals(receipts.isEmpty(), settled.patch().cells().isEmpty());
        return receipts.isEmpty();
    }

    @Test void erosionBoundsKeepPendingRowsAndBothProtectionMaps() {
        long row = Q4LakePlacement.actualCertificateBytes(4, 38 * 68, 168);
        long directories = 128 + AdaptiveLeaves.arrayBytes(80) + 2 * AdaptiveLeaves.arrayBytes(32)
            + Q4LakePlacement.actualPendingDirectoryBytes(2);
        assertEquals(directories + 4 * row, Q4LakePlacement.aprioriEpochReceiptsBytes(14, 12, 4, 3, 59, 2));
        assertEquals(directories + row, Q4LakePlacement.actualEpochReceiptsBytes(4, 2, row));
        long table = AdaptiveLeaves.arrayBytes(512) + AdaptiveLeaves.arrayBytes(256);
        long maps = 2048 + 3 * table + 256 * (12 + 28) + 64 * 12 + 112 * 14;
        assertEquals(maps, Q4LakePlacement.aprioriProposalMapsBytes(14));
        assertTrue(Q4LakePlacement.actualProposalMapsBytes(1, 13) < maps);
        assertThrows(IllegalArgumentException.class, () -> Q4LakePlacement.actualProposalMapsBytes(13, 13));
    }

    @Test void nativeBoundsCoverReaderOverlapAndFrozenEvidence() {
        var gate = new Gate();
        var a = receipt(gate);
        long n = 14 * 12;
        long scratch = 2 * AdaptiveLeaves.arrayBytes(4 * n) + AdaptiveLeaves.arrayBytes(2 * n)
            + 3 * AdaptiveLeaves.arrayBytes(n) + 2 * AdaptiveLeaves.arrayBytes(StoredForm.EDGE * StoredForm.EDGE);
        long pair = Q4LakePlacement.actualTrialReadersBytes(14, 12, 1);
        assertEquals(2 * gate.readers.getFirst() - scratch, pair);
        assertTrue(gate.readers.stream().allMatch(grant -> grant <= pair));
        assertEquals(Q4LakePlacement.actualTrialReadersBytes(14, 12, 3 * n),
            Q4LakePlacement.aprioriTrialReadersBytes(14, 12, 2));
        // Two payable epochs, each with up to eight receipts on a 14 by 12 grid.
        // A three-block filter apron permits a 76 by 68 scan, with at most 38 runs per row.
        long one = Q4LakePlacement.actualCertificateBytes(4, 38 * 68, n);
        assertEquals(one, Q4LakePlacement.aprioriCertificateBytes(14, 12, 4, 3));
        assertEquals(16 * one, Q4LakePlacement.aprioriCertificatesBytes(14, 12, 4, 3, 2));
        assertEquals(Q4LakePlacement.actualFloodQueueBytes(76 * 68), Q4LakePlacement.aprioriFloodQueueBytes(14, 12, 4, 3));
        assertEquals(Q4LakePlacement.actualPlansBytes(8 * 8, false), Q4LakePlacement.aprioriPlansBytes(14, 12, 4, 3, false));
        assertEquals(Q4LakePlacement.actualPlansBytes(6 * 6, true), Q4LakePlacement.aprioriPlansBytes(14, 12, 4, 3, true));
        assertEquals(Q4LakePlacement.actualPlansBytes(40, false), Q4LakePlacement.actualPlansBytes(1, 1, 3, false));
        assertEquals(Q4LakePlacement.actualPlansBytes(5, true), Q4LakePlacement.actualPlansBytes(1, 1, 3, true));
        long frozen = Q4LakePlacement.actualQ4Bytes(List.of(a));
        assertTrue(frozen >= a.bytes() + Q4LakePlacement.actualPlansBytes(4, true));
        assertTrue(Q4LakePlacement.aprioriQ4Bytes(14, 12, 4, 3, 30, 2) >= frozen);
    }

    @Test void payableEpochsAreCountedAtEntry() {
        var schedule = ErosionParameters.builder().set("epochFlow", "true").set("sediment", "true")
            .set("steps", "30").set("upliftFactor", "0.85").set("upliftSteps", "28").build();
        assertEquals(Q4LakePlacement.aprioriQ4Bytes(14, 12, 4, 3, 30, 2),
            Q4LakePlacement.aprioriQ4Bytes(14, 12, 4, 3, schedule));
    }

    @Test void directoryGrowthChargesPreviousTablesWithoutCopyingReceipts() {
        var a = receipt();
        assertEquals(a.bytes(), Q4LakePlacement.actualCertificateBytes(4, 13, 3));
        assertEquals(a.bytes(), Q4LakePlacement.actualCertificatesBytes(List.of(a)));
        var pending = new EpochDryLakeHeads.Pending();
        assertEquals(pending.bytes(), Q4LakePlacement.actualPendingDirectoryBytes(0));
        for (int i = 0; i < 5; i++) pending.add(a);
        assertEquals(pending.bytes() - 5 * a.bytes() + AdaptiveLeaves.arrayBytes(4 * 8),
            Q4LakePlacement.actualPendingDirectoryBytes(5));
        assertEquals(Q4LakePlacement.actualPendingDirectoryBytes(8), Q4LakePlacement.aprioriPendingDirectoryBytes(14, 12, 2));
        var pages = new HashSet<Column>();
        for (var columns : List.of(a.drySupport(), a.paidBlocks(), a.protectedBlocks().keySet())) {
            for (var point : columns) pages.add(new Column(point.x() >> 3, point.z() >> 3));
        }
        assertEquals(7, pages.size());
        var grants = new ArrayList<Long>();
        var index = new RillIndex(List.of(a), grants::add);
        long old = 3 * AdaptiveLeaves.arrayBytes(8 * 8);
        assertEquals(List.of(48L, 48 + old, index.bytes() + old, index.bytes()), grants);
        var denied = new RuntimeException("index growth");
        assertSame(denied, assertThrows(RuntimeException.class, () -> new RillIndex(List.of(a), bytes -> {
            if (bytes == index.bytes() + old) throw denied;
        })));
        assertEquals(48 + old, Q4LakePlacement.actualRillIndexBytes(6));
        assertEquals(index.bytes() + old, Q4LakePlacement.actualRillIndexBytes(pages.size()));
        assertTrue(Q4LakePlacement.actualRillIndexBytes(List.of(a)) >= index.bytes() + old);
        assertEquals(Q4LakePlacement.actualRillIndexBytes(10 * 9), Q4LakePlacement.aprioriRillIndexBytes(14, 12, 4));
    }

    @Test void emptyAndInvalidCountsKeepAllocationBoundaries() {
        assertEquals(0, Q4LakePlacement.aprioriCertificatesBytes(14, 12, 4, 3, 0));
        assertEquals(0, Q4LakePlacement.actualCertificatesBytes(List.of()));
        assertEquals(0, Q4LakePlacement.aprioriTrialReadersBytes(14, 12, 0));
        assertEquals(80, Q4LakePlacement.actualPlansBytes(0, false));
        assertEquals(new RillIndex(List.of()).bytes(), Q4LakePlacement.actualRillIndexBytes(0));
        for (int n : new int[]{0, 1, 255, 256, 257, 513}) {
            var queue = new Q4LakePlacement.FloodQueue(n, ignored -> {});
            for (int i = 0; i < n; i++) queue.add(i, -i);
            assertEquals(queue.bytes(), Q4LakePlacement.actualFloodQueueBytes(n));
        }
        assertThrows(IllegalArgumentException.class, () -> Q4LakePlacement.actualFloodQueueBytes(-1));
        assertThrows(IllegalArgumentException.class, () -> Q4LakePlacement.actualTrialReadersBytes(-2, -2, 0));
        assertThrows(IllegalArgumentException.class, () -> Q4LakePlacement.actualCertificateBytes(4, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> Q4LakePlacement.aprioriQ4Bytes(14, 12, 4, 0, 2, 3));
        assertThrows(ArithmeticException.class, () -> Q4LakePlacement.actualPlansBytes((1L << 29) + 1, true));
        assertThrows(ArithmeticException.class, () -> Q4LakePlacement.actualRillIndexBytes(Integer.MAX_VALUE));
        assertThrows(ArithmeticException.class, () -> Q4LakePlacement.actualProtectedOrderBytes(Long.MAX_VALUE));
        assertThrows(ArithmeticException.class, () -> Q4LakePlacement.aprioriCertificatesBytes(14, 12, 4, 3, Long.MAX_VALUE));
    }

    @Test void floodQueueRetainsSignedCoordinatesAndChargesTheLastPage() {
        var grants = new ArrayList<Long>();
        var queue = new Q4LakePlacement.FloodQueue(513, grants::add);
        for (int n = 0; n < 513; n++) queue.add(Integer.MIN_VALUE + n, -n);
        long shell = 64; // 16 byte header + 2 references + 3 ints + long, aligned to 16.
        assertEquals(shell + AdaptiveLeaves.arrayBytes(24), grants.getFirst());
        long peak = shell + AdaptiveLeaves.arrayBytes(24) + 2 * AdaptiveLeaves.arrayBytes(2048)
            + AdaptiveLeaves.arrayBytes(8);
        assertEquals(peak, Q4LakePlacement.actualFloodQueueBytes(513));
        assertEquals(peak, queue.bytes());
        assertEquals(queue.bytes(), grants.getLast());
        for (int n = 0; n < 513; n++) {
            long point = queue.remove();
            assertEquals(Integer.MIN_VALUE + n, (int) (point >> 32));
            assertEquals(-n, (int) point);
        }
        assertTrue(queue.isEmpty());
    }

    @Test void proposalAndPackedConnectionHoldOnlyTheirLivePages() {
        var gate = new Gate();
        var site = receipt(gate);
        long order = Q4LakePlacement.actualProtectedOrderBytes(site.protectedBlocks().size());
        long proposal = Q4LakePlacement.actualProposalMapsBytes(1, site.protectedBlocks().size());
        assertTrue(gate.proposals.contains(proposal + order + site.bytes()));
        assertEquals(0L, gate.proposals.getLast());
        assertEquals(List.of(site.bytes()), gate.receipts);
        long mask = ((Q4LakePlacement.Page) site.drySupport()).bytes();
        long queue = Q4LakePlacement.actualFloodQueueBytes(site.drySupport().size());
        assertEquals(mask, gate.workspace.getFirst());
        assertEquals(mask + queue, java.util.Collections.max(gate.workspace));
        assertEquals(0L, gate.workspace.getLast());
        gate.workspace.clear();
        var input = new HydrologyInput.Q4Placement(gate, null, (r, epoch, c) -> view(true, null), 0, () -> {});
        Q4LakePlacement.transferReceipts(input);
        assertEquals(0L, gate.receipts.getLast());
        Q4LakePlacement.verifyFinal(input, List.of(site), null, SolveControl.NONE);
        assertEquals(mask, gate.workspace.getFirst());
        assertTrue(gate.workspace.contains(mask + queue));
        assertEquals(0L, gate.workspace.getLast());
    }

    @Test void pricingFailuresPreserveTrialAndPackedRefusal() {
        var gate = new Gate();
        var diagnostic = new java.io.UncheckedIOException(new java.io.IOException("trace write"));
        gate.prices = new Q4LakePlacement.Pricing(event -> {
            if (event.startsWith("Q4_TRIAL_END ") || event.startsWith("Q4_FINAL_END ")) throw diagnostic;
        });
        gate.trialFailure = new IllegalStateException("trial failed");
        assertSame(gate.trialFailure, assertThrows(IllegalStateException.class, () -> receipt(gate)));
        assertArrayEquals(new Throwable[]{diagnostic}, gate.trialFailure.getSuppressed());
        assertEquals(0L, gate.proposals.getLast());

        gate.refusal = new PackedRefusal("lost anchor");
        var input = new HydrologyInput.Q4Placement(gate, null, (r, epoch, c) -> view(true, null), 0, () -> {});
        assertSame(gate.refusal, assertThrows(PackedRefusal.class, () ->
            Q4LakePlacement.verifyFinal(input, List.of(receipt()), null, SolveControl.NONE)));
        assertArrayEquals(new Throwable[]{diagnostic}, gate.refusal.getSuppressed());
    }

    @Test void packedRefusalKeepsItsIdentityAndTheViewCloseFailure() {
        var gate = new Gate();
        var rejection = gate.refusal = new PackedRefusal("lost anchor");
        var cleanup = new IllegalStateException("failed inner close");
        var input = new HydrologyInput.Q4Placement(gate, null, (r, epoch, c) -> new FilteredBase() {
            public double height(int x, int z) { throw new AssertionError(); }
            public boolean sample(int x, int z, BlockSample out) { throw new AssertionError(); }
            public void close() { throw cleanup; }
        }, 0, () -> {});
        var observed = assertThrows(PackedRefusal.class, () ->
            Q4LakePlacement.verifyFinal(input, List.of(receipt()), null, SolveControl.NONE));
        assertSame(rejection, observed);
        assertEquals("lost anchor", observed.getMessage());
        assertArrayEquals(new Throwable[]{cleanup}, observed.getSuppressed());
    }

    @Test void interruptedHandoffRetiresOnlyUncommittedPagesAndPreservesTheCause() {
        var row = receipt();
        for (var cause : List.of(new RuntimeException("capacity"), new java.util.concurrent.CancellationException())) {
            var pending = new EpochDryLakeHeads.Pending();
            var committed = new ArrayList<Admission>() {
                @Override public boolean add(Admission value) {
                    if (size() == 2) throw cause;
                    return super.add(value);
                }
            };
            committed.add(row);
            pending.add(row);
            pending.add(row);
            long directory = pending.bytes() - 2 * row.bytes();
            assertSame(cause, assertThrows(RuntimeException.class, () -> pending.moveTo(committed)));
            assertEquals(directory, pending.bytes());
            assertEquals(2, committed.size());
            assertSame(row, committed.getFirst());
            assertSame(row, committed.getLast());
            var later = new ArrayList<Admission>();
            pending.moveTo(later);
            assertTrue(later.isEmpty());
        }
    }

    @Test void pagesMoveWithoutCopyingOrChangingEvidence() {
        var a = receipt();
        assertEquals(1, a.epoch());
        assertEquals(1, a.lakeKey());
        assertEquals(4, a.latticeSpacing());
        assertEquals(16, a.paidArea());
        assertEquals(1, a.paidColumns());
        assertEquals(273, a.wetBefore());
        assertEquals(20, a.lakeWater());
        assertEquals(2, a.minimumMeanDepth());
        assertEquals(Set.of(PAID), a.paidBlocks());
        assertEquals(new Column(4, 0), a.wetReceiver());
        var wet = new HashSet<Column>();
        for (int z = -4; z <= 8; z++) for (int x = 1; x <= 21; x++) wet.add(new Column(x, z));
        wet.remove(PAID);
        assertEquals(wet, a.retainedWet());
        assertEquals(Set.of(new Column(0, 0), new Column(20, 8), new Column(24, 8)), a.protectedBlocks().keySet());
        assertEquals(new ProtectedColumn(16, 20, BlockSample.LAKE), a.protectedBlocks().get(a.wetAnchor()));
        assertEquals(new ProtectedColumn(22, Double.NaN, BlockSample.FLOODPLAIN), a.protectedBlocks().get(a.outlet()));
        var dry = new HashSet<Column>();
        // The wet lattice starts at column 5. Its two-cell apron begins at -16 + (5 - 2) * 4.
        for (int z = -8; z <= 8; z++) for (int x = -4; x <= 8; x++) {
            var c = new Column(x, z);
            if (x * x + z * z <= 64 && !wet.contains(c)) dry.add(c);
        }
        assertEquals(dry, a.drySupport());
        assertEquals(64 + AdaptiveLeaves.arrayBytes(112) + 80 + 2 * (48 + AdaptiveLeaves.arrayBytes(40))
            + 32 + AdaptiveLeaves.arrayBytes(13 * 12) + 96 + AdaptiveLeaves.arrayBytes(12)
            + 2 * AdaptiveLeaves.arrayBytes(24) + AdaptiveLeaves.arrayBytes(3), a.bytes());
        var pending = new EpochDryLakeHeads.Pending();
        var committed = new ArrayList<Admission>();
        pending.add(a);
        long held = pending.bytes();
        pending.moveTo(committed);
        assertSame(a, committed.getFirst());
        assertEquals(held - a.bytes(), pending.bytes());
        pending.add(a);
        pending.clear();
        pending.moveTo(committed);
        assertEquals(1, committed.size());
    }
}
