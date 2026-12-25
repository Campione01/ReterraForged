package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class CoastalProfileShapeTest {
    @Test
    void shoreDistanceIsEuclideanToTheNearestCrossing() {
        int side = CoastalProfile.SIDE;
        float[] heights = new float[side * side];
        Arrays.fill(heights, -10.0F);
        int centre = side / 2;
        heights[centre * side + centre] = 10.0F;
        float[] distance = new float[side * side];
        float[] rock = new float[side * side];
        float[] exposure = new float[side * side];
        CoastalProfile.shoreDistances(heights, new float[side * side], distance, rock, exposure);
        // Each neighbour of the one dry point crosses the shoreline half way to it; the nearest of the eight crossings counts.
        // Octile steps would overestimate the diagonal distances.
        int[][] offsets = {{4, 2}, {2, 4}, {-3, 3}, {5, 0}, {-2, -4}, {4, -3}, {-5, 1}};
        for (int[] offset : offsets) {
            float expected = Float.MAX_VALUE;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    float ex = offset[0] - 0.5F * dx;
                    float ez = offset[1] - 0.5F * dz;
                    expected = Math.min(expected, (float) Math.sqrt(ex * ex + ez * ez) * CoastalProfile.STEP);
                }
            }
            float actual = distance[(centre + offset[1]) * side + centre + offset[0]];
            assertEquals(expected, actual, 0.5F, "offset " + offset[0] + ", " + offset[1]);
        }
    }

    @Test
    void anIslandShelfJoinsTheContinentalShelfInsteadOfRisingToTheSurface() {
        // An island raised the bed 38 blocks, from 50 to 12 blocks deep: the 5-block shelf stays 5 blocks deep.
        assertEquals(5.0F, CoastalProfile.islandShelf(5.0F, 12.0F, 38.0F), 1.0E-6F);
        // Where the island stands above the shelf it keeps its own depth.
        assertEquals(1.5F, CoastalProfile.islandShelf(5.0F, 1.5F, 38.0F), 1.0E-6F);
        // Without an island the shelf is the profile's.
        assertEquals(5.0F, CoastalProfile.islandShelf(5.0F, 50.0F, 0.0F), 1.0E-6F);
        assertEquals(5.0F, CoastalProfile.islandShelf(5.0F, 1.5F, 0.0F), 1.0E-6F);
        // In between, the shelf follows the island's depth continuously and never grows shallower as the island deepens.
        float previous = CoastalProfile.islandShelf(5.0F, 0.0F, 38.0F);
        for (int step = 1; step <= 1200; step++) {
            float depth = step * 0.01F;
            float next = CoastalProfile.islandShelf(5.0F, depth, 38.0F);
            assertTrue(Math.abs(next - previous) < 0.02F, "jump at depth " + depth + ": " + previous + " to " + next);
            assertTrue(next >= previous - 1.0E-5F, "shallower at depth " + depth + ": " + previous + " to " + next);
            previous = next;
        }
    }

    @Test
    void theProfileMeetsTheNaturalBedWithoutAKink() {
        float soft = CoastalProfile.SOFT;
        assertEquals(0.0F, CoastalProfile.softPositive(-soft));
        assertEquals(soft, CoastalProfile.softPositive(soft));
        assertEquals(0.0F, CoastalProfile.softPositive(-5.0F));
        assertEquals(5.0F, CoastalProfile.softPositive(5.0F));
        assertTrue(CoastalProfile.softPositive(-0.5F * soft) > 0.0F, "the knee is rounded below zero");
        float h = 1.0E-3F;
        for (float knee : new float[] {-soft, soft}) {
            float left = (CoastalProfile.softPositive(knee) - CoastalProfile.softPositive(knee - h)) / h;
            float right = (CoastalProfile.softPositive(knee + h) - CoastalProfile.softPositive(knee)) / h;
            assertEquals(left, right, 0.01F, "slope at " + knee);
        }
        for (int step = -400; step <= 400; step++) {
            float value = step * 0.01F;
            float soft0 = CoastalProfile.softPositive(value);
            assertTrue(soft0 >= Math.max(0.0F, value) - 1.0E-6F && soft0 - Math.max(0.0F, value) <= soft / 4.0F + 1.0E-6F, "at " + value);
        }
    }
}
