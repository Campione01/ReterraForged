package raccoonman.reterraforged.world.worldgen.cell.continent.advanced;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.OriginalNoiseRange;

class BisectorBoundParityTest {
    @Test
    void theBisectorBoundKeepsItsBits() {
        var random = new Random(1189627736);
        int varied = 0, count = 40_000;
        for (int i = 0; i < count; i++) {
            int seed = random.nextInt(), cellX = random.nextInt(2001) - 1000, cellZ = random.nextInt(2001) - 1000;
            float jitter = i % 3 == 0 ? 1 : random.nextFloat();
            float x = cellX + random.nextFloat() * 3 - 1, z = cellZ + random.nextFloat() * 3 - 1;
            float width = i % 11 == 0 ? 0 : (float) Math.scalb(random.nextFloat(), -random.nextInt(9));
            var box = new OriginalNoiseRange.Box(new OriginalNoiseRange(x, x + width), new OriginalNoiseRange(z, z + width));
            boolean lower = (i & 1) == 0;
            float expected = original(box, cellX, cellZ, seed, jitter, lower);
            float actual = AdvancedContinentGenerator.bisectorBound(NoiseRange.of(x, x + width), NoiseRange.of(z, z + width), cellX, cellZ, seed, jitter, lower);
            assertEquals(Float.floatToIntBits(expected), Float.floatToIntBits(actual), () -> "cell " + cellX + ", " + cellZ + " over " + box);
            if (actual > 0 && actual < Float.MAX_VALUE) varied++;
        }
        assertTrue(varied > count / 2, varied + " positive bounds");
    }

    // As it was with one interval object per operation.
    private static float original(OriginalNoiseRange.Box box, int x, int z, int seed, float jitter, boolean lowerBound) {
        var v = NoiseUtil.cell(seed, x, z);
        float ax = x + v.x() * jitter, az = z + v.y() * jitter;
        float nearest = Float.MAX_VALUE;
        for (int j = z - 1; j <= z + 1; j++) {
            for (int i = x - 1; i <= x + 1; i++) {
                if (i == x && j == z) continue;
                var w = NoiseUtil.cell(seed, i, j);
                float bx = i + w.x() * jitter, bz = j + w.y() * jitter;
                float mx = AdvancedContinentGenerator.midPoint(ax, bx), mz = AdvancedContinentGenerator.midPoint(az, bz);
                float dx = (mx + -(bz - az)) - mx, dz = (mz + (bx - ax)) - mz;
                var along = box.x().minus(OriginalNoiseRange.point(mx)).times(dx)
                    .plus(box.z().minus(OriginalNoiseRange.point(mz)).times(dz)).divide(dx * dx + dz * dz);
                var ox = OriginalNoiseRange.point(mx).plus(along.times(dx));
                var oz = OriginalNoiseRange.point(mz).plus(along.times(dz));
                var distance = box.x().minus(ox).square().plus(box.z().minus(oz).square());
                if (distance.finite()) nearest = Math.min(nearest, lowerBound ? distance.lo() : distance.hi());
                else if (lowerBound) return 0;
            }
        }
        return nearest;
    }
}
