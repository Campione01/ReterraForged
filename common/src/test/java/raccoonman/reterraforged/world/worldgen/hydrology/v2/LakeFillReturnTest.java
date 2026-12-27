package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.SplittableRandom;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;

import static org.junit.jupiter.api.Assertions.*;

/** The shore of a lake follows the ground, not the rows of nodes at which the solve has filled ground up to the water. */
class LakeFillReturnTest {
    private static final float LEVEL = 20f;
    /** Square blocks, one per node of the drawings. */
    private static final double RIVER_AREA = 20;
    private final SedimentTransport.Report report = new SedimentTransport.Report();

    @Test
    void aPlainThatABreachHasPartedFromTheLakeIsLakeAgain() {
        // The breach path b lies between the lake and the plain f. Only n is as high as the water by itself.
        var state = shore(
            "######.######",
            "######o######",
            "#~~~~~~~~~~~#",
            "#~~~~~~~~~~~#",
            "#bbbbbbbbbbb#",
            "#fffffffffff#",
            "#nnfffnnfnnn#",
            "#############");
        assertEquals(26, returned(state));
        assertArrayEquals(new String[] {
            "###### ######",
            "######o######",
            "#~~~~~~~~~~~#",
            "#~~~~~~~~~~~#",
            "#~~~~~~~~~~~#",
            "#~~~~~~~~~~~#",
            "#  ~~~  ~   #",
            "#############"}, water(state));
        int breach = node(state, 5, 4), plain = node(state, 5, 5);
        assertEquals(16f, state.groundAt(breach));
        assertEquals(12f, state.groundAt(plain));
        assertEquals(0, (state.flags[breach] | state.flags[plain]) & (NodeFlags.FILLED | NodeFlags.FLOODPLAIN));
        assertEquals(LEVEL, state.lakeLevel[0]);
        assertDrains(state);
    }

    @Test
    void groundThatStandsAtTheWaterByItselfOrByErosionStaysDry() {
        // n has a natural cover above its rock, e was higher once, s lies less than a stored step below the water, d drains to lower ground.
        var state = shore(
            "######.######",
            "######o######",
            "#~~~~~~~~####",
            "#~~~~~~~~####",
            "#nneeesssdv##",
            "##########v##");
        float[] height = state.z.clone(), cover = state.alluvium.clone();
        byte[] flags = state.flags.clone();
        var before = water(state);
        assertEquals(0, returned(state));
        assertArrayEquals(before, water(state));
        assertArrayEquals(height, state.z);
        assertArrayEquals(cover, state.alluvium);
        assertArrayEquals(flags, state.flags);
        assertEquals(0, report.lakeFill);
    }

    @Test
    void theRiverThatLeavesAGrownLakeDoesNotRunAlongItsShoreAndStaysDryBeyondIt() {
        // The outflow passes the sill o, fill r beside the lake and the ground n. Behind the hill it runs on r again, beside more fill.
        var state = shore(
            "################",
            "#~~~~~~~~~######",
            "#~~~~~~~~~######",
            "#ffnorrrrrn#####",
            "#ff########rrrrv",
            "###########fff##",
            "################");
        assertEquals(9, returned(state));
        assertArrayEquals(new String[] {
            "################",
            "#~~~~~~~~~######",
            "#~~~~~~~~~######",
            "#~~  ~~~~~o#####",
            "#~~########     ",
            "###########   ##",
            "################"}, water(state));
        assertDrains(state);
    }

    @Test
    void aLakeWhoseOutflowBeginsOnFillReachesToTheEndOfIt() {
        // The lake touches its outlet O by a corner only. The river runs on r, then through the natural sill n.
        var state = shore(
            "##############",
            "#~~~~~########",
            "#~~~~~~#######",
            "#######Orrnrrv",
            "##############");
        assertEquals(3, returned(state));
        assertArrayEquals(new String[] {
            "##############",
            "#~~~~~########",
            "#~~~~~~#######",
            "#######~~~o   ",
            "##############"}, water(state));
        assertEquals(LEVEL, state.lakeLevel[0]);
        assertDrains(state);
    }

    @Test
    void theOutletStaysWhereAnotherRiverJoinsTheOutflow() {
        // The valley i enters at the sill o, where the lake leaves. The outflow follows the lake on the ground n. Only the long one is a river.
        for (int length : new int[] {2, 14}) {
            String high = "#".repeat(14 - length), valley = "i".repeat(length);
            var state = shore(
                "###########################",
                "#####fffff#################",
                "##~~~~~~~~#################",
                "##~~~~~~~~#################",
                "vnnnnnnnno" + valley + high + "###",
                "###########################");
            assertEquals(5, returned(state));
            assertEquals(node(state, length == 2 ? 1 : 9, 4), state.lakeOutlet[0]);
            assertDrains(state);
        }
    }

    @Test
    void aRiverIsLeftBetweenTwoLakes() {
        // The upper lake leaves over the fill O and r into the lower one w.
        var state = shore(
            "#################",
            "#~~~~~~##########",
            "#~~~~~~##########",
            "#ffffffOr########",
            "#ffffff##www#####",
            "#########www.....",
            "#################");
        addLake(state, LEVEL - 0.01f, node(state, 12, 5), 9, 4, 11, 5);
        assertEquals(12, returned(state));
        assertEquals(node(state, 7, 3), state.lakeOutlet[0]);
        assertEquals("#~~~~~~o ########", water(state)[3]);
    }

    @Test
    void aLakeKeepsItsOutletWhileASecondLakeOfItsHeightLeavesOverIt() {
        // All ground on the way out is fill. The river of both begins at O, where the first lake leaves.
        var state = shore(
            "##############",
            "#www####~~~~f#",
            "#www####~~~~f#",
            "####rrrO######",
            "########r#####",
            "########r#####",
            "########v#####");
        addLake(state, LEVEL, node(state, 4, 3), 1, 1, 3, 2);
        assertEquals(4, returned(state));
        assertArrayEquals(new int[] {node(state, 7, 3), node(state, 6, 3)}, Arrays.copyOf(state.lakeOutlet, 2));
        assertEquals("####~~oo######", water(state)[3]);
        assertDrains(state);
    }

    @Test
    void anOutletBeforeAnotherLakeStaysBesideItsOwn() {
        // The outflow of the lake runs along the lake w, which stands 0.01 higher and leaves to the north.
        var state = shore(
            "########.######",
            "#ffff###n######",
            "#~~~~##wwww####",
            "#~~~~##wwww####",
            "#~~~~Orrrrrrrrv",
            "###############");
        addLake(state, LEVEL + 0.01f, node(state, 8, 1), 7, 2, 10, 3);
        assertEquals(4, returned(state));
        assertEquals("#~~~~###o######", water(state)[1]);
        assertEquals("#~~~~o         ", water(state)[4]);
        assertDrains(state);
    }

    @Test
    void aShoreThatWouldCutOffGroundIsTakenBack() {
        // No solve makes such a lake: its two parts meet at the outlet only. Grown, it leaves at the end of the ground n, away from one of them.
        var state = shore(
            "##########",
            "#f~~o~~~~#",
            "#~~n######",
            "###n######",
            "###.######");
        int fill = node(state, 1, 1);
        state.deposited.set(fill, 2f);
        report.deposited = 2;
        float[] height = state.z.clone(), cover = state.alluvium.clone();
        byte[] flags = state.flags.clone();
        int[] lakes = SparseColumns.plain(state.lakeId);
        var flow = new FlowRouting(state.lattice);
        var topology = new EpochDrainage(state, flow);
        try (var workers = new RowParallel(4, null, SolveControl.NONE)) {
            rebuild(topology, workers, 1);
            int[] receivers = flow.receiver.clone(), drained = {0};
            assertEquals(0, LakeFillReturn.apply(state, topology, flow, RIVER_AREA, new LakeEvolution(state.lattice), report, () -> {
                drained[0]++;
                rebuild(topology, workers, 2);
            }));
            assertEquals(2, drained[0], "the new shore is refused, the old one drains");
            assertArrayEquals(receivers, flow.receiver);
        }
        assertArrayEquals(height, state.z);
        assertArrayEquals(cover, state.alluvium);
        assertArrayEquals(flags, state.flags);
        assertArrayEquals(lakes, SparseColumns.plain(state.lakeId));
        assertEquals(node(state, 4, 1), state.lakeOutlet[0]);
        assertEquals(2f, state.deposited.get(fill));
        assertEquals(0f, state.lakeBedFill.get(fill));
        assertEquals(2, report.deposited);
        assertEquals(0, report.lakeFill);
    }

    @Test
    void aLakeThatGainsNoBedKeepsItsOutlet() {
        var state = shore(
            "############",
            "#~~~~~~~~###",
            "#~~~~~~~~###",
            "#nnonnnnnnnv",
            "############");
        int outlet = state.lakeOutlet[0];
        assertEquals(0, returned(state));
        assertEquals(outlet, state.lakeOutlet[0]);
    }

    @Test
    void sedimentOnTheFillIsLaidOnTheLakeBedAndNoneIsLost() {
        var state = shore(
            "######.######",
            "######o######",
            "#~~~~~~~~~~~#",
            "#fffffffffff#",
            "#############");
        int thin = node(state, 3, 3), thick = node(state, 5, 3), full = node(state, 8, 3);
        state.deposited.set(thin, 2f);
        state.deposited.set(thick, 6.5f);
        // Here the sediment itself has reached the water.
        state.deposited.set(full, 8f);
        report.released = 40;
        report.deposited = 16.5;
        report.lakeFill = 3;
        assertEquals(10, returned(state));
        assertEquals("#~~~~~~~ ~~~#", water(state)[3]);
        assertEquals(14f, state.groundAt(thin));
        assertEquals(18.5f, state.groundAt(thick));
        assertEquals(12f, state.groundAt(node(state, 4, 3)));
        assertEquals(LEVEL, state.groundAt(full));
        assertEquals(8f, state.deposited.get(full));
        for (int node : new int[] {thin, thick}) {
            assertEquals(0f, state.deposited.get(node));
            assertEquals(0f, state.alluvium[node]);
        }
        assertEquals(8, report.deposited);
        assertEquals(11.5, report.lakeFill);
        assertEquals(40, report.released);
    }

    @Test
    void theGroundBehindTheShoreIsReadAsBefore() {
        // Sediment has raised the bed by 16 blocks, and half a block of fill keeps r and f dry. The change ends on the hill #.
        String[] rows = {
            "###############",
            "#~~~~~~~~~~~~##",
            "#~~~~~~~~~~~~##",
            "#~~~~~~~~~~~~##",
            "#rrrrrrrrffnno.",
            "###############",
            "###############",
            "###############"};
        var before = readSupport(rows, false);
        var after = readSupport(rows, true);
        assertFalse(before.isEmpty());
        assertEquals(before, after);
    }

    /** The dry nodes around the lake over which the reader applies the stored change without a commitment of the solve. */
    private BitSet readSupport(String[] rows, boolean returns) {
        var state = shore(8, rows);
        state.epochWriteMask = new EpochWriteMask(state.lattice.size);
        for (int i = 0; i < state.lattice.size; i++) {
            if (!state.active(i)) continue;
            if (state.lakeId.get(i) >= 0) {
                state.z0[i] = 3f;
                state.lakeBedFill.set(i, 16f);
            } else if (state.z0[i] < LEVEL) {
                state.z0[i] = LEVEL - 0.5f;
            }
            if (state.z[i] <= LEVEL) state.epochWriteMask.admitDrainage(i);
        }
        if (returns) assertEquals(10, returned(state));
        CriticalSlopes.hold(state, 0.3);
        var topology = new EpochDrainage(state, new FlowRouting(state.lattice));
        try (var workers = new RowParallel(1)) {
            rebuild(topology, workers, 3);
            SlopeRetreat.transition(state, topology, new LakeEvolution(state.lattice), workers, SolveControl.NONE);
        }
        var support = new BitSet();
        for (int i = 0; i < state.lattice.size; i++) if (state.epochWriteMask.transition(i)) support.set(i);
        return support;
    }

    @Test
    void aRiverLedIntoItsLakeTakesTheFillBesideItAlong() {
        // The river enters at the east end of the row r, which lies 0.04 below the lake, and has run past it to the west.
        var state = shore(
            "################",
            "##~~~~~~~~~~~###",
            "##~~~~~~~~~~~###",
            "vOrrrrrrrrrrrii#",
            "##ffffffffffff##",
            "################");
        for (int i = 0; i < state.lattice.size; i++) {
            if (state.active(i) && state.lakeId.get(i) < 0 && Math.abs(state.z[i] - LEVEL) < 0.01f) state.z[i] -= 0.04f;
        }
        var parameters = EpochReceiversTest.natural(14).toBuilder().set("areaChannel", "2").set("lakeMinArea", "4")
            .set("lakeMinDepth", "1").set("tarnMinDepth", "1").set("shallowLakeAreaFactor", "1").set("lakeMaxArms", "0").build();
        var flow = new FlowRouting(state.lattice);
        var topology = new EpochDrainage(state, flow, EpochDrainage.SaddleLease.NONE, parameters);
        var lakes = new LakeEvolution(state.lattice);
        int river = node(state, 13, 3);
        try (var workers = new RowParallel(1)) {
            rebuild(topology, workers, 1);
            assertTrue(state.lakeId.get(topology.receiver(river)) < 0);
            Runnable drain = () -> rebuild(topology, workers, 3);
            assertEquals(0, LakeFillReturn.apply(state, topology, flow, parameters.areaChannel, lakes, report, drain), "the row is a rim below the water");
            assertEquals(1, lakes.lowerToRivers(state, parameters, flow, workers));
            rebuild(topology, workers, 2);
            assertTrue(LakeFillReturn.apply(state, topology, flow, parameters.areaChannel, lakes, report, drain) > 20);
        }
        assertEquals(LEVEL - 0.04f, state.lakeLevel[0], 0.001f);
        assertTrue(state.lakeId.get(topology.receiver(river)) >= 0, "the river ends in the lake");
        assertEquals("##~~~~~~~~~~~~##", water(state)[4]);
    }

    /**
     * Whole solves with growing relief. Each of the first six islands had 27 to 109 such nodes when the last lakes were left as they
     * were. On 630 and 1293 an outlet once moved away from its lake. An outflow may touch its lake again only after another river has
     * joined it.
     */
    @Test
    void noSolveLeavesShoreThatOnlyFillKeepsDryOrAnOutflowBesideItsLake() {
        for (boolean natural : new boolean[] {false, true}) {
            int natives = 0;
            for (int seed : new int[] {0, 6, 14, 19, 22, 31, 630, 1293}) {
                var parameters = ErosionParameters.builder().set("epochFlow", "true").set("sediment", "true").set("upliftFactor", "0.85")
                    .set("upliftSteps", "20").set("upliftAdditive", "true").set("seed", Integer.toString(seed)).set("areaChannel", "6000")
                    .set("breachMaxDepth", "12").set("lakeMinDepth", "4").set("lakeMinArea", "1000").set("tarnMinDepth", "4")
                    .set("shallowLakeAreaFactor", "1").set("naturalReceivers", Boolean.toString(natural));
                var solved = ErosionSolver.run(EpochReceiversTest.basins(seed), parameters.set("threads", "1").build(), null);
                var state = solved.state;
                var outflow = new java.util.HashSet<Integer>();
                for (int lake = 0; lake < state.lakeCount; lake++) {
                    int i = state.lakeOutlet[lake];
                    if (i < 0) continue;
                    double lakeArea = 0;
                    for (int offset : state.lattice.offset) {
                        if (state.lakeId.get(i + offset) == lake && solved.routing.receiver[i + offset] == i) lakeArea += solved.routing.area[i + offset];
                    }
                    while (state.lakeId.get(i) < 0 && Math.abs(state.z[i] - state.lakeLevel[lake]) <= 0.02f && outflow.add(i)) {
                        boolean joined = solved.routing.area[i] - lakeArea >= 6000;
                        i = solved.routing.receiver[i];
                        for (int offset : state.lattice.offset) {
                            assertTrue(joined || !state.active(i) || state.lakeId.get(i + offset) != lake, "seed " + seed + ": the outflow of lake " + lake + " touches it again at " + i);
                        }
                    }
                }
                for (int i = 0; i < state.lattice.size; i++) {
                    if (!state.active(i) || outflow.contains(i)) continue;
                    int lake = lakeOfARim(state, i);
                    if (lake < 0 || Math.abs(state.z[i] - state.lakeLevel[lake]) > 0.02f) continue;
                    if (state.bedAt(i) >= state.lakeLevel[lake]) natives++;
                    float ground = state.bedAt(i) + state.deposited.get(i);
                    assertTrue(ground > state.lakeLevel[lake] - 0.0625f, "seed " + seed + " node " + i + " lies at " + ground);
                }
                var again = ErosionSolver.run(EpochReceiversTest.basins(seed), parameters.set("threads", "16").build(), null).state;
                assertArrayEquals(state.finalElevation(), again.finalElevation());
                assertArrayEquals(SparseColumns.plain(state.lakeId), SparseColumns.plain(again.lakeId));
            }
            assertTrue(natives > 20, natives + " rims that erosion has cut down to the water");
        }
    }

    /** The lake of a quick solve has fallen by three blocks since f and r were filled. n has that height by itself. */
    private static ErosionState fallen(String... rows) {
        var state = shore(rows);
        for (int i = 0; i < state.lattice.size; i++) if (state.active(i) && state.lakeId.get(i) < 0 && state.z[i] == LEVEL) state.z[i] += 3f;
        return state;
    }

    @Test
    void aQuickSolveTakesFillDownToTheWaterButNotTheValleyOfARiver() {
        String[] rows = {
            "###############",
            "#~~~~~~~~~~~~~#",
            "#fffffffffffff#",
            "#nnffffffffrrr.",
            "#nnffffffff####",
            "###############"};
        for (boolean river : new boolean[] {false, true}) {
            var state = fallen(rows);
            float[] height = state.z.clone();
            var flow = new FlowRouting(state.lattice);
            for (int x = 11; x <= 13; x++) flow.area[node(state, x, 3)] = (float) (river ? RIVER_AREA : RIVER_AREA - 1);
            var drained = new ArrayList<Integer>();
            int joined = LakeFillReturn.applyQuick(state, flow, RIVER_AREA, new LakeEvolution(state.lattice), drained::add);
            assertEquals(List.of(joined), drained);
            // Without a river only the two nodes beside the lower ground at the east end stay, else also the banks of the river.
            assertArrayEquals(river ? new String[] {
                "###############",
                "#~~~~~~~~~~~~~#",
                "#~~~~~~~~~#####",
                "###~~~~~~~#### ",
                "###~~~~~~~#####",
                "###############"} : new String[] {
                "###############",
                "#~~~~~~~~~~~~~#",
                "#~~~~~~~~~~~~##",
                "###~~~~~~~~~~# ",
                "###~~~~~~~~####",
                "###############"}, water(state));
            assertEquals(LEVEL, state.lakeLevel[0]);
            for (int i = 0; i < state.lattice.size; i++) {
                if (state.lakeId.get(i) < 0) assertEquals(height[i], state.z[i]);
                else assertEquals(LEVEL, state.z[i], 0.001f);
            }
            assertEquals(12f, state.groundAt(node(state, 5, 4)));
            assertEquals(0, LakeFillReturn.applyQuick(state, flow, RIVER_AREA, new LakeEvolution(state.lattice), drained::add), "a second pass finds nothing");
            assertEquals(1, drained.size());
        }
    }

    @Test
    void aQuickShoreThatDoesNotDrainIsTakenBack() {
        var state = fallen(
            "######.######",
            "######o######",
            "#~~~~~~~~~~~#",
            "#fffffffffff#",
            "#############");
        float[] height = state.z.clone(), cover = state.alluvium.clone();
        byte[] flags = state.flags.clone();
        int[] lakes = SparseColumns.plain(state.lakeId);
        var drained = new ArrayList<Integer>();
        // The rule leaves no ground without a way out, so the refusal is made here.
        assertEquals(0, LakeFillReturn.applyQuick(state, new FlowRouting(state.lattice), RIVER_AREA, new LakeEvolution(state.lattice), joined -> {
            drained.add(joined);
            if (joined != 0) throw new EpochDrainage.InvalidDrainage("no way out");
        }));
        assertEquals(List.of(11, 0), drained);
        assertArrayEquals(height, state.z);
        assertArrayEquals(cover, state.alluvium);
        assertArrayEquals(flags, state.flags);
        assertArrayEquals(lakes, SparseColumns.plain(state.lakeId));
    }

    /** Each of these islands had 20 to 52 such nodes when a quick solve left its fill where it was. */
    @Test
    void noQuickSolveLeavesShoreThatOnlyFillKeepsDryExceptBesideARiver() {
        int valleys = 0;
        for (int seed : new int[] {0, 5, 6, 26}) {
            var solved = FastPreparation.solveDetailed(quick(seed, 1));
            assertEquals(solved.result().contentHash, FastPreparation.solve(quick(seed, 16)).contentHash);
            var state = solved.terrain();
            assertTrue(state.lakeCount > 10);
            for (int i = 0; i < state.lattice.size; i++) {
                int lake = state.active(i) ? lakeOfARim(state, i) : -1;
                if (lake < 0) continue;
                float level = state.lakeLevel[lake];
                if (state.z[i] < level - 0.02f || state.bedAt(i) > level - 0.0625f) continue;
                boolean river = riverAbove(solved, i, level);
                for (int offset : state.lattice.offset) river |= riverAbove(solved, i + offset, level);
                assertTrue(river, "seed " + seed + " node " + i + " is dry " + (state.z[i] - level) + " above the lake");
                valleys++;
            }
        }
        assertTrue(valleys > 10, valleys + " banks of rivers above a lake");
    }

    /** The level at its mouth reaches up a short river, but not into the lake that it leaves. */
    @Test
    void aRiverLeavesAQuickLakeAtTheLevelOfTheWater() {
        int leaving = 0;
        for (int seed : new int[] {0, 5, 6, 26}) {
            var solved = FastPreparation.solveDetailed(quick(seed, 1));
            for (var river : solved.network().streams) {
                int lake = solved.network().reaches.get(river.reaches[0]).fromLake;
                if (lake < 0) continue;
                leaving++;
                assertEquals(solved.terrain().lakeLevel[lake], river.water[0], 1e-6, "seed " + seed + " lake " + lake);
                for (int i = 1; i < river.water.length; i++) {
                    assertTrue(river.water[i] <= river.water[i - 1], "seed " + seed + " lake " + lake + " rises at " + i
                        + " from " + river.water[i - 1] + " to " + river.water[i]);
                }
            }
        }
        assertTrue(leaving > 10, leaving + " rivers out of lakes");
    }

    private static boolean riverAbove(FastPreparation.Detailed solved, int node, float level) {
        return solved.terrain().active(node) && solved.routing().area[node] >= 6000 && solved.terrain().z[node] > level + 0.02f;
    }

    private static HydrologyInput quick(int seed, int workers) {
        var ground = EpochReceiversTest.basins(seed);
        var lattice = ground.lattice;
        byte[] kind = new byte[lattice.size], owned = new byte[lattice.size];
        for (int i = 0; i < lattice.size; i++) {
            if (!ground.active(i)) continue;
            kind[i] = HydrologyInput.LAND;
            owned[i] = 1;
        }
        var erosion = ErosionParameters.builder().set("sediment", Boolean.toString(seed % 2 == 0)).set("seed", Integer.toString(seed))
            .set("areaChannel", "6000").set("breachMaxDepth", "12").set("lakeMinDepth", "4").set("lakeMinArea", "1000").set("tarnMinDepth", "4")
            .set("shallowLakeAreaFactor", "1").set("threads", Integer.toString(workers)).build();
        return new HydrologyInput(0, 0, lattice.spacing, lattice.width, lattice.height, 0, ground.z0, kind, owned, ground.kRock, ground.rain,
            erosion, new ChannelNetwork.Parameters().set("areaChannel", "6000"), new ReadParameters(), SolveControl.NONE, null,
            HydrologyInput.BoundaryMode.OWNED_DIVIDE);
    }

    /** The one lake beside a dry node that touches no other lake and no ground below that lake, or -1. */
    private static int lakeOfARim(ErosionState state, int node) {
        if (state.lakeId.get(node) >= 0) return -1;
        int lake = -1;
        float lowest = Float.POSITIVE_INFINITY;
        for (int offset : state.lattice.offset) {
            int other = state.lakeId.get(node + offset);
            if (other < 0) lowest = Math.min(lowest, state.z[node + offset]);
            else if (lake >= 0 && lake != other) return -1;
            else lake = other;
        }
        return lake < 0 || lowest < state.lakeLevel[lake] - 0.02f ? -1 : lake;
    }

    private int returned(ErosionState state) {
        var flow = new FlowRouting(state.lattice);
        var topology = new EpochDrainage(state, flow);
        try (var workers = new RowParallel(1)) {
            rebuild(topology, workers, 1);
            state.lakesChanged = false;
            int[] drained = {0};
            int count = LakeFillReturn.apply(state, topology, flow, RIVER_AREA, new LakeEvolution(state.lattice), report, () -> {
                drained[0]++;
                rebuild(topology, workers, 2);
            });
            assertEquals(count != 0, state.lakesChanged);
            assertEquals(count != 0 ? 1 : 0, drained[0], "the new shore drains at once");
            assertEquals(0, LakeFillReturn.apply(state, topology, flow, RIVER_AREA, new LakeEvolution(state.lattice), report, () -> {}), "a second pass finds nothing");
            return count;
        }
    }

    private static void assertDrains(ErosionState state) {
        var topology = new EpochDrainage(state, new FlowRouting(state.lattice));
        try (var workers = new RowParallel(1)) { rebuild(topology, workers, 1); }
        for (int start = 0; start < state.lattice.size; start++) {
            int hops = 0;
            for (int node = start; state.active(node); node = topology.receiver(node)) {
                assertTrue(++hops <= state.activeCount, "circle from " + start);
                int lake = state.lakeId.get(node);
                if (lake >= 0 && state.lakeId.get(topology.receiver(node)) != lake) assertEquals(state.lakeOutlet[lake], topology.receiver(node));
            }
        }
    }

    private static void rebuild(EpochDrainage topology, RowParallel workers, int epoch) {
        topology.rebuild(new EpochKey("shore", 30, epoch), workers, SolveControl.NONE, new StageTimer(), 1.0);
    }

    /** One more lake, over the nodes from x0, z0 to x1, z1. */
    private static void addLake(ErosionState state, float level, int outlet, int x0, int z0, int x1, int z1) {
        int lake = state.addLake(level, outlet);
        state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        state.z[outlet] = level;
        for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            int i = node(state, x, z);
            state.lakeId.set(i, lake);
            state.flags[i] |= NodeFlags.LAKE;
            state.z[i] = level;
        }
    }

    /** The drawing lies inside of a border of sea. */
    private static int node(ErosionState state, int x, int z) { return (z + 1) * state.lattice.width + x + 1; }

    /** Lake ~, outlets o and O, high ground #, dry land a blank. */
    private static String[] water(ErosionState state) {
        var rows = new String[state.lattice.height - 2];
        for (int z = 0; z < rows.length; z++) {
            var row = new StringBuilder();
            for (int x = 0; x < state.lattice.width - 2; x++) {
                int i = node(state, x, z);
                row.append(state.lakeId.get(i) >= 0 ? '~' : (state.flags[i] & NodeFlags.LAKE_OUTLET) != 0 ? 'o'
                    : state.z[i] > LEVEL + 1 ? '#' : ' ');
            }
            rows[z] = row.toString();
        }
        return rows;
    }

    private static char drawn(String[] rows, Lattice lattice, int node) {
        return rows[node / lattice.width - 1].charAt(node % lattice.width - 1);
    }

    /**
     * A shore as the last epoch may find it, with one lake at {@link #LEVEL}. Heights in blocks:
     * ~ and w bed 15; b and f, r, O fill to the water over 16 and 12; o and n natural ground at the water, with 1 of cover; i river ground
     * just above it; e cut down from 24; s natural ground 0.03 below the water; d fill beside the lower ground v; . ground that falls
     * from the outlet to the sea; # 30.
     */
    private static ErosionState shore(String... rows) { return shore(1, rows); }

    private static ErosionState shore(int spacing, String... rows) {
        var lattice = new Lattice(rows[0].length() + 2, rows.length + 2, spacing);
        float[] ground = new float[lattice.size], one = new float[lattice.size], height = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(one, 1f);
        for (int i = 0; i < lattice.size; i++) {
            if (lattice.onBorder(i)) continue;
            char kind = drawn(rows, lattice, i);
            land[i] = 1;
            height[i] = switch (kind) {
                case '#' -> 30f;
                case '.' -> 10f;
                case 'v' -> 5f;
                case 'i' -> LEVEL + 0.5f;
                default -> LEVEL;
            };
            ground[i] = switch (kind) {
                case '~', 'w' -> 15f;
                case 'b' -> 16f;
                case 'f', 'r', 'O', 'd' -> 12f;
                case 'e' -> 24f;
                case 's' -> LEVEL - 0.03f;
                default -> height[i];
            };
        }
        var state = new ErosionState(lattice, ground, land, one, one, 0);
        state.alluvium = new float[lattice.size];
        state.deposited = new SparseColumn(lattice.size, 0f);
        state.lakeBedFill = new SparseColumn(lattice.size, 0f);
        int lake = state.addLake(LEVEL, -1), along = 0;
        for (int i = 0; i < lattice.size; i++) {
            if (!state.active(i)) continue;
            char kind = drawn(rows, lattice, i);
            state.z[i] = height[i];
            switch (kind) {
                case '~' -> {
                    state.lakeId.set(i, lake);
                    state.flags[i] |= NodeFlags.LAKE;
                }
                case 'o', 'O' -> {
                    state.lakeOutlet[lake] = i;
                    state.flags[i] |= NodeFlags.LAKE_OUTLET;
                }
                case 'b' -> state.flags[i] |= NodeFlags.FILLED | NodeFlags.BREACHED;
                case 'f' -> state.flags[i] |= NodeFlags.FILLED | NodeFlags.FLOODPLAIN;
                default -> { }
            }
            if (kind == 'n' || kind == 'o') state.alluvium[i] = 1f;
            else if (state.z0[i] < height[i]) state.alluvium[i] = height[i] - state.z0[i];
        }
        return state;
    }
}
