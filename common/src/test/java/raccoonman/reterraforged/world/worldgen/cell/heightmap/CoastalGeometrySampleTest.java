package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class CoastalGeometrySampleTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void geometrySamplesKeepTheOriginalCoastWithBothIslandModes() throws Exception {
        Preset preset = CoastalProfileContinuityTest.bayPreset();
        for (IslandGenerationMode mode : IslandGenerationMode.values()) {
            preset.island().generationMode = mode;
            compareSurface(preset, -39796458, 52800, -42688);
        }
    }

    @Test
    void geometrySamplesKeepLandRecipesAndCrossfades() {
        Preset preset = TestContexts.preset();
        preset.terrain().general.crossFadeRegionBorders = true;
        compareSurface(preset, 42, 36928, -53312);
    }

    @Test
    void geometrySamplesSkipTheTerrainClimateNoise() {
        var terrain = new TerrainPopulator(TerrainType.FLATS, Noises.constant(0.4F), Noises.constant(0.2F),
            Noises.constant(0.3F), Noises.constant(0.6F), 1.0F);
        Cell full = new Cell();
        Cell geometry = new Cell.GeometrySample();
        terrain.apply(full, 0, 0);
        terrain.apply(geometry, 0, 0);
        assertEquals(full.height, geometry.height);
        assertEquals(full.terrain, geometry.terrain);
        assertEquals(0.3F, full.erosion);
        assertEquals(0.6F, full.weirdness);
        assertEquals(0.0F, geometry.erosion);
        assertEquals(0.0F, geometry.weirdness);
    }
    private static void compareSurface(Preset preset, int seed, int centreX, int centreZ) {
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, 3, 1, 2, null);
        try {
            var map = context.generator.getHeightmap();
            Cell full = new Cell();
            Cell geometry = new Cell.GeometrySample();
            for (int z = centreZ - 750; z <= centreZ + 750; z += 19) {
                for (int x = centreX - 750; x <= centreX + 750; x += 19) {
                    map.sampleOriginalSurface(full.reset(), x, z);
                    map.sampleOriginalSurface(geometry.reset(), x, z);
                    assertEquals(Float.floatToRawIntBits(full.height), Float.floatToRawIntBits(geometry.height),
                        "height at " + x + ", " + z);
                    assertEquals(full.terrain, geometry.terrain, "terrain at " + x + ", " + z);
                    map.applyTerrain(full.reset(), x, z);
                    map.applyLatticeTerrain(geometry.reset(), x, z);
                    assertEquals(Float.floatToRawIntBits(full.height), Float.floatToRawIntBits(geometry.height),
                        "shaped height at " + x + ", " + z);
                    assertEquals(full.continentEdge, geometry.continentEdge);
                    assertEquals(full.continentX, geometry.continentX);
                    assertEquals(full.continentZ, geometry.continentZ);
                }
            }
        } finally {
            context.close();
        }
    }
}
