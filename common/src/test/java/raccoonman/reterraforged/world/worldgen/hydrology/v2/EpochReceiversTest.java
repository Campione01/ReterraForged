package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.SplittableRandom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;

import static org.junit.jupiter.api.Assertions.*;

/** The rule that keeps rivers off the eight directions, in the epochs and in FAST. */
class EpochReceiversTest {
    private static final int WIDTH = 11;
    /** Eighths of a block. Only the west side is an outlet that lies below the land. */
    private static final int[] GROUND = {
        0, 800, 800, 800, 800, 800, 800, 800, 800, 800, 800,
        0,  63,  85, 107, 136, 158, 176, 198, 227, 249, 800,
        0,  65,  92, 112, 139, 159, 174, 194, 221, 248, 800,
        0,  66,  91, 116, 141, 166, 173, 191, 216, 241, 800,
        0,  71,  94, 117, 140, 163, 168, 191, 221, 244, 800,
        0,  66,  87, 115, 136, 164, 173, 194, 222, 243, 800,
        0,  60,  86, 112, 131, 157, 179, 198, 224, 250, 800,
        0, 800, 800, 800, 800, 800, 800, 800, 800, 800, 800
    };
    /** Directions of the 9 x 6 land nodes, calculated apart from this code: 3 is south-west, 4 west, 5 north-west. */
    private static final String[] STEEPEST = {"444444444", "444444444", "444445444", "444444444", "444443444", "444444444"};
    private static final String[] EPOCHS = {"444444443", "455544444", "444555444", "443344444", "443444445", "444444554"};
    private static final String[] FAST = {"444343334", "355544333", "345554343", "334433454", "334334445", "454444554"};

    static ErosionParameters natural(int seed) {
        return ErosionParameters.builder().set("epochFlow", "true").set("naturalReceivers", "true").set("seed", Integer.toString(seed)).build();
    }

    @Test
    void literalReceiversOfEpochsAndFast() {
        var state = slope();
        assertArrayEquals(STEEPEST, directions(rebuilt(state, ErosionParameters.builder().set("epochFlow", "true").build(), 1)));
        assertArrayEquals(EPOCHS, directions(rebuilt(state, natural(14), 1)));
        assertArrayEquals(EPOCHS, directions(rebuilt(state, natural(14), 16)));
        var fast = ErosionParameters.builder().set("seed", "14").build();
        var flow = new FlowRouting(state.lattice);
        flow.computeReceivers(state, fast, null, 0, state.lattice.height);
        assertArrayEquals(FAST, directions(flow));
        int[] captured = new int[state.lattice.size];
        Arrays.setAll(captured, i -> state.active(i) ? RiverCapture.receiverOf(state.lattice, fast, state.z, null, i) : -1);
        assertArrayEquals(flow.receiver, captured);
    }

    @Test
    void noTwoFallingLinksCrossInACellOfTheLattice() {
        for (int seed = 0; seed < 24; seed++) {
            var state = hills(seed);
            // Rough ground, on every other island in whole blocks, so that many corners of a cell are equal.
            var random = new SplittableRandom(~seed);
            for (int i = 0; i < state.lattice.size; i++) {
                if (state.active(i)) state.z[i] = seed % 2 == 0 ? state.z[i] + 9 * (float) random.nextDouble() : 1 + random.nextInt(30);
            }
            var topology = topology(state, natural(seed), new FlowRouting(state.lattice));
            rebuild(topology, 1, 16);
            int aside = 0, checked = 0;
            for (int i = 0; i < state.lattice.size; i++) {
                if (!onItsGround(topology, state, i)) continue;
                assertTrue(state.z[topology.receiver(i)] < state.z[i]);
                checked++;
                if (topology.receiver(i) != steepest(state, i)) aside++;
            }
            assertTrue(checked > 200 && aside > checked / 20, aside + " of " + checked + " beside the steepest link");
            assertEquals(0, crossings(receivers(topology), topology, state), "seed " + seed);
        }
    }

    @Test
    void noFallingLinkCrossesALakeOrItsOutletWhereAnotherNeighbourIsLower() {
        int tempted = 0;
        for (int seed = 0; seed < 24; seed++) {
            var state = hills(seed);
            stairLakes(state, seed);
            var topology = topology(state, natural(seed), new FlowRouting(state.lattice));
            rebuild(topology, 1, 16);
            int[] receiver = receivers(topology);
            for (int i = 0; i < state.lattice.size; i++) {
                if (!state.active(i) || state.lakeId.get(i) >= 0 || topology.flatRank(i) != 0) continue;
                boolean free = false, over = false;
                for (int k = 0; k < 8; k++) {
                    int j = i + state.lattice.offset[k];
                    if (!(topology.spill(j) < topology.spill(i))) continue;
                    if (overLake(state, i, k)) over = true;
                    else free = true;
                }
                if (free) for (int k = 0; k < 8; k++) {
                    assertFalse(receiver[i] == i + state.lattice.offset[k] && overLake(state, i, k), "seed " + seed + " node " + i);
                }
                if (free && over) tempted++;
            }
            assertEquals(0, crossings(receiver, topology, state), "seed " + seed);
        }
        assertTrue(tempted > 500, "only " + tempted + " nodes beside a lake that is higher than its shore");
    }

    /** Lakes of four nodes that touch at their corners only, and leave by a corner too. Many are higher than the ground beside them. */
    static void stairLakes(ErosionState state, int seed) {
        var random = new SplittableRandom(seed);
        int width = state.lattice.width;
        for (int z = 6; z < state.lattice.height - 12; z += 9) for (int x = 6; x < width - 12; x += 9) {
            int step = random.nextBoolean() ? 1 : -1, first = z * width + x + (step < 0 ? 5 : 0), next = width + step, outlet = first + 4 * next;
            if (!state.active(outlet)) continue;
            int lake = state.addLake(state.z[outlet] + (float) random.nextDouble(), outlet);
            state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
            for (int k = 0; k < 4; k++) {
                state.lakeId.set(first + k * next, lake);
                state.flags[first + k * next] |= NodeFlags.LAKE;
            }
        }
    }

    /** Whether both other corners of the cell under this link belong to one lake, the outlet counted in. */
    private static boolean overLake(ErosionState state, int i, int k) {
        if (k % 2 == 0) return false;
        int width = state.lattice.width, x = i + Lattice.DX[k], z = i + Lattice.DZ[k] * width, a = state.lakeId.get(x), b = state.lakeId.get(z);
        return a >= 0 && (a == b || state.lakeOutlet[a] == z) || b >= 0 && state.lakeOutlet[b] == x;
    }

    @Test
    void aLoweredBedKeepsItsRiverAndARestoredOneFindsItsOldWay() {
        var state = hills(9);
        var topology = topology(state, natural(9), new FlowRouting(state.lattice));
        rebuild(topology, 1, 1);
        var key = topology.key();
        var changes = topology.changes();
        int width = state.lattice.width, lowered = 0;
        float[] before = state.z.clone();
        int[] receivers = receivers(topology);
        // Six nodes apart, so that every node sees one lowered bed at most.
        for (int z = 3; z < width - 3; z += 6) for (int x = 3; x < width - 3; x += 6) {
            int i = z * width + x, bed = topology.receiver(i), next = topology.receiver(bed);
            if (!onItsGround(topology, state, i) || !state.active(bed) || !(before[next] < before[bed])) continue;
            state.z[bed] = before[bed] - 0.9f * (before[bed] - before[next]);
            lowered++;
        }
        rebuild(topology, 2, 1);
        for (int i = 0; i < state.lattice.size; i++) {
            if (state.active(i) && state.z[receivers[i]] < before[receivers[i]] && onItsGround(topology, state, i)) {
                int x = i % width, z = i / width;
                if (x % 6 == 3 && z % 6 == 3) assertEquals(receivers[i], topology.receiver(i), "node " + i);
            }
        }
        assertTrue(lowered > 60, "lowered " + lowered);
        System.arraycopy(before, 0, state.z, 0, before.length);
        topology.restore(key, changes);
        assertArrayEquals(receivers, receivers(topology));
        assertEquals(changes, topology.changes());
    }

    @Test
    void aLakeLeavesByItsOutletWhateverTheHashSays() {
        var lattice = new Lattice(7, 7, 1);
        int center = 3 * 7 + 3, outlet = center + 1, aside = 0;
        for (int seed = 0; seed < 24; seed++) {
            for (boolean lake : new boolean[] {true, false}) {
                float[] ground = new float[lattice.size], one = new float[lattice.size];
                byte[] land = new byte[lattice.size];
                Arrays.fill(one, 1f);
                for (int i = 0; i < lattice.size; i++) {
                    if (lattice.onBorder(i)) continue;
                    land[i] = 1;
                    ground[i] = 9;
                }
                ground[center] = 5;
                // Both neighbours of the outlet lie lower than the water too, and lower than the outlet.
                for (int row = -1; row < 2; row++) ground[outlet + row * 7] = ground[outlet + row * 7 + 1] = row == 0 ? 1 : 0.5f;
                var state = new ErosionState(lattice, ground, land, one, one, 0);
                if (lake) {
                    state.lakeId.set(center, state.addLake(5f, outlet));
                    state.flags[center] |= NodeFlags.LAKE;
                    state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
                }
                int receiver = rebuilt(state, natural(seed), 1).receiver[center];
                if (lake) assertEquals(outlet, receiver, "seed " + seed);
                else if (receiver != outlet) aside++;
            }
        }
        assertTrue(aside > 4, "dry ground takes the side link " + aside + " times");
    }

    @Test
    void aWholeSolveDrainsByTheRuleOnAnyNumberOfWorkers() {
        var parameters = natural(3).toBuilder();
        var first = ErosionSolver.run(hills(3), parameters.set("threads", "1").build(), null);
        var second = ErosionSolver.run(hills(3), parameters.set("threads", "16").build(), null);
        assertArrayEquals(first.state.z, second.state.z);
        assertArrayEquals(first.routing.receiver, second.routing.receiver);
        assertArrayEquals(rebuilt(first.state, natural(3), 1).receiver, first.routing.receiver);
        var plain = ErosionSolver.run(hills(3), parameters.set("naturalReceivers", "false").build(), null);
        assertFalse(Arrays.equals(plain.state.z, first.state.z));
    }

    /** These four islands have such rivers if the last epoch leaves the lakes a little above their rims. */
    @Test
    void noRiverRunsAlongALakeBelowItsWater() {
        var parameters = natural(0).toBuilder().set("areaChannel", "6000").set("breachMaxDepth", "12").set("lakeMinDepth", "4")
            .set("lakeMinArea", "1000").set("tarnMinDepth", "4").set("shallowLakeAreaFactor", "1");
        int entering = 0;
        for (int seed : new int[] {0, 6, 14, 22}) {
            var solved = ErosionSolver.run(basins(seed), parameters.set("seed", Integer.toString(seed)).build(), null);
            var state = solved.state;
            int[] receiver = solved.routing.receiver;
            var outflow = new java.util.HashSet<Long>();
            for (int lake = 0; lake < state.lakeCount; lake++) {
                for (int i = state.lakeOutlet[lake]; i >= 0 && beside(state, i, lake); i = receiver[i]) outflow.add(link(lake, i));
            }
            for (int i = 0; i < state.lattice.size; i++) {
                if (!state.active(i) || state.lakeId.get(i) >= 0 || solved.routing.area[i] < 6000) continue;
                if (state.lakeId.get(receiver[i]) >= 0) entering++;
                for (int offset : state.lattice.offset) {
                    int lake = state.lakeId.get(i + offset);
                    if (lake < 0 || outflow.contains(link(lake, i))) continue;
                    assertTrue(state.z[i] >= state.lakeLevel[lake], "seed " + seed + " node " + i);
                }
            }
        }
        assertTrue(entering > 20, entering + " rivers end in a lake");
    }

    private static boolean beside(ErosionState state, int node, int lake) {
        return state.active(node) && Arrays.stream(state.lattice.offset).anyMatch(offset -> state.lakeId.get(node + offset) == lake);
    }

    private static long link(int lake, int node) { return (long) lake << 32 | node; }

    /** Round basins and hills on ground that rises gently to the east. */
    static ErosionState basins(int seed) {
        var random = new SplittableRandom(seed);
        double phaseZ = random.nextDouble() * 6, phaseX = random.nextDouble() * 6;
        double lengthX = 2 + random.nextDouble() * 3, lengthZ = 2 + random.nextDouble() * 3;
        return square((x, z) -> 30 + 0.2 * x + 20 * Math.sin(z / lengthZ + phaseZ) * Math.sin(x / lengthX + phaseX) + random.nextDouble());
    }

    private static ErosionState square(java.util.function.DoubleBinaryOperator height) {
        var lattice = new Lattice(72, 72, 8);
        float[] ground = new float[lattice.size], one = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(one, 1f);
        for (int i = 0; i < lattice.size; i++) {
            if (lattice.onBorder(i)) continue;
            land[i] = 1;
            ground[i] = (float) height.applyAsDouble(i % 72, i / 72);
        }
        return new ErosionState(lattice, ground, land, one, one, 0);
    }

    @Test
    @ResourceLock(value = Resources.SYSTEM_PROPERTIES, mode = ResourceAccessMode.READ)
    void aWholeSolveWithTheSecondFlowDrainsByTheRuleToo() {
        var parameters = natural(7).toBuilder().set("sediment", "true");
        var first = solveWithBothFlows(hills(7), parameters.set("threads", "1").build());
        var second = solveWithBothFlows(hills(7), parameters.set("threads", "16").build());
        assertArrayEquals(first.state.z, second.state.z);
        assertArrayEquals(first.routing.receiver, second.routing.receiver);
        assertTrue(first.adaptiveFlow instanceof RegularFlow regular && regular.portCount > 100);
        var ranks = topology(first.state, natural(7), new FlowRouting(first.state.lattice));
        rebuild(ranks, 1, 1);
        assertArrayEquals(receivers(ranks), first.routing.receiver);
        assertEquals(0, crossings(first.routing.receiver, ranks, first.state));
    }

    @Test
    void theRouteAfterThePlanedBeltDrainsByTheRule() {
        var rule = natural(3);
        var solved = ErosionSolver.run(hills(3), rule, null);
        var state = solved.state;
        int lowered = 0;
        for (int at = 0; at < solved.routing.stackSize; at++) {
            int node = solved.routing.stack[at], to = solved.routing.receiver[node];
            if (node % 3 != 0 || to < 0 || !BeltPlaning.movable(state, node)) continue;
            float height = Math.max(Math.nextUp(state.z[to]), state.z[node] - 4);
            if (height < state.z[node]) lowered++;
            state.z[node] = Math.min(state.z[node], height);
        }
        assertTrue(lowered > 50, "lowered " + lowered);
        int side = state.lattice.width, nodes = state.lattice.size;
        float[] one = new float[nodes];
        Arrays.fill(one, 1f);
        var in = new HydrologyInput(0, 0, state.lattice.spacing, side, side, 0, state.z.clone(), new byte[nodes], new byte[nodes],
            one, one, rule, null, null, SolveControl.NONE);
        ErosionSolver.routeAfterBelt(solved, rule, in, false);
        assertArrayEquals(rebuilt(state, rule, 1).receiver, solved.routing.receiver);
        var plain = ErosionParameters.builder().set("epochFlow", "true").build();
        assertFalse(Arrays.equals(rebuilt(state, plain, 1).receiver, solved.routing.receiver));
    }

    @Test
    void naturalReceiversAreASettingOfTheEpochsOnly() {
        assertFalse(ErosionParameters.builder().set("epochFlow", "true").build().asMap().containsKey("naturalReceivers"));
        assertEquals(Boolean.TRUE, natural(1).asMap().get("naturalReceivers"));
        assertTrue(natural(1).toBuilder().build().naturalReceivers);
        assertThrows(IllegalArgumentException.class, () -> ErosionParameters.builder().set("naturalReceivers", "true").build());
        assertThrows(IllegalArgumentException.class, () -> natural(1).toBuilder().set("areaStable", "4e5").build());
        assertThrows(IllegalArgumentException.class, () -> natural(1).toBuilder().set("dither", "0").build());
    }

    private static ErosionState slope() {
        var lattice = new Lattice(WIDTH, GROUND.length / WIDTH, 1);
        float[] ground = new float[lattice.size], one = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(one, 1f);
        for (int i = 0; i < lattice.size; i++) {
            ground[i] = GROUND[i] / 8f;
            land[i] = (byte) (lattice.onBorder(i) ? 0 : 1);
        }
        return new ErosionState(lattice, ground, land, one, one, 0);
    }

    private static ErosionState hills(int seed) {
        var random = new SplittableRandom(seed);
        return square((x, z) -> 8 + 1.4 * Math.min(x, 71 - (int) z / 2) + 12 * Math.sin(z / 9.0) * Math.sin(x / 11.0)
            + random.nextDouble());
    }

    /** The ground of the lattice in columns: owned within the border nodes, closed outside of them. */
    private record Land(int from, int to) implements AdaptiveDrainage.Source {
        private boolean owned(int x, int z) { return x >= from && z >= from && x < to && z < to; }

        @Override public AdaptiveDrainage.Coverage coverage(AdaptiveDrainage.Bounds box) {
            long width = Math.max(0, Math.min(to, box.x1()) - Math.max(from, box.x0()));
            long inside = width * Math.max(0, Math.min(to, box.z1()) - Math.max(from, box.z0()));
            return new AdaptiveDrainage.Coverage(inside, 0, 0, box.area() - inside);
        }

        @Override public AdaptiveDrainage.Site exactSample(int x, int z) {
            var kind = owned(x, z) ? AdaptiveDrainage.Kind.OWNED : AdaptiveDrainage.Kind.GUARD;
            return new AdaptiveDrainage.Site(x, z, new AdaptiveDrainage.Sample(1, 1), kind, Round6Contracts.Terminal.NONE, -1);
        }

        @Override public AdaptiveDrainage.Crossing crossing(AdaptiveDrainage.Leaf from, AdaptiveDrainage.Leaf to) { throw new AssertionError(); }
    }

    private static ErosionSolver.Result solveWithBothFlows(ErosionState state, ErosionParameters parameters) {
        int side = state.lattice.width, node = (int) state.lattice.spacing;
        var domain = new AdaptiveDrainage.Domain(new AdaptiveDrainage.Bounds(0, 0, side * node, side * node),
            new AdaptiveDrainage.Profile(32 * node, 8 * node, node), new Land(node, (side - 1) * node), 4 * state.lattice.size);
        var both = new AdaptiveEpochInput("receivers", domain, (st, topology) -> leaf -> leaf.site().base(), null, 30_000);
        return ErosionSolver.run(state, parameters, null, SolveControl.NONE, null, false, 0, both, null, false, 0);
    }

    /** Cells of the lattice in which two links of dry nodes cross that are not on a flat. */
    private static int crossings(int[] receiver, EpochDrainage ranks, ErosionState state) {
        int width = state.lattice.width, count = 0;
        for (int i = 0; i < state.lattice.size - width; i++) {
            if (i % width == width - 1) continue;
            int east = i + 1, south = i + width, across = south + 1;
            if ((falls(receiver, ranks, state, i, across) || falls(receiver, ranks, state, across, i))
                && (falls(receiver, ranks, state, east, south) || falls(receiver, ranks, state, south, east))) count++;
        }
        return count;
    }

    private static boolean falls(int[] receiver, EpochDrainage ranks, ErosionState state, int from, int to) {
        return state.active(from) && receiver[from] == to && ranks.flatRank(from) == 0 && state.lakeId.get(from) < 0;
    }

    private static EpochDrainage topology(ErosionState state, ErosionParameters rule, FlowRouting flow) {
        return new EpochDrainage(state, flow, EpochDrainage.SaddleLease.NONE, rule);
    }

    private static FlowRouting rebuilt(ErosionState state, ErosionParameters rule, int threads) {
        var flow = new FlowRouting(state.lattice);
        rebuild(topology(state, rule, flow), 1, threads);
        return flow;
    }

    private static void rebuild(EpochDrainage topology, int epoch, int threads) {
        try (var workers = new RowParallel(threads)) {
            topology.rebuild(new EpochKey("receivers", 30, epoch), workers, SolveControl.NONE, new StageTimer(), 1);
        }
    }

    private static int[] receivers(EpochDrainage topology) {
        int[] all = new int[topology.nodeCount()];
        Arrays.setAll(all, topology::receiver);
        return all;
    }

    /** An active node whose water, like that of its neighbours, stands no higher than the ground. */
    private static boolean onItsGround(EpochDrainage topology, ErosionState state, int i) {
        if (!state.active(i) || topology.flatRank(i) != 0 || topology.spill(i) != state.z[i]) return false;
        for (int offset : state.lattice.offset) if (topology.spill(i + offset) != state.z[i + offset]) return false;
        return true;
    }

    private static int steepest(ErosionState state, int i) {
        int best = -1;
        double most = 0;
        for (int k = 0; k < 8; k++) {
            double fall = ((double) state.z[i] - state.z[i + state.lattice.offset[k]]) * state.lattice.inverseDistance[k];
            if (fall > most) {
                most = fall;
                best = i + state.lattice.offset[k];
            }
        }
        return best;
    }

    private static String[] directions(FlowRouting flow) {
        var rows = new String[GROUND.length / WIDTH - 2];
        for (int z = 0; z < rows.length; z++) {
            var row = new StringBuilder();
            for (int x = 1; x < WIDTH - 1; x++) row.append(flow.direction[(z + 1) * WIDTH + x]);
            rows[z] = row.toString();
        }
        return rows;
    }
}
