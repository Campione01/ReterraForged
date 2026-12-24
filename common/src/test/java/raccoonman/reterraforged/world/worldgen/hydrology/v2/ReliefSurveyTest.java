package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class ReliefSurveyTest {
    /**
     * Cut ground in yards with high banks. A yard has inner sills and at most a few wet columns, and some have a gate. A
     * wet column mostly lies between two nodes of a search. The search sees it only when it comes to one of the two
     * before it knows the other, so sites side by side get different answers, and routes of earlier sites count.
     */
    static final class Slope implements TerraceDrainage.ParallelHeightSource {
        final int h, width = 56, rows = 44;
        final ReadParameters read = new ReadParameters();
        final ValleyGradeProjection.Inputs in;
        private final float[] heights;
        ReliefSurvey last;

        Slope(long seed) {
            var random = new Random(seed);
            h = 4 + 4 * (int) (seed & 3);
            int side = width * h;
            heights = new float[side * rows * h];
            double wide = (0.4 + 0.5 * random.nextDouble()) / h, deep = (0.4 + 0.5 * random.nextDouble()) / h, swing = 3 + 5 * random.nextDouble();
            int yard = 15 * h + random.nextInt(6 * h), wet = h * h * (30 + random.nextInt(60));
            for (int p = 0; p < heights.length; p++) {
                int x = p % side, z = p / side, across = x + z / 3 + yard, along = z - x / 3 + 3 * yard;
                double value = 160 + swing * Math.sin(x * wide) * Math.sin(z * deep) + random.nextInt(4) * 0.5;
                boolean gate = (across / yard + 5 * (along / yard)) % 4 == 0 && (across + along) % yard < h;
                if (Math.min(across % yard, along % yard) < 2 && !gate) value += 20;
                heights[p] = random.nextInt(wet) == 0 ? Float.NaN : (float) value;
            }
            var grid = new Lattice(width, rows, h);
            float[] raw = new float[grid.size], dz = new float[grid.size];
            byte[] flags = new byte[grid.size], extra = new byte[grid.size];
            Arrays.fill(raw, 160);
            Arrays.fill(dz, -5);
            Arrays.fill(flags, (byte) (StoredForm.OWNED | StoredForm.WALL));
            Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
            var state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
            var mask = state.epochWriteMask = new EpochWriteMask(grid.size);
            mask.begin(grid.size);
            mask.land().set(0, grid.size);
            mask.commit();
            mask.finish(new int[grid.size]);
            var flow = new FlowRouting(grid);
            for (int i = 0; i < grid.size; i++) {
                flow.receiver[i] = grid.onBorder(i) || random.nextInt(9) == 0 ? -1 : i + grid.offset[random.nextInt(8)];
            }
            in = new ValleyGradeProjection.Inputs(state, flow, dz, state.z.clone(), flags, extra, SolveControl.NONE, new BitSet());
        }

        @Override public float height(int x, int z) { return heights[z * width * h + x]; }
        @Override public TerraceDrainage.HeightSource pointSampler() { return this::height; }

        BitSet sites() {
            var sites = new BitSet();
            for (int i = 0; i < in.dz().length; i++) if (ValleyGradeProjection.dryBasis(in, i)) sites.set(i);
            return sites;
        }

        BitSet survey(int lanes, int sites, int heights, int ahead) {
            var candidates = new BitSet();
            var stats = new ValleyGradeProjection.Counts();
            try (var pool = new RowParallel(lanes, null, SolveControl.NONE)) {
                stats.pool = pool;
                var crew = new ReliefCrew(this, SolveControl.NONE, stats);
                var section = new ValleySection(in.state(), 0, 0, in.dz(), in.floor(), in.flags(), in.extra(), read, 0);
                var survey = new ReliefSurvey(crew, section, in, stats.workspace, candidates, sites, heights, ahead);
                sites().stream().forEach(survey::add);
                survey.finish();
                assertEquals(stats.workspace.used(), survey.borrowed());
                last = survey;
            }
            return candidates;
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {4, 6, 9, 11})
    void searchesAheadChangeNoCandidate(long seed) {
        var slope = new Slope(seed);
        var expected = new LegacyRelief(slope.in, slope.read, slope, 0, 0, new ValleyGradeProjection.Counts()).survey();
        assertTrue(expected.cardinality() > 100, "candidates " + expected.cardinality());
        assertEquals(expected, slope.survey(16, 8192, 1 << 19, 2048), "as in production");
        assertEquals(expected, slope.survey(6, 100, 3000, 64), "short searches, small parts");
        assertEquals(expected, slope.survey(3, 7, 200, 2048), "hardly any tape");
    }

    @Test void noTwoSitesShareAPlaceOnTheTape() {
        int lanes = 8, size = 3;
        var part = new ReliefSurvey.Part(lanes * 20_000, lanes * 20_000 * size);
        var start = new CyclicBarrier(lanes);
        try (var pool = new RowParallel(lanes)) {
            pool.forTasks(lanes, lane -> {
                float[] heights = new float[size];
                ValleyGroupsTest.meet(start);
                for (int i = lane; i < part.sites.length; i += lanes) {
                    Arrays.fill(heights, i);
                    part.keep(i, heights, size);
                }
            });
        }
        assertEquals(part.tape.length, part.taken.get());
        for (int i = 0; i < part.sites.length; i++) {
            for (int k = 0; k < size; k++) assertEquals(i, part.tape[part.from[i] + k]);
        }
    }

    @Test void theOrderedSearchHardlySamples() {
        var slope = new Slope(4);
        slope.survey(16, 8192, 1 << 19, 2048);
        assertTrue(slope.last.alone() * 5 < slope.last.ahead(), slope.last.cost());
    }
}
