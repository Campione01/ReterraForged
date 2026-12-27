package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rebuilds of the epoch drainage that find new receivers only around what the refill has raised. The reference floods the
 * whole surface, ranks all flats and looks at every node.
 */
class EpochDrainageParityTest {
    private static final int SIDE = 240;
    private static final Lattice GRID = new Lattice(SIDE, SIDE, 8);

    private static final class Island {
        final ErosionState state = terrain();
        final FlowRouting flow = new FlowRouting(GRID);
        final ErosionParameters rule;
        final EpochDrainage topology;

        Island(ErosionParameters rule) {
            this.rule = rule;
            topology = new EpochDrainage(state, flow, EpochDrainage.SaddleLease.NONE, rule);
        }

        void rebuild(int epoch, RowParallel rows) {
            topology.rebuild(new EpochKey("parity", 30, epoch), rows, SolveControl.NONE, new StageTimer(), 1);
        }

        /** Gives every node a drop to its receiver, now and then none, so that only the changes of the next epoch leave pits. */
        void drain(int epoch) {
            var random = new SplittableRandom(epoch);
            for (int k = 0; k < flow.stackSize; k++) {
                int i = flow.stack[k], r = flow.receiver[i];
                if (r < 0 || state.z[i] > state.z[r]) continue;
                state.z[i] = random.nextInt(12) == 0 ? state.z[r] : state.z[r] + 0.01f + 0.1f * (float) random.nextDouble();
            }
        }

        void disturb(int epoch) {
            var random = new SplittableRandom(-epoch);
            for (int i = 0; i < GRID.size; i++) {
                int what = random.nextInt(2_000);
                if (!state.active(i)) continue;
                if (what == 0) state.z[i] += 1.5f;
                if (what == 1) state.z[i] -= 0.75f;
            }
        }

        List<Object> found() {
            return List.of(Arrays.toString(Arrays.copyOf(flow.stack, flow.stackSize)), Arrays.toString(flow.receiver),
                Arrays.toString(Arrays.copyOf(flow.chunkStart, flow.chunkCount + 1)), Arrays.toString(flow.area), topology.changes(),
                topology.divideEdges(), topology.flats(),
                IntStream.range(0, GRID.size).mapToLong(topology::basinKey).boxed().toList(),
                IntStream.range(0, GRID.size).mapToObj(topology::geometricArea).toList(),
                IntStream.range(0, topology.saddleCount()).mapToObj(topology::saddle).toList());
        }
    }

    @Test void receiversFoundAgainAreThoseOfAWholeSecondPass() { compareRebuilds(ErosionParameters.builder().build()); }

    @Test void naturalReceiversFoundAgainAreThoseOfAWholeSecondPass() { compareRebuilds(EpochReceiversTest.natural(14)); }

    @Test void theFinalRerouteOverwritesEveryLentRankAndHandsItsColumnBack() {
        var rule = ErosionParameters.builder().build();
        var ordinary = new Island(rule);
        var state = terrain();
        var flow = new FlowRouting(GRID);
        state.packColumns = new PackColumns(GRID.size);
        int[] lookup = state.packColumns.streams();
        Arrays.fill(lookup, Integer.MIN_VALUE);
        String name = "rtf.fluvial.fans";
        String previous = System.setProperty(name, "true");
        EpochDrainage topology;
        try {
            topology = new EpochDrainage(state, flow, EpochDrainage.SaddleLease.NONE, rule);
        } finally {
            if (previous == null) System.clearProperty(name);
            else System.setProperty(name, previous);
        }
        try (var rows = new RowParallel(1)) {
            ordinary.rebuild(0, rows);
            topology.rebuild(new EpochKey("parity", 30, 0), rows, SolveControl.NONE, new StageTimer(), 1);
        }
        assertArrayEquals(ordinary.flow.receiver, flow.receiver);
        assertArrayEquals(ordinary.flow.area, flow.area);
        assertTrue(Arrays.stream(lookup).noneMatch(v -> v == Integer.MIN_VALUE));
        PackColumns.routed(state, topology);
        assertSame(lookup, state.packColumns.streams());
        assertThrows(IllegalStateException.class, () -> topology.geometricArea(0));
    }

    private static void compareRebuilds(ErosionParameters rule) {
        var alone = new Island(rule);
        var shared = new Island(rule);
        int refills = 0, cut = 0;
        try (var one = new RowParallel(1); var many = new RowParallel(16)) {
            for (int epoch = 0; epoch < 6; epoch++) {
                if (epoch > 0) for (var island : List.of(alone, shared)) {
                    island.drain(epoch);
                    island.disturb(epoch);
                }
                alone.rebuild(epoch, one);
                shared.rebuild(epoch, many);
                check(shared, "epoch " + epoch);
                assertEquals(alone.found(), shared.found(), "epoch " + epoch);
                assertTrue(shared.topology.flats() > 0);
                if (epoch > 0 && shared.topology.flooded()) refills++;
                for (int c = 0; c < shared.flow.chunkCount; c++) if (shared.flow.cuts.met(shared.flow.cuts.first(c), c)) cut++;
            }
        }
        assertEquals(5, refills);
        assertTrue(cut >= 5, "chunks in parts " + cut);
    }

    private static void check(Island island, String at) {
        var state = island.state;
        float[] level = flood(state);
        int[] rank = ranks(state, level);
        for (int i = 0; i < GRID.size; i++) {
            if (!state.active(i)) continue;
            assertEquals(level[i], island.topology.spill(i), at + " level of " + i);
            assertEquals(rank[i], island.topology.flatRank(i), at + " rank of " + i);
            int steepest = direction(state, level, rank, i);
            assertEquals(island.rule.naturalReceivers && rank[i] == 0 ? natural(level, i, steepest, island.rule.seed) : steepest,
                island.flow.direction[i], at + " direction of " + i);
        }
    }

    /** The lowest pass from every node to a terminal. */
    private static float[] flood(ErosionState state) {
        float[] level = new float[GRID.size];
        Arrays.fill(level, Float.POSITIVE_INFINITY);
        record Entry(float height, int node) {}
        var open = new PriorityQueue<Entry>((a, b) -> Float.compare(a.height, b.height));
        for (int i = 0; i < GRID.size; i++) {
            if (state.terminal(i) == Round6Contracts.Terminal.NONE) continue;
            level[i] = state.z[i];
            open.add(new Entry(level[i], i));
        }
        while (!open.isEmpty()) {
            var entry = open.poll();
            if (entry.height > level[entry.node]) continue;
            for (int k = 0; k < 8; k++) {
                int x = entry.node % SIDE + Lattice.DX[k], z = entry.node / SIDE + Lattice.DZ[k];
                if (x < 0 || z < 0 || x >= SIDE || z >= SIDE) continue;
                int j = z * SIDE + x;
                if (!state.active(j) || Math.max(entry.height, state.z[j]) >= level[j]) continue;
                level[j] = Math.max(entry.height, state.z[j]);
                open.add(new Entry(level[j], j));
            }
        }
        return level;
    }

    /** Steps over the flat to the first node that can leave it, zero where a neighbour is lower. */
    private static int[] ranks(ErosionState state, float[] level) {
        int[] rank = new int[GRID.size];
        var open = new ArrayDeque<Integer>();
        for (int i = 0; i < GRID.size; i++) {
            if (state.active(i) && level(level, i)) rank[i] = -1;
            else if (state.active(i) || state.terminal(i) != Round6Contracts.Terminal.NONE) open.add(i);
        }
        while (!open.isEmpty()) {
            int i = open.poll();
            for (int k = 0; k < 8; k++) {
                int x = i % SIDE + Lattice.DX[k], z = i / SIDE + Lattice.DZ[k];
                if (x < 0 || z < 0 || x >= SIDE || z >= SIDE || rank[z * SIDE + x] >= 0 || level[z * SIDE + x] != level[i]) continue;
                rank[z * SIDE + x] = rank[i] + 1;
                open.add(z * SIDE + x);
            }
        }
        return rank;
    }

    private static boolean level(float[] height, int i) {
        for (int offset : GRID.offset) if (height[i + offset] < height[i]) return false;
        return true;
    }

    private static int direction(ErosionState state, float[] level, int[] rank, int i) {
        int best = -1;
        for (int k = 0; k < 8; k++) {
            int j = i + GRID.offset[k];
            if (rank[i] == 0 ? !(level[j] < level[i]) : level[j] != level[i] || rank[j] >= rank[i]) continue;
            if (best < 0 || better(state, level, rank, i, k, best)) best = k;
        }
        return best;
    }

    /** The neighbour beside the steepest one with the larger fall, by the share of the fall and the node's number. A diagonal one
     * counts only if it lies lower than a straight steepest one. */
    private static int natural(float[] level, int i, int steepest, int seed) {
        double[] fall = new double[8];
        for (int k = 0; k < 8; k++) fall[k] = ((double) level[i] - level[i + GRID.offset[k]]) * GRID.inverseDistance[k];
        int before = Math.floorMod(steepest - 1, 8), after = Math.floorMod(steepest + 1, 8);
        if (steepest % 2 == 0) for (int side : new int[] {before, after}) {
            if (level[i + GRID.offset[side]] >= level[i + GRID.offset[steepest]]) fall[side] = 0;
        }
        double number = FlowRouting.ditherHash(seed, i);
        if (fall[before] >= fall[after]) {
            if (fall[before] > 0 && 1 - number < 0.9 * (fall[before] / (fall[steepest] + fall[before]))) return before;
        } else if (fall[after] > 0 && number < 0.9 * (fall[after] / (fall[steepest] + fall[after]))) return after;
        return steepest;
    }

    private static boolean better(ErosionState state, float[] level, int[] rank, int i, int k, int best) {
        int j = i + GRID.offset[k], old = i + GRID.offset[best];
        float[] height = rank[i] == 0 ? level : state.z;
        if (rank[i] != 0 && rank[j] != rank[old]) return rank[j] < rank[old];
        double slope = ((double) height[i] - height[j]) * GRID.inverseDistance[k];
        double prior = ((double) height[i] - height[old]) * GRID.inverseDistance[best];
        return slope != prior ? slope > prior : j < old;
    }

    /** A bowl that leaves through one gap and a few small ones, with walls between them. */
    private static ErosionState terrain() {
        byte[] land = new byte[GRID.size];
        float[] height = new float[GRID.size], rain = new float[GRID.size];
        var random = new SplittableRandom(11);
        for (int i = 0; i < GRID.size; i++) {
            int x = i % SIDE, z = i / SIDE;
            rain[i] = (float) (0.5 + random.nextDouble());
            if (GRID.onBorder(i)) continue;
            land[i] = 1;
            double hills = 5 * Math.sin(x / 17.0) * Math.cos(z / 13.0) + 2 * random.nextDouble();
            height[i] = (float) (20 + 0.4 * Math.hypot(x, z - SIDE / 2) + hills);
        }
        var state = new ErosionState(GRID, height, land, rain, rain, 0);
        for (int i = 0; i < GRID.size; i++) {
            boolean gap = i == SIDE / 2 * SIDE || i / SIDE == SIDE - 1 && i % 40 == 9;
            if (GRID.onBorder(i) && !gap) state.makeWall(i);
        }
        return state;
    }
}
