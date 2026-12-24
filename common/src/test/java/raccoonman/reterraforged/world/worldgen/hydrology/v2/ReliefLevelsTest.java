package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

class ReliefLevelsTest {
    @Test void stripsGiveTheLevelsOfAFullFlood() {
        var random = new Random(240);
        int crossed = 0;
        for (int workers : new int[]{1, 6}) {
            var stats = new ValleyGradeProjection.Counts();
            try (var pool = workers == 1 ? null : new RowParallel(workers, null, SolveControl.NONE)) {
                stats.pool = pool;
                var crew = new ReliefCrew(new Flat(), SolveControl.NONE, stats);
                assertEquals(workers, crew.lanes);
                for (int round = 0; round < 400; round++) {
                    int edge = 3 + random.nextInt(round % 50 == 0 ? 300 : 60);
                    int parts = 1 + random.nextInt(Math.min(edge, 9));
                    var ground = new float[1 + random.nextInt(3)][];
                    var level = new float[ground.length][edge * edge];
                    var strips = new LevelRaster[ground.length * parts];
                    for (int layer = 0; layer < ground.length; layer++) {
                        ground[layer] = random.nextInt(3) == 0 ? maze(random, edge) : plain(random, edge);
                        int[] link = new int[edge * edge];
                        for (int part = 0; part < parts; part++) {
                            strips[layer * parts + part] = new LevelRaster(edge, edge * part / parts,
                                edge * (part + 1) / parts, ground[layer], level[layer], link, SolveControl.NONE);
                        }
                    }
                    // Alone they miss every way out that leaves their rows.
                    for (var strip : strips) strip.run();
                    var flood = new ValleyFlood(edge);
                    for (int layer = 0; layer < ground.length; layer++) {
                        flood.compute(ground[layer]);
                        for (int k = 0; k < edge * edge; k++) if (level[layer][k] != flood.level[k]) crossed++;
                    }
                    ReliefLevels.settle(strips, parts, crew);
                    for (int layer = 0; layer < ground.length; layer++) {
                        flood.compute(ground[layer]);
                        assertArrayEquals(flood.level, level[layer],
                            "workers " + workers + " round " + round + " edge " + edge + " parts " + parts);
                    }
                }
            } finally {
                stats.workspace.close();
            }
        }
        assertTrue(crossed > 50000, crossed + " cells drain through another strip");
    }

    // Whole numbers give plateaus and ties.
    private static float[] plain(Random random, int edge) {
        int heights = 2 + random.nextInt(30), gaps = random.nextInt(3) * random.nextInt(8);
        double wave = 0.05 + random.nextDouble();
        float[] ground = new float[edge * edge];
        for (int k = 0; k < ground.length; k++) {
            double value = random.nextInt(heights) + heights * Math.sin(k % edge * wave) * Math.cos(k / edge * wave);
            ground[k] = random.nextInt(1000) < gaps ? Float.NEGATIVE_INFINITY : Math.round(value);
        }
        return ground;
    }

    // One way out, up and down between walls through all strips.
    private static float[] maze(Random random, int edge) {
        float[] ground = new float[edge * edge];
        int noise = 1 + random.nextInt(9);
        for (int k = 0; k < ground.length; k++) {
            int x = k % edge, z = k / edge;
            boolean wall = z == 0 || z == edge - 1 || x == edge - 1 || x == 0 && z != 1;
            if (x % 3 == 2 && z != (x / 3 % 2 == 0 ? edge - 2 : 1)) wall = true;
            ground[k] = (wall ? 100 : 0) + random.nextInt(noise);
        }
        return ground;
    }

    private static final class Flat implements TerraceDrainage.ParallelHeightSource {
        @Override public float height(int x, int z) { return 0; }
        @Override public TerraceDrainage.HeightSource pointSampler() { return this; }
    }
}
