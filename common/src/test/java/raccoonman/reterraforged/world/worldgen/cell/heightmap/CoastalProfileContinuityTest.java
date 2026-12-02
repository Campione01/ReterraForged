package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

class CoastalProfileContinuityTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void wetBedSlopeIsContinuousThroughTheWorldGridLine() throws IOException {
        GeneratorContext context = bay();
        try {
            Heightmap map = context.generator.getHeightmap();
            float x = -57008.0F;
            float z = 64145.0F;
            float step = 0.25F;
            float height = bed(map, x, z);
            assertTrue(height > raw(map, x, z) + 5.0F, "the shelf profile still shoals the basin");
            float left = (height - bed(map, x - step, z)) / step;
            float right = (bed(map, x + step, z) - height) / step;
            assertTrue(Math.abs(right - left) < 0.07F, "wet-bed slope change at x=-57008: " + left + " to " + right);
        } finally {
            context.close();
        }
    }

    @Test
    void shallowFallbackFadesIntoTheShoaledBed() throws IOException {
        GeneratorContext context = bay();
        try {
            Heightmap map = context.generator.getHeightmap();
            float x = -56649.0F;
            float deep = 63759.0F;
            float shallow = 63760.0F;
            float water = map.levels().waterY;
            assertTrue(water - raw(map, x, deep) > 2.0F);
            assertTrue(water - raw(map, x, shallow) < 2.0F);
            // At these coordinates 1/64 block exceeds the float coordinate resolution.
            for (int i = 0; i < 6; i++) {
                float mid = (deep + shallow) * 0.5F;
                if (water - raw(map, x, mid) >= 2.0F) deep = mid;
                else shallow = mid;
            }
            float oneSide = bed(map, x, deep);
            float otherSide = bed(map, x, shallow);
            assertTrue(oneSide > raw(map, x, deep) + 0.2F, "the shoaling correction is active");
            assertTrue(Math.abs(oneSide - otherSide) < 0.06F,
                "wet-bed step across the two-block raw depth: " + oneSide + " to " + otherSide);
        } finally {
            context.close();
        }
    }

    @Test
    void submergedShelfDoesNotRetainTheNarrowGridRidge() throws IOException {
        GeneratorContext context = bay();
        try {
            Heightmap map = context.generator.getHeightmap();
            float x = -57008.0F;
            float z = 64160.0F;
            float across = (bed(map, x - 16.0F, z) + bed(map, x + 16.0F, z)) * 0.5F;
            float deviation = bed(map, x, z) - across;
            assertTrue(Math.abs(deviation) < 0.35F, "narrow shelf ridge over a 32-block transect: " + deviation);
        } finally {
            context.close();
        }
    }

    private static GeneratorContext bay() throws IOException {
        Preset preset = bayPreset();
        return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 2, null);
    }

    static Preset bayPreset() throws IOException {
        var json = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, TestContexts.preset()).getOrThrow().getAsJsonObject();
        try (var input = CoastalProfileContinuityTest.class.getResourceAsStream("/gates/islands-d207-terrain.json")) {
            var terrain = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
            terrain.entrySet().forEach(field -> json.add(field.getKey(), field.getValue()));
        }
        Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        preset.island().generationMode = IslandGenerationMode.ENHANCED;
        preset.world().properties.seabedMode = SeabedMode.UNCLAMPED;
        preset.world().properties.shoreProfile = ShoreProfileMode.COASTAL;
        return preset;
    }

    private static float bed(Heightmap map, float x, float z) {
        Cell cell = new Cell();
        map.applyTerrain(cell, x, z);
        return cell.height * map.levels().worldHeight;
    }

    private static float raw(Heightmap map, float x, float z) {
        Cell cell = new Cell();
        map.applyTerrainForFilters(cell, x, z);
        return cell.height * map.levels().worldHeight;
    }
}
