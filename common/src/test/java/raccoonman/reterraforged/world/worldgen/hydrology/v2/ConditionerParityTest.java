package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.SolveBatches;

class ConditionerParityTest {
    @Test void queueKeepsTheOrderOfTheSingleHeap() {
        for (int seed = 0; seed < 40; seed++) {
            var random = new Random(seed);
            var expected = new NodeHeap(16);
            var actual = new FloodQueue(4000, -3f, 40f);
            float level = -3f;
            int node = 0;
            while (node < 4000 || !expected.isEmpty()) {
                assertEquals(expected.isEmpty(), actual.isEmpty());
                if (node < 4000 && (expected.isEmpty() || random.nextInt(3) != 0)) {
                    // Ties, both zeros, heights below the last pop and heights outside the announced range.
                    float height = switch (random.nextInt(8)) {
                        case 0 -> level;
                        case 1 -> random.nextBoolean() ? -0.0f : 0.0f;
                        case 2 -> level - random.nextFloat();
                        case 3 -> random.nextInt(200) == 0 ? Float.MAX_VALUE : -100f;
                        case 4 -> random.nextInt(200) == 0 ? Float.POSITIVE_INFINITY : 60f + random.nextInt(3);
                        default -> level + random.nextFloat() * 20f;
                    };
                    int id = node++ ^ 0x155;
                    expected.push(height, id);
                    actual.push(height, id);
                } else {
                    level = Math.min(expected.firstKey(), 40f);
                    assertEquals(expected.pop(), actual.pop());
                }
            }
            assertTrue(actual.isEmpty());
        }
    }

    @Test void conditioningEqualsTheSingleHeapFlood() {
        int reshaped = 0, breached = 0, lakes = 0, filled = 0, pauses = 0;
        for (int seed = 0; seed < 140; seed++) {
            var parameters = ErosionParameters.builder().set("lakeMinArea", seed % 2 == 0 ? "900" : "9216")
                .set("lakeMinDepth", seed % 3 == 0 ? "3" : "8").set("breachMaxDepth", seed % 7 == 6 ? "0" : seed % 5 == 0 ? "3" : "24")
                .set("breachMaxLength", seed % 4 == 0 ? "6" : "128").set("lakeMaxArms", seed % 2 == 0 ? "1" : "3")
                .set("steps", "30").set("stepSchedule", "").set("climatePulse", "0").set("epochFlow", seed % 5 == 3 ? "true" : "false").build();
            var expected = terrain(seed);
            var a = ReferenceConditioner.condition(expected, parameters);
            for (int workers : new int[] {0, 1, 16}) {
                for (int[] division : new int[][] {{SpillLevels.BLOCK_SIDE, FloodParts.PARTS}, {4, FloodParts.MOST_PARTS}, {11, 3}}) {
                    if (workers < 16 && division[0] != SpillLevels.BLOCK_SIDE) continue;
                    var actual = terrain(seed);
                    HydrologicalConditioner.Report b;
                    try (var rows = workers == 0 ? null : new RowParallel(workers, null, SolveControl.NONE)) {
                        b = HydrologicalConditioner.condition(actual, parameters, SolveControl.NONE, rows, division[0], division[1]);
                    }
                    same(expected, a, actual, b, "seed " + seed + ", workers " + workers + ", blocks of " + division[0]);
                }
            }
            // The batches of a real solve, which pause and get more and fewer workers.
            var restless = new RegularCensusParityTest.Restless();
            var actual = terrain(seed);
            try (var rows = new RowParallel(16, SolveBatches.of(restless), restless)) {
                var b = HydrologicalConditioner.condition(actual, parameters, restless, rows, 7, 20);
                same(expected, a, actual, b, "seed " + seed + ", restless");
            }
            pauses += restless.pauses;
            reshaped += a.reshapedLakes + a.drainedLakes;
            breached += a.breachedNodes;
            lakes += a.lakes;
            filled += a.filledBasins;
        }
        assertTrue(reshaped > 0 && breached > 0 && lakes > 0 && filled > 0 && pauses > 20, "the fixtures must reach both floods, " + pauses + " pauses");
    }

    @Test void spillLevelsAreTheLowestHighestGroundOnTheWay() {
        int unreached = 0, parts = 0;
        for (int seed = 0; seed < 40; seed++) {
            var state = terrain(seed);
            boolean terminals = seed % 2 == 0;
            // Land inside a ring of walls has no outlet when walls do not count as one.
            for (int x = 20; x < 30; x++) for (int z = 15; z < 25; z++) {
                if ((x == 20 || x == 29 || z == 15 || z == 24) && seed % 4 == 0) state.makeWall(z * state.lattice.width + x);
            }
            float[] expected = levels(state, terminals);
            for (int side : new int[] {3, 8, 17, 256}) {
                try (var rows = new RowParallel(16, null, SolveControl.NONE)) {
                    int[] scratch = new int[state.lattice.size];
                    float[] actual = SpillLevels.of(state, state.z0, terminals, -100f, 200f, scratch, side, rows, new RegularPoll(SolveControl.NONE));
                    for (int i = 0; i < actual.length; i++) {
                        // Both zeros are one height.
                        if (expected[i] != actual[i]) assertTrue(Float.isNaN(expected[i]) && Float.isNaN(actual[i]), seed + ": " + i);
                        if (actual[i] == Float.POSITIVE_INFINITY) unreached++;
                    }
                    var divided = FloodParts.of(state, actual, scratch, 9, rows, new RegularPoll(SolveControl.NONE));
                    parts = Math.max(parts, divided.outlets.length);
                    assertTrue(divided.outlets.length <= 9);
                    int waiting = 0, size = 0;
                    for (int i = 0; i < actual.length; i++) {
                        boolean reached = state.active(i) && actual[i] < Float.POSITIVE_INFINITY;
                        assertEquals(reached, divided.part[i + divided.margin] > 0);
                        if (reached) waiting++;
                        else if (state.active(i)) assertEquals(-1, scratch[i]);
                    }
                    for (int nodes : divided.sizes) size += nodes;
                    assertEquals(waiting, size);
                }
            }
        }
        assertTrue(unreached > 0 && parts > 4, unreached + " unreached, " + parts + " parts");
    }

    /** Dijkstra over single nodes with the highest ground as the length of a way. */
    private static float[] levels(ErosionState state, boolean terminals) {
        var lattice = state.lattice;
        float[] level = new float[lattice.size];
        var heap = new NodeHeap(16);
        for (int i = 0; i < level.length; i++) {
            level[i] = state.active(i) ? Float.POSITIVE_INFINITY : Float.NaN;
            if (state.active(i) || terminals && state.terminal(i) == Round6Contracts.Terminal.NONE) continue;
            for (int k = 0; k < 8; k++) {
                int x = i % lattice.width + Lattice.DX[k], z = i / lattice.width + Lattice.DZ[k];
                if (x < 0 || z < 0 || x >= lattice.width || z >= lattice.height || !state.active(i + lattice.offset[k])) continue;
                level[i] = state.z[i];
                heap.push(level[i], i);
                break;
            }
        }
        while (!heap.isEmpty()) {
            float at = heap.firstKey();
            int i = heap.pop();
            if (at > level[i]) continue;
            for (int k = 0; k < 8; k++) {
                int x = i % lattice.width + Lattice.DX[k], z = i / lattice.width + Lattice.DZ[k];
                if (x < 0 || z < 0 || x >= lattice.width || z >= lattice.height) continue;
                int j = i + lattice.offset[k];
                float next = Math.max(at, state.z0[j]);
                if (!state.active(j) || next >= level[j]) continue;
                level[j] = next;
                heap.push(next, j);
            }
        }
        return level;
    }

    @Test void slopesAndFloorsDoNotDependOnWorkers() {
        int floors = 0;
        for (int seed = 0; seed < 30; seed++) {
            var parameters = ErosionParameters.builder().set("lakeMinArea", "900").set("lakeMinDepth", "3").set("breachMaxDepth", "3").build();
            var expected = terrain(seed);
            HydrologicalConditioner.condition(expected, parameters);
            var alone = terrain(seed);
            HydrologicalConditioner.condition(alone, parameters);
            float[] critical = slopes(expected, parameters);
            floors(expected, parameters);
            alone.initSlopeLimits(parameters);
            LakeEvolution.initFloors(alone, parameters);
            same(expected, critical, alone, "seed " + seed);
            for (int workers : new int[] {1, 16}) {
                var shared = terrain(seed);
                try (var rows = new RowParallel(workers, null, SolveControl.NONE)) {
                    HydrologicalConditioner.condition(shared, parameters, SolveControl.NONE, rows);
                    shared.initSlopeLimits(parameters, rows);
                    LakeEvolution.initFloors(shared, parameters, rows);
                }
                same(expected, critical, shared, "seed " + seed + ", workers " + workers);
            }
            if (expected.minElevation != null) floors++;
        }
        assertTrue(floors > 5, floors + " with floors");
    }

    private static void same(ErosionState expected, float[] critical, ErosionState actual, String at) {
        assertArrayEquals(bits(expected.baseSlope), bits(actual.baseSlope), at);
        for (int i = 0; i < critical.length; i++) assertEquals(critical[i], actual.criticalSlopeAt(i), at);
        assertEquals(expected.minElevation == null, actual.minElevation == null, at);
        if (expected.minElevation != null) assertArrayEquals(bits(SparseColumns.plain(expected.minElevation)), bits(SparseColumns.plain(actual.minElevation)), at);
    }

    /** The plain loop over a copy of the base heights. Returns the critical slopes, zero outside active land. */
    private static float[] slopes(ErosionState st, ErosionParameters p) {
        float[] base = new float[st.lattice.size], critical = new float[base.length];
        for (int i = 0; i < base.length; i++) base[i] = st.active(i) ? st.z0[i] : st.z[i];
        for (int i = 0; i < base.length; i++) {
            if (!st.active(i)) continue;
            double best = 0.0;
            for (int k = 0; k < 8; k++) best = Math.max(best, (base[i] - base[i + st.lattice.offset[k]]) * st.lattice.inverseDistance[k]);
            st.baseSlope[i] = (float) best;
            critical[i] = (float) p.criticalSlopeFor(st.kRock[i]);
        }
        return critical;
    }

    /** The plain loop over all nodes. */
    private static void floors(ErosionState st, ErosionParameters p) {
        if (st.lakeCount == 0) return;
        float[] floors = new float[st.lattice.size];
        java.util.Arrays.fill(floors, Float.NEGATIVE_INFINITY);
        for (int i = 0; i < floors.length; i++) {
            if (st.lakeId.get(i) < 0) continue;
            float floor = (float) (st.lakeLevel[st.lakeId.get(i)] - p.lakeDrainMax);
            floors[i] = Math.max(floors[i], floor);
            for (int offset : st.lattice.offset) {
                int j = i + offset;
                if (st.active(j) && st.lakeId.get(j) != st.lakeId.get(i)) floors[j] = Math.max(floors[j], floor);
            }
        }
        st.minElevation = SparseColumns.of(Float.NEGATIVE_INFINITY, floors);
    }

    private static void same(ErosionState expected, HydrologicalConditioner.Report a, ErosionState actual, HydrologicalConditioner.Report b,
                             String at) {
        assertArrayEquals(bits(expected.z), bits(actual.z), at);
        assertArrayEquals(expected.flags, actual.flags, at);
        assertArrayEquals(SparseColumns.plain(expected.lakeId), SparseColumns.plain(actual.lakeId), at);
        assertEquals(expected.lakeCount, actual.lakeCount, at);
        assertArrayEquals(bits(expected.lakeLevel), bits(actual.lakeLevel), at);
        assertArrayEquals(expected.lakeOutlet, actual.lakeOutlet, at);
        assertEquals(report(a), report(b), at);
        if (expected.epochWriteMask != null) {
            for (int i = 0; i < expected.z.length; i++) {
                assertEquals(expected.epochWriteMask.containsCommitted(i), actual.epochWriteMask.containsCommitted(i), at);
            }
        }
    }

    private static int[] bits(float[] values) {
        var bits = new int[values.length];
        for (int i = 0; i < bits.length; i++) bits[i] = Float.floatToRawIntBits(values[i]);
        return bits;
    }

    private static String report(HydrologicalConditioner.Report r) {
        return r.depressions + "/" + r.lakes + "/" + r.lakeNodes + "/" + r.filledBasins + "/" + r.filledNodes + "/" + r.maxFillDepth
            + "/" + r.breaches + "/" + r.breachedNodes + "/" + r.reshapedLakes + "/" + r.drainedLakes;
    }

    /** Ridged noise with terraces, an inner sea, walls and a fixed outlet. Widths cross the word size of the open bitmap. */
    private static ErosionState terrain(int seed) {
        var random = new Random(seed);
        int width = 61 + seed % 9, height = 40 + seed % 13;
        var lattice = new Lattice(width, height, 12);
        var height0 = new float[lattice.size];
        var land = new byte[lattice.size];
        var rain = new float[lattice.size];
        var bumps = new double[24][4];
        for (var bump : bumps) {
            bump[0] = random.nextDouble() * width;
            bump[1] = random.nextDouble() * height;
            bump[2] = 2 + random.nextDouble() * 9;
            bump[3] = (random.nextDouble() - 0.55) * 60;
        }
        boolean terraced = seed % 3 == 1;
        for (int i = 0; i < lattice.size; i++) {
            int x = i % width, z = i / width;
            double sum = 18;
            for (var bump : bumps) sum += bump[3] * Math.exp(-(sq(x - bump[0]) + sq(z - bump[1])) / sq(bump[2]));
            sum += random.nextDouble() * (seed % 4);
            height0[i] = terraced ? 4f * Math.round(sum / 4) : (float) sum;
            if (height0[i] == 0f && random.nextBoolean()) height0[i] = -0.0f;
            boolean edge = Math.min(Math.min(x, z), Math.min(width - 1 - x, height - 1 - z)) < 2 + random.nextInt(2);
            land[i] = (byte) (edge || seed % 6 == 0 && sq(x - 30) + sq(z - 20) < 20 ? 0 : 1);
            rain[i] = 1f;
        }
        var state = new ErosionState(lattice, height0, land, rain, rain, 0);
        for (int k = 0; k < seed % 5; k++) state.makeWall(width * (5 + 3 * k) + 9 + k);
        if (seed % 2 == 1) state.makeFixedOutlet(width * 12 + 25, 7.5f);
        if (seed % 4 < 2) state.epochWriteMask = new EpochWriteMask(lattice.size);
        return state;
    }

    private static double sq(double v) { return v * v; }
}
