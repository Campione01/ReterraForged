package raccoonman.reterraforged.world.worldgen.densityfunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

class IslandBeachBiomeTest {
    private static final List<Field> CLIMATE_FIELDS = List.of(
            Field.TEMPERATURE, Field.MOISTURE, Field.CONTINENT, Field.EROSION, Field.WEIRDNESS);
    private static Climate.ParameterList<Holder<Biome>> overworldBiomes;

    @BeforeAll
    static void bootstrapMinecraft() {
        TestContexts.bootstrapMinecraft();
        overworldBiomes = VanillaRegistries.createLookup()
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).value().parameters();
    }

    @ParameterizedTest
    @CsvSource({"LEGACY,-3936,-96", "ENHANCED,-3968,-2208"})
    void islandShoreSelectsBeachInDirectAndCachedLookup(IslandGenerationMode mode, int x, int z) {
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.FLAT;
        preset.island().enableArchipelago = true;
        preset.island().generationMode = mode;
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, 1, false);
        try {
            assertNull(context.fluvialOverlay());
            assertNull(context.cache.provideAtChunkIfPresent(x >> 4, z >> 4));
            var heightmap = context.generator.getHeightmap();
            Cell raw = new Cell();
            heightmap.apply(raw, x, z, true);
            assertSame(TerrainType.ISLAND_BEACH, raw.terrain);

            Cell publicLookup = new Cell();
            context.lookup.applyCell(publicLookup, x, z, true);
            assertSame(TerrainType.BEACH, publicLookup.terrain, "public dry shore classification");

            assertEquals(Biomes.BEACH, selectBiome(context, x, z, null), "cold island shore biome");
            var chunk = context.cache.provideAtChunk(x >> 4, z >> 4).getChunkReader(x >> 4, z >> 4);
            assertNotNull(chunk);
            CellSampler.clearThreadLocalCache();
            assertEquals(Biomes.BEACH, selectBiome(context, x, z, null), "warm island shore biome");
            assertEquals(Biomes.BEACH, selectBiome(context, x, z, chunk), "chunk-local island shore biome");
        } finally {
            CellSampler.clearThreadLocalCache();
            context.close();
        }
    }

    @Test
    void directSamplerRefreshesTheSameQuartWhenItsTileIsPublished() {
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.FLAT;
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, 1, false);
        try {
            WorldLookup lookup = new WorldLookup(context) {
                @Override
                public boolean applyCell(Cell cell, int x, int z, boolean load, boolean climate) {
                    boolean ready = context.cache.provideAtChunkIfPresent(x >> 4, z >> 4) != null;
                    cell.height = ready ? 0.75F : 0.25F;
                    cell.terrain = TerrainType.ISLAND_BEACH;
                    return ready;
                }
            };
            var sampler = new CellSampler(() -> lookup, Field.HEIGHT);
            var point = new SinglePointContext(32, 64, 32);
            assertEquals(0.25D, sampler.compute(point));
            context.cache.provideAtChunk(2, 2);
            assertEquals(0.75D, sampler.compute(point));
        } finally {
            context.close();
        }
    }

    private static ResourceKey<Biome> selectBiome(GeneratorContext context, int x, int z, Tile.Chunk chunk) {
        var point = new SinglePointContext(x, 0, z);
        float[] values = new float[CLIMATE_FIELDS.size()];
        for (int i = 0; i < values.length; i++) {
            var sampler = new CellSampler(() -> context.lookup, CLIMATE_FIELDS.get(i));
            values[i] = (float) (chunk == null ? sampler.compute(point)
                    : sampler.new CacheChunk(chunk, null, x >> 4, z >> 4).compute(point));
        }
        return overworldBiomes.findValue(Climate.target(
                values[0], values[1], values[2], values[3], 0.0F, values[4])).unwrapKey().orElseThrow();
    }
}
