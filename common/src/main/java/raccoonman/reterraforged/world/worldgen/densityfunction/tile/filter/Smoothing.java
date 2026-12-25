package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Deterministic smoothing pass. Each iteration reads a frozen height buffer. */
public record Smoothing(float smoothingRadius, float smoothingRate, Modifier modifier) implements Filter {

    @Override
    public void apply(Filterable map, int seedX, int seedZ, int iterations) {
        int length = map.getBlockSize().arraySize();
        float[] source = new float[length];
        float[] target = new float[length];
        for (int i = 0; i < length; ++i) source[i] = map.getBacking()[i].height;
        while (iterations-- > 0) {
            this.apply(map, source, target);
            float[] swap = source;
            source = target;
            target = swap;
        }
        for (int i = 0; i < length; ++i) map.getBacking()[i].height = source[i];
    }

    /** Updates only the dependency region needed for one final output cell. */
    void applyForTarget(Filterable map, int centerX, int centerZ, int iterations) {
        int total = map.getBlockSize().total();
        int length = map.getBlockSize().arraySize();
        float[] source = new float[length];
        float[] target = new float[length];
        for (int i = 0; i < length; ++i) source[i] = map.getBacking()[i].height;
        int support = NoiseUtil.round(this.smoothingRadius + 0.5F);
        for (int iteration = 0; iteration < iterations; ++iteration) {
            int remaining = support * (iterations - iteration - 1);
            this.apply(map, source, target, centerX - remaining, centerZ - remaining,
                centerX + remaining, centerZ + remaining);
            float[] swap = source;
            source = target;
            target = swap;
        }
        if (iterations > 0) map.getBacking()[centerZ * total + centerX].height = source[centerZ * total + centerX];
    }

    private void apply(Filterable map, float[] source, float[] target) {
        int total = map.getBlockSize().total();
        this.apply(map, source, target, 0, 0, total - 1, total - 1);
    }

    private void apply(Filterable map, float[] source, float[] target,
        int minX, int minZ, int maxX, int maxZ) {
        int radius = NoiseUtil.round(this.smoothingRadius + 0.5F);
        float radiusSq = this.smoothingRadius * this.smoothingRadius;
        int total = map.getBlockSize().total();
        int firstX = Math.max(radius, minX), firstZ = Math.max(radius, minZ);
        int lastX = Math.min(total - radius - 1, maxX), lastZ = Math.min(total - radius - 1, maxZ);
        System.arraycopy(source, 0, target, 0, source.length);
        if (radius <= 0 || radiusSq <= 0.0F) return;
        for (int z = firstZ; z <= lastZ; ++z) {
            for (int x = firstX; x <= lastX; ++x) {
                int index = z * total + x;
                Cell cell = map.getCellRaw(x, z);
                if (cell.erosionMask) continue;
                float sum = 0.0F;
                float weights = 0.0F;
                for (int dz = -radius; dz <= radius; ++dz) {
                    for (int dx = -radius; dx <= radius; ++dx) {
                        float distanceSq = dx * dx + dz * dz;
                        if (distanceSq > radiusSq) continue;
                        int neighbourX = x + dx;
                        int neighbourZ = z + dz;
                        Cell neighbour = map.getCellRaw(neighbourX, neighbourZ);
                        if (neighbour.isAbsent()) continue;
                        float weight = 1.0F - distanceSq / radiusSq;
                        sum += source[neighbourZ * total + neighbourX] * weight;
                        weights += weight;
                    }
                }
                if (weights > 0.0F) {
                    float difference = source[index] - sum / weights;
                    target[index] = source[index] - this.modifier.modify(cell, difference * this.smoothingRate);
                }
            }
        }
    }

    public static Smoothing make(FilterSettings.Smoothing settings, Levels levels) {
        return new Smoothing(settings.smoothingRadius, settings.smoothingRate,
            Modifier.range(levels.ground(1), levels.ground(120)).invert());
    }
}
