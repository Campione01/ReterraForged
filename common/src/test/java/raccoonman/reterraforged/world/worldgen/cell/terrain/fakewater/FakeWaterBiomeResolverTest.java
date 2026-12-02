package raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;

class FakeWaterBiomeResolverTest {
    private static Climate.ParameterList<Holder<Biome>> overworldBiomes;
    private GeneratorContext context;

    @BeforeAll
    static void setupBiomes() {
        TestContexts.bootstrapMinecraft();
        overworldBiomes = VanillaRegistries.createLookup()
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).value().parameters();
    }

    @BeforeEach
    void setupContext() {
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.FLAT;
        context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 2, 1, 1);
        assertNull(context.fluvialOverlay());
    }

    @AfterEach
    void closeContext() {
        if (context != null) context.close();
    }

    @Test
    void steppeOptionKeepsTheRiverTuple() {
        setOptions(true, true, false);
        Cell cell = column(TerrainType.STEPPE, context.levels.water(-2));
        var heightmap = context.generator.getHeightmap();
        assertEquals(Continentalness.NEAR_INLAND.mid(), Field.CONTINENT.read(cell, heightmap));
        assertEquals(Erosion.LEVEL_6.mid(), Field.EROSION.read(cell, heightmap));
        assertEquals(Weirdness.VALLEY.mid(), Field.WEIRDNESS.read(cell, heightmap));
        assertSame(FakeWaterBiomeTarget.RIVER, cell.fakeWaterBiome);
        assertSame(FakeWaterBiomeTarget.NONE, resolve(column(TerrainType.BADLANDS, cell.height)));
    }

    @Test
    void badlandsOptionSelectsOcean() {
        setOptions(true, false, true);
        Cell cell = column(TerrainType.BADLANDS, context.levels.water(-2));
        assertEquals(Biomes.LUKEWARM_OCEAN, biome(cell), "low badlands must select an ocean biome");
        assertSame(FakeWaterBiomeTarget.OCEAN, cell.fakeWaterBiome);
        assertSame(FakeWaterBiomeTarget.NONE, resolve(column(TerrainType.STEPPE, cell.height)));
    }

    @Test
    void masterSwitchAndWaterlineLeaveOtherColumnsUnmarked() {
        setOptions(true, true, true);
        float limit = context.levels.water - context.preset.fakeWaterBiomes().heightOffset;
        assertSame(FakeWaterBiomeTarget.RIVER, resolve(column(TerrainType.STEPPE, Math.nextDown(limit))));
        assertSame(FakeWaterBiomeTarget.NONE, resolve(column(TerrainType.BADLANDS, limit)));
        assertSame(FakeWaterBiomeTarget.NONE, resolve(column(TerrainType.STEPPE, Math.nextUp(limit))));
        assertSame(FakeWaterBiomeTarget.NONE, resolve(column(TerrainType.FLATS, context.levels.water(-2))));
        setOptions(false, true, true);
        assertSame(FakeWaterBiomeTarget.NONE, resolve(column(TerrainType.BADLANDS, context.levels.water(-2))));
        assertSame(FakeWaterBiomeTarget.NONE, resolve(column(TerrainType.STEPPE, context.levels.water(-2))));
    }

    private void setOptions(boolean enabled, boolean steppe, boolean badlands) {
        var settings = context.preset.fakeWaterBiomes();
        settings.enableFakeWaterBiomes = enabled;
        settings.steppeBelowSeaLevelRiverBiomes = steppe;
        settings.badlandsBelowSeaLevelOceanBiomes = badlands;
        settings.heightOffset = context.levels.unit;
    }

    private static Cell column(Terrain terrain, float height) {
        Cell cell = new Cell();
        cell.terrain = terrain;
        cell.height = height;
        cell.temperature = 0.375F;
        cell.moisture = -0.225F;
        return cell;
    }

    private FakeWaterBiomeTarget resolve(Cell cell) {
        context.generator.getHeightmap().fakeWaterBiomeResolver().apply(cell);
        return cell.fakeWaterBiome;
    }

    private ResourceKey<Biome> biome(Cell cell) {
        var heightmap = context.generator.getHeightmap();
        return overworldBiomes.findValue(Climate.target(
                Field.TEMPERATURE.read(cell, heightmap), Field.MOISTURE.read(cell, heightmap),
                Field.CONTINENT.read(cell, heightmap), Field.EROSION.read(cell, heightmap),
                0.0F, Field.WEIRDNESS.read(cell, heightmap))).unwrapKey().orElseThrow();
    }
}
