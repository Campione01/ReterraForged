package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Stage;

import static org.junit.jupiter.api.Assertions.*;

/** The steps that move sediment on all workers, each against the serial walk. */
class PlanationParityTest {
    private static final int WIDTH = 320, HEIGHT = 280;
    private static final ErosionParameters PARAMETERS = ErosionParameters.builder().set("epochFlow", "true").set("areaFloodplain", "4000")
        .set("alluvialSlope", "0.6").set("channelWidthCoefficient", "0.03").set("streamPowerThreshold", "1").build();

    /** A valley of low hills whose streams meet in one great basin, within an epoch that has begun. */
    private static final class Valley {
        final ErosionState state;
        final FlowRouting flow;
        final EpochTransaction proposal;

        Valley(boolean entryBound, RowParallel rows) {
            var lattice = new Lattice(WIDTH, HEIGHT, 4);
            var random = new Random(11);
            byte[] land = new byte[lattice.size];
            float[] height = new float[lattice.size], ones = new float[lattice.size];
            Arrays.fill(ones, 1f);
            for (int i = 0; i < lattice.size; i++) {
                if (lattice.onBorder(i)) continue;
                land[i] = 1;
                int x = i % WIDTH, z = i / WIDTH;
                height[i] = (float) (4 + 0.06 * x + 0.05 * Math.abs(z - HEIGHT / 2) + Math.sin(x / 23.0) * Math.cos(z / 19.0)
                    + 0.4 * random.nextDouble());
            }
            state = new ErosionState(lattice, height, land, ones, ones, 0);
            // All water leaves in the middle of the west side, except on a strip in the south.
            for (int i = 0; i < lattice.size; i++) {
                if (lattice.onBorder(i) && i != HEIGHT / 2 * WIDTH && i / WIDTH != HEIGHT - 1) state.makeWall(i);
            }
            state.supply = new SparseColumn(lattice.size, 0f);
            state.alluvium = new float[lattice.size];
            state.deposited = new SparseColumn(lattice.size, 0f);
            state.floorRecord = new FloorRecord(lattice.size, 30);
            if (entryBound) state.epochWriteMask = new EpochWriteMask();
            flow = new FlowRouting(lattice);
            var topology = new EpochDrainage(state, flow);
            topology.rebuild(new EpochKey("valley", 30, 0), rows, SolveControl.NONE, new StageTimer(), 1);
            proposal = new EpochTransaction(state, topology, PARAMETERS, SolveControl.NONE, null);
            proposal.begin(new EpochKey("valley", 30, 1), new SedimentTransport.Report(), false);
            if (entryBound) state.epochWriteMask.prepare(state, topology, flow, PARAMETERS, SolveControl.NONE);
        }
    }

    @Test void ringsInRangesOfTheStackPlaneWhatWholeChunksDid() {
        for (boolean entryBound : new boolean[]{false, true}) {
            for (int workers : new int[]{1, 16}) {
                try (var rows = new RowParallel(workers)) {
                    Valley old = new Valley(entryBound, rows), now = new Valley(entryBound, rows);
                    var legacy = new LegacyPlanation(old.state.lattice);
                    var planation = new LateralPlanation(now.state.lattice, true);
                    var lists = new AtomicLong();
                    planation.lists = lists::addAndGet;
                    long kept = planation.retainedOutputBytes();
                    int[] chunk = now.flow.chunkStart;
                    int longest = 0;
                    for (int c = 0; c < now.flow.chunkCount; c++) longest = Math.max(longest, chunk[c + 1] - chunk[c]);
                    assertTrue(longest > 2 * 2048, "one basin needs several ranges, not " + longest);
                    for (int step = 1; step <= 3; step++) {
                        var expected = legacy.apply(old.state, old.flow, PARAMETERS, step);
                        var actual = planation.apply(now.state, now.flow, PARAMETERS, new LateralPlanation.Report(), rows, step);
                        String at = "mask " + entryBound + " workers " + workers + " step " + step;
                        assertTrue(expected.sources > 100 && expected.lowered > 1000, at + " " + expected.sources + " " + expected.lowered);
                        assertEquals(expected.sources, actual.sources, at);
                        assertEquals(expected.reached, actual.reached, at);
                        assertEquals(expected.lowered, actual.lowered, at);
                        assertEquals(expected.knobsFilled, actual.knobsFilled, at);
                        assertEquals(expected.loweredVolume, actual.loweredVolume, at);
                        assertEquals(planation.retainedOutputBytes() - kept, lists.get(), at);
                        same(old.state, now.state, at);
                    }
                }
            }
        }
    }

    private static FloorShape.Rule sidesOfTheirOwn() {
        var widths = new ChannelNetwork.Parameters();
        widths.widthCoefficient = 0.03;
        return new FloorShape.Rule(widths, 1000, -2000);
    }

    @Test void theMaskOpensEveryNodeThatFloorsWithSidesOfTheirOwnReach() {
        try (var rows = new RowParallel(1)) {
            var valley = new Valley(false, rows);
            var state = valley.state;
            state.floorRule = sidesOfTheirOwn();
            var topology = new EpochDrainage(state, valley.flow);
            topology.rebuild(new EpochKey("valley", 30, 0), rows, SolveControl.NONE, new StageTimer(), 1);
            var mask = new EpochWriteMask();
            mask.prepare(state, topology, valley.flow, PARAMETERS, SolveControl.NONE);
            var sides = FloorShape.of(state, valley.flow, PARAMETERS).new Reach();
            int sources = 0, broader = 0, reached = 0;
            for (int at = 0; at < valley.flow.stackSize; at++) {
                int node = valley.flow.stack[at], receiver = valley.flow.receiver[node];
                if (!state.active(node) || valley.flow.area[node] < PARAMETERS.areaFloodplain || !sides.aim(node)) continue;
                double slope = (state.z[node] - state.z[receiver]) * state.lattice.inverseDistance[valley.flow.direction[node]];
                if (slope >= PARAMETERS.alluvialSlope) continue;
                sources++;
                if (Math.max(sides.room(true), sides.room(false)) >= 2 * Math.min(sides.room(true), sides.room(false))) broader++;
                int span = (int) sides.farthest(), x = node % WIDTH, z = node / WIDTH;
                for (int dz = -span; dz <= span; dz++) {
                    for (int dx = -span; dx <= span; dx++) {
                        if (x + dx < 1 || z + dz < 1 || x + dx > WIDTH - 2 || z + dz > HEIGHT - 2) continue;
                        int other = node + dz * WIDTH + dx;
                        if (!state.active(other) || topology.basinKey(other) != topology.basinKey(node)
                            || Math.abs(state.z[other] - state.z[node]) > PARAMETERS.reachHeight
                            || sides.beyond(other, dx, dz) == Double.POSITIVE_INFINITY) continue;
                        reached++;
                        assertTrue(mask.land().get(other), "node " + other + " of river node " + node);
                    }
                }
            }
            // The brooks of three blocks have at least a width on both sides, so most of theirs are alike.
            assertTrue(sources > 100 && reached > 1000 && broader > 100, sources + " " + reached + " " + broader);
        }
    }

    @Test void floorsWithSidesOfTheirOwnAreThoseOfOneThread() {
        ErosionState expected = null;
        LateralPlanation.Report first = null;
        for (int workers : new int[]{1, 16}) {
            try (var rows = new RowParallel(workers)) {
                var valley = new Valley(false, rows);
                var state = valley.state;
                state.floorRule = sidesOfTheirOwn();
                var planation = new LateralPlanation(state.lattice, true);
                var report = new LateralPlanation.Report();
                for (int step = 1; step <= 3; step++) planation.apply(state, valley.flow, PARAMETERS, report, rows, step);
                assertTrue(report.sources > 100 && report.lowered > 1000, report.sources + " " + report.lowered);
                double supplied = 0.0;
                for (int i = 0; i < state.lattice.size; i++) supplied += state.supply.get(i);
                assertEquals(report.loweredVolume, supplied * state.lattice.cellArea(), 1e-3 * report.loweredVolume);
                if (expected == null) {
                    expected = state;
                    first = report;
                    continue;
                }
                assertEquals(first.sources, report.sources);
                assertEquals(first.loweredVolume, report.loweredVolume);
                same(expected, state, "workers " + workers);
            }
        }
    }

    private static void same(ErosionState expected, ErosionState actual, String at) {
        assertArrayEquals(expected.z, actual.z, at);
        assertArrayEquals(expected.flags, actual.flags, at);
        assertArrayEquals(SparseColumns.plain(expected.supply), SparseColumns.plain(actual.supply), at);
        assertArrayEquals(expected.alluvium, actual.alluvium, at);
        for (int i = 0; i < expected.z.length; i++) {
            assertEquals(expected.floorRecord.step(i), actual.floorRecord.step(i), at);
            assertEquals(expected.floorRecord.height(i), actual.floorRecord.height(i), at);
            assertEquals(expected.floorRecord.source(i), actual.floorRecord.source(i), at);
        }
    }

    @Test void ringOffersAreThoseOfTheSerialTraceAndOnlySourcesHoldThem() {
        for (int workers : new int[]{1, 16}) {
            try (var rows = new RowParallel(workers)) {
                var valley = new Valley(true, rows);
                var state = valley.state;
                valley.proposal.stage(Stage.TRANSPORT);
                var closed = new BitSet();
                for (int i = 0; i < state.lattice.size; i += 7) closed.set(i);
                var expected = new LegacyPlanation(state.lattice).capacities(state, valley.flow, PARAMETERS, valley.proposal, closed,
                    node -> state.z[node] + 0.5, 0.25);
                var planation = new LateralPlanation(state.lattice, true);
                var lists = new AtomicLong();
                planation.lists = lists::addAndGet;
                var offers = planation.ringOffers(state, valley.flow, PARAMETERS, valley.proposal, rows, closed, node -> state.z[node] + 0.5, 0.25);
                assertTrue(expected.size() > 50, "only " + expected.size() + " rings");
                for (int node = 0; node < state.lattice.size; node++) {
                    assertEquals(expected.getOrDefault(node, 0.0), offers.hold(node, Double.POSITIVE_INFINITY), "node " + node);
                }
                assertTrue(lists.get() >= new HeldArrays().from(offers).bytes() + 128L * expected.size());
                offers.release();
                assertEquals(0, lists.get());
            }
        }
    }

    @Test void pairedSlopesInBandsMoveWhatOneThreadMoves() {
        // Low critical slopes on hard rock make some of the faces talus.
        var steep = PARAMETERS.toBuilder().set("criticalSlopeHard", "0.03").set("criticalSlope", "0.02")
            .set("criticalSlopeSoft", "0.01").set("hillslopeCliffSlope", "0.03").build();
        Object[] expected = null;
        for (int workers : new int[]{1, 16}) {
            try (var rows = new RowParallel(workers)) {
                var valley = new Valley(true, rows);
                var state = valley.state;
                for (int i = 0; i < state.lattice.size; i++) {
                    if (state.active(i)) state.alluvium[i] = 0.25f + i % 5;
                    state.kRock[i] = i / 50 % 2 == 0 ? 0.2f : 1f;
                }
                assertTrue(state.epochWriteMask.land().cardinality() > 8192, "too few nodes for bands");
                valley.proposal.stage(Stage.SLOPE_RELAXATION);
                valley.proposal.beginOptionalShape();
                state.endOptionalShape();
                var report = new EpochSlopeRelaxation(state.lattice, true, state.epochWriteMask).apply(state, valley.flow,
                    steep, valley.proposal, rows);
                assertTrue(report.pairedCubicBlocks() > 100 && report.talusCubicBlocks() > 0 && report.carriedCubicBlocks() != 0,
                    report.toString());
                Object[] actual = {report, valley.proposal.pairedResidual(), valley.proposal.pairedCarry(), state.z, state.alluvium,
                    SparseColumns.plain(state.supply), SparseColumns.plain(state.deposited)};
                if (expected == null) expected = actual;
                else for (int i = 0; i < expected.length; i++) assertArrayEquals(new Object[]{expected[i]}, new Object[]{actual[i]});
            }
        }
    }

    /** Lakes on uneven beds after a rescale: some beds stand above the water and cut their lake, some sills are lifted. */
    private static ErosionState unevenLakes(FlowRouting flow, ErosionState state) {
        var random = new Random(17);
        for (int at = 0; at < flow.stackSize; at++) {
            int node = flow.stack[at], x = node % WIDTH, z = node / WIDTH;
            int dx = x % 40 - 20, dz = z % 40 - 20;
            if (!state.active(node) || dx * dx + dz * dz > 200) continue;
            int seed = node - dx - dz * WIDTH;
            int lake = 0;
            while (lake < state.lakeCount && state.lakeId.get(seed) != lake) lake++;
            if (state.lakeId.get(seed) < 0) {
                lake = state.addLake(state.z0[seed] + 1f, flow.receiver[node]);
                state.lakeId.set(seed, lake);
            }
            state.lakeId.set(node, lake);
            state.flags[node] |= NodeFlags.LAKE;
            state.z[node] = state.lakeLevel[lake] + random.nextInt(3) * 0.002f;
        }
        return state;
    }

    @Test void lakesAreSplitAndRaisedAsWithoutWorkers() {
        try (var rows = new RowParallel(16)) {
            Valley first = new Valley(false, rows), second = new Valley(false, rows);
            ErosionState expected = unevenLakes(first.flow, first.state), actual = unevenLakes(second.flow, second.state);
            int before = expected.lakeCount;
            LakeEvolution old = new LakeEvolution(expected.lattice), now = new LakeEvolution(actual.lattice);
            boolean[] oldTouched = new boolean[expected.lattice.size], touched = new boolean[expected.lattice.size];
            int raised = old.relevel(expected, oldTouched, first.flow, null);
            assertTrue(raised > 10 && old.lastDropped > 1000 && expected.lakeCount > before + 10,
                raised + " " + old.lastDropped + " " + before + " " + expected.lakeCount);
            assertEquals(raised, now.relevel(actual, touched, second.flow, rows));
            assertEquals(old.lastDropped, now.lastDropped);
            assertEquals(old.lastNoOps, now.lastNoOps);
            assertEquals(expected.lakeCount, actual.lakeCount);
            assertArrayEquals(expected.lakeLevel, actual.lakeLevel);
            assertArrayEquals(expected.lakeOutlet, actual.lakeOutlet);
            assertArrayEquals(SparseColumns.plain(expected.lakeId), SparseColumns.plain(actual.lakeId));
            assertArrayEquals(expected.z, actual.z);
            assertArrayEquals(expected.flags, actual.flags);
            assertArrayEquals(oldTouched, touched);
            for (byte mark : now.scratchMarks()) assertEquals(0, mark);
        }
    }

    @Test void lakeSumsFromRunsAreThoseOfTheWalkOverAllNodes() {
        for (int workers : new int[]{1, 16}) {
            try (var rows = new RowParallel(workers)) {
                var state = new Valley(false, rows).state;
                var random = new Random(3);
                state.lakeBedFill = new SparseColumn(state.lattice.size, 0f);
                // The last lake has no node, every third row of the others is not flagged.
                for (int lake = 0; lake < 90; lake++) state.addLake(20 + random.nextFloat(), -1);
                for (int i = 0; i < state.lattice.size; i++) {
                    int lake = i % WIDTH / 40 * 11 + i / WIDTH / 25;
                    if (lake >= 89 || !state.active(i) || (i % WIDTH + i / WIDTH) % 13 == 0) continue;
                    state.lakeId.set(i, lake);
                    state.lakeBedFill.set(i, random.nextFloat() / 7);
                    if (i / WIDTH % 3 != 0) state.flags[i] |= NodeFlags.LAKE;
                }
                LakeRooms expected = new LakeRooms(state.lattice), actual = new LakeRooms(state.lattice);
                expected.measure(state, PARAMETERS, null, null);
                var flow = new FlowRouting(state.lattice);
                flow.exitScratch = new int[state.lattice.size];
                Arrays.fill(flow.exitScratch, -9);
                actual.measure(state, PARAMETERS, flow, rows);
                assertTrue(Arrays.stream(expected.nodes).filter(nodes -> nodes > 50).count() > 60);
                assertEquals(0, expected.nodes[89]);
                assertArrayEquals(expected.nodes, actual.nodes);
                assertArrayEquals(expected.volume, actual.volume);
                assertArrayEquals(expected.filled, actual.filled);
                assertArrayEquals(expected.capacity, actual.capacity);
                assertArrayEquals(expected.length, actual.length);
                assertFalse(state.lakesChanged);
            }
        }
    }
}
