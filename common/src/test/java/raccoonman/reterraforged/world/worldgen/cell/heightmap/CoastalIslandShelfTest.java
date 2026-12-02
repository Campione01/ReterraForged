package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

class CoastalIslandShelfTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    // One-block neighbours at the outer island footprint, two witnesses per census seed.
    @ParameterizedTest
    @CsvSource({
        "42, 28864, -38656, 28865, -38656",
        "42, -11520, 43456, -11520, 43457",
        "-1371640137, -39168, 31808, -39167, 31808",
        "-1371640137, -16576, 22336, -16576, 22337",
        "-39796458, 52096, -43456, 52097, -43456",
        "-39796458, -30656, 49728, -30656, 49729"
    })
    void offshoreIslandFootprintKeepsItsDeepBed(int seed, int x0, int z0, int x1, int z1) throws IOException {
        Preset active = CoastalProfileContinuityTest.bayPreset();
        Preset unshaped = active.copy();
        unshaped.world().properties.shoreProfile = ShoreProfileMode.OFF;
        GeneratorContext shapedContext = context(active, seed);
        GeneratorContext unshapedContext = context(unshaped, seed);
        try {
            Heightmap map = shapedContext.generator.getHeightmap();
            assertEquals(0.0F, map.continent().getEdgeValue(x0, z0), "first column's continental generator");
            assertEquals(0.0F, map.continent().getEdgeValue(x1, z1), "second column's continental generator");
            Heights direct = directHeights(shapedContext, x0, z0, x1, z1);
            Heights directReference = directHeights(unshapedContext, x0, z0, x1, z1);
            Heights tile = tileHeights(shapedContext, x0, z0, x1, z1);
            Heights tileReference = tileHeights(unshapedContext, x0, z0, x1, z1);
            assertAll(
                () -> assertTrue(direct.step() <= 8.0F, "direct step exceeds eight blocks: " + direct),
                () -> assertTrue(direct.noRiseFrom(directReference), "direct deep floor rose: " + directReference + " to " + direct),
                () -> assertTrue(tile.step() <= 8.0F, "tile step exceeds eight blocks: " + tile),
                () -> assertTrue(tile.noRiseFrom(tileReference), "tile deep floor rose: " + tileReference + " to " + tile)
            );
        } finally {
            shapedContext.close();
            unshapedContext.close();
        }
    }

    private static GeneratorContext context(Preset preset, int seed) {
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed,
            TestContexts.TILE_SIZE, 2, TestContexts.BATCH_COUNT, null);
        context.generator.setExecutor(Runnable::run);
        return context;
    }

    private static Heights directHeights(GeneratorContext context, int x0, int z0, int x1, int z1) {
        var map = context.generator.getHeightmap();
        var first = new Cell();
        var second = new Cell();
        map.applyTerrain(first, x0, z0);
        map.applyTerrain(second, x1, z1);
        float scale = map.levels().worldHeight;
        return new Heights(first.height * scale, second.height * scale);
    }

    private static Heights tileHeights(GeneratorContext context, int x0, int z0, int x1, int z1) {
        int shift = TestContexts.TILE_SIZE + 4;
        int tileX = x0 >> shift;
        int tileZ = z0 >> shift;
        assertEquals(tileX, x1 >> shift);
        assertEquals(tileZ, z1 >> shift);
        try (Tile tile = context.generator.generate(tileX, tileZ).join()) {
            float scale = context.generator.getHeightmap().levels().worldHeight;
            return new Heights(tile.lookup(x0, z0).height * scale, tile.lookup(x1, z1).height * scale);
        }
    }

    private record Heights(float first, float second) {
        float step() {
            return Math.abs(this.first - this.second);
        }

        boolean noRiseFrom(Heights reference) {
            return this.first <= reference.first + 0.0001F && this.second <= reference.second + 0.0001F;
        }
    }
}
