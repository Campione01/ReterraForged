package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BankCapacityTest {
    private static final int W = 41, BED = 20 * W + 20;
    private final Lattice grid = new Lattice(W, W, 8);
    private final ErosionParameters p = ErosionParameters.builder().build();
    private final FlowRouting flow = new FlowRouting(grid);
    private final int[] basins = new int[grid.size];
    private final ErosionState state;
    private final EpochWriteMask mask = new EpochWriteMask(grid.size);

    BankCapacityTest() {
        float[] base = new float[grid.size], ones = new float[grid.size];
        byte[] owned = new byte[grid.size];
        Arrays.fill(base, 200);
        Arrays.fill(ones, 1);
        Arrays.fill(owned, (byte) 1);
        state = new ErosionState(grid, base, owned, ones, ones, 62);
        state.epochOwned = owned;
        state.epochWriteMask = mask;
        state.supply = new SparseColumn(grid.size, 0f);
        state.alluvium = new float[grid.size];
        state.deposited = new SparseColumn(grid.size, 0f);
        CriticalSlopes.hold(state, 1);
        Arrays.fill(basins, 10);
        mask.finish(basins);
        for (int i = 0; i < grid.size; i++) {
            int dir = i / W < 20 ? 2 : i / W > 20 ? 6 : 0;
            flow.receiver[i] = grid.onBorder(i) ? -1 : i + grid.offset[dir];
            flow.direction[i] = (byte) dir;
        }
        reach(BED);
        state.z[BED + 1] = 80;
        flow.chunkCount = 1;
    }

    @Test
    void sectionReservesOnlyTheWetWidthBeyondTheLastHalfCell() {
        assertEquals(0.0, BankCapacity.occupiedRun(3, 8));
        assertEquals(2.0, BankCapacity.occupiedRun(6, 8));
        assertEquals(4.0, BankCapacity.occupiedRun(12, 16));
    }

    private void reach(int node) {
        flow.stack[flow.stackSize++] = node;
        flow.chunkStart[0] = 0;
        flow.chunkStart[1] = flow.stackSize;
        flow.area[node] = 500000;
        mask.land().set(node);
    }

    private BankCapacity prepare() {
        return BankCapacity.prepare(state, flow, p, state.z0, new float[grid.size], SolveControl.NONE, false);
    }

    @Test
    void unsupportedPlainAndNaturalValleyDoNotGetTheSameDepth() {
        double flat = 200 - prepare().minimum(BED);
        assertEquals(Math.sqrt(96 * 8), flat, 0.001);
        for (int j = 1; j < 20; j++) {
            state.z0[BED + j * W] += 4 * j;
            state.z0[BED - j * W] += 4 * j;
        }
        double valley = 200 - prepare().minimum(BED);
        assertTrue(valley > flat + 40);
        Arrays.fill(state.z0, 200);
        CriticalSlopes.hold(state, 1.4);
        assertTrue(200 - prepare().minimum(BED) > flat);
    }

    @Test
    void nearDivideLimitsBothBanksAndNoMaterialCrossesIt() {
        basins[BED - 3 * W] = 12;
        assertEquals(184f, prepare().minimum(BED));
        state.epochOwned[BED + W] = 0;
        assertEquals(200f, prepare().minimum(BED));
    }

    @Test
    void shoreAndHardCliffEndTheSectionWithoutRaisingAnExistingCut() {
        state.lakeId.set(BED - 2 * W, 0);
        assertEquals(192f, prepare().minimum(BED));
        state.lakeId.set(BED - 2 * W, -1);
        state.z0[BED + W] += 40;
        assertEquals(200f, prepare().minimum(BED));
        state.z[BED] = 165;
        assertEquals(165f, prepare().minimum(BED));
    }

    @Test
    void incisionOnlyPaysForTheAcceptedDrop() {
        state.alluvium[BED] = 20;
        state.deposited.set(BED, 5);
        state.supply.set(BED, 1);
        state.lakeId.set(BED + 2 * W, 0);
        var report = new StreamPowerIncision.Report();
        try (var workers = new RowParallel(1)) {
            StreamPowerIncision.apply(state, flow, p, report, workers, prepare());
        }
        assertEquals(192f, state.z[BED]);
        assertEquals(8f, state.lastDrop.get(BED));
        assertEquals(9f, state.supply.get(BED));
        assertEquals(12f, state.alluvium[BED]);
        assertEquals(0f, state.deposited.get(BED));
        assertEquals(8 * 64, report.incisedVolume);
    }

    @Test
    void headwaterBoundReachesTheReceiverBeforeTheDownstreamFirstPass() {
        state.z[BED + 1] = 200;
        state.z[BED + 2] = 80;
        reach(BED + 1);
        flow.stack[0] = BED + 1;
        flow.stack[1] = BED;
        state.epochOwned[BED + W] = 0;
        var capacity = prepare();
        assertEquals(200f, capacity.minimum(BED));
        assertEquals(192f, capacity.minimum(BED + 1));
        try (var workers = new RowParallel(2)) {
            StreamPowerIncision.apply(state, flow, p, new StreamPowerIncision.Report(), workers, capacity);
        }
        assertEquals(192f, state.z[BED + 1]);
        assertEquals(200f, state.z[BED]);
    }

    @Test
    void confluentArmBorrowsOnlyTheSharedDownstreamCapacity() {
        state.z[BED + 1] = 200;
        reach(BED + 1);
        flow.stack[0] = BED + 1;
        flow.stack[1] = BED;
        flow.area[BED + W] = 400000;
        state.lakeId.set(BED + 1 + 3 * W, 0);
        assertEquals(184f, prepare().minimum(BED));
        flow.receiver[BED + W] = BED + 2 * W;
        assertEquals(200f, prepare().minimum(BED));
    }

    @Test
    void toeSkipsOnlyTheContinuousBedOfThisReach() {
        state.floorRecord = new FloorRecord(grid.size, 30);
        int bank = BED + W;
        state.floorRecord.put(bank, 200, BED, 2);
        state.lakeId.set(BED + 3 * W, 0);
        assertEquals(192f, prepare().minimum(BED));
        // A high, abandoned floor remains dry bank. Its old stamp is not a lake or a divide.
        state.z[bank] = 215;
        assertEquals(184f, prepare().minimum(BED));
        state.z[bank] = 200;
        state.floorRecord.put(bank, 200, BED + 4, 2);
        assertEquals(184f, prepare().minimum(BED));
        state.minElevation = new SparseColumn(grid.size, Float.NEGATIVE_INFINITY);
        state.minElevation.set(bank, 191);
        assertEquals(200f, prepare().minimum(BED));
    }

    @Test
    void aWeatheredCapUsesHorizontalRoomBeforeHardRock() {
        var geology = StreamPowerIncision.Geology.create(14, state.z0);
        state.epochOriginZ = -160;
        state.lakeId.set(BED + 2 * W, 0);
        state.lakeId.set(BED - 2 * W, 0);
        for (int x = -50000; x <= 50000; x += 64) {
            var l = geology.sampler.column(x, -8, 200);
            var r = geology.sampler.column(x, 8, 200);
            boolean bothHard = true;
            for (int y = 198; y >= 178; y--) {
                if (l.kind(y) != 2 || r.kind(y) != 2) {
                    bothHard = false;
                    break;
                }
            }
            if (!bothHard) continue;
            state.epochOriginX = x - 160;
            var result = BankCapacity.prepare(state, flow, p, state.z0, new float[grid.size], SolveControl.NONE, false, geology);
            double depth = 2 + (8 - 2 / 0.7) * StreamPowerIncision.Geology.HARD_SLOPE;
            assertEquals(200 - depth, result.minimum(BED), 0.00002);
            return;
        }
        fail("missing two-sided hard rock sample");
    }

    @Test
    void hardWedgeRetreatsOverburdenWithoutChargingItself() {
        var side = new BankCapacity.Side();
        side.reset();
        side.advance(4, 0.7, false, 16.8);
        assertEquals(5.6, side.spent, 1e-10);
        side.advance(8, 4, true, 16.8);
        assertEquals(18.8, side.affordable, 1e-10);
        assertEquals(28, side.spent, 1e-10);
        assertEquals(34.8, side.depth, 1e-10);
        side.reset();
        side.advance(24, 4, true, 16.8);
        assertEquals(0, side.spent, 1e-10);
        assertEquals(96, side.depth, 1e-10);
        assertTrue(Double.isInfinite(side.affordable));
    }

    @Test
    void aBuriedWeakSeamPaysOnlyItsOwnTriangleAndTheWeakCover() {
        var side = new BankCapacity.Side();
        side.reset();
        side.advance(4, 1, false, 26);
        side.advance(2, 4, true, 26);
        side.advance(4, 1, false, 26);
        // 8 + 8 already spent. 4*h + h*h/2 = 10 gives h = 2.
        assertEquals(14, side.affordable, 1e-10);
        assertEquals(40, side.spent, 1e-10);
        side.reset();
        side.advance(80, 0.9, false, 384);
        assertEquals(Math.sqrt(0.9 * 768), side.affordable, 1e-10);
    }

    @Test
    void capReliefStillObeysTheNearestProtectedBank() {
        var tags = new java.util.ArrayList<>(NativeStrata.Input.defaults(14, 600).tags());
        for (int i = 0; i < tags.size(); i++) tags.set(i, java.util.List.of("minecraft:granite"));
        var geology = StreamPowerIncision.Geology.create(new NativeStrata.Input(14, 600, tags, false), state.z0);
        var full = BankCapacity.prepare(state, flow, p, state.z0, new float[grid.size], SolveControl.NONE, false, geology);
        assertEquals(104, full.minimum(BED), 0.001); // The hard wedge reaches the 96-block incision limit.
        state.lakeId.set(BED + 2 * W, 0);
        var atLake = BankCapacity.prepare(state, flow, p, state.z0, new float[grid.size], SolveControl.NONE, false, geology);
        assertEquals(198 - 4 * (8 - 2 / 0.7), atLake.minimum(BED), 0.001);
    }

    @Test
    void defaultBudgetChargesWeakCoverAndHardRateIsSelectable() {
        assertEquals(0.55, StreamPowerIncision.Geology.HARD_RATE);
        assertTrue(BankCapacity.WEAK_RETREAT);
        assertEquals(0.20, StreamPowerIncision.Geology.hardRate("0.20"));
        assertThrows(IllegalArgumentException.class, () -> StreamPowerIncision.Geology.hardRate("NaN"));
        assertThrows(IllegalArgumentException.class, () -> StreamPowerIncision.Geology.hardRate("0"));
        var side = new BankCapacity.Side();
        side.reset();
        side.section(10, 4, true, 50);
        assertEquals(0, side.spent, 1e-12);
        assertEquals(40, side.depth, 1e-12);
        assertTrue(Double.isInfinite(side.affordable));
    }

    @Test
    void sectionPaysForAConnectedFlankOnceAndKeepsTheOppositeLake() {
        var lake = new LakeEvolution(grid);
        var geology = StreamPowerIncision.Geology.create(14L, state.z0);
        mask.begin(grid.size);
        state.lakeId.set(BED - W, 0);
        state.z[BED] = 150;
        state.lastDrop.set(BED, 4);
        state.alluvium[BED + W] = 1;
        state.deposited.set(BED + W, 1);
        lake.scratchNodes()[0] = BED;
        var section = BankCapacity.prepare(state, flow, p, state.z0, lake.scratchHeights(), SolveControl.NONE, false, geology);
        section.retreat(lake, 1, SolveControl.NONE, 1);
        mask.commit();
        int bank = BED + W;
        double drop = 200 - state.z[bank];
        assertTrue(drop > 0 && drop <= 2);
        assertEquals(drop, state.supply.get(bank), 1e-6);
        assertEquals(Math.max(0, 1 - drop), state.alluvium[bank], 1e-6);
        assertEquals(state.alluvium[bank], state.deposited.get(bank));
        assertTrue(mask.collapse(bank));
        assertFalse(state.epochLandAllowed(bank));
        assertEquals(200, state.z[BED - W]);
        assertEquals(0, lake.scratchMarks()[bank]);
    }

    private void retreat(ErosionParameters parameters) {
        var lake = new LakeEvolution(grid);
        var geology = StreamPowerIncision.Geology.create(14L, state.z0);
        mask.begin(grid.size);
        lake.scratchNodes()[0] = BED;
        var section = BankCapacity.prepare(state, flow, parameters, state.z0, lake.scratchHeights(), SolveControl.NONE, false, geology);
        section.retreat(lake, 1, SolveControl.NONE, 1);
        mask.commit();
    }

    @Test
    void retreatRejectsAnInBasinFlankDrainingAcrossTheDivide() {
        int bank = BED + W;
        flow.receiver[bank] = bank + 1;
        flow.direction[bank] = 0;
        basins[bank + 1] = 12;
        state.z[bank + 1] = 140;
        state.z[BED] = 150;
        state.lastDrop.set(BED, 4);
        retreat(p);
        assertEquals(200f, state.z[bank]);
        assertEquals(0f, state.supply.get(bank));
        assertFalse(mask.collapse(bank));
        assertTrue(mask.collapse(BED - W));
    }

    @Test
    void looseCapCanRetreatBelowTheConfiguredSoftSlope() {
        var parameters = p.toBuilder().set("criticalSlopeSoft", "0.9").set("channelWidthCoefficient", "0.011").build();
        flow.area[BED] = 1_000_000;
        state.z[BED] = 198;
        state.lastDrop.set(BED, 2);
        // A 2.5-block run permits 1.75 blocks of loose cover. The soft-rock test would allow 2.25.
        retreat(parameters);
        assertEquals(199.75f, state.z[BED + W]);
        assertEquals(0.25f, state.supply.get(BED + W));
        assertTrue(mask.collapse(BED + W));
    }

    @Test
    void upwardIntegrationUsesTheFrozenContact() {
        var groups = new java.util.ArrayList<>(NativeStrata.Input.defaults(14, 600).tags());
        for (int i = 0; i < groups.size(); i++) groups.set(i, java.util.List.of("minecraft:granite"));
        var geology = StreamPowerIncision.Geology.create(new NativeStrata.Input(14, 600, groups, false), state.z0);
        var profile = new StreamPowerIncision.Profile();
        profile.load(geology, state, BED);
        assertEquals(4.0, profile.bankRise(10, 1), 1e-8);
        assertEquals(8.7, profile.bankRise(10, 3), 1e-8);
        assertEquals(0.7, profile.bankRise(2, 1), 1e-8);
    }

    @Test
    void aDryFlankDoesNotAcquireAnotherRiverFloor() {
        flow.area[BED] = 0;
        assertEquals(Float.NEGATIVE_INFINITY, prepare().minimum(BED));
    }

    @Test
    void eachShoulderFailsOnItsOwnAndKeepsItsInheritedRelief() {
        assertTrue(BankCapacity.fails(200, 169, 200, 200, 30));
        assertFalse(BankCapacity.fails(200, 170, 200, 200, 30));
        assertFalse(BankCapacity.fails(130, 130, 210, 210, 30));
        assertFalse(BankCapacity.fails(130, 100, 210, 210, 30));
        assertTrue(BankCapacity.fails(130, 99, 210, 210, 30));
    }

    @Test
    void anInheritedGorgePaysForFailureWithoutANewBedCut() {
        var lake = new LakeEvolution(grid);
        var geology = StreamPowerIncision.Geology.create(14L, state.z0);
        mask.begin(grid.size);
        state.epochRead = new ReadParameters();
        state.z[BED] = 100;
        state.lakeId.set(BED - W, 0);
        basins[BED + 3 * W] = 11;
        var section = BankCapacity.prepare(state, flow, p, state.z0, lake.scratchHeights(), SolveControl.NONE, false, geology);
        section.retreat(lake, 0, SolveControl.NONE, 2);
        mask.commit();
        assertEquals(100, state.z[BED]);
        assertEquals(0, state.supply.get(BED));
        assertTrue(state.z[BED + W] < 120);
        assertTrue(state.z[BED + 2 * W] < 140);
        assertEquals(200, state.z[BED + 3 * W]);
        assertEquals(200, state.z[BED - W]);
        assertEquals(200.0, state.z[BED + W] + (double) state.supply.get(BED + W), 0.00001);
        assertEquals(200.0, state.z[BED + 2 * W] + (double) state.supply.get(BED + 2 * W), 0.00001);
        assertFalse(state.epochLandAllowed(BED + W));
        assertTrue(mask.collapse(BED + W));
        assertEquals(0, lake.scratchMarks()[BED + W]);
    }

    private void collapse(double bed) {
        collapse(bed, new ReadParameters());
    }

    private void collapse(double bed, ReadParameters read) {
        var lake = new LakeEvolution(grid);
        var geology = StreamPowerIncision.Geology.create(14L, state.z0);
        mask.begin(grid.size);
        state.epochRead = read;
        state.z[BED] = (float) bed;
        flow.area[BED] = (float) p.channelHeadArea;
        var section = BankCapacity.prepare(state, flow, p, state.z0, lake.scratchHeights(), SolveControl.NONE, false, geology);
        section.retreat(lake, 0, SolveControl.NONE, 2);
        mask.commit();
    }

    // A second seed beside the bank, `side` rows from the bed: its offer to the bank waits on the bank's drain, which
    // the bed's own scarp lowers. Mirrored across the bed, the two seeds are found in the opposite order.
    private float lateDrain(int side, int dx, float toe) {
        int drain = BED + side * W, bank = BED + 2 * side * W, seed = bank + dx;
        reach(seed);
        flow.area[seed] = (float) p.channelHeadArea;
        state.z[seed] = toe;
        collapse(150);
        assertEquals(162, state.z[drain]);
        assertEquals(200f - state.z[bank], state.supply.get(bank), "the final cut is paid once");
        return state.z[bank];
    }

    @Test
    void aBankSettlesTheSameWhicheverScarpIsFoundFirst() {
        for (int dx : new int[] {-1, 1}) {
            for (float toe : new float[] {150, 153}) {
                double target = Math.max(toe + 12.0, 162 + p.epsilon);
                float expected = (float) target;
                if (expected < target) expected = Math.nextUp(expected);
                String at = "dx " + dx + ", toe " + toe;
                assertEquals(expected, new BankCapacityTest().lateDrain(-1, dx, toe), "found first, " + at);
                assertEquals(expected, new BankCapacityTest().lateDrain(1, dx, toe), "found last, " + at);
            }
        }
    }

    @Test
    void aLowFloorOnOneSideDoesNotHoldUpTheOppositeScarp() {
        state.z[BED - W] = 150;
        collapse(150);
        assertEquals(162, state.z[BED + W]);
        assertEquals(38, state.supply.get(BED + W));
        assertEquals(150, state.z[BED - W]);
        assertEquals(150, state.z[BED]);
    }

    @Test
    void aSmallUndercutOfASteepNativeFaceDoesNotStartAThinSkinRetreat() {
        state.z0[BED + W] = 230;
        state.z[BED + W] = 230;
        collapse(199);
        assertEquals(230, state.z[BED + W]);
        assertEquals(0, state.supply.get(BED + W));
        assertEquals(199, state.z[BED]);
    }

    @Test
    void anOpenedFillFailsLikeItsBankButAFillHoldingALakeStays() {
        state.flags[BED + W] |= NodeFlags.FILLED;
        state.flags[BED - W] |= NodeFlags.FILLED;
        state.lakeId.set(BED - 2 * W, 0);
        collapse(170);
        assertEquals(182, state.z[BED + W]);
        assertEquals(18, state.supply.get(BED + W));
        assertEquals(200, state.z[BED - W]);
    }

    @Test
    void aFaceHigherThanTheReadSideCanRampFailsBackToTheSideWall() {
        collapse(170);
        assertEquals(182, state.z[BED + W]);
        assertEquals(182, state.z[BED - W]);
        assertEquals(18, state.supply.get(BED - W));
    }

    // With a read ramp shorter than the cell, the side wall across the cell sets the failure height.
    @Test
    void aFaceBelowTheSideWallAcrossAWideCellStands() {
        state.z[BED + W] = state.z[BED - W] = 199;
        state.z[BED - 1] = 215;
        var read = new ReadParameters();
        read.sideReach = 4;
        collapse(190, read);
        assertEquals(199, state.z[BED + W]);
        assertEquals(215, state.z[BED - 1]);
    }

    @Test
    void aFaceAboveTheSideWallAcrossAWideCellFails() {
        state.z[BED + W] = state.z[BED - W] = 203;
        state.z[BED - 1] = 215;
        var read = new ReadParameters();
        read.sideReach = 4;
        collapse(190, read);
        assertEquals(202, state.z[BED + W]);
        assertEquals(202, state.z[BED - 1]);
    }

    @Test
    void aFaceTheReadSideCanRampStands() {
        collapse(176);
        assertEquals(200, state.z[BED + W]);
        assertEquals(200, state.z[BED - W]);
        assertEquals(0, state.supply.get(BED - W));
    }

    @Test
    void aDryIncisedHeadKeepsItsDepthWhileTheFlanksFail() {
        var lake = new LakeEvolution(grid);
        var geology = StreamPowerIncision.Geology.create(14L, state.z0);
        mask.begin(grid.size);
        state.epochRead = new ReadParameters();
        state.z[BED] = 135;
        flow.area[BED] = (float) p.channelHeadArea;
        var section = BankCapacity.prepare(state, flow, p, state.z0, lake.scratchHeights(), SolveControl.NONE, false, geology);
        section.retreat(lake, 0, SolveControl.NONE, 2);
        mask.commit();
        assertEquals(135, state.z[BED]);
        assertEquals(147, state.z[BED + W]);
        assertEquals(147, state.z[BED - W]);
        assertEquals(53, state.supply.get(BED - W));
    }

    @Test
    void aCancelledSeedScanStopsEvenWithoutAFailureOrPassage() {
        var lakes = new LakeEvolution(grid);
        var geology = StreamPowerIncision.Geology.create(14L, state.z0);
        mask.begin(grid.size);
        state.epochRead = new ReadParameters();
        var section = BankCapacity.prepare(state, flow, p, state.z0, lakes.scratchHeights(), SolveControl.NONE, false, geology);
        var stop = new SolveControl() {
            @Override public boolean cancelled() { return true; }
            @Override public void progress(String stage, double fraction) {}
        };
        assertThrows(java.util.concurrent.CancellationException.class, () -> section.retreat(lakes, 0, stop, 1));
        assertArrayEquals(new byte[grid.size], lakes.scratchMarks());
    }

    @Test
    void aGrowingScarpQueueAndItsPaymentBothPollAndReleaseScratch() {
        // Alternating low channels and dry banks force more than one polling interval.
        for (boolean duringPayment : new boolean[]{false, true}) {
            var g = new Lattice(131, 131, 8);
            int n = g.size;
            float[] base = new float[n], ones = new float[n];
            Arrays.fill(base, 200);
            Arrays.fill(ones, 1);
            byte[] owned = new byte[n];
            Arrays.fill(owned, (byte) 1);
            var st = new ErosionState(g, base, owned, ones, ones, 62);
            st.epochOwned = owned;
            st.epochRead = new ReadParameters();
            st.epochWriteMask = new EpochWriteMask(n);
            st.epochWriteMask.finish(new int[n]);
            st.supply = new SparseColumn(n, 0f);
            var flow = new FlowRouting(g);
            var lakes = new LakeEvolution(g);
            var control = new SolveControl() {
                @Override public boolean cancelled() {
                    if (duringPayment) return st.supply.get(lakes.scratchNodes()[0]) > 0;
                    return lakes.scratchMarks()[lakes.scratchNodes()[0]] == 3
                        && lakes.scratchMarks()[lakes.scratchNodes()[4096]] == 2;
                }
                @Override public void progress(String stage, double fraction) {}
            };
            var tx = new EpochTransaction(st, new EpochDrainage(st, flow), p, control, new boolean[n]);
            tx.begin(new Round6Contracts.EpochKey("scarps", 15, 1), new SedimentTransport.Report(), false);
            for (int i = 0; i < n; i++) {
                if (g.onBorder(i)) continue;
                int x = i % g.width;
                flow.direction[i] = (byte) (x % 2 == 0 ? 6 : x == 1 ? 0 : 4);
                flow.receiver[i] = i + g.offset[flow.direction[i]];
                if (x % 2 == 0) {
                    st.epochWriteMask.land().set(i);
                    flow.area[i] = (float) p.channelHeadArea;
                    st.z[i] = 140;
                }
            }
            var geo = StreamPowerIncision.Geology.create(14L, base);
            var section = BankCapacity.prepare(st, flow, p, base, lakes.scratchHeights(), SolveControl.NONE, false, geo);
            var failure = assertThrows(java.util.concurrent.CancellationException.class,
                () -> section.retreat(lakes, 0, control, 1));
            assertArrayEquals(new byte[n], lakes.scratchMarks());
            tx.abort(failure);
            assertArrayEquals(base, st.z);
            assertArrayEquals(new float[n], SparseColumns.plain(st.supply));
        }
    }
}
