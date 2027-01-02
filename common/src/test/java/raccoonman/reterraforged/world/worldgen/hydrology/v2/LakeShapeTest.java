package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class LakeShapeTest {
    private static final Lattice GRID = new Lattice(97, 83, 8);
    private static final int LAKE = 7;

    @Test void aThirtyFirstKnotStaysWetWithoutCallingForAnotherCut() {
        var grid = new Lattice(137, 137, 12);
        var bed = new float[grid.size];
        var land = new byte[grid.size];
        var unit = new float[grid.size];
        Arrays.fill(unit, 1f);
        Arrays.fill(bed, 24f);
        int pit = 68 * grid.width + 68;
        int[] nodes = new int[257];
        nodes[0] = pit;
        int count = 1;
        for (int step : new int[] {-1, 1, -grid.width, grid.width}) {
            for (int k = 1; k <= 64; k++) nodes[count++] = pit + step * k;
        }
        for (int i : nodes) {
            land[i] = 1;
            bed[i] = 10f;
        }
        bed[pit] = 1f;
        bed[pit - 64] = 19.5f;
        var p = ErosionParameters.builder().set("lakeMaxArms", "3").set("breachMaxDepth", "3").build();
        var scratch = new LakeShape.Scratch(grid.size);
        for (int n : new int[] {256, 257}) {
            var st = new ErosionState(grid, bed, land, unit, unit, 0);
            st.addLake(20f, -1);
            for (int q = 0; q < n; q++) st.lakeId.set(nodes[q], 0);
            var shape = LakeShape.measure(grid, i -> bed[i], pit, 20f, st.lakeId::get, 0, scratch);
            assertEquals(n, shape.area);
            assertEquals(4, shape.arms);
            assertEquals(n == 256 ? 3 : 4, shape.shapingArms);
            var result = LakeShaping.allowances(st, p, bed, nodes, new int[] {0, n}, null, new RegularPoll(SolveControl.NONE));
            // At 19 only the two long arms reach 32 distal nodes. The other two each retain 31.
            assertEquals(n == 256 ? 0f : 7f, result.allowance[0]);
            assertEquals(0, st.lakeId.get(nodes[255]));
            bed[nodes[256]] = 19.5f;
        }
    }

    @Test void aSharedScratchCountsTheSameArmsAsWholeLatticeColumns() {
        var scratch = new LakeShape.Scratch(GRID.size);
        int armed = 0, lone = 0, longest = 0;
        for (long seed = 1; seed <= 60; seed++) {
            var random = new Random(seed);
            var bed = new float[GRID.size];
            var mask = new int[GRID.size];
            Arrays.fill(mask, -1);
            int pit = 41 * GRID.width + 48;
            star(random, mask, bed, pit);
            // The level cuts the star back, as the callers do when they look for a lower lake.
            for (float level : new float[]{Float.POSITIVE_INFINITY, 40, 20, 5, -1}) {
                var old = new Columns(bed, pit, level, mask);
                var now = LakeShape.measure(GRID, bed, pit, level, mask, LAKE, scratch);
                String at = "seed " + seed + " level " + level;
                assertEquals(old.area, now.area, at);
                assertEquals(old.perimeter, now.perimeter, at);
                assertEquals(old.arms.size(), now.arms, at);
                var arms = LakeShape.arms(GRID, node -> bed[node], pit, level, node -> mask[node], LAKE, scratch);
                assertEquals(old.arms.size(), arms.size(), at);
                for (int a = 0; a < arms.size(); a++) assertArrayEquals(old.arms.get(a), arms.get(a), at);
                if (now.arms > 2) armed++;
                if (now.area == 1) lone++;
                longest = Math.max(longest, old.farthest);
            }
        }
        assertTrue(armed > 20 && lone > 0 && longest > 64, armed + " " + lone + " " + longest);
    }

    // Winding arms of random width around the deepest node. The bed rises along them.
    private static void star(Random random, int[] mask, float[] bed, int pit) {
        mask[pit] = LAKE;
        for (int arm = 0, arms = 1 + random.nextInt(6); arm < arms; arm++) {
            int x = pit % GRID.width, z = pit / GRID.width, dir = random.nextInt(8), wide = random.nextInt(2);
            for (int step = 1, end = 5 + random.nextInt(110); step < end; step++) {
                if (random.nextInt(6) == 0) dir = dir + random.nextInt(3) - 1 & 7;
                x = Math.clamp(x + Lattice.DX[dir], 2, GRID.width - 3);
                z = Math.clamp(z + Lattice.DZ[dir], 2, GRID.height - 3);
                for (int b = -wide; b <= wide; b++) for (int a = -wide; a <= wide; a++) {
                    int i = (z + b) * GRID.width + x + a;
                    if (mask[i] == LAKE) continue;
                    mask[i] = LAKE;
                    bed[i] = 0.5F * step + random.nextFloat();
                }
            }
        }
    }

    // The search as it was, with a distance and a stamp per lattice node.
    private static final class Columns {
        final List<int[]> arms = new ArrayList<>();
        int area, perimeter, farthest;

        Columns(float[] bed, int pit, float level, int[] mask) {
            int[] queue = new int[GRID.size], distance = new int[GRID.size], visited = new int[GRID.size];
            int head = 0, tail = 0;
            queue[tail++] = pit;
            visited[pit] = 1;
            while (head < tail) {
                int c = queue[head++];
                area++;
                farthest = Math.max(farthest, distance[c]);
                for (int k = 0; k < 8; k++) {
                    int j = c + GRID.offset[k];
                    boolean inside = mask[j] == LAKE && bed[j] < level;
                    if ((k & 1) == 0 && !inside) perimeter++;
                    if (inside && visited[j] != 1) {
                        visited[j] = 1;
                        distance[j] = distance[c] + 1;
                        queue[tail++] = j;
                    }
                }
            }
            int threshold = Math.max(2, farthest / 2);
            int[] nodes = Arrays.copyOf(queue, tail);
            for (int start : nodes) {
                if (distance[start] <= threshold || visited[start] == 2) continue;
                head = 0;
                tail = 0;
                queue[tail++] = start;
                visited[start] = 2;
                while (head < tail) {
                    int c = queue[head++];
                    for (int k = 0; k < 8; k++) {
                        int j = c + GRID.offset[k];
                        if (visited[j] != 1 || distance[j] <= threshold) continue;
                        visited[j] = 2;
                        queue[tail++] = j;
                    }
                }
                arms.add(Arrays.copyOf(queue, tail));
            }
        }
    }
}
