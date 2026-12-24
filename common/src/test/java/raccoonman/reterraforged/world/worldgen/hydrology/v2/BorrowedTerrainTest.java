package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** The epochs read the input terrain in place of their copy of it, with the regular routing of production. */
@ResourceLock(value = Resources.SYSTEM_PROPERTIES, mode = ResourceAccessMode.READ)
class BorrowedTerrainTest {
    private static final int SIDE = 40, SPACING = 8, AGE = 15, RELIEF = 6;
    private static final double SEA = 63.3;

    @Test void everyEpochIsTheOneOfTheCopiedTerrainForAnyWorkerCount() {
        List<String> expected = null;
        for (boolean borrowed : new boolean[] {false, true}) for (int threads : new int[] {1, 16}) {
            var island = new Island();
            var run = new Run(island, borrowed, -1);
            var result = run.solve(threads);
            assertEquals(AGE, result.stepReport.size());
            assertEquals(RELIEF, result.upliftRescales);
            run.states.add(result.stepReport.toString());
            run.states.add(result.adaptiveFlow.fingerprint(SolveControl.NONE));
            run.states.add(result.adaptiveBaseFingerprint);
            if (expected == null) expected = run.states;
            assertEquals(expected, run.states, () -> "borrowed " + borrowed + ", threads " + threads);
            assertArrayEquals(new Island().terrain, island.terrain, "the solve wrote its input");
            if (borrowed) assertSame(island.terrain, run.state.z0);
            assertSeaSupportsAtSeaLevel(island, (RegularFlow) result.adaptiveFlow);
            result.releaseMaterial();
        }
        assertEquals(AGE + 4, expected.size());
    }

    private static void assertSeaSupportsAtSeaLevel(Island island, RegularFlow flow) {
        int above = 0;
        for (int i = 0; i < flow.n; i++) {
            var site = flow.leaf(i).site();
            if (site.terminal() != Terminal.SEA) continue;
            assertEquals((float) SEA, site.base().elevation());
            if (island.terrain[flow.mesh.anchor(i)] > SEA) above++;
        }
        assertTrue(above > 0);
    }

    @Test void aRefusedEpochReturnsToItsEntryWithoutTouchingTheInput() {
        // Epoch 3 moves the relief. Epoch 9 has the full relief and already reads the input as its base level.
        for (int refused : new int[] {3, 9}) {
            String expected = null;
            for (boolean borrowed : new boolean[] {false, true}) {
                var island = new Island();
                var run = new Run(island, borrowed, refused);
                var failure = assertThrows(RuntimeException.class, () -> run.solve(16));
                assertSame(run.refusal, failure.getCause() == null ? failure : failure.getCause());
                assertEquals(run.states.getLast(), run.released);
                if (expected == null) expected = run.released;
                assertEquals(expected, run.released);
                assertArrayEquals(new Island().terrain, island.terrain);
                assertEquals(borrowed && refused > RELIEF, run.state.z0 == island.terrain);
            }
        }
    }

    @Test void anOutletOfAnotherHeightKeepsTheCopy() {
        var island = new Island();
        var state = island.state(false);
        int coast = 0;
        while (state.terminal(coast) != Terminal.SEA) coast++;
        assertNotEquals((float) SEA, island.terrain[coast]);
        assertEquals((float) SEA, state.z[coast]);
        state.makeFixedOutlet(coast, Math.nextUp((float) SEA));
        assertFalse(state.borrowTerrain());
        assertNull(state.borrowedTerrain());
        state.makeFixedOutlet(coast, (float) SEA);
        assertTrue(state.borrowTerrain());
        assertEquals((float) SEA, state.outletDatum(state.z0, coast));
        assertEquals(island.terrain[coast], state.outletDatum(state.z0.clone(), coast));
    }

    static final class Run implements SolveControl, ErosionSolver.MaterialLease {
        final RuntimeException refusal = new IllegalStateException("refuse the routed epoch");
        final List<String> states = new ArrayList<>();
        final Island island;
        final ErosionState state;
        final boolean borrowed;
        final int refused;
        Round6Contracts.Topology flow;
        String released;
        ErosionParameters parameters;
        AdaptiveEpochInput adaptive;

        Run(Island island, boolean borrowed, int refused) {
            this.island = island;
            this.borrowed = borrowed;
            this.refused = refused;
            state = island.state(borrowed);
        }

        ErosionSolver.Result solve(int threads) {
            parameters = ErosionParameters.builder().set("epochFlow", "true").set("steps", Integer.toString(AGE))
                .set("threads", Integer.toString(threads)).set("upliftFactor", "0.4").set("upliftSteps", Integer.toString(RELIEF))
                .set("sediment", "true").set("captureBudget", "0").set("hillslopeRhoMax", "0").build();
            var domain = new AdaptiveDrainage.Domain(new Bounds(0, 0, SIDE * SPACING, SIDE * SPACING),
                new AdaptiveDrainage.Profile(128, 32, SPACING), island, 1 << 16);
            adaptive = new AdaptiveEpochInput("borrowed", domain, (current, topology) -> {
                flow = topology;
                if (topology.key().epoch() == refused) throw refusal;
                return leaf -> leaf.site().base();
            }, null, 16);
            return ErosionSolver.run(state, parameters, null, this, null, false, 0, adaptive, new Planform.Parameters(), false);
        }

        @Override public boolean cancelled() { return false; }

        // After a commit or a rollback, and before a failed solve gives up its material ports.
        @Override public void releaseRollback() { released = FoundationEpochBoundaryTest.identity(state, flow); }

        @Override public void progress(String stage, double fraction) {
            if (!stage.equals("erosion")) return;
            states.add(FoundationEpochBoundaryTest.identity(state, flow));
            int epoch = states.size() - 1;
            // The column of the growing relief lives until the first epoch that starts on the full one.
            assertEquals(borrowed && epoch > RELIEF, state.z0 == island.terrain, () -> "epoch " + epoch);
            assertNull(state.baseSlope, "the first alluvium is laid");
        }
    }

    /** A hilly island with foreign land in one corner. Every second sea node has ground above the sea level. */
    static final class Island implements AdaptiveDrainage.Source {
        final Lattice lattice = new Lattice(SIDE, SIDE, SPACING);
        final float[] terrain = new float[lattice.size], rock = new float[lattice.size], rain = new float[lattice.size];
        final byte[] kinds = new byte[lattice.size];

        Island() {
            var random = new SplittableRandom(20261222);
            for (int i = 0; i < lattice.size; i++) {
                int x = i % SIDE, z = i / SIDE, coast = Math.min(Math.min(x, z), Math.min(SIDE - 1 - x, SIDE - 1 - z));
                boolean sea = coast < 2 + random.nextInt(2);
                kinds[i] = sea ? HydrologyInput.OCEAN : x + z < 14 ? HydrologyInput.FOREIGN_LAND : HydrologyInput.LAND;
                double hill = 40 * Math.sin(x * 0.31) * Math.cos(z * 0.23) + 9 * coast;
                terrain[i] = (float) (sea ? SEA + (i % 2 == 0 ? 11 : -17) : SEA + 6 + Math.abs(hill) + random.nextDouble(8));
                rock[i] = 0.5f + random.nextInt(5) / 4f;
                rain[i] = 0.75f + random.nextInt(3) / 4f;
            }
        }

        ErosionState state(boolean borrowed) {
            var land = new byte[lattice.size];
            for (int i = 0; i < land.length; i++) land[i] = (byte) (kinds[i] == HydrologyInput.LAND ? 1 : 0);
            var state = new ErosionState(lattice, borrowed ? terrain : terrain.clone(), land, rock, rain, SEA);
            state.bandBase = new boolean[lattice.size];
            for (int i = 0; i < kinds.length; i++) {
                if (kinds[i] == HydrologyInput.OCEAN) state.makeFixedOutlet(i, (float) SEA);
                if (kinds[i] == HydrologyInput.FOREIGN_LAND) {
                    state.makeFixedOutlet(i, terrain[i]);
                    state.bandBase[i] = true;
                }
            }
            state.configureEpoch(new HydrologyInput(0, 0, SPACING, SIDE, SIDE, SEA, terrain, kinds, land, rock, rain, null, null, null,
                SolveControl.NONE), kinds);
            state.epochDrivers = new Round6Contracts.DriverFields() {
                @Override public float erodibility(int node) { return rock[node]; }
                @Override public float runoff(int node) { return rain[node]; }
                @Override public float bankResistance(int node) { return 0.5f; }
                @Override public float sedimentSupply(int node) { return 1; }
                @Override public Round6Contracts.ReliefHistory baseLevelHistory() {
                    return new Round6Contracts.ReliefHistory(0.4, RELIEF, false);
                }
                @Override public double upliftRate() { return 0; }
                @Override public double climatePulse() { return 0; }
            };
            if (borrowed) assertTrue(state.borrowTerrain());
            return state;
        }

        @Override public Coverage coverage(Bounds box) {
            long[] counts = new long[3];
            for (int z = box.z0(); z < box.z1(); ) {
                int down = Math.min(box.z1(), (z / SPACING + 1) * SPACING) - z;
                for (int x = box.x0(); x < box.x1(); ) {
                    int across = Math.min(box.x1(), (x / SPACING + 1) * SPACING) - x;
                    counts[switch (kinds[node(x, z)]) {
                        case HydrologyInput.LAND -> 0;
                        case HydrologyInput.OCEAN -> 1;
                        default -> 2;
                    }] += (long) across * down;
                    x += across;
                }
                z += down;
            }
            return new Coverage(counts[0], counts[1], counts[2], 0);
        }

        @Override public Site exactSample(int x, int z) {
            int node = node(x, z);
            return switch (kinds[node]) {
                case HydrologyInput.LAND -> new Site(x, z, new Sample(terrain[node], rain[node]), Kind.OWNED, Terminal.NONE,
                    Round6Contracts.NO_KEY);
                case HydrologyInput.OCEAN -> new Site(x, z, new Sample((float) SEA, 0), Kind.SEA, Terminal.SEA, node);
                default -> new Site(x, z, new Sample(terrain[node], 0), Kind.FOREIGN, Terminal.FOREIGN_FIXED, node);
            };
        }

        @Override public Crossing crossing(Leaf from, Leaf to) { throw new AssertionError("regular routing asked for a native pass"); }

        private static int node(int x, int z) { return z / SPACING * SIDE + x / SPACING; }
    }
}
