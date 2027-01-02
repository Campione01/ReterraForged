package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.function.DoublePredicate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.MountainFoot;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineForm;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class MountainFootTest {
    @BeforeAll static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test void onlyHeightEasesAndTheTwoBoundsContainTheWholeFoot() {
        CellPopulator plain = (cell, x, z) -> cell.height = cell.erosion = cell.weirdness = 0.25F;
        CellPopulator chain = (cell, x, z) -> cell.height = cell.erosion = cell.weirdness = 2.75F;
        var control = Noises.constant(0.33125F);
        var eased = new Blender(control, plain, chain, 0.3F, 0.8F, 0.575F, true);
        var old = new Blender(control, plain, chain, 0.3F, 0.8F, 0.575F);
        Cell a = new Cell(), b = new Cell();
        eased.apply(a, 0, 0);
        old.apply(b, 0, 0);
        assertEquals(0.25F + 2.5F * 0.046875F, a.height);
        assertEquals(0.25F + 2.5F * 0.0625F, b.height);
        assertEquals(b.erosion, a.erosion);
        assertEquals(b.weirdness, a.weirdness);
        for (int i = -1; i <= 33; i++) {
            float lo = 0.3F + i / 512F, hi = lo + 3 / 512F;
            var weights = eased.heightWeights(new AffineForm().range(lo, hi).map(0.3F, 0.8F, 0.5F));
            long bounds = eased.heightBounds(NoiseRange.point(0.25F), NoiseRange.point(2.75F), NoiseRange.of(lo, hi));
            assertTrue(NoiseRange.finite(bounds) && weights.finite());
            for (int j = 0; j <= 256; j++) {
                float t = Math.max(0, (NoiseUtil.lerp(lo, hi, j / 256F) - 0.3F) / 0.5F);
                float u = Math.min(1, 8 * t);
                float w = eased.heightWeight(t);
                assertEquals(t * u * (2 - u), w, 2 * Math.ulp(w));
                assertEquals(t, old.heightWeight(t));
                assertTrue(weights.lo() <= w && w <= weights.hi());
                float y = NoiseUtil.lerp(0.25F, 2.75F, w);
                assertTrue(NoiseRange.lo(bounds) <= y && y <= NoiseRange.hi(bounds));
            }
        }
    }

    @Test void aChangeOfSecondSiteKeepsTheSelectorButRoundsTheHeight() {
        CellPopulator plain = (cell, x, z) -> cell.height = cell.erosion = 0.25F;
        CellPopulator mountain = (cell, x, z) -> cell.height = cell.erosion = 4.0F;
        var linear = MountainFoot.chain(42, 43, 1000, 5, false, plain, mountain);
        var soft = MountainFoot.chain(42, 43, 1000, 5, true, plain, mountain);
        var profile = soft.mountainFoot();
        var warp = profile.warp();
        Cell a = new Cell(), b = new Cell();
        int turns = 0;
        for (int i = -47312; i <= -47184; i++) {
            float x = i * 0.2F, z = -35864 * 0.2F;
            long pair = profile.sample(warp.getX(x, z, 0), warp.getZ(x, z, 0));
            float s = linear.censusControl().compute(x, z, 0);
            assertEquals(s, MountainFoot.control(pair));
            linear.apply(a, x, z);
            soft.apply(b, x, z);
            assertEquals(a.erosion, b.erosion);
            if (MountainFoot.turn(pair) > 0) {
                assertTrue(b.height < a.height);
                turns++;
            }
        }
        assertTrue(turns > 0);
        for (int i = 0; i <= 256; i++) {
            float t = i / 1024F;
            var interval = soft.heightWeights(new AffineForm().point(t));
            float s = 0.3F + t * 0.5F;
            long bounds = soft.heightBounds(NoiseRange.point(0.25F), NoiseRange.of(0, 5), NoiseRange.point(s));
            for (float turn : new float[] { 0, 1.0F / 64 }) {
                float last = 0;
                for (int m = 0; m <= 80; m++) {
                    float high = m / 16F;
                    float w = soft.heightWeight(t, turn, high, -9452, -7173);
                    assertTrue(w >= last && w >= interval.lo() && w <= interval.hi());
                    assertTrue(w >= soft.heightWeight(Math.max(0, t - 1 / 1024F), turn, high, -9452, -7173));
                    float y = NoiseUtil.lerp(0.25F, high, w);
                    assertTrue(NoiseRange.lo(bounds) <= y && y <= NoiseRange.hi(bounds));
                    last = w;
                }
            }
        }
    }

    @Test void aNativeTileAcrossTheStandardFootAgreesWithPointBatchAndCensus() {
        nativeFoot(1, -57918, -21088);
    }

    @Test void aNativeTileAcrossTheWideTurnAgreesWithPointBatchAndCensus() {
        nativeFoot(5, -47258, -35864);
    }

    private static void nativeFoot(int scale, int x0, int z0) {
        var preset = Presets.makeRTFDefault().forNewWorld();
        if (scale > 1) {
            // The wide turn is inland with X's continent. Merely stretching
            // the terrain recipes leaves this tile offshore on Standard.
            preset.world().continent = new WorldSettings.Continent(ContinentType.MULTI_IMPROVED,
                DistanceFunction.NATURAL, 10000, 0.7F, 0.38065326F, 0.5232412F, 6, 0.32F, 5.2F);
            var general = preset.terrain().general;
            general.terrainSeedOffset = 0;
            general.terrainRegionSize = 3442;
            general.globalHorizontalScale = scale;
            general.legacyMountainScaling = true;
        }
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 4, null);
        var map = context.generator.getHeightmap();
        var filters = new WorldFilters(context) {
            int compared;

            @Override public void apply(Tile tile, boolean optional, Runnable finish) {
                // Inspect the actual tile after rivers and climate, before erosion moves any material.
                var batch = map.terrainBatch(256);
                var cells = new Cell[256];
                Arrays.setAll(cells, i -> new Cell());
                var point = new Cell();
                float[] x = new float[256], z = new float[256];
                for (int j = 0; j < 128; j += 16) for (int i = 0; i < 128; i += 16) {
                    for (int p = 0; p < 256; p++) {
                        x[p] = tile.getBlockX() + i + p % 16;
                        z[p] = tile.getBlockZ() + j + p / 16;
                        cells[p].reset();
                    }
                    batch.chunkFilters(cells, x, z);
                    Rivermap rivers = null;
                    for (int p = 0; p < 256; p++) {
                        map.applyTerrainForFilters(point.reset(), x[p], z[p]);
                        assertEquals(point.height, cells[p].height);
                        rivers = Rivermap.get(point, rivers, map);
                        map.applyRivers(point, x[p], z[p], rivers);
                        map.applyClimate(point, x[p], z[p], true);
                        assertEquals(point.height, tile.lookup((int) x[p], (int) z[p]).height);
                        compared++;
                    }
                }
                super.apply(tile, optional, finish);
            }
        };
        try {
            var generator = new TileGenerator(map, filters, 3, 1, 4);
            generator.setExecutor(Runnable::run);
            try (var tile = generator.generate(x0 >> 7, z0 >> 7).join()) {
                assertEquals(128 * 128, filters.compared);
                assertTrue(denseBoxes(map, tile.getBlockX(), tile.getBlockZ()).land > 0);
            }
        } finally {
            filters.close();
            context.close();
        }
    }

    @Test void aLargeConeIsPartOfWhatTheCensusProves() {
        var preset = Presets.makeRTFDefault().forNewWorld();
        var settings = preset.terrain().stratovolcano;
        settings.chance = settings.oceanicChance = settings.activeCraterChance = 1;
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 4, null);
        try {
            var map = context.generator.getHeightmap();
            var points = map.controlPoints();
            var sea = vent(map, edge -> edge < points.deepOcean);
            var inland = vent(map, edge -> edge > points.inland);
            // Bare rock high above a former deep sea.
            var summit = new Cell.GeometrySample();
            map.applyLatticeTerrain(summit, sea.x() + 3 * sea.rim(), sea.z());
            assertTrue(summit.height > map.levels().water(50));
            denseBoxes(map, Math.round(sea.x() + 3 * sea.rim()) & -32, sea.z() & -32);
            assertTrue(denseBoxes(map, Math.round(inland.x() + 3 * inland.rim()) & -32, inland.z() & -32).land > 0);
            int x = sea.x() & -32, z = sea.z() & -32;
            while (map.volcanoes().intersects(x, z, x + 128, z + 128)) x += 128;
            assertTrue(denseBoxes(map, x, z).water > 0, "open water beside the cone");
        } finally {
            context.close();
        }
    }

    private static VolcanoField.Vent vent(Heightmap map, DoublePredicate edge) {
        for (int z = -60000; z <= 60000; z += 2000) for (int x = -60000; x <= 60000; x += 2000) {
            var vent = map.volcanoes().liveNear(x, z, 1000);
            if (vent != null && edge.test(map.continent().getEdgeValue(vent.x(), vent.z()))) return vent;
        }
        throw new AssertionError("no such vent");
    }

    private record Proved(int land, int water) {}

    /** Counts columns, one for each proved box that holds them. */
    private static Proved denseBoxes(Heightmap map, int x0, int z0) {
        var query = InlandTerrainBounds.newQuery(map);
        var point = new Cell.GeometrySample();
        int proved = 0, wet = 0;
        for (int side = 32; side >= 4; side /= 2) {
            for (int z = z0; z < z0 + 128; z += side) for (int x = x0; x < x0 + 128; x += side) {
                var decision = query.waterline(x, z, side);
                if (!decision.proved()) continue;
                for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
                    map.applyLatticeTerrain(point.reset(), x + i, z + j);
                    boolean land = point.height > map.levels().water && point.continentEdge > map.controlPoints().shallowOcean;
                    if (land != (decision == InlandTerrainBounds.Decision.LAND)) {
                        fail(decision + " over " + side + " blocks at " + x + "," + z + ", but the ground is "
                            + (point.height - map.levels().water) * map.levels().worldHeight + " above the sea");
                    }
                    if (!land) wet++;
                    if (land) {
                        assertFalse(query.provedWithin(Math.nextUp(point.height), Float.POSITIVE_INFINITY));
                        assertFalse(query.provedWithin(Float.NEGATIVE_INFINITY, Math.nextDown(point.height)));
                        proved++;
                    }
                }
            }
        }
        return new Proved(proved, wet);
    }
}
