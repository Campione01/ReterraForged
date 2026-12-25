package raccoonman.reterraforged.world.worldgen.densityfunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonParser;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeResolver;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

class IslandBeachBiomeTest {
    private static final List<Field> CLIMATE_FIELDS = List.of(
            Field.TEMPERATURE, Field.MOISTURE, Field.CONTINENT, Field.EROSION, Field.WEIRDNESS);
    private static Climate.ParameterList<Holder<Biome>> overworldBiomes;

    private static Set<ResourceKey<Biome>> shipwreckBiomes;
    private static Set<ResourceKey<Biome>> monumentBiomes;

    @BeforeAll
    static void bootstrapMinecraft() throws IOException {
        TestContexts.bootstrapMinecraft();
        var registries = VanillaRegistries.createLookup();
        overworldBiomes = registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).value().parameters();
        var structures = registries.lookupOrThrow(Registries.STRUCTURE);
        shipwreckBiomes = biomeTag(structures.getOrThrow(BuiltinStructures.SHIPWRECK).value().biomes().unwrapKey().orElseThrow().location());
        monumentBiomes = biomeTag(structures.getOrThrow(BuiltinStructures.OCEAN_MONUMENT).value().biomes().unwrapKey().orElseThrow().location());
    }

    // Bootstrap supplies the structure's tag key, but does not bind datapack tags. Resolve the
    // vanilla 1.21.1 values (including nested is_ocean / is_deep_ocean) from the game resources.
    private static Set<ResourceKey<Biome>> biomeTag(ResourceLocation tag) throws IOException {
        String path = "/data/" + tag.getNamespace() + "/tags/worldgen/biome/" + tag.getPath() + ".json";
        var result = new HashSet<ResourceKey<Biome>>();
        try (var stream = IslandBeachBiomeTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, path);
            var json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            for (var entry : json.getAsJsonObject().getAsJsonArray("values")) {
                String value = entry.getAsString();
                if (value.startsWith("#")) result.addAll(biomeTag(ResourceLocation.parse(value.substring(1))));
                else result.add(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(value)));
            }
        }
        return result;
    }

    @ParameterizedTest
    @CsvSource({"LEGACY,-3936,-96,0.45,0.35,beach", "ENHANCED,-3968,-2208,0.45,0.35,beach",
            "LEGACY,-3936,-96,0.05,0.0,beach", "ENHANCED,-3968,-2208,0.05,0.0,beach",
            "ENHANCED,-3968,-2208,0.90,0.10,beach"})
    void islandShoreSelectsBeachInDirectAndCachedLookup(IslandGenerationMode mode, int x, int z,
            float temperature, float moisture, String expectedBiome) {
        var preset = TestContexts.preset();
        preset.climate().temperature.min = preset.climate().temperature.max = temperature;
        preset.climate().moisture.min = preset.climate().moisture.max = moisture;
        var expected = ResourceKey.create(Registries.BIOME, ResourceLocation.withDefaultNamespace(expectedBiome));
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
            assertSame(BiomeType.SAVANNA, raw.biome);
            assertEquals(raccoonman.reterraforged.world.worldgen.biome.Temperature.LEVEL_3.mid(), raw.temperature);
            assertEquals(raccoonman.reterraforged.world.worldgen.biome.Humidity.LEVEL_1.mid(), raw.moisture);
            Cell sampled = new CellSampler.Cache2d().getAndUpdate(context.lookup, x, z, true);
            assertEquals(raw.temperature, Field.TEMPERATURE.read(sampled, heightmap));
            assertEquals(raw.moisture, Field.MOISTURE.read(sampled, heightmap));
            assertEquals(raw.erosion, Field.EROSION.read(sampled, heightmap));
            assertEquals(-0.15F, Field.WEIRDNESS.read(sampled, heightmap));

            Cell publicLookup = new Cell();
            context.lookup.applyCell(publicLookup, x, z, true);
            assertSame(TerrainType.BEACH, publicLookup.terrain, "public dry shore classification");

            assertEquals(expected, selectBiome(context, x, z, null), "uncached island shore biome");
            var chunk = context.cache.provideAtChunk(x >> 4, z >> 4).getChunkReader(x >> 4, z >> 4);
            assertNotNull(chunk);
            CellSampler.clearThreadLocalCache();
            assertEquals(expected, selectBiome(context, x, z, null), "cached island shore biome");
            assertEquals(expected, selectBiome(context, x, z, chunk), "chunk-local island shore biome");
        } finally {
            CellSampler.clearThreadLocalCache();
            context.close();
        }
    }

    private static Heightmap samplerHeightmap() {
        var preset = TestContexts.preset();
        var levels = new Levels(320, 63);
        return new Heightmap(null, null, null, null, levels, preset.world().controlPoints, 1.0F, null,
                new FakeWaterBiomeResolver(preset.fakeWaterBiomes(), levels));
    }

    private static ResourceKey<Biome> surfaceBiome(Cell cell, Heightmap map) {
        return overworldBiomes.findValue(Climate.target(
                Field.TEMPERATURE.read(cell, map), Field.MOISTURE.read(cell, map), Field.CONTINENT.read(cell, map),
                Field.EROSION.read(cell, map), 0.0F, Field.WEIRDNESS.read(cell, map))).unwrapKey().orElseThrow();
    }

    @Test
    void quantizedOceanBoundaryIsIndependentOfThePreviousBiomeAndSeparatesMonumentStarts() {
        var map = samplerHeightmap();
        float edge = map.controlPoints().deepOcean;
        long split = Climate.quantizeCoord(Continentalness.DEEP_OCEAN.max());
        assertEquals(split, Climate.quantizeCoord(Continentalness.OCEAN.min()));
        Cell cell = new Cell();
        cell.height = map.levels().water(-10);
        for (float near : new float[] {edge, Math.nextDown(edge), Math.nextUp(edge)}) {
            cell.continentEdge = near;
            cell.terrain = TerrainType.DEEP_OCEAN;
            assertEquals(split - 1, Climate.quantizeCoord(Field.CONTINENT.read(cell, map)));
            var deep = surfaceBiome(cell, map);
            assertEquals(Biomes.DEEP_OCEAN, deep);
            assertTrue(monumentBiomes.contains(deep));
            cell.terrain = TerrainType.SHALLOW_OCEAN;
            assertEquals(split + 1, Climate.quantizeCoord(Field.CONTINENT.read(cell, map)));
            var shallow = surfaceBiome(cell, map);
            assertEquals(Biomes.OCEAN, shallow);
            assertTrue(shipwreckBiomes.contains(shallow));
            assertTrue(!monumentBiomes.contains(shallow));
        }
        map.controlPoints().deepOcean = map.controlPoints().shallowOcean = 0.0F;
        cell.terrain = TerrainType.DEEP_OCEAN;
        assertEquals(Continentalness.DEEP_OCEAN.mid(), Field.CONTINENT.read(cell, map));
        cell.terrain = TerrainType.SHALLOW_OCEAN;
        assertEquals(Continentalness.OCEAN.mid(), Field.CONTINENT.read(cell, map));
    }

    @Test
    void finalWaterlineSeparatesOpenOceanFromDryShoresAndRealisticFreshwater() {
        var map = samplerHeightmap();
        Cell cell = new Cell();
        cell.erosion = 0.25F;
        cell.continentEdge = map.controlPoints().shallowOcean;
        for (var terrain : List.of(TerrainType.SHALLOW_OCEAN, TerrainType.DEEP_OCEAN, TerrainType.ISLAND_BEACH,
                TerrainType.ISLAND, TerrainType.ISLAND_MOUNTAINS, TerrainType.MUSHROOM_FIELDS, TerrainType.BEACH)) {
            cell.terrain = terrain;
            cell.height = map.levels().water;
            assertTrue(shipwreckBiomes.contains(surfaceBiome(cell, map)), "submerged " + terrain);
            cell.height = Math.nextUp(map.levels().water);
            var dry = surfaceBiome(cell, map);
            assertTrue(!shipwreckBiomes.contains(dry) && !monumentBiomes.contains(dry), "dry " + terrain);
            assertSame(terrain, cell.terrain);
        }

        cell.height = map.levels().water(-2);
        cell.terrain = TerrainType.ISLAND_BEACH;
        FluvialMarks.channel(cell, 1.0F);
        assertTrue(!shipwreckBiomes.contains(surfaceBiome(cell, map)), "narrow channel keeps its shore");
        FluvialMarks.channel(cell, FluvialMarks.RIVER_BIOME_MIN_WIDTH);
        FluvialMarks.afterClimate(cell, map, null);
        assertEquals(Biomes.RIVER, surfaceBiome(cell, map));
        FluvialMarks.lake(cell);
        FluvialMarks.afterClimate(cell, map, null);
        assertEquals(Biomes.RIVER, surfaceBiome(cell, map));
        cell.temperature = -0.8F;
        assertEquals(Biomes.FROZEN_RIVER, surfaceBiome(cell, map));
    }

    @ParameterizedTest
    @CsvSource({"LEGACY,-3936,-96", "ENHANCED,-3968,-2208"})
    void islandLandDoesNotSelectOceanBiomesAcrossTheShore(IslandGenerationMode mode, int centerX, int centerZ) {
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.FLAT;
        preset.island().enableArchipelago = true;
        preset.island().generationMode = mode;
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, 1, false);
        try {
            int dry = 0;
            int ocean = 0;
            for (int z = centerZ - 64; z <= centerZ + 64; z += 8) {
                for (int x = centerX - 64; x <= centerX + 64; x += 8) {
                    var chunk = context.cache.provideAtChunk(x >> 4, z >> 4).getChunkReader(x >> 4, z >> 4);
                    var cell = chunk.getCell(x, z);
                    var biome = selectBiome(context, x, z, chunk);
                    if (cell.height > context.levels.water) {
                        assertTrue(!shipwreckBiomes.contains(biome) && !monumentBiomes.contains(biome),
                                mode + " dry column at " + x + "," + z + ": " + biome);
                        dry++;
                    } else if (shipwreckBiomes.contains(biome)) {
                        ocean++;
                    }
                }
            }
            assertTrue(dry > 0, "the window must include island land");
            assertTrue(ocean > 0, "offshore ocean biomes must still be available");
        } finally {
            CellSampler.clearThreadLocalCache();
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
