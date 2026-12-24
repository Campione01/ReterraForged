package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ProductionBatches;
import static org.junit.jupiter.api.Assertions.*;

class ValleyJointParityTest {
    private static final int WIDTH = 33, SPACING = 12, FIRST = 12 * WIDTH + 14, SECOND = FIRST + 2;

    @Test void overlappingWindowsMatchSerialMovesAndReplayBeforeRelief() {
        var in = overlappingCuts();
        var serial = project(in, 1);
        for (int workers : new int[]{2, 4, 8, 16}) {
            String label = "workers=" + workers;
            var actual = project(in, workers);
            assertArrayEquals(serial.dz(), actual.dz(), label);
            assertArrayEquals(serial.floor(), actual.floor(), label);
            assertArrayEquals(serial.group().members(), actual.group().members(), label);
            assertArrayEquals(serial.group().moves(), actual.group().moves(), label);
            assertEquals(serial.group().rows(), actual.group().rows(), label);
            assertEquals(serial.group().rounds(), actual.group().rounds(), label);
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {5, 9, 10, 11, 12})
    void randomStreamsMatchTheOldSolveAndItsReplay(long seed) {
        var streams = new Streams(seed);
        var expected = streams.solve(1, null, SolveControl.NONE, true);
        for (int workers : new int[]{1, 16}) {
            expected.assertSame(streams.solve(workers, null, SolveControl.NONE, false), "workers=" + workers);
        }
        // The memo answers every site of the second pack, so its lanes must not make room for searches on the terrain.
        long searches = 16 * ValleySection.sweeperBytes(streams.h, true, false, 1024);
        if (streams.memoRoom == Long.MAX_VALUE) assertTrue(streams.secondRoom < searches, streams.secondRoom + " of " + searches);
    }

    @Test void theOldModeWithoutSectionsMatchesToo() {
        var streams = new Streams(13);
        streams.sections = false;
        var expected = streams.solve(1, null, SolveControl.NONE, true);
        for (int workers : new int[]{1, 16}) {
            expected.assertSame(streams.solve(workers, null, SolveControl.NONE, false), "workers=" + workers);
        }
    }

    /** Panels without room are prepared again for every trial, and no more windows are tried at once than fit. */
    @Test void aSmallRoomChangesNoBit() {
        var streams = new Streams(5);
        var expected = streams.solve(1, null, SolveControl.NONE, true);
        for (int workers : new int[]{0, 1, 4}) {
            long room = streams.groupRoom = workers == 0 ? 0 : 800_000;
            String label = "room=" + room + " workers=" + workers;
            expected.assertSame(streams.solve(Math.max(workers, 1), null, SolveControl.NONE, false), label);
            assertTrue(streams.cold.rebuilds > 1, label);
            assertEquals(room == 0, streams.cold.compact == 0, label);
            assertTrue(streams.cold.residentPeak <= room / 2, label);
        }
    }

    /** The cut of one knot has no place in the stored form. The sweep does not get there, but a window does. */
    @Test void aCutBeyondTheStoredRangeIsRefusedWithTheOldText() {
        var streams = new Streams(11);
        streams.spoil(30909);
        assertFalse(streams.sweep(0, 1, null, SolveControl.NONE).isEmpty());
        for (int workers : new int[]{0, 1, 6}) {
            var refusal = assertThrows(IllegalStateException.class,
                () -> streams.solve(Math.max(workers, 1), null, SolveControl.NONE, workers == 0), "workers=" + workers);
            assertEquals("value -3000.0 exceeds the 16-bit range", refusal.getMessage(), "workers=" + workers);
        }
    }

    /** The search reads the terrain of a window first, its group reads it again. */
    @Test void aFailureWhileAGroupIsSolvedIsNotLost() {
        var streams = new Streams(11);
        int seed = 36796;
        streams.badX = streams.ox + seed % streams.width * streams.h;
        streams.badZ = streams.oz + seed / streams.width * streams.h;
        streams.solve(1, null, SolveControl.NONE, false);
        streams.goodReads = streams.reads.getAndSet(0) - 1;
        assertTrue(streams.goodReads > 0);
        var failure = assertThrows(IllegalStateException.class, () -> streams.solve(1, null, SolveControl.NONE, false));
        assertEquals("No height at " + streams.badX + "," + streams.badZ, failure.getMessage());
        assertEquals(0, streams.cold.moves);
    }

    /** The second pack knows most windows, but one of their group has changed. */
    @Test void aKnownWindowIsSolvedAgainInANewGroup() {
        var streams = new Streams(11);
        streams.drift = new int[]{30909};
        var expected = streams.solve(1, null, SolveControl.NONE, true);
        long panelHits = expected.second.get(10), groupHits = expected.second.get(11), groupMiss = expected.second.get(12);
        assertTrue(panelHits > 0 && groupHits == 0 && groupMiss == 1, expected.second.toString());
        for (int workers : new int[]{1, 6}) {
            expected.assertSame(streams.solve(workers, null, SolveControl.NONE, false), "workers=" + workers);
        }
    }

    /** The background solve of a running game, through the pool that production uses. */
    @Test void pausesAndAMovingAllowanceChangeNoBit() {
        int[] allowances = {7, 2, 0, 1, 16, 3, 0, 5};
        var probes = new AtomicInteger();
        var pauses = new AtomicInteger();
        var live = new LiveAllowance() {
            @Override int allowance(boolean await) {
                int now = allowances[Math.floorMod(probes.getAndIncrement() / 11, allowances.length)];
                if (!await || now > 0) return now;
                pauses.incrementAndGet();
                return 1;
            }
        };
        var streams = new Streams(5);
        var expected = streams.solve(1, null, SolveControl.NONE, true);
        expected.assertSame(streams.solve(8, ProductionBatches.of(live), live, false), "moving allowance");
        assertTrue(pauses.get() > 0);
    }

    // Both stacks run against the node order, and some wide search ends nearer than the narrow one before it.
    @ParameterizedTest
    @ValueSource(longs = {15, 28})
    void theSweepLeavesWhatTheLoopLeft(long seed) {
        var streams = new Streams(seed);
        var expected = streams.sweep(0, 1, null, SolveControl.NONE);
        assertTrue(expected.size() > 20, expected.toString());
        assertEquals(expected, streams.sweep(ValleySweep.PART, 1, null, SolveControl.NONE));
        for (int part : new int[]{ValleySweep.PART, 100, 7}) {
            assertEquals(expected, streams.sweep(part, 6, null, SolveControl.NONE), "part=" + part);
        }
    }

    /** A job that began with a few threads keeps them when it is allowed more later. */
    @Test void aRisingAllowanceAddsNoLaneToTheSweep() {
        var live = new LiveAllowance() {
            @Override int allowance(boolean await) { return 12; }
        };
        var streams = new Streams(9);
        var expected = streams.sweep(0, 1, null, SolveControl.NONE);
        assertEquals(expected, streams.sweep(ValleySweep.PART, 4, ProductionBatches.of(live), live));
    }

    private record JointEvidence(int[] dz, int[] floor, ValleyReceipts.Group group) {}

    private static JointEvidence project(ValleyGradeProjection.Inputs in, int workers) {
        String label = "workers=" + workers;
        var owner = Thread.currentThread();
        var sampled = new AtomicBoolean();
        var source = new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int x, int z) {
                if (Thread.currentThread() != owner) fail("worker shared coordinator sampler " + label);
                return terrain(x);
            }
            @Override public TerraceDrainage.HeightSource pointSampler() {
                return (x, z) -> {
                    if (Thread.currentThread() != owner) sampled.set(true);
                    return terrain(x);
                };
            }
        };
        var read = new ReadParameters();
        var cold = new ValleyGradeProjection.Counts();
        var replay = new ValleyGradeProjection.Counts();
        cold.capture = new ValleyGradeProjection.Memo(null, in.state(), in.flow(), read);
        try (var pool = workers == 1 ? null : new RowParallel(workers, null, in.control())) {
            cold.pool = replay.pool = pool;
            apply(in, read, source, cold);
            assertEquals(workers > 1, sampled.get(), label);
            assertEquals(2, cold.windows, label);
            assertEquals(1, cold.groupMiss, label);
            assertTrue(cold.trialFloods > 0 && cold.rows > 0 && cold.rounds > 0, label);
            assertEquals(2, cold.moves, label);

            // Page.matches caches its answer. Let replay make the first check of the saved pages.
            replay.previous = cold.capture;
            apply(in, read, (x, z) -> fail("replay resampled terrain " + label), replay);
        }
        assertTrue(replay.replayed, label);
        assertEquals(2, replay.hits, label);
        assertEquals(2, replay.panelHits, label);
        assertEquals(1, replay.groupHits, label);
        assertEquals(0, replay.groupMiss, label);
        assertEquals(0, replay.trialFloods, label);
        assertEquals(cold.rows, replay.rows, label);
        assertEquals(cold.rounds, replay.rounds, label);
        assertEquals(cold.moves, replay.moves, label);
        assertEquals(cold.returned, replay.returned, label);

        var book = cold.capture.book;
        var first = book.panel(in, FIRST, false);
        var second = book.panel(in, SECOND, false);
        assertNotNull(first, label);
        assertNotNull(second, label);
        // The midpoint between the controls belongs to both masks, in panel-local coordinates.
        assertTrue(ValleyComponent.within(first.hot()::get, 2 * first.radius() + 1,
            first.radius() + SPACING, first.radius()), label);
        assertTrue(ValleyComponent.within(second.hot()::get, 2 * second.radius() + 1,
            second.radius() - SPACING, second.radius()), label);
        var group = first.group();
        assertNotNull(group, label);
        assertSame(group, second.group(), label);
        assertArrayEquals(new int[]{FIRST, SECOND}, group.members(), label);
        assertEquals(cold.rows, group.rows(), label);
        assertEquals(cold.rounds, group.rounds(), label);
        int[] moves = group.moves();
        assertEquals(4, moves.length, label);
        assertEquals(FIRST, moves[0], label);
        assertEquals(SECOND, moves[2], label);
        float[] dz = in.dz().clone(), floor = in.floor().clone();
        for (int k = 0; k < moves.length; k += 2) {
            int node = moves[k], ticks = moves[k + 1];
            assertTrue(ticks > 0, label);
            dz[node] += ticks * StoredForm.Z_QUANTUM;
            floor[node] += ticks * StoredForm.Z_QUANTUM;
        }
        int[] cuts = bits(cold.inputs.dz()), beds = bits(cold.inputs.floor());
        assertArrayEquals(bits(dz), cuts, label);
        assertArrayEquals(bits(floor), beds, label);
        assertArrayEquals(cuts, bits(replay.inputs.dz()), label);
        assertArrayEquals(beds, bits(replay.inputs.floor()), label);
        assertArrayEquals(bits(in.floor()), bits(in.state().z), label);
        return new JointEvidence(cuts, beds, group);
    }

    private static void apply(ValleyGradeProjection.Inputs in, ReadParameters read,
                              TerraceDrainage.HeightSource source, ValleyGradeProjection.Counts stats) {
        stats.sections = true;
        try {
            ValleyGradeProjection.apply(in.state(), in.flow(), read, in.dz().clone(), in.floor().clone(),
                in.flags(), in.extra(), in.control(), in.blocked(), source, 0, 0, stats);
        } finally {
            stats.workspace.close();
        }
    }

    private static int[] bits(float[] values) {
        int[] result = new int[values.length];
        for (int i = 0; i < values.length; i++) result[i] = Float.floatToRawIntBits(values[i]);
        return result;
    }

    /** What the first pack and its replay by the second leave behind, with everything the memo holds in between. */
    record Result(int[] dz, int[] floor, List<Long> first, List<Long> second, List<Object> memo) {
        void assertSame(Result actual, String label) {
            assertEquals(first, actual.first, label);
            assertArrayEquals(dz, actual.dz, label);
            assertArrayEquals(floor, actual.floor, label);
            assertEquals(memo.size(), actual.memo.size(), label);
            for (int i = 0; i < memo.size(); i++) assertEquals(memo.get(i), actual.memo.get(i), label);
            assertEquals(second, actual.second, label);
        }
    }

    /**
     * Random streams through rolling ground. A stream falls steadily, so its cut is deep where the ground is high, and
     * the smooth cut leaves sills in between. Some run on broad plains, some join another one or change their basin, and
     * a few never reach an outlet. The memo of every third seed is almost full, as on a large island.
     */
    static final class Streams {
        final int h, width, rows, ox, oz;
        private final long memoRoom;
        boolean sections = true, log;
        long groupRoom = new ValleyGradeProjection.Counts().groupRoom;
        /** The first pack of the last solve, and the most the second one has claimed. */
        ValleyGradeProjection.Counts cold;
        private long secondRoom;
        /** Knots whose cut is half a block shallower in the second pack. The memo is not read before it then. */
        int[] drift = {};
        /** A column that cannot be read from this many readings on, and the readings so far. */
        int badX, badZ;
        long goodReads = Long.MAX_VALUE;
        final AtomicLong reads = new AtomicLong();
        private final ReadParameters read = new ReadParameters();
        private final ErosionState state;
        private final FlowRouting flow;
        private final float[] dz, heights;
        private final byte[] flags, extra;
        private final BitSet blocked = new BitSet();

        Streams(long seed) {
            var random = new Random(seed);
            h = new int[]{4, 8, 12}[random.nextInt(3)];
            boolean strip = random.nextBoolean();
            width = (strip ? 2100 : 1000) / h + random.nextInt(20);
            rows = (strip ? 400 : 700) / h + random.nextInt(20);
            ox = random.nextInt(2000) - 1000;
            oz = random.nextInt(2000) - 1000;
            memoRoom = seed % 3 == 0 ? 20_000 + random.nextInt(200_000) : Long.MAX_VALUE;
            read.c4Hydraulics = random.nextBoolean();
            var grid = new Lattice(width, rows, h);
            float[] ground = new float[grid.size];
            dz = new float[grid.size];
            flags = new byte[grid.size];
            extra = new byte[grid.size];
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
            double[] waves = random.doubles(6).toArray();
            double broad = 3 + 9 * random.nextDouble(), knotty = 6 * random.nextDouble(), fine = 5 * random.nextDouble();
            for (int i = 0; i < grid.size; i++) {
                int x = i % width, z = i / width;
                ground[i] = (float) (160 + broad * Math.sin(x * (0.1 + waves[0] * 0.5)) * Math.cos(z * (0.1 + waves[1] * 0.5))
                    + knotty * (random.nextDouble() - 0.5));
            }
            state = new ErosionState(grid, ground, flags.clone(), ground, ground, 62);
            flow = new FlowRouting(grid);
            Arrays.fill(flow.receiver, -1);
            var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            int[] basins = new int[grid.size], owner = new int[grid.size];
            for (int stream = 3 + random.nextInt(6); stream > 0; stream--) {
                int x = 6 + random.nextInt(width - 12), z = 6 + random.nextInt(rows - 12), last = -1, label = stream;
                double course = random.nextDouble() * 2 * Math.PI, bed = 158 - random.nextInt(14), fall = 0.4 * random.nextDouble();
                boolean plain = random.nextInt(4) == 0;
                int reach = plain ? 1 + random.nextInt(2) : random.nextInt(2);
                byte kind = (byte) (StoredForm.OWNED | (plain ? StoredForm.FLOODPLAIN : StoredForm.WALL));
                for (int length = 15 + random.nextInt(60); length > 0; length--) {
                    int i = z * width + x;
                    if (last >= 0) flow.receiver[last] = i;
                    if (owner[i] != 0 && owner[i] != stream) break;
                    bed = Math.min(bed - fall, ground[i] - 1);
                    if (random.nextInt(50) == 0) label += 100;
                    boolean breach = random.nextInt(12) == 0;
                    for (int p = 0; p < (2 * reach + 1) * (2 * reach + 1); p++) {
                        int a = p % (2 * reach + 1) - reach, b = p / (2 * reach + 1) - reach;
                        if (x + a < 4 || z + b < 4 || x + a >= width - 4 || z + b >= rows - 4) continue;
                        int j = i + b * width + a;
                        float level = (float) (bed + (plain ? 0.1 : 1.5) * Math.max(Math.abs(a), Math.abs(b)));
                        if (owner[j] != 0 && j != i || level >= ground[j]) continue;
                        owner[j] = stream;
                        basins[j] = label;
                        state.z[j] = level;
                        dz[j] = level - ground[j];
                        flags[j] = kind;
                        if (j != i) flow.receiver[j] = i;
                        if (breach) state.flags[j] |= NodeFlags.BREACHED;
                        if (random.nextInt(60) == 0) blocked.set(j);
                        mask.land().set(j);
                    }
                    last = i;
                    course += random.nextGaussian() * 0.35;
                    x = Math.clamp(x + (int) Math.round(Math.cos(course)), 5, width - 6);
                    z = Math.clamp(z + (int) Math.round(Math.sin(course)), 5, rows - 6);
                    if (z * width + x == last) break;
                }
                if (last >= 0 && owner[last] == stream && random.nextInt(6) != 0) {
                    flow.receiver[last] = -1;
                    state.makeFixedOutlet(last, (float) bed);
                }
            }
            for (int i = 0; i < grid.size; i++) {
                if (random.nextInt(3000) == 0) extra[i] = 0;
                if (random.nextInt(6000) == 0) flags[i] |= StoredForm.LAKE;
                if (random.nextInt(4000) == 0) flags[i] |= StoredForm.CHANNEL;
                if (random.nextInt(200) == 0) extra[i] |= StoredForm.DEPOSIT;
                if (flow.receiver[i] >= 0) flow.stack[flow.stackSize++] = i;
            }
            if (random.nextBoolean()) {
                for (int a = 0, b = flow.stackSize - 1; a < b; a++, b--) {
                    int swap = flow.stack[a];
                    flow.stack[a] = flow.stack[b];
                    flow.stack[b] = swap;
                }
            }
            mask.commit();
            mask.finish(basins);
            heights = new float[width * h * rows * h];
            int rough = random.nextInt(3);
            for (int p = 0; p < heights.length; p++) {
                int x = p % (width * h), z = p / (width * h);
                int i = Math.min(z / h, rows - 2) * width + Math.min(x / h, width - 2);
                double u = x / (double) h - i % width, v = z / (double) h - i / width;
                double value = (ground[i] * (1 - u) + ground[i + 1] * u) * (1 - v) + (ground[i + width] * (1 - u) + ground[i + width + 1] * u) * v;
                value += fine * Math.sin(x * (0.05 + waves[2] * 0.4)) * Math.sin(z * (0.05 + waves[3] * 0.4)) + rough * random.nextDouble();
                heights[p] = rough == 0 ? Math.round(value * 2) / 2f : (float) value;
            }
        }

        private float height(int x, int z) {
            if (x == badX && z == badZ && reads.getAndIncrement() >= goodReads) {
                throw new IllegalStateException("No height at " + x + "," + z);
            }
            return heights[(z - oz) * width * h + x - ox];
        }

        /** Makes the stored form refuse the cut of a knot. */
        void spoil(int node) { dz[node] = -3000; }

        private final TerraceDrainage.ParallelHeightSource base = new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int x, int z) { return Streams.this.height(x, z); }

            @Override public TerraceDrainage.HeightSource pointSampler() { return new LoneSampler(Streams.this::height); }
        };

        Result solve(int workers, ThreadFactory threads, SolveControl control, boolean legacy) {
            var first = cold = new ValleyGradeProjection.Counts();
            var second = new ValleyGradeProjection.Counts();
            var memo = first.capture = new ValleyGradeProjection.Memo(null, state, flow, read);
            long filler = memo.book.spare() - ValleyReceipts.RELIEF - memoRoom;
            if (filler > 0) assertNotNull(memo.book.saveGroup(new int[(int) (filler / 4)], new int[0], 0, 0));
            var held = new ArrayList<Object>();
            try (var pool = workers == 1 ? null : new RowParallel(workers, threads, control)) {
                first.pool = second.pool = pool;
                apply(first, control, legacy);
                var in = new ValleyGradeProjection.Inputs(state, flow, dz, state.z, flags, extra, control, blocked);
                held.add(List.of(memo.book.bytes(), memo.book.pageCount()));
                for (int k = 0; k < flow.stackSize && drift.length == 0; k++) {
                    int i = flow.stack[k];
                    var profile = memo.book.profile(in, i);
                    if (profile != null) held.add(List.of(i, profile.reach(), profile.low(), profile.seed(), profile.wide(), list(profile.basin())));
                    for (boolean wide : new boolean[]{false, true}) {
                        var panel = memo.book.panel(in, i, wide);
                        if (panel == null) continue;
                        held.add(List.of(i, panel.radius(), wide, panel.expansions(), panel.truncated(),
                            LegacyJoint.columns(panel), list(panel.basin())));
                        if (panel.group() != null) held.add(List.of(list(panel.group().members()), list(panel.group().moves()),
                            panel.group().rows(), panel.group().rounds()));
                    }
                }
                second.previous = memo;
                second.workspace = new ValleyGradeProjection.Workspace(new BlockCompositionAssembly.Lease() {
                    @Override public void reserveRequired(String name, long bytes) { secondRoom += bytes; }
                    @Override public void releaseReserved(String name, long bytes) {}
                });
                secondRoom = 0;
                apply(second, control, legacy);
            }
            if (drift.length == 0) {
                assertArrayEquals(bits(first.inputs.dz()), bits(second.inputs.dz()), "replay");
                assertArrayEquals(bits(first.inputs.floor()), bits(second.inputs.floor()), "replay");
            }
            return new Result(bits(second.inputs.dz()), bits(second.inputs.floor()), counters(first), counters(second), held);
        }

        /**
         * The counters of the sweep, every seed with its low and whether it was found by a wide search, and the records
         * for the memo in their order. Without parts it is the old loop.
         */
        List<Object> sweep(int part, int workers, ThreadFactory threads, SolveControl control) {
            var stats = new ValleyGradeProjection.Counts();
            stats.sections = true;
            stats.inputs = new ValleyGradeProjection.Inputs(state, flow, dz, state.z, flags, extra, control, blocked);
            stats.capture = new ValleyGradeProjection.Memo(null, state, flow, read);
            var section = new ValleySection(state, ox, oz, dz, state.z, flags, extra, read);
            var seeds = new TreeSet<Integer>();
            if (part == 0) seeds = LegacyJoint.sweep(section, base, stats);
            else {
                section.begin(stats);
                long mark = stats.workspace.used();
                try (var pool = workers == 1 ? null : new RowParallel(workers, threads, control)) {
                    stats.pool = pool;
                    new ValleySweep(new ReliefCrew(base, control, stats), section, stats, part).collect(seeds);
                }
                if (workers > 1) assertEquals(512L * seeds.size(), stats.workspace.used() - mark, "claimed after the sweep");
            }
            var found = new ArrayList<Object>(List.of(stats.profiles, stats.actual));
            for (int i : seeds) found.add(List.of(i, stats.lows.get(i), stats.wide.contains(i)));
            for (var record : stats.capture.book.deferred) {
                found.add(List.of(record.anchor(), record.reach(), record.low(), record.seed(), record.wide()));
            }
            return found;
        }

        private void apply(ValleyGradeProjection.Counts stats, SolveControl control, boolean legacy) {
            stats.sections = sections;
            stats.log |= log;
            stats.groupRoom = groupRoom;
            float[] cut = dz.clone(), floor = state.z.clone();
            if (stats.previous != null) for (int i : drift) cut[i] += 0.5f;
            try {
                if (legacy) LegacyJoint.apply(state, flow, read, cut, floor, flags, extra, control, blocked, base, ox, oz, stats);
                else ValleyGradeProjection.apply(state, flow, read, cut, floor, flags, extra, control, blocked, base, ox, oz, stats);
                assertEquals(0, stats.workspace.used());
            } finally {
                stats.workspace.close();
            }
        }

        private static List<Object> list(long[] values) { return Arrays.stream(values).<Object>mapToObj(v -> v).toList(); }

        private static List<Object> list(int[] values) { return Arrays.stream(values).<Object>mapToObj(v -> v).toList(); }

        static List<Long> counters(ValleyGradeProjection.Counts s) {
            return List.of(s.profiles, s.actual, s.hits, (long) s.wideCount, s.covered, s.proven, s.nativeKept, s.windows, s.expansions,
                s.unresolved, s.panelHits, s.groupHits, s.groupMiss, s.rows, s.rounds, s.tighter, s.moves, s.returned, s.breachMoves, s.guardedMoves);
        }
    }

    // Vary the sub-cell terrain while keeping the lattice knots at 140.
    private static float terrain(int x) { return 140 + (x % SPACING) / 32f; }

    private static ValleyGradeProjection.Inputs overlappingCuts() {
        var grid = new Lattice(WIDTH, 25, SPACING);
        float[] raw = new float[grid.size], dz = new float[grid.size];
        byte[] flags = new byte[grid.size], extra = new byte[grid.size];
        Arrays.fill(raw, 140);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        var state = new ErosionState(grid, raw, flags, raw, raw, 62);
        var flow = new FlowRouting(grid);
        Arrays.fill(flow.receiver, -1);
        var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
        mask.begin(grid.size);
        int[] basins = new int[grid.size];
        // Overlapping cubic supports share a depression. Distinct terminals prevent
        // the first panel from covering the second seed. Discover them in reverse order.
        for (int i : new int[]{SECOND, FIRST}) {
            flow.stack[flow.stackSize++] = i;
            flow.receiver[i] = basins[i] = i + 1;
            state.makeFixedOutlet(i + 1, 80);
            flags[i] |= StoredForm.WALL;
            dz[i] = i == FIRST ? -40 : -34;
            state.z[i] = raw[i] + dz[i];
            mask.land().set(i);
        }
        mask.commit();
        mask.finish(basins);
        return new ValleyGradeProjection.Inputs(state, flow, dz, state.finalElevation(), flags, extra,
            SolveControl.NONE, new BitSet());
    }
}
