package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilteredTerrainSamplerTest {
    @Test
    void neighboringCornersUseTheirAbsoluteTileKeysAtPositiveAndNegativeBoundaries() {
        FilteredTerrainSampler sampler = sampler();
        for (int x : new int[] {-33, -32, -1, 0, 31, 32, 63}) {
            for (int z : new int[] {-33, -32, -1, 0, 31, 32, 63}) {
                Cell nw = new Cell(); sampler.apply(nw, x, z);
                Cell ne = new Cell(); sampler.apply(ne, x + 1, z);
                Cell sw = new Cell(); sampler.apply(sw, x, z + 1);
                Cell se = new Cell(); sampler.apply(se, x + 1, z + 1);
                Cell fractional = new Cell();
                sampler.apply(fractional, x + 0.5F, z + 0.5F);
                assertTrue(Float.isFinite(nw.height));
                assertTrue(Float.isFinite(fractional.height));
                assertEquals((nw.height + ne.height + sw.height + se.height) / 4.0F,
                    fractional.height, 1.0e-4F, "absolute corner lookup at " + x + "," + z);
            }
        }
    }

    @Test
    void filteredTileCacheStaysWithinItsBoundedWorkingSet() {
        FilterSettings settings = new FilterSettings(new FilterSettings.Erosion(), new FilterSettings.Smoothing(0, 0.0F, 0.0F));
        FilteredTerrainSampler sampler = new FilteredTerrainSampler(settings, new Levels(384, 63), 0L,
            (cell, x, z) -> {
                cell.terrain = raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType.FLATS;
                cell.height = 0.3F;
            });
        Cell cell = new Cell();
        for (int tile = 0; tile < FilteredTerrainSampler.MAX_CACHED_TILES + 8; ++tile) {
            sampler.apply(cell, tile * 32, 0);
        }
        assertEquals(FilteredTerrainSampler.MAX_CACHED_TILES, sampler.cachedTiles());
    }

    @Test
    void sparseHaloSamplesMatchTheDenseFieldAcrossPositiveAndNegativeSeams() {
        FilteredTerrainSampler sampler = sampler();
        int[][] coordinates = {
            {-33, -32}, {-32, -31}, {-1, 0}, {0, 1},
            {30, 31}, {31, 32}, {32, 33}, {33, 34},
            {-65, 64}, {63, -64}
        };
        for (int[] coordinate : coordinates) {
            Cell dense = new Cell();
            Cell sparse = new Cell();
            sampler.apply(dense, coordinate[0], coordinate[1]);
            sampler.applySparse(sparse, coordinate[0], coordinate[1]);
            assertEquals(dense.height, sparse.height, 1.0e-6F,
                "height at " + coordinate[0] + "," + coordinate[1]);
            assertEquals(dense.heightErosion, sparse.heightErosion, 1.0e-6F,
                "erosion at " + coordinate[0] + "," + coordinate[1]);
            assertEquals(dense.sediment, sparse.sediment, 1.0e-6F,
                "sediment at " + coordinate[0] + "," + coordinate[1]);
        }
    }

    @Test
    void sparseHaloMatchesDenseOutputAcrossSmoothingSettingsAndSeveralCells() {
        int[] iterations = {0, 1, 2, 3};
        float[] radii = {0.0F, 1.0F, 1.8F, 2.5F};
        int[][] coordinates = {{-17, -5}, {0, 0}, {29, 35}, {64, -32}};
        for (int count : iterations) {
            for (float smoothingRadius : radii) {
                FilterSettings settings = new FilterSettings(new FilterSettings.Erosion(),
                    new FilterSettings.Smoothing(count, smoothingRadius, 0.73F));
                FilteredTerrainSampler sampler = sampler(settings);
                for (int[] coordinate : coordinates) {
                    Cell dense = new Cell(), sparse = new Cell();
                    sampler.apply(dense, coordinate[0], coordinate[1]);
                    sampler.applySparse(sparse, coordinate[0], coordinate[1]);
                    assertEquals(dense.height, sparse.height, 1.0e-6F,
                        "height for iterations=" + count + " radius=" + smoothingRadius + " at " + coordinate[0] + "," + coordinate[1]);
                    assertEquals(dense.heightErosion, sparse.heightErosion, 1.0e-6F,
                        "erosion for iterations=" + count + " radius=" + smoothingRadius + " at " + coordinate[0] + "," + coordinate[1]);
                    assertEquals(dense.sediment, sparse.sediment, 1.0e-6F,
                        "sediment for iterations=" + count + " radius=" + smoothingRadius + " at " + coordinate[0] + "," + coordinate[1]);
                }
            }
        }
    }

    @Test
    void sparseFractionalSamplesMatchBilinearDenseCorners() {
        FilteredTerrainSampler sampler = sampler();
        for (float[] coordinate : new float[][] {{-32.25F, -31.75F}, {-0.5F, 0.25F}, {31.5F, 32.75F}, {64.25F, -64.5F}}) {
            Cell dense = new Cell(), sparse = new Cell();
            sampler.apply(dense, coordinate[0], coordinate[1]);
            sampler.applySparse(sparse, coordinate[0], coordinate[1]);
            assertEquals(dense.height, sparse.height, 1.0e-6F, "height at " + coordinate[0] + "," + coordinate[1]);
            assertEquals(dense.heightErosion, sparse.heightErosion, 1.0e-6F,
                "erosion at " + coordinate[0] + "," + coordinate[1]);
            assertEquals(dense.sediment, sparse.sediment, 1.0e-6F,
                "sediment at " + coordinate[0] + "," + coordinate[1]);
        }
    }

    @Test
    void adjacentTileOutputsRemainDeterministicAcrossSeamsAndRequestOrder() {
        int[][] coordinates = {
            {-1, -1}, {0, -1}, {-1, 0}, {0, 0},
            {30, 30}, {31, 31}, {32, 31}, {31, 32}, {32, 32}, {33, 33},
            {-33, 31}, {-32, 32}, {63, -1}, {64, 0}
        };
        Cell[] forward = new Cell[coordinates.length];
        Cell[] reverse = new Cell[coordinates.length];
        FilteredTerrainSampler first = sampler();
        FilteredTerrainSampler second = sampler();

        for (int i = 0; i < coordinates.length; ++i) {
            forward[i] = new Cell();
            first.apply(forward[i], coordinates[i][0], coordinates[i][1]);
        }
        for (int i = coordinates.length - 1; i >= 0; --i) {
            reverse[i] = new Cell();
            second.apply(reverse[i], coordinates[i][0], coordinates[i][1]);
        }
        for (int i = 0; i < coordinates.length; ++i) {
            assertEquals(forward[i].height, reverse[i].height, 1.0e-6F, "height at " + coordinates[i][0] + "," + coordinates[i][1]);
            assertEquals(forward[i].heightErosion, reverse[i].heightErosion, 1.0e-6F,
                "erosion at " + coordinates[i][0] + "," + coordinates[i][1]);
            assertEquals(forward[i].sediment, reverse[i].sediment, 1.0e-6F,
                "sediment at " + coordinates[i][0] + "," + coordinates[i][1]);
        }
    }

    @Test
    void concurrentRequestsAtTileEdgesAreStableAndDoNotUseActiveTileState() throws Exception {
        FilteredTerrainSampler sampler = sampler();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Float>[] results = new Future[32];
            for (int i = 0; i < results.length; i++) {
                final int x = 31;
                final int z = 32;
                results[i] = pool.submit(() -> {
                    start.await();
                    Cell cell = new Cell();
                    sampler.apply(cell, x + 0.25F, z + 0.75F);
                    return cell.height;
                });
            }
            start.countDown();
            float expected = results[0].get();
            for (int i = 1; i < results.length; i++) assertEquals(expected, results[i].get(), 1.0e-5F);
        } finally {
            pool.shutdownNow();
        }
    }

    private static FilteredTerrainSampler sampler() {
        return sampler(new FilterSettings(new FilterSettings.Erosion(), new FilterSettings.Smoothing(1, 1.8F, 0.9F)));
    }

    private static FilteredTerrainSampler sampler(FilterSettings settings) {
        return new FilteredTerrainSampler(settings, new Levels(384, 63), 0x1234ABCDL, (cell, x, z) -> {
                cell.terrain = raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType.FLATS;
                cell.height = sample((int) x, (int) z);
                cell.riverMask = 1.0F;
            });
    }

    private static float sample(int x, int z) {
        return 0.2F + 0.0007F * x + 0.0011F * z;
    }
}
