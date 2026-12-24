package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import org.junit.jupiter.api.Test;

class ReliefPatchTest {
    private static final int ALL = 1 << 10;

    // Whole numbers give plateaus and ties, single holes give outlets of their own, and squares reach over the rim.
    @Test void changedSquaresGetTheLevelsOfAFullFlood() {
        var random = new Random(68);
        int rises = 0, falls = 0, undone = 0, kept = 0, severe = 0, full = 0;
        for (int round = 0; round < 400; round++) {
            int radius = 3 + random.nextInt(26), edge = 2 * radius + 1, heights = 2 + random.nextInt(30);
            int gaps = random.nextInt(3) * random.nextInt(8);
            float[] ground = new float[edge * edge], raw = new float[ground.length], natural = new float[ground.length];
            double slope = random.nextInt(3) * random.nextDouble(), wave = 0.05 + random.nextDouble();
            for (int k = 0; k < ground.length; k++) {
                double value = random.nextInt(heights) * (round % 2 == 0 ? 1 : 0.2) + slope * (k % edge)
                    + heights * Math.sin(k % edge * wave) * Math.cos(k / edge * wave);
                ground[k] = random.nextInt(1000) < gaps ? Float.NEGATIVE_INFINITY : Math.round(value);
                raw[k] = ground[k] + random.nextInt(4);
                natural[k] = random.nextInt(4);
            }
            var flood = new ValleyFlood(edge);
            flood.levels(ground);
            float[] level = flood.level.clone();
            for (int k = 0; k < ground.length; k++) {
                if (severe(ground, level, raw, natural, k)) natural[k] = Float.POSITIVE_INFINITY;
            }
            var patch = new ReliefPatch(edge, ALL, SolveControl.NONE);
            var small = new ReliefPatch(edge, 1 + random.nextInt(9), SolveControl.NONE);
            patch.over(ground, level, raw, natural);
            small.over(ground, level, raw, natural);
            boolean fits = true;
            float[] now = ground.clone();
            for (int step = 0; step < 12; step++) {
                int side = 6 + random.nextInt(8), x = random.nextInt(edge) - side / 2, z = random.nextInt(edge) - side / 2;
                int left = Math.max(0, x), right = Math.min(edge, x + side) - 1;
                int top = Math.max(0, z), bottom = Math.min(edge, z + side) - 1;
                int least = random.nextInt(7) - 4, some = 1 + random.nextInt(4);
                float[] square = new float[(right - left + 1) * (bottom - top + 1)];
                for (int j = 0; j < square.length; j++) {
                    int k = (top + j / (right - left + 1)) * edge + left + j % (right - left + 1);
                    if (random.nextInt(some) == 0 && Float.isFinite(now[k])) now[k] += least + random.nextInt(5);
                    square[j] = now[k];
                }
                String label = "round " + round + " step " + step;
                float[] old = flood.level.clone();
                patch.update(left, top, right, bottom, square);
                flood.compute(now);
                int first = -1, deepest = -1;
                for (int k = 0; k < now.length; k++) {
                    assertEquals(now[k], patch.ground(code(k, edge)), label);
                    assertEquals(flood.level[k] - now[k], patch.depth(code(k, edge)), label);
                    if (severe(now, flood.level, raw, natural, k)) {
                        if (first < 0) first = k;
                        if (deepest < 0 || flood.level[k] - now[k] > flood.level[deepest] - now[deepest]) deepest = k;
                    }
                    if (k % edge >= left && k % edge <= right && k / edge >= top && k / edge <= bottom) continue;
                    if (old[k] < flood.level[k]) rises++;
                    if (old[k] > flood.level[k]) falls++;
                }
                if (first >= 0) severe++;
                assertEquals(code(first, edge), patch.first(), label);
                assertEquals(code(deepest, edge), patch.deepest(), label);
                try {
                    if (fits) small.update(left, top, right, bottom, square);
                    if (fits) assertEquals(code(deepest, edge), small.deepest(), label);
                } catch (ReliefPatch.Full tight) {
                    fits = false;
                    full++;
                }
                crests(flood, now, patch, radius, random, label);
                if (random.nextInt(3) == 0) {
                    patch.keep();
                    assertArrayEquals(now, ground, label);
                    assertArrayEquals(flood.level, level, label);
                    for (int k = 0; k < ground.length; k++) {
                        if (natural[k] == Float.POSITIVE_INFINITY) natural[k] = 0;
                        if (severe(ground, level, raw, natural, k)) natural[k] = Float.POSITIVE_INFINITY;
                    }
                    kept++;
                } else if (random.nextBoolean()) {
                    patch.reset();
                    now = ground.clone();
                    flood.levels(now);
                    undone++;
                } else continue;
                // Without room for the last change it has left no trace either.
                small.reset();
                fits = true;
            }
        }
        String seen = rises + " levels rose outside, " + falls + " fell, " + undone + " undone, " + kept + " kept, "
            + severe + " with a severe cell, " + full + " without room";
        assertTrue(rises > 5000 && falls > 5000 && undone > 500 && kept > 500 && severe > 200 && full > 50, seen);
    }

    // Behind a dam in the last columns the lake rises over a slope, where every cell is a plateau of its own, and over
    // a flat floor in the west. In the end all of them are severe.
    @Test void aLakeOnTheWholeWidestPanelFitsItsLists() {
        int edge = 1537, last = edge - 1, middle = edge / 2, parts = 1 << 17;
        assertTrue(ReliefPatch.bytes(edge, parts) < 57L << 20);
        float[] ground = new float[edge * edge], raw = new float[ground.length];
        for (int k = 0; k < ground.length; k++) {
            int x = k % edge, z = k / edge, off = Math.abs(z - middle);
            boolean gap = x == last && off < 9;
            ground[k] = !gap && (x == 0 || x == last || z == 0 || z == last) ? 200
                : x < 700 ? 108.36f : 100 + 0.01f * (last - x) + 0.0001f * off;
            raw[k] = ground[k] + 1;
        }
        var flood = new ValleyFlood(edge);
        flood.levels(ground);
        float[] level = flood.level.clone(), natural = new float[ground.length];
        var patch = new ReliefPatch(edge, parts, SolveControl.NONE);
        patch.over(ground, level, raw, natural);
        int left = last - 12, top = middle - 12;
        float[] dam = new float[13 * 25], open = new float[dam.length], dammed = ground.clone();
        for (int j = 0; j < dam.length; j++) {
            int k = (top + j / 13) * edge + left + j % 13;
            open[j] = ground[k];
            dammed[k] = dam[j] = Math.max(117, ground[k]);
        }
        flood.compute(dammed);
        int deepest = -1;
        for (int k = 0; k < dammed.length; k++) {
            if (!severe(dammed, flood.level, raw, natural, k)) continue;
            if (deepest < 0 || flood.level[k] - dammed[k] > flood.level[deepest] - dammed[deepest]) deepest = k;
        }
        for (int step = 0; step < 2; step++) {
            patch.update(left, top, last, top + 24, dam);
            assertEquals(-1, wrong(patch, dammed, flood.level));
            assertEquals(ReliefPatch.ROW + 1, patch.first());
            assertEquals(code(deepest, edge), patch.deepest());
            if (step > 0) break;
            assertEquals(code(flood.outlet[deepest], edge), patch.crest(code(deepest, edge), null, 0));
            patch.update(left, top, last, top + 24, open);
            assertEquals(-1, wrong(patch, ground, level));
            assertEquals(-1, patch.first());
        }
        patch.keep();
        assertArrayEquals(dammed, ground);
        assertArrayEquals(flood.level, level);
    }

    private static int wrong(ReliefPatch patch, float[] ground, float[] level) {
        int edge = (int) Math.sqrt(ground.length);
        for (int k = 0; k < ground.length; k++) {
            int code = code(k, edge);
            if (patch.ground(code) != ground[k] || patch.depth(code) != level[k] - ground[k]) return k;
        }
        return -1;
    }

    private static void crests(ValleyFlood flood, float[] now, ReliefPatch patch, int radius, Random random,
                               String label) {
        int edge = 2 * radius + 1, span = random.nextInt(radius), side = 2 * span + 1;
        for (int k = 0; k < now.length; k++) {
            if (random.nextInt(40) > 0 || !(now[k] < flood.level[k])) continue;
            int[] known = new int[side * side];
            java.util.Arrays.fill(known, -1);
            assertEquals(code(flood.outlet[k], edge), patch.crest(code(k, edge), known, span), label);
            for (int j = 0; j < known.length; j++) {
                int cell = (radius - span + j / side) * edge + radius - span + j % side;
                if (cell == k) assertTrue(known[j] >= 0, label);
                if (known[j] >= 0) assertEquals(code(flood.outlet[cell], edge), known[j], label);
            }
            assertEquals(flood.level[k] - now[k], patch.depth(code(k, edge)), label);
        }
    }

    private static int code(int k, int edge) { return k < 0 ? -1 : k / edge * ReliefPatch.ROW + k % edge; }

    private static boolean severe(float[] ground, float[] level, float[] raw, float[] natural, int k) {
        float depth = level[k] - ground[k];
        return depth > 8 && ground[k] < raw[k] && depth > natural[k] + SpillClosure.CLOSED_DEPTH;
    }
}
