package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ValleyGradeProjectionTest {
    private static final int W = 13, I = 6 * W + 6, R = I + W + 1;
    private final Lattice lattice = new Lattice(W, W, 8);
    private final FlowRouting flow = new FlowRouting(lattice);
    private final ReadParameters parameters = new ReadParameters();
    private final float[] floor;
    private final ValleyGradeProjection.Counts stats = new ValleyGradeProjection.Counts();
    private final ErosionState state;
    private final float[] dz = new float[lattice.size];
    private final byte[] flags = new byte[lattice.size], extra = new byte[lattice.size];
    private final int[] basins = new int[lattice.size];

    ValleyGradeProjectionTest() {
        float[] base = new float[lattice.size], ones = new float[lattice.size];
        byte[] owned = new byte[lattice.size];
        Arrays.fill(base, 160);
        Arrays.fill(ones, 1);
        Arrays.fill(owned, (byte) 1);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        Arrays.fill(flow.receiver, -1);
        state = new ErosionState(lattice, base, owned, ones, ones, 62);
        var mask = state.epochWriteMask = new EpochWriteMask(lattice.size);
        state.epochOwned = owned;
        mask.begin(lattice.size);
        for (int i : new int[]{I - W, I - 1, I - W - 1, I, R, R + W + 1, R + 2 * (W + 1), R + 3 * (W + 1), R + 4 * (W + 1)}) {
            flags[i] |= StoredForm.FLOODPLAIN;
            dz[i] = -48;
            state.z[i] = 112;
            mask.land().set(i);
        }
        state.z[R] = 111;
        dz[R] = -49;
        flow.receiver[I] = R;
        for (int j = 0; j < 5; j++) {
            int node = R + j * W;
            flow.receiver[node] = node + W;
            state.z[node + W] = 110 - j;
        }
        floor = state.finalElevation();
        flow.stack[0] = I;
        flow.stackSize = 1;
        flow.direction[I] = 1;
        flow.area[I] = 40000;
        Arrays.fill(basins, 7);
        mask.commit();
        mask.finish(basins);
    }

    private void project() {
        apply(new java.util.BitSet());
    }

    private void apply(java.util.BitSet blocked) {
        ValleyGradeProjection.apply(state, flow, parameters, dz, floor, flags, extra, SolveControl.NONE, blocked,
            (x, z) -> 160, 0, 0, stats);
    }

    private ValleySection section() {
        return new ValleySection(state, 0, 0, dz, floor, flags, extra, parameters);
    }

    @Test void diagonalContactIncludesBothStairSteps() {
        Arrays.fill(dz, 0);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        for (int j = -5; j <= 5; j++) dz[I + j * (W + 1)] = -60;
        // Even a constant-depth oblique slot has a mid-edge barrier.
        double rise = section().measure(I, true, (x, z) -> 160);
        assertTrue(rise > 2 && rise < 5);
    }

    @Test void aDiagonalCrackIsNotAnOutlet() {
        Arrays.fill(dz, 0);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        double rise = section().measure(I, true, (x, z) -> x == z ? 100 : 110);
        assertEquals(10, rise);
    }

    private void openValley() {
        Arrays.fill(dz, 0);
        Arrays.fill(floor, 160);
        for (int k = -5; k <= 5; k++) {
            dz[I + k] = dz[I - W + k] = -48;
            floor[I + k] = floor[I - W + k] = 112;
        }
    }

    @Test void twoControlValleyWithAFreeExitIsUnchanged() {
        stats.sections = false;
        openValley();
        float[] before = dz.clone();
        project();
        assertArrayEquals(before, dz);
    }

    @Test void sectionChecksTheShelfBeyondTheTwoControlExit() {
        assertTrue(stats.sections);
        openValley();
        float[] physical = state.z.clone();
        project();
        assertEquals(-24f, dz[I - W - 1]);
        assertArrayEquals(physical, state.z);
    }

    @Test void nativeDepressionIsNotChargedToTheProjection() {
        stats.sections = false; // Original projection without the section coverage filter.
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        flags[I] |= StoredForm.WALL;
        float[] before = dz.clone();
        ValleyGradeProjection.apply(state, flow, parameters, dz, floor, flags, extra, SolveControl.NONE,
            new java.util.BitSet(), (x, z) -> x == 46 && z == 46 ? 100 : 160, 0, 0, stats);
        assertEquals(1, stats.nativeKept);
        assertArrayEquals(before, dz);
    }

    @Test void sectionPreservesTheNativeDepressionAndPhysicalHeights() {
        assertTrue(stats.sections);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        flags[I] |= StoredForm.WALL;
        float[] physical = state.z.clone();
        float[] original = state.z0.clone();
        ValleyGradeProjection.apply(state, flow, parameters, dz, floor, flags, extra, SolveControl.NONE,
            new java.util.BitSet(), (x, z) -> x == 46 && z == 46 ? 100 : 160, 0, 0, stats);
        assertArrayEquals(physical, state.z);
        assertArrayEquals(original, state.z0);
        assertEquals(0, stats.nativeKept);
    }

    @Test void rillStencilCannotReceiveCompensatingCut() {
        stats.sections = false; // Original projection without the section coverage filter.
        var blocked = new java.util.BitSet();
        blocked.set(R);
        float[] before = dz.clone();
        apply(blocked);
        assertArrayEquals(before, dz);
    }

    @Test void sectionMayReturnCutButNeverIncisesTheRillStencilFurther() {
        assertTrue(stats.sections);
        var blocked = new java.util.BitSet();
        blocked.set(R);
        float[] before = dz.clone();
        float[] physical = state.z.clone();
        apply(blocked);
        assertEquals(-31f, dz[I - W - 1]);
        for (int k = 0; k < dz.length; k++) assertTrue(dz[k] >= before[k]);
        assertArrayEquals(physical, state.z);
    }

    @Test void lakeOutletProtectsTheDownstreamGuide() {
        var blocked = new java.util.BitSet();
        new RillProjectionGuard(blocked, state, flow, -512, -256).spill(I, R);
        assertTrue(blocked.get(R + 3 * W + 2));
        assertTrue(blocked.get(I - 1 - W));
    }

    @Test void brokenReceiverChainIsNotAnExit() {
        flow.receiver[R] = -1;
        float[] before = dz.clone();
        project();
        assertArrayEquals(before, dz);
    }

    private double amount() {
        double sum = 0;
        for (float v : dz) sum += v;
        return sum;
    }

    @Test void narrowingDoesNotDebitMaterialTwice() {
        float[] physical = state.z.clone();
        double before = amount();
        project();
        assertTrue(dz[I] > -48);
        assertTrue(dz[I] <= -24);
        assertEquals(before + stats.returned * StoredForm.DZ_QUANTUM, amount());
        for (int j : new int[]{I, I - W, I - 1, I - W - 1, R}) {
            assertEquals(state.z0[j] + dz[j], floor[j]);
        }
        assertTrue(section().measure(I, true, (x, z) -> 160) <= 8);
        ValleyGradeProjection.release(state, floor, flags);
        assertArrayEquals(physical, floor);
        assertArrayEquals(physical, state.z);
    }

    @Test void foreignBasinIsNotAReceiver() {
        basins[R] = 8;
        float[] before = dz.clone();
        project();
        assertArrayEquals(before, dz);
    }

    @Test void aHistoricalBreachDoesNotFreezeACommittedDryFloor() {
        for (int i = 0; i < lattice.size; i++) {
            if (dz[i] < 0) state.flags[i] |= NodeFlags.BREACHED;
        }
        float[] physical = state.z.clone();
        project();
        assertTrue(stats.breachMoves > 0);
        assertTrue(dz[I] > -48);
        assertArrayEquals(physical, state.z);
    }

    @Test void breachCannotOverrideLakeOutletProtection() {
        state.flags[I] |= NodeFlags.BREACHED | NodeFlags.LAKE_OUTLET;
        float[] before = dz.clone();
        project();
        assertArrayEquals(before, dz);
    }

    /** Rows on controls with these limits. A demand on low {@code k} names the control that lifts it and the one that lifts its saddle. */
    private static ValleyRows rows(double... limits) {
        var rows = new ValleyRows(java.util.stream.IntStream.range(0, limits.length).toArray(), limits);
        rows.grow(8);
        return rows;
    }

    /** Most rows have few shares, so the shares outgrow their arrays at other times than the rows. */
    @Test void growingRowsAskForTheArraysTheyReplaceOnly() {
        var rows = new ValleyRows(new int[]{0, 1}, new double[]{12, 12});
        int alone = 0;
        for (int low = 0; low < 5000; low++) {
            if (low % 8 == 0) {
                long bytes = rows.bytes(), growth = rows.growth(8), outgrown = rows.outgrown(8);
                rows.grow(8);
                assertEquals(bytes + growth - outgrown, rows.bytes());
                assertEquals(0, rows.growth(8));
                assertEquals(0, rows.outgrown(8));
                if (growth > 0 && growth < rows.bytes() - 2048) alone++;
            }
            rows.open();
            rows.add(low % 2, 0.5, false);
            rows.close(low, 9999, 1);
        }
        assertTrue(alone > 2, alone + " growths of one kind");
    }

    @Test void cappedSupportsLeaveTheRemainingConstraintToTheirNeighbours() {
        var rows = rows(1, 6);
        rows.open();
        rows.add(0, 0.5, false);
        rows.add(1, 0.25, false);
        assertFalse(rows.close(1, 2, 1.5));
        rows.merge();
        assertTrue(rows.relax(SolveControl.NONE));
        assertEquals(1, rows.amount(0));
        assertEquals(4, rows.amount(1), 1e-6);
        assertArrayEquals(new int[]{(int) (1 / ValleyRows.UNIT), (int) (4 / ValleyRows.UNIT)}, rows.ticks);
    }

    @Test void sharedSaddleRemainsInBothInequalities() {
        var rows = rows(12, 12);
        for (int low = 0; low < 2; low++) {
            rows.open();
            rows.add(low, 0.5, false);
            rows.add(1 - low, low == 0 ? 0.125 : 0.25, true);
            rows.close(low, 9, low == 0 ? 1.5 : 2);
        }
        rows.merge();
        rows.relax(SolveControl.NONE);
        assertEquals(1.5, 0.5 * rows.amount(0) - 0.125 * rows.amount(1), 1e-6);
        assertEquals(2, 0.5 * rows.amount(1) - 0.25 * rows.amount(0), 1e-6);
    }

    @Test void reverseFloodFindsBothLowsAndTheSamePass() {
        var f = new ValleyFlood(7);
        float[] ground = new float[49];
        Arrays.fill(ground, 130);
        ground[22] = 100;
        ground[23] = 108;
        ground[24] = 101;
        ground[17] = 109;
        ground[10] = 111;
        ground[3] = 90;
        ground[0] = ground[8] = ground[16] = 90;
        f.compute(ground);
        assertEquals(111, f.level[22]);
        assertEquals(111, f.level[24]);
        assertEquals(10, f.outlet[22]);
        assertEquals(10, f.outlet[24]);
    }

    @Test void candidateOrderCannotChangeThePackedResult() {
        var other = new ValleyGradeProjectionTest();
        flow.stackSize = other.flow.stackSize = 2;
        flow.stack[1] = R;
        other.flow.stack[0] = R;
        other.flow.stack[1] = I;
        project();
        other.project();
        assertTrue(stats.moves > 0);
        assertArrayEquals(dz, other.dz);
        assertArrayEquals(floor, other.floor);
        assertEquals(stats.returned, other.stats.returned);
    }

    @Test void anInteriorSaddleCanDrainOnlyToATruncatedShelf() {
        var local = new ValleyFlood(7);
        float[] heights = new float[49];
        Arrays.fill(heights, 130);
        heights[24] = 100;
        heights[23] = 110;
        heights[22] = heights[21] = 105;
        heights[25] = 114;
        heights[26] = heights[27] = 98;
        local.compute(heights);
        assertEquals(23, local.outlet[24]);
        assertTrue(local.truncated(heights, 24));

        var wider = new ValleyFlood(9);
        float[] expanded = new float[81];
        Arrays.fill(expanded, 130);
        for (int z = 0; z < 7; z++) System.arraycopy(heights, z * 7, expanded, z * 9 + 10, 7);
        expanded[44] = 95;
        wider.compute(expanded);
        assertFalse(wider.truncated(expanded, 40));
        assertEquals(114, wider.level[40]);
        assertEquals(41, wider.outlet[40]);
    }

    @Test void avoidLiftingTheOutletWhenTwoSupportsGiveTheSameGain() {
        var rows = rows(12, 12);
        // The near control also lifts the saddle by an eighth.
        rows.open();
        rows.add(0, 0.625, false);
        rows.add(1, 0.5, false);
        rows.add(0, 0.125, true);
        rows.close(1, 2, 3);
        rows.merge();
        rows.relax(SolveControl.NONE);
        assertEquals(2, rows.amount(0), 1e-6);
        assertEquals(4, rows.amount(1), 1e-6);
    }

    @Test void wetContactIsImmutable() {
        flags[R + 2] |= StoredForm.CHANNEL;
        float[] before = dz.clone();
        project();
        assertArrayEquals(before, dz);
    }

    @Test void identicalProjectionInputsReplayBothSurfacesExactly() {
        float[] original = dz.clone(), physical = floor.clone();
        var blocked = new java.util.BitSet();
        stats.capture = new ValleyGradeProjection.Memo(null, state, flow, parameters);
        project();
        var next = new ValleyGradeProjection.Counts();
        next.previous = stats.capture;
        ValleyGradeProjection.apply(state, flow, parameters, original, physical, flags, extra, SolveControl.NONE,
            blocked, (x, z) -> fail("unchanged input requested terrain"), 0, 0, next);
        assertTrue(next.replayed);
        assertEquals(1, next.hits);
        assertArrayEquals(dz, original);
        assertArrayEquals(floor, physical);
        assertEquals(stats.returned, next.returned);
        assertTrue(next.memoBytes() > 0);
    }

    private ValleyGradeProjection.Inputs input(java.util.BitSet guard) {
        return new ValleyGradeProjection.Inputs(state, flow, dz, floor, flags, extra, SolveControl.NONE, guard);
    }

    private ValleyReceipts snapshot(ValleyGradeProjection.Inputs input) {
        var book = new ValleyReceipts(ValleyReceipts.RELIEF + (1 << 20));
        book.saveProfile(input, new ValleyReceipts.Profile(I, 2, 0, false, false, null));
        return book;
    }

    @Test void oneBitChangesToCoefficientsOrRoutingInvalidateTheWindow() {
        var input = input(new java.util.BitSet());
        var before = snapshot(input);
        dz[I + W] = -0.0f;
        assertNull(before.profile(input, I));
        dz[I + W] = 0;
        before = snapshot(input);
        extra[I - 1] = 0;
        assertNull(before.profile(input, I));
        extra[I - 1] = StoredForm.WRITE_SUPPORT;
        before = snapshot(input);
        state.z[R + 4 * W] = Math.nextUp(state.z[R + 4 * W]);
        assertNull(before.profile(input, I));
    }

    @Test void guardAndLimitsArePartOfTheMemoIdentity() {
        var guard = new java.util.BitSet();
        var memo = new ValleyGradeProjection.Memo(null, state, flow, parameters);
        var input = input(guard);
        var before = snapshot(input);
        assertTrue(memo.matches(null, state, flow, parameters));
        guard.set(I);
        assertNull(before.profile(input, I));
        guard.clear();
        parameters.floorHollowDepth += 1;
        assertFalse(memo.matches(null, state, flow, parameters));
    }

    @Test void workspaceReservesBeforeGrowthAndReturnsCapacity() {
        long[] live = {0};
        var budget = new ValleyGradeProjection.Workspace(new BlockCompositionAssembly.Lease() {
            @Override public void reserveRequired(String name, long bytes) { live[0] += bytes; }
        });
        budget.claim(1);
        assertEquals(1L << 20, live[0]);
        budget.claim(1L << 20);
        assertEquals(2L << 20, live[0]);
        budget.release(1L << 20);
        budget.claim(1024);
        assertThrows(IllegalStateException.class, () -> budget.claim(384L << 20));
        budget.close();
        assertEquals(0, live[0]);
    }

    // Nothing keeps the projection's section once apply returns, so the
    // residual pass after it does not stack its own section on top.
    @Test void aProjectionReturnsItsSectionCharge() {
        var f = new RecoveryCase(2, false);
        var counts = new ValleyGradeProjection.Counts();
        counts.sections = true;
        ValleyGradeProjection.apply(f.state, f.in.flow(), f.read, f.dz, f.floor, f.flags, f.extra, SolveControl.NONE,
            new java.util.BitSet(), FLAT, 0, 0, counts);
        assertEquals(0, counts.workspace.used());
    }

    // The section and the coarse search are charged only when a deep
    // eligible site needs them, and then exactly what they allocate.
    @Test void aResidualPassChargesOnlyWhatItsSitesUse() {
        var cases = new RecoveryCase[] {new RecoveryCase(2, false), new RecoveryCase(36, false), new RecoveryCase(8, true)};
        long[] used = new long[cases.length];
        for (int k = 0; k < cases.length; k++) {
            var counts = new ValleyGradeProjection.Counts();
            ValleyRelief.settle(cases[k].in, cases[k].read, FLAT, 0, 0, counts);
            used[k] = counts.workspace.used();
        }
        var f = new RecoveryCase(36, false);
        long side = Math.max(16L * f.h, Math.min(48L * f.h, 768)) + 1;
        long fixed = 16384L + 24L * Math.ceilDiv(f.state.lattice.size, 64);
        // The section's own caches, as the first survey of the low builds them.
        var probe = new ValleyGradeProjection.Counts();
        var section = new ValleySection(f.state, 0, 0, f.dz, f.floor, f.flags, f.extra, f.read);
        section.begin(probe);
        section.measure(f.low, false, FLAT);
        long opened = fixed + 16 * side * side + probe.workspace.used();
        assertEquals(fixed, used[0], "nothing examined");
        assertEquals(opened, used[1], "one site, no coarse search");
        assertEquals(opened, used[2], "the route search released its temporary storage");
    }

    // The pass boundary of project(): a residual pass with nothing to do
    // reserves no page beyond what the projection already reserved.
    @Test void anIdleResidualPassAddsNoPageAfterTheProjection() {
        var f = new RecoveryCase(2, false);
        long[] reserved = {0};
        var counts = new ValleyGradeProjection.Counts();
        counts.workspace = new ValleyGradeProjection.Workspace(new BlockCompositionAssembly.Lease() {
            @Override public void reserveRequired(String name, long bytes) { reserved[0] += bytes; }
        });
        counts.sections = true;
        counts.workspace.claim(32768);
        ValleyGradeProjection.apply(f.state, f.in.flow(), f.read, f.dz, f.floor, f.flags, f.extra, SolveControl.NONE,
            new java.util.BitSet(), FLAT, 0, 0, counts);
        long projection = reserved[0];
        assertTrue(projection > 0);
        ValleyRelief.settle(counts.inputs, f.read, FLAT, 0, 0, counts);
        assertEquals(projection, reserved[0]);
        counts.workspace.close();
        assertEquals(0, reserved[0]);
    }

    @Test void aNearbyButDistinctLowIsNotCovered() {
        var active = new java.util.BitSet();
        active.set(3 * 8 + 3);
        assertTrue(ValleyComponent.within(active::get, 8, 3, 3));
        assertFalse(ValleyComponent.within(active::get, 8, 4, 3));
        assertFalse(ValleyComponent.within(active::get, 8, -5, 4));
    }

    @Test void duplicateWitnessUsesTheStrictestBoundInEitherOrder() {
        for (boolean tightFirst : new boolean[]{false, true}) {
            var rows = rows(10);
            for (int k = 0; k < 2; k++) {
                rows.open();
                rows.add(0, 0.5, false);
                boolean tight = tightFirst == (k == 0);
                assertEquals(k == 1 && tight, rows.close(5, 7, tight ? 3 : 1));
                rows.merge();
            }
            assertEquals(1, rows.count());
            rows.relax(SolveControl.NONE);
            assertEquals(6, rows.amount(0));
        }
    }

    @Test void thinCoverDoesNotAuthorizeRemovingAPaidDeposit() {
        var mask = new java.util.BitSet();
        extra[I] |= StoredForm.RAISED;
        assertFalse(ValleyGradeProjection.eligible(state, flags, extra, mask, I, false));
        assertTrue(ValleyGradeProjection.eligible(state, flags, extra, mask, I, true));
        extra[I] |= StoredForm.DEPOSIT;
        assertFalse(ValleyGradeProjection.eligible(state, flags, extra, mask, I, true));
    }

    @Test void sectionKeepsTheWetExclusionEvenInADeepBasin() {
        stats.sections = true;
        flags[R + W] |= StoredForm.LAKE;
        float[] before = dz.clone();
        project();
        assertArrayEquals(before, dz);
    }

    @Test void compressedProfilesCompareActualInputsAndRejectCorruption() {
        var input = input(new java.util.BitSet());
        var before = snapshot(input);
        assertNotNull(before.profile(input, I));
        before = snapshot(input);
        floor[I] = Math.nextUp(floor[I]);
        assertNull(before.profile(input, I));
        var damaged = new ValleyReceipts.Page(new byte[]{1, 2, 3});
        assertFalse(damaged.matches(input, 0));
    }

    @Test void failedBudgetOrChangedMembershipNeverReplaysPartialMoves() {
        var tiny = new ValleyReceipts(1024);
        var members = new int[]{I, R};
        assertNull(tiny.saveGroup(members, new int[]{I, 3}, 1, 1));
        var book = new ValleyReceipts(ValleyReceipts.RELIEF + (1 << 20));
        var group = book.saveGroup(members, new int[]{I, 3}, 1, 1);
        assertTrue(ValleyReceipts.sameGroup(group, members));
        assertFalse(ValleyReceipts.sameGroup(group, new int[]{I}));
        assertFalse(ValleyReceipts.sameGroup(group, new int[]{I, R + 1}));
    }

    @Test void overlappingProfilesShareControlPages() {
        var in = input(new java.util.BitSet());
        var book = snapshot(in);
        int pages = book.pageCount();
        book.saveProfile(in, new ValleyReceipts.Profile(I - 1, 1, 0, false, false, null));
        assertEquals(pages, book.pageCount());
        basins[I - 1]++;
        assertNull(book.profile(in, I));
    }

    @Test void exteriorSummaryOnlyDiscardsProvenEmptyCentres() {
        int n = 37;
        var lattice = new Lattice(n, n, 4);
        var base = new float[n * n];
        var owned = new byte[base.length];
        var extra = new byte[base.length];
        Arrays.fill(base, 120);
        Arrays.fill(owned, (byte) 1);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        var terrain = new ErosionState(lattice, base, owned, base, base, 62);
        var cut = new float[base.length];
        var probe = new ValleySection(terrain, 0, 0, cut, base, owned, extra, parameters);
        var rim = new ValleyRim(4, true, SolveControl.NONE);
        assertTrue(rim.empty(72, 72, 48, probe, (x, z) -> 120));
        cut[18 * n + 18] = -48;
        assertFalse(rim.empty(72, 72, 48, probe, (x, z) -> 120));
    }

    @Test void onlyTheGroupWhoseInputsChangedIsRecomputed() {
        int width = 100;
        var grid = new Lattice(width, 33, 4);
        float[] terrain = new float[grid.size], cut = new float[grid.size];
        byte[] marks = new byte[grid.size], writes = new byte[grid.size];
        Arrays.fill(terrain, 140);
        Arrays.fill(marks, (byte) StoredForm.OWNED);
        Arrays.fill(writes, (byte) StoredForm.WRITE_SUPPORT);
        var s = new ErosionState(grid, terrain, marks.clone(), terrain, terrain, 62);
        var routing = new FlowRouting(grid);
        Arrays.fill(routing.receiver, -1);
        var mask = s.epochWriteMask = new EpochWriteMask(grid.size);
        mask.begin(grid.size);
        int first = 16 * width + 18, second = first + 60;
        for (int i : new int[]{first, second}) {
            routing.stack[routing.stackSize++] = i;
            routing.receiver[i] = i + 1;
            s.makeFixedOutlet(i + 1, 80);
            marks[i] |= StoredForm.WALL;
            cut[i] = -40;
            s.z[i] = 100;
            mask.land().set(i);
        }
        mask.commit();
        int[] keys = new int[grid.size];
        keys[first] = first + 1;
        keys[second] = second + 1;
        mask.finish(keys);
        var guard = new java.util.BitSet();
        stats.sections = true;
        stats.capture = new ValleyGradeProjection.Memo(null, s, routing, parameters);
        float[] output = cut.clone();
        ValleyGradeProjection.apply(s, routing, parameters, output, s.finalElevation(), marks, writes,
            SolveControl.NONE, guard, (x, z) -> 140, 0, 0, stats);
        assertEquals(2, stats.groupMiss);
        var secondPack = new ValleyGradeProjection.Counts();
        secondPack.sections = true;
        secondPack.previous = stats.capture;
        cut[first] = -38;
        var expected = cut.clone();
        ValleyGradeProjection.apply(s, routing, parameters, cut, s.finalElevation(), marks, writes,
            SolveControl.NONE, guard, (x, z) -> 140, 0, 0, secondPack);
        var cold = new ValleyGradeProjection.Counts();
        cold.sections = true;
        ValleyGradeProjection.apply(s, routing, parameters, expected, s.finalElevation(), marks, writes,
            SolveControl.NONE, guard, (x, z) -> 140, 0, 0, cold);
        assertEquals(1, secondPack.groupHits);
        assertEquals(1, secondPack.groupMiss);
        assertArrayEquals(expected, cut);
    }

    @Test void flatBasinMayReachAPanelRimBeforeTheActualSill() {
        int edge = 55, centre = edge * edge / 2;
        var grid = new Lattice(edge, edge, 8);
        float[] raw = new float[grid.size], ones = new float[grid.size];
        byte[] owned = new byte[grid.size], writes = new byte[grid.size];
        Arrays.fill(raw, 130);
        Arrays.fill(ones, 1);
        Arrays.fill(owned, (byte) StoredForm.OWNED);
        Arrays.fill(writes, (byte) StoredForm.WRITE_SUPPORT);
        var terrain = new ErosionState(grid, raw, owned, ones, ones, 62);
        var section = new ValleySection(terrain, 0, 0, new float[grid.size], raw, owned, writes, parameters);
        TerraceDrainage.HeightSource height = (x, z) -> {
            int r = Math.max(Math.abs(x - 216), Math.abs(z - 216));
            if (r == 120) return 108;
            return r > 120 ? 94 : 100;
        };
        assertEquals(0, section.measure(centre, true, height));
        assertTrue(section.shelf());
        assertEquals(8, section.measure(centre, true, height, true));
        long low = section.lowKey();
        int reach = section.reach(), pauses = 0;
        section.watch(SolveControl.NONE, () -> true);
        double rise = section.measure(centre, true, height, true);
        for (; section.paused(); pauses++) rise = section.resume();
        assertTrue(pauses > 2);
        assertEquals(8, rise);
        assertEquals(low, section.lowKey());
        assertEquals(reach, section.reach());
    }

    @Test void interleavedSolvesConsumeOnlyTheirOwnHandoffOnce() {
        var other = new ValleyGradeProjectionTest();
        var first = new ValleyGradeProjection.Memo(null, state, flow, parameters);
        var second = new ValleyGradeProjection.Memo(null, other.state, other.flow, other.parameters);
        var lease = BlockCompositionAssembly.Lease.none();
        ValleyGradeProjection.Pending.publish(state, lease, null, first);
        ValleyGradeProjection.Pending.publish(other.state, lease, null, second);
        assertSame(first, ValleyGradeProjection.Pending.take(state).cache().get());
        assertNull(ValleyGradeProjection.Pending.take(state));
        assertSame(second, ValleyGradeProjection.Pending.take(other.state).cache().get());
        assertNull(ValleyGradeProjection.Pending.take(other.state));
    }

    @Test void coldReconstructionBetweenTrialsRetainsTheSameQuantizedSolution() {
        var bounded = new ValleyGradeProjectionTest();
        stats.sections = bounded.stats.sections = true;
        bounded.stats.groupRoom = 0;
        project();
        bounded.project();
        assertTrue(stats.moves > 0);
        assertTrue(bounded.stats.rebuilds > 1);
        assertEquals(0, bounded.stats.residentPeak);
        assertEquals(stats.returned, bounded.stats.returned);
        assertEquals(stats.rows, bounded.stats.rows);
        assertArrayEquals(dz, bounded.dz);
        assertArrayEquals(floor, bounded.floor);
    }

    @Test void levelQueuePreservesAllEscapeHeights() {
        var random = new java.util.Random(731);
        for (int n : new int[]{3, 8, 19, 43}) {
            var dense = new ValleyFlood(n);
            var light = new ValleyFlood(n);
            for (int round = 0; round < 36; round++) {
                float[] g = new float[n * n];
                for (int k = 0; k < g.length; k++) {
                    g[k] = random.nextInt(19) == 0 ? Float.NEGATIVE_INFINITY : random.nextInt(13);
                    if (k < n && (k & 3) != 0) g[k] = Float.POSITIVE_INFINITY;
                }
                dense.compute(g);
                light.levels(g);
                assertArrayEquals(dense.level, light.level);
            }
        }
    }

    @Test void fixedRingsPreserveSharedAndTiedCrests() {
        var random = new java.util.Random(239);
        int n = 27;
        var old = new ValleyFlood(n);
        var dense = new ValleyFlood(n);
        var reduced = new ValleyFlood(n);
        var hot = new java.util.BitSet();
        int removed = 0;
        for (int round = 0; round < 72; round++) {
            var changed = new java.util.BitSet();
            float[] base = new float[n * n];
            hot.clear();
            for (int k = 0; k < base.length; k++) {
                base[k] = random.nextInt(31) == 0 ? Float.NEGATIVE_INFINITY : random.nextInt(9);
                if (Float.isFinite(base[k]) && random.nextInt(30) == 0) changed.set(k);
            }
            old.compute(base);
            for (int k = 0; k < base.length; k++) {
                if (base[k] < old.level[k] && (k % 11) == 0) hot.set(k);
            }
            int count = ValleyTrial.select(n, base, old.level, changed, hot, reduced.end, reduced.heap);
            int[] domain = Arrays.copyOf(reduced.heap, count);
            removed += base.length - count;
            float[] trial = base.clone();
            for (int k = changed.nextSetBit(0); k >= 0; k = changed.nextSetBit(k + 1)) {
                trial[k] += random.nextInt(11) - 4;
            }
            dense.compute(trial);
            reduced.levels(trial, domain, count);
            var seeds = new java.util.BitSet();
            for (int code : domain) if (code < 0) seeds.set(~code);
            for (int k = 0; k < base.length; k++) {
                if (reduced.outlet[k] == -2) {
                    assertFalse(changed.get(k) || hot.get(k));
                    assertEquals(old.level[k], dense.level[k]);
                } else {
                    assertEquals(dense.level[k], reduced.level[k]);
                    assertEquals(dense.outlet[k], reduced.crest(k, trial, seeds));
                }
            }
        }
        assertTrue(removed > n * n);
    }

    @Test void parallelPanelUsesPrivateSourcesAndExactOffsets() {
        var counts = new ValleyGradeProjection.Counts();
        var a = new ValleySection(state, 171, -99, dz, floor, flags, extra, parameters);
        var b = new ValleySection(state, 171, -99, dz, floor, flags, extra, parameters);
        TerraceDrainage.HeightSource reference = (x, z) -> (float) (x * 0.15 + z * 0.31);
        TerraceDrainage.ParallelHeightSource source = new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int x, int z) { return fail("coordinator sampled a filled slot"); }
            @Override public TerraceDrainage.HeightSource pointSampler() { return reference; }
        };
        try (var rows = new RowParallel(4)) {
            counts.pool = rows;
            a.begin(counts);
            for (int start : new int[]{3, 9, 1027, 3}) {
                a.prepare(start, start, 73, source);
                for (int z = start; z < start + 73; z++) {
                    for (int x = start; x < start + 73; x++) {
                        assertEquals(b.sample(x, z, reference), a.survey(x, z, source));
                        assertEquals((float) b.raw(), (float) a.raw());
                    }
                }
            }
        }
        assertTrue(counts.prefilled > 0);
        assertEquals(0, counts.terrainMiss);
    }

    @Test void innerRimCannotStandInForAnActualExit() {
        int n = 45;
        var grid = new Lattice(n, n, 4);
        var raw = new float[grid.size];
        var owned = new byte[grid.size];
        var writes = new byte[grid.size];
        Arrays.fill(raw, 120);
        Arrays.fill(owned, (byte) StoredForm.OWNED);
        Arrays.fill(writes, (byte) StoredForm.WRITE_SUPPORT);
        var terrain = new ErosionState(grid, raw, owned, raw, raw, 62);
        var cut = new float[grid.size];
        Arrays.fill(cut, -2);
        var probe = new ValleySection(terrain, 0, 0, cut, raw, owned, writes, parameters);
        var rim = new ValleyRim(4, true, SolveControl.NONE);
        TerraceDrainage.HeightSource hill = (x, z) ->
            Math.max(Math.abs(x - 88), Math.abs(z - 88)) == 29 ? 132 : 120;
        assertFalse(rim.empty(88, 88, 48, probe, hill));
        assertFalse(rim.drains(88, 88, 48, 0, 0, 123, probe, hill));
        TerraceDrainage.HeightSource path = (x, z) ->
            z == 88 && x >= 88 && x <= 110 || x == 110 && z > 88 ? 120 : 140;
        assertTrue(rim.drains(88, 88, 48, 0, 0, 118, probe, path));
        assertFalse(rim.drains(88, 88, 48, 0, 0, Math.nextDown(118f), probe, path));
        assertTrue(rim.empty(88, 88, 48, probe, (x, z) -> 120));
    }

    private static final class RecoveryCase {
        final int w, centre, low;
        final int h;
        final Lattice grid;
        final float[] dz, floor;
        final byte[] flags, extra;
        final ReadParameters read = new ReadParameters();
        final ValleyGradeProjection.Inputs in;
        final ErosionState state;

        RecoveryCase(int depth, boolean boundary) { this(depth, boundary, 35); }

        RecoveryCase(int depth, boolean boundary, int width) { this(depth, boundary, width, 8); }

        RecoveryCase(int depth, boolean boundary, int width, int spacing) {
            h = spacing;
            w = width;
            centre = w / 2 * h;
            low = w * w / 2;
            grid = new Lattice(w, w, h);
            dz = new float[grid.size];
            floor = new float[grid.size];
            flags = new byte[grid.size];
            extra = new byte[grid.size];
            float[] raw = new float[grid.size], ones = new float[grid.size];
            Arrays.fill(raw, 160);
            Arrays.fill(ones, 1);
            Arrays.fill(floor, 160);
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            if (!boundary) Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
            state = new ErosionState(grid, raw, flags.clone(), ones, ones, 62);
            var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            mask.land().set(low);
            mask.commit();
            mask.finish(new int[grid.size]);
            dz[low] = -depth;
            flags[low] |= StoredForm.WALL;
            extra[low] |= StoredForm.WRITE_SUPPORT;
            floor[low] = state.z[low] = 160 - depth;
            in = new ValleyGradeProjection.Inputs(state, new FlowRouting(grid), dz, floor, flags, extra,
                SolveControl.NONE, new java.util.BitSet());
        }

        void solve(TerraceDrainage.HeightSource base) {
            new ValleyRelief(in, read, base, 0, 0, new ValleyGradeProjection.Counts()).run();
        }

        double rise(TerraceDrainage.HeightSource base) {
            var sampler = new ValleySection(state, 0, 0, dz, floor, flags, extra, read);
            int radius = (w / 2 - 4) * h;
            int edge = 2 * radius + 1;
            var flood = new ValleyFlood(edge);
            float[] surface = new float[edge * edge];
            for (int k = 0; k < surface.length; k++) {
                surface[k] = (float) sampler.sample(centre - radius + k % edge, centre - radius + k / edge, base);
            }
            flood.compute(surface);
            return flood.level[surface.length / 2] - surface[surface.length / 2];
        }
    }

    @Test void independentDryRowRecoversOnlyPaidMaterial() {
        var f = new RecoveryCase(36, false);
        TerraceDrainage.HeightSource base = (x, z) -> 160;
        assertTrue(f.rise(base) > 8);
        f.solve(base);
        assertTrue(f.rise(base) <= 8);
        assertTrue(f.dz[f.low] <= -1);
        assertEquals(160 + f.dz[f.low], f.floor[f.low]);
        assertEquals(124, f.state.z[f.low]);
    }

    @Test void channelContactUsesOpenSplineSupportButLakeHaloIsRetained() {
        var f = new RecoveryCase(36, false);
        f.flags[f.low + 2] |= StoredForm.CHANNEL;
        assertTrue(ValleyGradeProjection.dryBasis(f.in, f.low));
        f.solve((x, z) -> 160);
        assertTrue(f.dz[f.low] > -36);
        assertEquals(0, f.dz[f.low + 2]);
        f.flags[f.low + 1] |= StoredForm.CHANNEL;
        assertFalse(ValleyGradeProjection.dryBasis(f.in, f.low));
        f.flags[f.low + 1] = StoredForm.OWNED;
        f.flags[f.low + 3] |= StoredForm.LAKE;
        assertFalse(ValleyGradeProjection.dryBasis(f.in, f.low));
    }

    @Test void aCoarseStrideCannotSkipADrySill() {
        checkSill(true, 12);
        checkSill(true, 16);
    }

    @Test void fullySupportedCutStillNeedsAContinuousOutlet() {
        checkSill(false, 12);
    }

    private void checkSill(boolean exposed, int h) {
        var f = new RecoveryCase(24, exposed, 35, h);
        TerraceDrainage.HeightSource surface = (x, z) -> {
            int radius = Math.max(Math.abs(x - f.centre), Math.abs(z - f.centre));
            return radius <= (exposed ? h / 4 : 3 * h / 4) || radius == 2 * h - 1 ? 160 : 156;
        };
        var section = new ValleySection(f.state, 0, 0, f.dz, f.floor, f.flags, f.extra, f.read);
        double coarse = section.measure(f.low, false, surface);
        assertTrue(coarse >= 2 && coarse < 7, "coarse path " + coarse);
        assertTrue(f.rise(surface) > 8);
        f.solve(surface);
        assertTrue(f.rise(surface) <= 8, "missed sill at spacing " + h);
        assertEquals(160 + f.dz[f.low], f.floor[f.low]);
    }

    @Test void aRealGapInTheSillKeepsItsOriginalCut() {
        var f = new RecoveryCase(24, true, 35, 12);
        TerraceDrainage.HeightSource surface = (x, z) -> {
            int distance = Math.max(Math.abs(x - f.centre), Math.abs(z - f.centre));
            return distance <= 3 || distance == 23 && x != f.centre ? 160 : 156;
        };
        assertTrue(f.rise(surface) < 7);
        f.solve(surface);
        assertEquals(-24, f.dz[f.low]);
        assertEquals(136, f.floor[f.low]);
    }

    @Test void aLowerShelfBehindAnInnerPassCanStillBeClosed() {
        var f = new RecoveryCase(24, true);
        TerraceDrainage.HeightSource base = (x, z) -> {
            int d = Math.max(Math.abs(x - f.centre), Math.abs(z - f.centre));
            return d == 10 * f.h ? 159 : 160 - Math.min(6, d * 1.5f);
        };
        assertTrue(f.rise(base) > 8);
        f.solve(base);
        assertTrue(f.rise(base) <= 8);
    }

    @Test void aNativeSillAndAnAlreadySafeCutStayUnchanged() {
        var f = new RecoveryCase(6, false);
        f.solve((x, z) -> 160);
        assertEquals(-6, f.dz[f.low]);
        f.solve((x, z) -> Math.max(Math.abs(x - f.centre), Math.abs(z - f.centre)) <= 2 ? 145 : 160);
        assertEquals(-6, f.dz[f.low]);
    }

    @Test void repaymentIsAvailableOnCommittedConditioningButNotOnAnUnpaidShoulder() {
        var f = new RecoveryCase(36, false);
        var mask = f.state.epochWriteMask = new EpochWriteMask(f.grid.size);
        mask.begin(f.grid.size);
        mask.admitRetreat(f.low, EpochWriteMask.Retreat.TRANSITION);
        mask.commit();
        mask.finish(new int[f.grid.size]);
        assertFalse(ValleyGradeProjection.dryBasis(f.in, f.low));
        mask.admitDrainage(f.low);
        assertFalse(mask.containsCommittedLand(f.low));
        assertTrue(ValleyGradeProjection.dryBasis(f.in, f.low));
        f.solve((x, z) -> 160);
        assertTrue(f.rise((x, z) -> 160) <= 8);
        assertEquals(124, f.state.z[f.low]);
    }

    @Test void aFiniteExitRequiresRecheckingTheAdjoiningBasin() {
        var f = new RecoveryCase(24, true, 113);
        TerraceDrainage.HeightSource base = (x, z) -> {
            int r = Math.max(Math.abs(x - f.centre), Math.abs(z - f.centre));
            return r == 410 ? 161 : 160 - Math.min(2, r);
        };
        assertTrue(f.rise(base) > 8);
        f.solve(base);
        assertTrue(f.rise(base) <= 8);
    }

    @Test void diagonalLakeHaloIncludesTheStripAndTheWholeCubicFootprint() {
        var fine = new RecoveryCase(24, true);
        fine.flags[fine.low + 3 * fine.w + 3] |= StoredForm.LAKE;
        assertFalse(ValleyGradeProjection.dryBasis(fine.in, fine.low));
        var wide = new RecoveryCase(24, true, 35, 16);
        int corner = wide.low + 3 * wide.w + 3;
        wide.flags[corner] |= StoredForm.LAKE;
        assertTrue(ValleyGradeProjection.dryBasis(wide.in, wide.low));
        wide.flags[corner - 1] |= StoredForm.LAKE;
        assertFalse(ValleyGradeProjection.dryBasis(wide.in, wide.low));
    }

    private static final TerraceDrainage.HeightSource FLAT = (x, z) -> 160;
    private static final TerraceDrainage.HeightSource UNREAD = (x, z) -> {
        throw new AssertionError("the second pack solved the residual again");
    };

    // Runs the residual of the first pack with a handoff, then returns the
    // pack input to its state before that pass.
    private static ValleyGradeProjection.Memo firstPack(RecoveryCase f, float[] solvedDz, float[] solvedFloor) {
        return firstPack(f, solvedDz, solvedFloor, FLAT);
    }

    private static ValleyGradeProjection.Memo firstPack(RecoveryCase f, float[] solvedDz, float[] solvedFloor,
                                                        TerraceDrainage.HeightSource base) {
        float[] dz = f.dz.clone(), floor = f.floor.clone();
        var memo = new ValleyGradeProjection.Memo(null, f.state, f.in.flow(), f.read);
        var first = new ValleyGradeProjection.Counts();
        first.capture = memo;
        ValleyRelief.settle(f.in, f.read, base, 0, 0, first);
        assertFalse(first.reliefReplayed);
        assertTrue(first.reliefCaptured);
        assertNotNull(memo.book.relief());
        System.arraycopy(f.dz, 0, solvedDz, 0, dz.length);
        System.arraycopy(f.floor, 0, solvedFloor, 0, floor.length);
        System.arraycopy(dz, 0, f.dz, 0, dz.length);
        System.arraycopy(floor, 0, f.floor, 0, floor.length);
        return memo;
    }

    private static boolean secondPack(RecoveryCase f, ValleyGradeProjection.Memo memo, TerraceDrainage.HeightSource base) {
        var second = new ValleyGradeProjection.Counts();
        second.previous = memo;
        ValleyRelief.settle(f.in, f.read, base, 0, 0, second);
        return second.reliefReplayed;
    }

    @Test void theSecondPackAppliesTheResidualOfAnIdenticalInput() {
        var f = new RecoveryCase(36, false);
        float[] dz = new float[f.dz.length], floor = new float[f.floor.length];
        var memo = firstPack(f, dz, floor);
        assertTrue(dz[f.low] > -36);
        assertEquals(-36, f.dz[f.low]);
        assertTrue(secondPack(f, memo, UNREAD));
        assertArrayEquals(dz, f.dz);
        assertArrayEquals(floor, f.floor);
    }

    // Later rounds and stages revisit nodes after earlier moves. The receipt
    // keeps each node's bits from before the first visit.
    @Test void aResidualSolvedOverSeveralStagesIsReplayed() {
        var f = new RecoveryCase(24, true, 113);
        TerraceDrainage.HeightSource base = (x, z) -> {
            int r = Math.max(Math.abs(x - f.centre), Math.abs(z - f.centre));
            return r == 410 ? 161 : 160 - Math.min(2, r);
        };
        float[] dz = new float[f.dz.length], floor = new float[f.floor.length];
        var memo = firstPack(f, dz, floor, base);
        assertFalse(Arrays.equals(dz, f.dz));
        assertTrue(secondPack(f, memo, UNREAD));
        assertArrayEquals(dz, f.dz);
        assertArrayEquals(floor, f.floor);
    }

    @Test void aChangedPackInputIsSolvedAgain() {
        var f = new RecoveryCase(36, false);
        float[] dz = new float[f.dz.length], floor = new float[f.floor.length];
        var memo = firstPack(f, dz, floor);
        f.extra[3 * f.w + 3] &= ~StoredForm.WRITE_SUPPORT;
        assertFalse(secondPack(f, memo, FLAT));
        assertArrayEquals(dz, f.dz);
        assertArrayEquals(floor, f.floor);
    }

    @Test void aChangedBasinAnswerIsSolvedAgain() {
        var f = new RecoveryCase(36, false);
        float[] dz = new float[f.dz.length], floor = new float[f.floor.length];
        var memo = firstPack(f, dz, floor);
        var mask = f.state.epochWriteMask = new EpochWriteMask(f.grid.size);
        mask.begin(f.grid.size);
        mask.land().set(f.low);
        mask.commit();
        int[] basins = new int[f.grid.size];
        basins[f.low] = -1;
        mask.finish(basins);
        assertArrayEquals(memo.book.relief().key(), ValleyReceipts.reliefKey(f.in));
        assertTrue(memo.book.relief().queries().length > 0);
        assertFalse(secondPack(f, memo, FLAT));
        assertEquals(-36, f.dz[f.low]);
        assertEquals(124, f.floor[f.low]);
    }

    @Test void aFalseBasinAnswerIsReplayed() {
        var f = new RecoveryCase(36, false);
        var mask = f.state.epochWriteMask = new EpochWriteMask(f.grid.size);
        mask.begin(f.grid.size);
        mask.land().set(f.low);
        mask.commit();
        int[] basins = new int[f.grid.size];
        basins[f.low] = -1;
        mask.finish(basins);
        float[] dz = new float[f.dz.length], floor = new float[f.floor.length];
        var memo = firstPack(f, dz, floor);
        assertTrue(memo.book.relief().queries().length > 0);
        assertTrue(secondPack(f, memo, UNREAD));
        assertArrayEquals(dz, f.dz);
        assertArrayEquals(floor, f.floor);
    }

    @Test void aFalseBasinAnswerThatTurnsTrueIsSolvedAgain() {
        var f = new RecoveryCase(36, false);
        var mask = f.state.epochWriteMask = new EpochWriteMask(f.grid.size);
        mask.begin(f.grid.size);
        mask.land().set(f.low);
        mask.commit();
        int[] basins = new int[f.grid.size];
        basins[f.low] = -1;
        mask.finish(basins);
        float[] dz = new float[f.dz.length], floor = new float[f.floor.length];
        var memo = firstPack(f, dz, floor);
        basins[f.low] = 0;
        assertArrayEquals(memo.book.relief().key(), ValleyReceipts.reliefKey(f.in));
        assertFalse(secondPack(f, memo, FLAT));
        assertTrue(f.dz[f.low] > -36);
    }

    @Test void aChangedPackFlagIsSolvedAgain() {
        var f = new RecoveryCase(36, false);
        float[] dz = new float[f.dz.length], floor = new float[f.floor.length];
        var memo = firstPack(f, dz, floor);
        f.flags[3 * f.w + 3] |= StoredForm.LAKE;
        assertFalse(secondPack(f, memo, FLAT));
    }

    @Test void aCancelledReplayWritesNothing() {
        var f = new RecoveryCase(36, false);
        float[] dz = new float[f.dz.length], floor = new float[f.floor.length];
        var memo = firstPack(f, dz, floor);
        var receipt = memo.book.relief();
        assertTrue(receipt.nodes().length > 0);
        int[] checks = {0};
        int last = (receipt.queries().length + 131071) / 131072 + (receipt.nodes().length + 65535) / 65536 + 1;
        SolveControl late = new SolveControl() {
            @Override public boolean cancelled() { return ++checks[0] == last; }

            @Override public void progress(String stage, double fraction) { }
        };
        var cancelled = new ValleyGradeProjection.Inputs(f.state, f.in.flow(), f.dz, f.floor, f.flags, f.extra, late,
            new java.util.BitSet());
        float[] dzBefore = f.dz.clone(), floorBefore = f.floor.clone();
        assertThrows(java.util.concurrent.CancellationException.class, () -> receipt.replay(cancelled, receipt.key()));
        assertArrayEquals(dzBefore, f.dz);
        assertArrayEquals(floorBefore, f.floor);
    }

    @Test void aReplayThatFailsLateWritesNothing() {
        var f = new RecoveryCase(36, false);
        int a = f.low, b = f.low + 1;
        int[] before = {Float.floatToRawIntBits(f.dz[a]), Float.floatToRawIntBits(f.floor[a]),
            Float.floatToRawIntBits(f.dz[b] + 1), Float.floatToRawIntBits(f.floor[b])};
        int[] after = {Float.floatToRawIntBits(-5f), Float.floatToRawIntBits(155f),
            Float.floatToRawIntBits(f.dz[b]), Float.floatToRawIntBits(f.floor[b])};
        var receipt = new ValleyReceipts.Relief(ValleyReceipts.reliefKey(f.in), new int[] {a, b}, before, after, new int[0]);
        assertFalse(receipt.replay(f.in, receipt.key()));
        assertEquals(-36, f.dz[a]);
        assertEquals(124, f.floor[a]);
        before[2] = Float.floatToRawIntBits(f.dz[b]);
        assertTrue(receipt.replay(f.in, receipt.key()));
        assertEquals(-5, f.dz[a]);
        assertEquals(155, f.floor[a]);
    }

    @Test void aCaptureWithoutRoomLeavesTheResidualUnchanged() {
        var plain = new RecoveryCase(36, false);
        ValleyRelief.settle(plain.in, plain.read, FLAT, 0, 0, new ValleyGradeProjection.Counts());
        var f = new RecoveryCase(36, false);
        var memo = new ValleyGradeProjection.Memo(null, f.state, f.in.flow(), f.read);
        long free = memo.book.spare() - ValleyReceipts.RELIEF;
        assertNotNull(memo.book.saveGroup(new int[(int) ((free - 160) / 4)], new int[0], 0, 0));
        long left = memo.book.spare();
        var filler = new ValleyReceipts.Relief(new byte[32], new int[0], new int[0], new int[0],
            new int[2 * (int) ((left - 300) / 8)]);
        memo.book.saveRelief(filler);
        assertSame(filler, memo.book.relief());
        assertTrue(memo.book.spare() < ValleyReceipts.Relief.bound(0, 1));
        var first = new ValleyGradeProjection.Counts();
        first.capture = memo;
        ValleyRelief.settle(f.in, f.read, FLAT, 0, 0, first);
        assertFalse(first.reliefCaptured);
        assertSame(filler, memo.book.relief());
        assertArrayEquals(plain.dz, f.dz);
        assertArrayEquals(plain.floor, f.floor);
    }

    // The journal is charged against the handoff room less a fixed margin,
    // so one byte less than its peak plus the margin drops the capture.
    @Test void theJournalKeepsItsMarginFree() {
        var open = new RecoveryCase(36, false);
        var wide = new ValleyGradeProjection.Counts();
        wide.capture = new ValleyGradeProjection.Memo(null, open.state, open.in.flow(), open.read);
        ValleyRelief.settle(open.in, open.read, FLAT, 0, 0, wide);
        assertTrue(wide.reliefCaptured);
        long peak = wide.journalPeak;
        assertTrue(peak >= wide.capture.book.relief().bytes());
        for (long spare : new long[] {peak + ValleyRelief.JOURNAL_MARGIN - 1, peak + ValleyRelief.JOURNAL_MARGIN}) {
            var f = new RecoveryCase(36, false);
            var memo = new ValleyGradeProjection.Memo(null, f.state, f.in.flow(), f.read);
            long free = memo.book.spare() - ValleyReceipts.RELIEF;
            assertNotNull(memo.book.saveGroup(new int[(int) ((free - 160) / 4)], new int[0], 0, 0));
            long excess = memo.book.spare() - spare - ValleyReceipts.Relief.bound(0, 0);
            var filler = new ValleyReceipts.Relief(new byte[32 + (int) (excess % 8)], new int[0], new int[0],
                new int[0], new int[2 * (int) (excess / 8)]);
            memo.book.saveRelief(filler);
            assertEquals(spare, memo.book.spare());
            var counts = new ValleyGradeProjection.Counts();
            counts.capture = memo;
            ValleyRelief.settle(f.in, f.read, FLAT, 0, 0, counts);
            boolean fits = spare == peak + ValleyRelief.JOURNAL_MARGIN;
            assertEquals(fits, counts.reliefCaptured);
            if (fits) assertNotSame(filler, memo.book.relief());
            else assertSame(filler, memo.book.relief());
        }
    }

    // The dense panel's own labels decide every answer, including ties at
    // the closed depth, unavailable columns and bounds reused in one panel.
    @Test void theNativeProofAgreesWithTheDenseNativeLabels() {
        var random = new java.util.Random(20261217L);
        int checked = 0, native_ = 0;
        for (int trial = 0; trial < 300; trial++) {
            int radius = 4 + random.nextInt(12), side = 2 * radius + 1, size = side * side;
            float[] raw = new float[size];
            for (int i = 0; i < size; i++) {
                raw[i] = trial % 2 == 0 ? random.nextInt(24) : 100 + 40 * random.nextFloat();
                if (random.nextInt(60) == 0) raw[i] = Float.NEGATIVE_INFINITY;
            }
            var flood = new ValleyFlood(side);
            flood.levels(raw);
            var proof = nativeProof(raw, radius, 100 * size);
            for (int q = 0; q < 3 * side; q++) {
                int k = (1 + random.nextInt(side - 2)) * side + 1 + random.nextInt(side - 2);
                if (!Float.isFinite(raw[k])) continue;
                float depth = 0.25f * random.nextInt(120);
                float natural = flood.level[k] - raw[k];
                boolean severe = depth > natural + SpillClosure.CLOSED_DEPTH;
                assertEquals(severe ? ReliefScan.DENSE : ReliefScan.SETTLED, proof.excess(proof.code(k % side, k / side), depth),
                    "trial " + trial + " node " + k + " depth " + depth);
                checked++;
                if (!severe) native_++;
            }
        }
        assertTrue(native_ > 1000 && checked - native_ > 1000);
    }

    @Test void aNativeProofPastItsBudgetLeavesTheDecisionToTheDensePanel() {
        int side = 9;
        float[] raw = new float[side * side];
        Arrays.fill(raw, 120);
        for (int z = 2; z <= 6; z++) for (int x = 2; x <= 6; x++) raw[z * side + x] = 100;
        var tight = nativeProof(raw, 4, 3);
        assertEquals(ReliefScan.DENSE, tight.excess(tight.code(4, 4), 12));
        var ample = nativeProof(raw, 4, 1000);
        assertEquals(ReliefScan.SETTLED, ample.excess(ample.code(4, 4), 12));
        assertEquals(ReliefScan.DENSE, ample.excess(ample.code(4, 4), 20.75f));
    }

    // The panel starts inside a tile. A column beside it is far below any exit, so a search that left it would show.
    private static ReliefScan nativeProof(float[] raw, int radius, int budget) {
        int side = 2 * radius + 1, left = 5, top = 11;
        var scan = new ReliefScan(new ReliefScan.Ground() {
            @Override public void load(int x, int z, float[] base, float[] surface, int offset) {
                for (int p = 0; p < ReliefScan.EDGE * ReliefScan.EDGE; p++) {
                    int a = x + p % ReliefScan.EDGE - left, b = z + p / ReliefScan.EDGE - top;
                    base[offset + p] = a < 0 || b < 0 || a >= side || b >= side ? -1000 : raw[b * side + a];
                }
            }

            @Override public void change(int x, int z, float base, double[] splineAndFade) {
                fail("the native proof read the cut");
            }
        }, radius - 1, radius, ReliefScan.tiles(radius), budget, SolveControl.NONE, () -> false);
        scan.open(left, top, radius);
        return scan;
    }

    @Test void tiedNativeCrestsPollAcrossTheWholeComparisonProduct() {
        var f = new RecoveryCase(6, false, 35, 16);
        // Each of the 33 x 33 central columns is below a common native
        // rim with over 200 possible crests. No single row is 4096 long.
        var control = new SolveControl() {
            int polls;
            @Override public boolean cancelled() { return ++polls >= 16; }
            @Override public void progress(String stage, double fraction) {}
        };
        var input = new ValleyGradeProjection.Inputs(f.state, f.in.flow(), f.dz, f.floor,
            f.flags, f.extra, control, f.in.blocked());
        var pass = new ValleyRelief(input, f.read, (x, z) ->
            Math.max(Math.abs(x - f.centre), Math.abs(z - f.centre)) < 2 * f.h ? 140 : 160,
            0, 0, new ValleyGradeProjection.Counts());
        assertThrows(java.util.concurrent.CancellationException.class, pass::run);
        assertEquals(-6, f.dz[f.low]);
    }

    @Test void stalledRowDoesNotBlockItsNeighbour() {
        // Two low columns share a single pass at (0, -7). Only the centre
        // coefficient is available. Lifting it helps the centre low, but
        // raises the pass faster than the deeper low at (-8, 0).
        var f = new RecoveryCase(36, false);
        f.dz[f.low - 2] = -200;
        var stencil = new ValleySection(f.state, 0, 0, f.dz, f.floor, f.flags, f.extra, f.read);
        TerraceDrainage.HeightSource surface = (x, z) -> {
            int a = x - f.centre, b = z - f.centre;
            float target = 160;
            if (b == 0 && a >= -8 && a <= 0) target = a == -8 ? 139 : a == 0 ? 145 : 153;
            if (a == 0 && b < 0) target = b > -7 ? 153 : b == -7 ? 154 : 150;
            return (float) (target - stencil.sample(x, z, (xx, zz) -> 0));
        };
        int side = 4 * f.h + 1;
        float[] nativeBase = new float[side * side];
        int offset = f.centre - 2 * f.h;
        for (int k = 0; k < nativeBase.length; k++) nativeBase[k] = surface.height(offset + k % side, offset + k / side);
        TerraceDrainage.HeightSource base = (x, z) -> x >= offset && z >= offset && x < offset + side && z < offset + side
            ? nativeBase[(z - offset) * side + x - offset] : 150;
        assertEquals(9, f.rise(base), 0.001);
        f.solve(base);
        assertTrue(f.rise(base) <= 8);
        assertEquals(-200, f.dz[f.low - 2]);
    }

    @Test void aBroadFloorDoesNotDischargeAtTheSurveyRim() {
        for (double slope : new double[]{0, 0.01}) {
            var f = new RecoveryCase(30, false, 101, 8);
            Arrays.fill(f.dz, 0);
            for (int z = -32; z <= 32; z++) {
                for (int x = -32; x <= 32; x++) f.dz[f.low + z * f.w + x] = -30;
            }
            for (int x = 33; x <= 48; x++) f.dz[f.low + x] = -30;
            TerraceDrainage.HeightSource base = (x, z) -> (float) (100 + slope * (x - f.centre));
            var sampler = new ValleySection(f.state, 0, 0, f.dz, f.floor, f.flags, f.extra, f.read);
            assertTrue(sampler.measure(f.low, false, base) < 2);
            var pass = new ValleyRelief(f.in, f.read, base, 0, 0, new ValleyGradeProjection.Counts());
            pass.run();
            // Only one control is authorized in this fixture. The entire
            // floor cannot be lifted with it, but its severe low must be tried.
            assertTrue(f.dz[f.low] > -30, "window ended inside the broad floor");
        }
    }

    @Test void channelKnotCanContainBothWetAndDryColumns() {
        var f = new RecoveryCase(24, false);
        int i = f.low + 2;
        f.flags[i] |= StoredForm.CHANNEL;
        float x = f.centre + 2 * f.h;
        var vectors = new ChannelVectors(new int[]{0, 2}, new float[]{x, x}, new float[]{0, 31},
            new float[]{90, 90}, new float[]{1, 1}, new float[]{4, 4}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_OCEAN}, new float[0], new int[0], x - 16, 0, 1, 1,
            new int[]{0, 1}, new int[]{0});
        var wet = new ValleyWater(FLAT, vectors, 0.75);
        assertTrue(Float.isNaN(wet.height((int) x + 1, 12)));
        assertEquals(160, wet.height((int) x + 2, 12));
        byte[] material = wet.materialFlags(f.flags, new ValleyGradeProjection.Counts().workspace, SolveControl.NONE);
        assertEquals(0, material[i] & StoredForm.CHANNEL);
        assertNotEquals(0, f.flags[i] & StoredForm.CHANNEL);
        byte[] key = ValleyReceipts.reliefKey(f.in, wet);
        vectors.width[0] += 1;
        assertFalse(Arrays.equals(key, ValleyReceipts.reliefKey(f.in, wet)));
    }

    @Test void aCoarseShoulderCannotRaiseTheEscapeAllowanceOfItsLow() {
        var f = new RecoveryCase(36, false, 35, 16);
        var sampler = new ValleySection(f.state, 0, 0, f.dz, f.floor, f.flags, f.extra, f.read);
        int centre = f.centre;
        var stencil = new ValleySection(f.state, 0, 0, f.dz, f.floor, f.flags, f.extra, f.read);
        TerraceDrainage.HeightSource base = (x, z) -> {
            int r = Math.max(Math.abs(x - centre), Math.abs(z - centre));
            float target = r == 0 ? 144 : x == centre + 1 && z == centre ? 142 : 150.5f;
            return (float) (target - stencil.sample(x, z, (a, b) -> 0));
        };
        var routes = new ValleyPaths(sampler, base, f.in, new ValleyGradeProjection.Workspace(BlockCompositionAssembly.Lease.none()));
        long start = ((long) centre << 32) | centre;
        assertFalse(routes.drains(start, 7));
    }
}
