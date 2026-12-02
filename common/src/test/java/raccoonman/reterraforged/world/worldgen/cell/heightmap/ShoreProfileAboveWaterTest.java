package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialDriverSampler;

class ShoreProfileAboveWaterTest {
    private static final int SIDE = 48;
    private static final int STRIDE = 13;

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void theBayKeepsEveryColumnOnItsSideOfTheWater() throws Exception {
        check(CoastalProfileContinuityTest.bayPreset(), 42, -57008, 64145);
    }

    @Test
    void anIslandShelfKeepsEveryColumnOnItsSideOfTheWater() throws Exception {
        check(CoastalProfileContinuityTest.bayPreset(), -39796458, 52800, -42688);
    }

    @Test
    void aDefaultCoastKeepsEveryColumnOnItsSideOfTheWater() throws Exception {
        check(TestContexts.preset(), 42, 36928, -53312);
    }

    // The land samplers and the driver sampler skip the shore profile; whatever they read must not move with it.
    private static void check(Preset preset, int seed, int centerX, int centerZ) throws Exception {
        GeneratorContext context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, 3, 1, 2, null);
        try {
            Heightmap map = context.generator.getHeightmap();
            float water = map.levels().water;
            float shallow = map.controlPoints().shallowOcean;
            TerrainSurfaceSampler land = TerrainSurfaceSampler.heightmap(map);
            FluvialDriverSampler drivers = FluvialDriverSampler.heightmap(map);
            var sample = new TerrainSurfaceSampler.Sample();
            var driver = new FluvialDriverSampler.Sample();
            Cell shaped = new Cell();
            Cell above = new Cell();
            int moved = 0;
            for (int index = 0; index < SIDE * SIDE; index++) {
                int x = centerX - SIDE * STRIDE / 2 + index % SIDE * STRIDE;
                int z = centerZ - SIDE * STRIDE / 2 + index / SIDE * STRIDE;
                String at = " at " + x + ", " + z;
                map.applyTerrain(shaped.reset(), x, z);
                map.applyTerrainAboveWater(above.reset(), x, z);
                assertEquals(shaped.height < water, above.height < water, "below the water" + at);
                assertEquals(shaped.height > water, above.height > water, "above the water" + at);
                if (above.height >= water) {
                    assertEquals(Float.floatToRawIntBits(shaped.height), Float.floatToRawIntBits(above.height), "dry height" + at);
                } else if (shaped.height != above.height) {
                    moved++;
                }
                land.sample(x, z, sample);
                assertEquals(shaped.continentEdge > shallow && shaped.height > water, sample.land(), "LAND" + at);
                assertEquals(shaped.continentCellX, sample.continentCellX(), "continent cell" + at);
                assertEquals(shaped.continentCellZ, sample.continentCellZ(), "continent cell" + at);

                drivers.sample(x, z, driver);
                VolcanoPopulator.modifyVolcanoType(shaped, map.levels());
                int terrainClass = shaped.terrain.getId();
                map.applyClimate(shaped, x, z, true);
                assertEquals(terrainClass, driver.terrainClass(), "driver terrain class" + at);
                assertEquals(Float.floatToRawIntBits(shaped.temperature), Float.floatToRawIntBits(driver.temperature()), "driver temperature" + at);
                assertEquals(Float.floatToRawIntBits(shaped.moisture), Float.floatToRawIntBits(driver.moisture()), "driver moisture" + at);
            }
            assertTrue(moved > SIDE * SIDE / 20, "the window crosses the shaped shore: " + moved);
        } finally {
            context.close();
        }
    }
}
