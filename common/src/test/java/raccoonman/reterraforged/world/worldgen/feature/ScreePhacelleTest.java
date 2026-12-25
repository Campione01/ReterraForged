package raccoonman.reterraforged.world.worldgen.feature;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/** Fixed-seed measurements use the same filtered Phacelle cells and noises as surface placement. */
class ScreePhacelleTest {
    private static final float SLOPE_LIMIT = 0.4F;

    @Test
    void fixedSeedTerrainReportsSignedDepositsInWorldBlockHeightBands() {
        probe();
    }

    public static void main(String[] args) {
        probe();
    }

    private static void probe() {
        TestContexts.bootstrapMinecraft();
        var context = TestContexts.cached(42);
        try {
            var heightmap = context.generator.getHeightmap();
            Noise noise = Noises.white(heightmap.climate().randomSeed(), 1);
            Cell centre = new Cell();
            int sites = 0;
            int[][] totals = new int[4][8];
            float[] ranges = {1.0F, -1.0F, Float.MAX_VALUE, -Float.MAX_VALUE};
            for (int z = -4096; z < 4096 && sites < 4; z += 256) {
                for (int x = -4096; x < 4096 && sites < 4; x += 256) {
                    heightmap.applyRawTerrainForFilters(centre.reset(), x + 64, z + 64);
                    if (!centre.terrain.isMountain() || context.levels.scale(centre.height) < 120) continue;
                    var tile = context.cache.provideAtChunk(x >> 4, z >> 4);
                    tile.iterate((cell, dx, dz) -> {
                        if (cell.height <= context.levels.ground || cell.terrain.isRiver()
                                || cell.terrain.isLake() || cell.terrain.isWetland()) return;
                        int blockHeight = context.levels.scale(cell.height);
                        int band = blockHeight < context.levels.waterLevel ? 0
                            : blockHeight < 120 ? 1 : blockHeight < 180 ? 2 : 3;
                        int worldX = tile.getBlockX() + dx;
                        int worldZ = tile.getBlockZ() + dz;
                        float slope = cell.gradient + noise.compute(worldX, worldZ, 1) * 0.05F;
                        float deposit = cell.sediment + noise.compute(worldX, worldZ, 2) * 0.05F;
                        ranges[0] = Math.min(ranges[0], cell.sediment);
                        ranges[1] = Math.max(ranges[1], cell.sediment);
                        ranges[2] = Math.min(ranges[2], cell.gradient);
                        ranges[3] = Math.max(ranges[3], cell.gradient);
                        totals[band][0]++;
                        if (cell.sediment < 0.0F) totals[band][1]++;
                        if (cell.sediment > 0.0F) totals[band][2]++;
                        if (slope >= SLOPE_LIMIT) totals[band][3]++;
                        if (slope >= SLOPE_LIMIT && deposit > 0.55F) totals[band][4]++;
                        if (slope >= SLOPE_LIMIT && deposit > 0.40F) totals[band][5]++;
                        if (slope >= SLOPE_LIMIT && deposit > 0.30F) totals[band][6]++;
                        if (slope >= SLOPE_LIMIT && deposit > 0.20F) totals[band][7]++;
                    });
                    sites++;
                }
            }
            System.out.println("Phacelle scree fixed seed=42 sites=" + sites
                + " sedimentRange=" + ranges[0] + ".." + ranges[1]
                + " slopeRange=" + ranges[2] + ".." + ranges[3]
                + " heightBands=[<sea,<120,120-179,>=180] rows=" + java.util.Arrays.deepToString(totals));
            if (sites != 4) throw new AssertionError("Expected four fixed-seed mountain sites, got " + sites);
        } finally {
            context.close();
        }
    }
}
