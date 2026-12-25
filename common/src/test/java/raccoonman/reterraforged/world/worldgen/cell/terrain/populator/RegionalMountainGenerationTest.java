package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.provider.TerrainProvider;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

class RegionalMountainGenerationTest {
    private static final int SIDE = 128;
    private static final int SPACING = 128;
    private static final int ORIGIN = -8192;

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void allThreeMosaicMountainsKeepWeightAndChooseProfilesWithoutDoubleBlending() {
        var preset = TestContexts.preset();
        preset.terrain().general.regionalMountainVariation = 1.0F;
        var noise = Noises.zero();
        var config = new RegionConfig(42, 500, noise, noise, 0);
        var original = TerrainProvider.generateTerrain(new Seed(42), preset.terrain(), config,
            new Levels(256, 63), TestContexts.noise(preset));
        assertTrue(original.stream().noneMatch(RegionalMountainPopulator.Region.class::isInstance));
        preset.terrain().general.extendedRelief = true;
        var profiles = TerrainProvider.generateTerrain(new Seed(42), preset.terrain(), config,
            new Levels(256, 63), TestContexts.noise(preset));
        var types = new HashSet<Terrain>();
        for (var profile : profiles) {
            if (!(profile instanceof RegionalMountainPopulator.Region region)) continue;
            types.add(region.center().type());
            assertEquals(preset.terrain().mountains.weight, region.weight());
            assertTrue(region.low().heightScale() < region.center().heightScale());
            assertTrue(region.high().heightScale() > region.center().heightScale());
            Cell actual = new Cell();
            Cell expected = new Cell();
            for (int i = 0; i < 32; ++i) {
                actual.terrainRegionEdge = 0.0F;
                actual.terrainRegionId = i / 32.0F;
                region.apply(actual, 91, -237);
                var selected = switch (RegionalMountainPopulator.index(actual.terrainRegionId, 3)) {
                    case 0 -> region.low();
                    case 1 -> region.center();
                    default -> region.high();
                };
                selected.apply(expected, 91, -237);
                assertEquals(expected.height, actual.height);
            }
        }
        assertEquals(java.util.Set.of(TerrainType.MOUNTAINS_1, TerrainType.MOUNTAINS_2, TerrainType.MOUNTAINS_3), types);
    }

    @Test
    void enabledVariationChangesMountainReliefDeterministically() {
        Preset standard = Presets.makeRTFDefault();
        Preset varied = standard.copy();
        varied.terrain().general.regionalMountainVariation = 1.0F;

        GeneratorContext standardContext = context(standard, 42);
        GeneratorContext variedContext = context(varied, 42);
        GeneratorContext repeatedContext = context(varied.copy(), 42);
        try {
            long[] standardSamples = sample(standardContext.generator.getHeightmap());
            long[] variedSamples = sample(variedContext.generator.getHeightmap());
            long[] repeatedSamples = sample(repeatedContext.generator.getHeightmap());

            assertArrayEquals(variedSamples, repeatedSamples, "the same seed and settings reproduce the regional profiles");
            int mountainCells = 0;
            int changedMountainCells = 0;
            for (int i = 0; i < standardSamples.length; i++) {
                if (terrainId(variedSamples[i]) == TerrainType.MOUNTAIN_CHAIN.getId()) {
                    mountainCells++;
                    if (standardSamples[i] != variedSamples[i]) {
                        changedMountainCells++;
                    }
                }
            }
            assertTrue(mountainCells > 0, "the sample window includes mountain-chain terrain");
            assertTrue(changedMountainCells > 0, "regional variation changes mountain relief when enabled");
        } finally {
            standardContext.close();
            variedContext.close();
            repeatedContext.close();
        }
    }

    @Test
    void variationStaysWithinTheConfiguredWorldTop() {
        Preset preset = Presets.makeRTFDefault();
        preset.world().properties.worldHeight = 128;
        preset.terrain().general.regionalMountainVariation = 1.0F;
        GeneratorContext context = context(preset, 42);
        try {
            float maxHeight = preset.world().properties.worldHeight / (float) context.levels.worldHeight;
            Cell cell = new Cell();
            int mountainCells = 0;
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    context.generator.getHeightmap().applyTerrain(cell.reset(), ORIGIN + x * SPACING, ORIGIN + z * SPACING);
                    if (cell.terrain == TerrainType.MOUNTAIN_CHAIN) {
                        mountainCells++;
                        assertTrue(cell.height <= maxHeight + 1.0E-6F,
                            "regional mountain height must stay below the configured world top");
                    }
                }
            }
            assertTrue(mountainCells > 0, "the sample window includes mountain-chain terrain");
        } finally {
            context.close();
        }
    }

    private static GeneratorContext context(Preset preset, int seed) {
        return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed,
            TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
    }

    private static long[] sample(Heightmap heightmap) {
        long[] samples = new long[SIDE * SIDE];
        Cell cell = new Cell();
        for (int z = 0; z < SIDE; z++) {
            for (int x = 0; x < SIDE; x++) {
                heightmap.applyTerrain(cell.reset(), ORIGIN + x * SPACING, ORIGIN + z * SPACING);
                samples[z * SIDE + x] = ((long) cell.terrain.getId() << 32) | (Float.floatToRawIntBits(cell.height) & 0xffffffffL);
            }
        }
        return samples;
    }

    private static int terrainId(long sample) {
        return (int) (sample >>> 32);
    }
}
