package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;

class InlandTerrainBoundsTest {
    @Test
    void certifiesAnActiveSubmergedIslandShelfAndRejectsRaisedIslandColumns() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        var levels = new Levels(256, 63);
        var settings = preset.island();
        settings.islandDensity = 0.9F;
        var archipelago = new ArchipelagoPopulator(settings, levels, preset.world().controlPoints, 42);
        float floor = levels.water(-20);
        boolean shelf = false, island = false;
        var cell = new Cell.GeometrySample();
        for (int z = -4096; z <= 4096; z += 41) {
            for (int x = -4096; x <= 4096; x += 37) {
                cell.reset();
                cell.height = floor;
                cell.terrain = TerrainType.DEEP_OCEAN;
                archipelago.apply(cell, x, z);
                if (cell.height == floor) continue;
                var box = new NoiseRange.Box(NoiseRange.point(x), NoiseRange.point(z));
                boolean submerged = archipelago.remainsSubmerged(box, floor, levels.water, true);
                if (cell.height > levels.water) {
                    assertFalse(submerged, "raised island at " + x + "," + z);
                    island = true;
                } else if (submerged) {
                    assertFalse(archipelago.inactive(box), "the proof must include a nonzero shape mask");
                    shelf = true;
                }
                if (shelf && island) return;
            }
        }
        fail("expected an active submerged shelf and a raised island");
    }

    @Test
    void provesActualContinentalShelfRectanglesBeyondTheDeepFloor() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.world().continent.continentSkipping = 0;
        preset.island().enableArchipelago = false;
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 2, null);
        try {
            var map = context.generator.getHeightmap();
            var cell = new Cell.GeometrySample();
            for (int z = -8192; z <= 8192; z += 97) {
                for (int x = -8192; x <= 8192; x += 113) {
                    float edge = map.continent().getEdgeValue(x, z);
                    if (!(edge > map.controlPoints().deepOcean && edge < map.controlPoints().shallowOcean)
                            || !InlandTerrainBounds.oceanFor(map).submerged(x, z, x + 8, z + 8)) continue;
                    for (int j = z; j < z + 8; j++) for (int i = x; i < x + 8; i++) {
                        map.applyLatticeTerrain(cell.reset(), i, j);
                        assertTrue(Float.isFinite(cell.height) && cell.height <= map.levels().water, "column " + i + "," + j);
                    }
                    return;
                }
            }
            fail("no shallow continental shelf was certified");
        } finally {
            context.close();
        }
    }

    @Test
    void provesDryCoastToLandBlendsBelowTheInlandEndpoint() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.world().continent.continentSkipping = 0;
        preset.terrain().general.crossFadeRegionBorders = false;
        preset.island().enableArchipelago = false;
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 2, null);
        try {
            var map = context.generator.getHeightmap();
            var cell = new Cell.GeometrySample();
            for (int z = -8192; z <= 8192; z += 97) {
                for (int x = -8192; x <= 8192; x += 113) {
                    float edge = map.continent().getEdgeValue(x, z);
                    if (!(edge > map.controlPoints().coast && edge < map.controlPoints().inland)
                            || !InlandTerrainBounds.provesDryLand(map, x, z, x + 8, z + 8)) continue;
                    for (int j = z; j < z + 8; j++) for (int i = x; i < x + 8; i++) {
                        map.applyLatticeTerrain(cell.reset(), i, j);
                        assertTrue(Float.isFinite(cell.height) && cell.height > map.levels().water
                            && cell.continentEdge > map.controlPoints().shallowOcean, "column " + i + "," + j);
                    }
                    return;
                }
            }
            fail("no dry coast-to-land blend was certified");
        } finally {
            context.close();
        }
    }

    @Test
    void aNativeDryRectangleCannotCertifyAReplacementWithOneWetInteriorColumn() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.world().continent.continentSkipping = 0;
        preset.terrain().general.crossFadeRegionBorders = false;
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 2, null);
        try {
            var nativeMap = context.generator.getHeightmap();
            final int size = 16;
            for (int z = -8192; z <= 8192; z += 512) {
                for (int x = -8192; x <= 8192; x += 512) {
                    if (!InlandTerrainBounds.provesDryLand(nativeMap, x, z, x + size, z + size)) continue;
                    int holeX = x + 5, holeZ = z + 9;
                    var cell = new Cell.GeometrySample();
                    for (int j = z; j < z + size; j++) {
                        for (int i = x; i < x + size; i++) {
                            nativeMap.applyTerrainAboveWater(cell.reset(), i, j);
                            assertTrue(Float.isFinite(cell.height) && cell.height > nativeMap.levels().water
                                && cell.continentEdge > nativeMap.controlPoints().shallowOcean, "column " + i + "," + j);
                        }
                    }
                    CellPopulator withHole = (sample, sx, sz) -> {
                        nativeMap.terrain().apply(sample, sx, sz);
                        if (sx == holeX * nativeMap.terrainFrequency() && sz == holeZ * nativeMap.terrainFrequency()) {
                            sample.height = nativeMap.levels().water;
                        }
                    };
                    var changed = new Heightmap(withHole, nativeMap.region(), nativeMap.continent(), nativeMap.climate(),
                        nativeMap.levels(), nativeMap.controlPoints(), nativeMap.terrainFrequency(), nativeMap.beachNoise(),
                        nativeMap.fakeWaterBiomeResolver(), nativeMap.skipsIslandRivers(), nativeMap.shoreDepth(),
                        nativeMap.unclampedSeabed(), nativeMap.coastalProfile(), nativeMap.oceanCoverage());
                    changed.applyTerrainAboveWater(cell.reset(), holeX, holeZ);
                    assertEquals(changed.levels().water, cell.height);
                    assertFalse(InlandTerrainBounds.provesDryLand(changed, x, z, x + size, z + size));
                    assertEquals(null, InlandTerrainBounds.oceanFor(changed));
                    return;
                }
            }
            fail("no native dry rectangle was certified");
        } finally {
            context.close();
        }
    }
}
