package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The final landform facts of a solved island, measured by one worker and by many. */
class ValleyStationsTest {
    private static final SyntheticIsland ISLAND = new SyntheticIsland(7, GateFixtures.SEA, 3072.0, 3072.0, 2700.0);
    private static HydrologySolver.Detailed solved;

    @BeforeAll static void solve() {
        var input = input(16);
        // Many small streams, so that one turn holds stations of several walks.
        input.network.areaChannel = 60_000;
        solved = HydrologySolver.solveDetailed(input, false);
        // Cover in bands, so that the walks do not all find the same kind of valley.
        solved.state.alluvium = new float[input.width * input.height];
        for (int i = 0; i < solved.state.alluvium.length; i++) solved.state.alluvium[i] = i % input.width / 20 % 2 * 2;
        solved.state.epochDrivers = new Round6Contracts.DriverFields() {
            @Override public float erodibility(int node) { return 1; }
            @Override public float runoff(int node) { return 1; }
            @Override public float bankResistance(int node) { return 0.1f * (node % 7); }
            @Override public float sedimentSupply(int node) { return 0; }
            @Override public Round6Contracts.ReliefHistory baseLevelHistory() { return new Round6Contracts.ReliefHistory(1, 0, false); }
            @Override public double upliftRate() { return 0; }
            @Override public double climatePulse() { return 1; }
        };
    }

    private static HydrologyInput input(int workers) { return GateFixtures.input(ISLAND, workers, false, null, null); }

    /** Plain reads belong to the coordinator, every sampler to one thread at a time. */
    private static final class Terrain implements TerraceDrainage.ParallelHeightSource {
        final Thread coordinator = Thread.currentThread();
        final AtomicInteger samplers = new AtomicInteger();
        final int refusedX, refusedZ;

        Terrain(int refusedX, int refusedZ) {
            this.refusedX = refusedX;
            this.refusedZ = refusedZ;
        }

        // Gaps cut some walks, rough ground ends others at their banks.
        private float at(int x, int z) {
            if (x == refusedX && z == refusedZ) throw new IllegalStateException("refused " + x + "," + z);
            if (Math.floorMod(x * 31 + z * 17, 1009) == 0) return Float.NaN;
            return (float) (ISLAND.height(x, z) + 1.5 * Math.sin(x * 0.7) * Math.cos(z * 0.9));
        }

        @Override public float height(int x, int z) {
            assertSame(coordinator, Thread.currentThread());
            return at(x, z);
        }

        @Override public TerraceDrainage.HeightSource pointSampler() {
            samplers.incrementAndGet();
            var busy = new AtomicBoolean();
            return (x, z) -> {
                assertTrue(busy.compareAndSet(false, true), "a sampler was shared");
                try {
                    return at(x, z);
                } finally {
                    busy.set(false);
                }
            };
        }
    }

    private static LandformFacts compile(int workers, TerraceDrainage.HeightSource terrain) {
        return ValleyPointAssembly.compile(input(workers, terrain), solved.state, solved.solve.routing, solved.network,
            solved.result.stored, SolveControl.NONE);
    }

    private static HydrologyInput input(int workers, TerraceDrainage.HeightSource terrain) {
        return input(workers).withBlockBase(new TerraceDrainage.BlockBase(0, 0, terrain));
    }

    @Test void everyWorkerCountMeasuresTheSameValleys() {
        var serial = new Terrain(-1, -1);
        var expected = compile(1, serial);
        assertEquals(0, serial.samplers.get());
        assertTrue(expected.valleys().size() > 100, "only " + expected.valleys().size() + " runs");
        assertTrue(expected.entries().stream().filter(e -> e.kind() == Round6Contracts.Membership.VALLEY).count() > 1000);
        assertTrue(expected.valleys().stream().map(LandformFacts.ValleyRun::kind).distinct().count() > 1);
        var shared = new Terrain(-1, -1);
        var many = compile(16, shared);
        assertEquals(16, shared.samplers.get());
        // A source without samplers of its own stays on the coordinator.
        var plain = compile(16, serial::height);
        // The island fits one normal window. Small ones are filled again and again.
        var small = ValleyPointAssembly.compile(input(16, new Terrain(-1, -1)), solved.state, solved.solve.routing, solved.network,
            solved.result.stored, 64, SolveControl.NONE);
        for (var actual : java.util.List.of(many, plain, small)) {
            assertEquals(expected.valleys(), actual.valleys());
            assertEquals(expected.entries(), actual.entries());
            assertEquals(expected.activePieces(), actual.activePieces());
        }
    }

    @Test void aRefusedColumnEndsTheCompilation() {
        var arcs = new ArrayList<int[]>();
        for (var stream : solved.network.streams) {
            if (stream.x.length > 400) arcs.add(new int[]{(int) Math.round(stream.x[0]), (int) Math.round(stream.z[0])});
        }
        var at = arcs.getLast();
        for (int workers : new int[]{1, 16}) {
            var failure = assertThrows(IllegalStateException.class, () -> compile(workers, new Terrain(at[0], at[1])));
            assertEquals("refused " + at[0] + "," + at[1], failure.getMessage());
        }
    }

    @Test void basinsAreLabelledChunkByChunk() {
        var flow = solved.solve.routing;
        assertTrue(flow.chunkCount > 1);
        var one = RelictTerraceAssembly.basins(solved.state, flow, input(1), SolveControl.NONE);
        var many = RelictTerraceAssembly.basins(solved.state, flow, input(16), SolveControl.NONE);
        assertTrue(java.util.Arrays.stream(one).filter(b -> b >= 0).distinct().count() > 1);
        assertArrayEquals(one, many);
    }
}
