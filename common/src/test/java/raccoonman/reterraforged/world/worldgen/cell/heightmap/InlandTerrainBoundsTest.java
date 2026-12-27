package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;

class InlandTerrainBoundsTest {
	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void certifiesAnActiveSubmergedIslandShelfAndRejectsRaisedIslandColumns(boolean outline) {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        var levels = new Levels(256, 63);
        var settings = preset.island();
        settings.islandDensity = 0.9F;
        if (outline) settings.generationMode = IslandGenerationMode.ENHANCED;
		var archipelago = new ArchipelagoPopulator(settings, levels, preset.world().controlPoints, 42, outline);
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
                long boxX = NoiseRange.point(x), boxZ = NoiseRange.point(z);
                boolean submerged = archipelago.remainsSubmerged(boxX, boxZ, floor, levels.water, true);
                if (cell.height > levels.water) {
                    assertFalse(submerged, "raised island at " + x + "," + z);
                    island = true;
                } else if (submerged) {
                    assertFalse(archipelago.inactive(boxX, boxZ), "the proof must include a nonzero shape mask");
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
    void boundsSubmergedFilterInputsWithoutCertifyingDryLand() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.legacyTerrain(TestContexts.preset(), 8);
        preset.world().properties.seaLevel = 65;
        preset.world().continent.continentSkipping = 0;
        preset.terrain().general.crossFadeRegionBorders = false;
        preset.island().enableArchipelago = false;
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 2, null);
        try {
            var map = context.generator.getHeightmap();
            var cell = new Cell();
            for (int z = -8192; z <= 8192; z += 97) {
                for (int x = -8192; x <= 8192; x += 113) {
                    float edge = map.continent().getEdgeValue(x, z);
                    if (!(edge > map.controlPoints().shallowOcean && edge < map.controlPoints().coast)) continue;
                    map.applyTerrainForFilters(cell.reset(), x, z);
                    if (!(cell.height < map.levels().water)
                            || !InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x + 2, z + 2)) continue;
                    assertFalse(InlandTerrainBounds.provesDryLand(map, x, z, x + 2, z + 2));
                    for (int j = z; j < z + 2; j++) for (int i = x; i < x + 2; i++) {
                        map.applyTerrainForFilters(cell.reset(), i, j);
                        assertTrue(cell.height >= 0 && cell.height <= 32 && Float.isFinite(cell.terrainRegionEdge),
                            "filter input at " + i + "," + j);
                    }
                    assertFalse(InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x, z + 2));
                    assertFalse(InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x + 2, z - 1));
                    var atLimit = TestContexts.legacyTerrain(preset.copy(), 16);
                    var other = GeneratorContext.makeUncached(atLimit, TestContexts.noise(atLimit), 42, 3, 1, 2, null);
                    try {
                        var deep = other.generator.getHeightmap();
                        assertEquals(deep.levels().water * 0.25F, deep.shoreDepth());
                        assertFalse(InlandTerrainBounds.provesFilterInputEnvelope(deep, x, z, x + 2, z + 2));
                    } finally {
                        other.close();
                    }
                    int waterY = map.levels().waterY;
                    try {
                        map.levels().waterY = waterY + 1;
                        assertFalse(InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x + 2, z + 2));
                    } finally {
                        map.levels().waterY = waterY;
                    }
                    return;
                }
            }
            fail("no submerged shore blend had bounded filter inputs");
        } finally {
            context.close();
        }
    }

    @Test
    void dryLandAboveTheNormalizedFilterLimitNeedsExactInputs() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.world().continent.continentSkipping = 0;
        preset.terrain().general.crossFadeRegionBorders = false;
        preset.terrain().mountains.baseScale = 256;
        preset.terrain().steppe.baseScale = 256;
        preset.island().enableArchipelago = false;
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 2, null);
        try {
            var map = context.generator.getHeightmap();
            var cell = new Cell();
            for (int z = -8192; z <= 8192; z += 512) {
                for (int x = -8192; x <= 8192; x += 512) {
                    map.applyTerrainForFilters(cell.reset(), x, z);
                    if (!(cell.height > 32 && Float.isFinite(cell.height))
                            || !InlandTerrainBounds.provesDryLand(map, x, z, x + 1, z + 1)) continue;
                    assertFalse(InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x + 1, z + 1));
                    return;
                }
            }
            fail("no certified dry column exceeded the filter input limit");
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
                    assertTrue(InlandTerrainBounds.provesFilterInputEnvelope(nativeMap, x, z, x + size, z + size));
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
                    assertFalse(InlandTerrainBounds.provesFilterInputEnvelope(changed, x, z, x + size, z + size));
                    assertEquals(null, InlandTerrainBounds.oceanFor(changed));
                    return;
                }
            }
            fail("no native dry rectangle was certified");
        } finally {
            context.close();
        }
    }

    private enum Land { SHARP_BORDERS, CROSS_FADE, CROSS_FADE_OF_SCALED_MIXTURES, REGIONAL_RELIEF }

    @ParameterizedTest
    @EnumSource(Land.class)
    void everyExactColumnLiesWithinTheProvedBounds(Land kind) {
        TestContexts.bootstrapMinecraft();
        boolean scaled = kind == Land.CROSS_FADE_OF_SCALED_MIXTURES || kind == Land.REGIONAL_RELIEF;
        var preset = scaled ? TestContexts.withRules(TestContexts.preset(), WorldRules.MIXTURE_SCALES) : TestContexts.preset();
        preset.world().continent.continentSkipping = 0;
        preset.terrain().general.crossFadeRegionBorders = kind != Land.SHARP_BORDERS;
		if (kind == Land.REGIONAL_RELIEF) {
			preset.terrain().general.extendedRelief = true;
			// Keep the same island settings as the scaled mixture case for the land proof count.
			// Extended shelves with nonzero masks have a separate refusal test in EnhancedIslandsTest.
			preset.terrain().general.regionalMountainVariation = 1.0F;
		}
        if (scaled) {
            // This rule gives the mixtures of two landforms the scales of both.
            var terrain = preset.terrain();
            float scale = 0.9F;
            for (var landform : List.of(terrain.steppe, terrain.plains, terrain.hills, terrain.dales, terrain.torridonian, terrain.plateau, terrain.badlands)) {
                landform.baseScale = scale;
                landform.verticalScale = 2 * scale;
                scale += 0.1F;
            }
            terrain.steppe.horizontalScale = terrain.dales.horizontalScale = 0.12F;
        }
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 2, null);
        try {
            var map = context.generator.getHeightmap();
            var query = InlandTerrainBounds.newQuery(map);
            float water = map.levels().water;
            var cell = new Cell.GeometrySample();
            var filterInput = new Cell();
            int[] answers = new int[InlandTerrainBounds.Decision.values().length];
            int betweenRegions = 0, mixtures = 0, dry = 0, enveloped = 0;
            for (int k = 0; k < 6000; k++) {
                int side = 4 << k % 4, x = k * 7919 % 32768 - 16384 & -32, z = k * 104729 % 32768 - 16384 & -32;
                var decision = query.waterline(x, z, side);
                answers[decision.ordinal()]++;
                boolean certified = InlandTerrainBounds.provesDryLand(map, x, z, x + side, z + side);
                boolean envelope = InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x + side, z + side);
                if (certified) dry++;
                if (envelope) enveloped++;
                if (!decision.proved() && !certified && !envelope) continue;
                boolean land = decision == InlandTerrainBounds.Decision.LAND;
                for (int j = 0; j < 16; j++) {
                    int bx = x + j % 4 * (side - 1) / 3, bz = z + j / 4 * (side - 1) / 3;
                    String column = side + " blocks, column " + bx + "," + bz;
                    map.applyLatticeTerrain(cell.reset(), bx, bz);
                    float height = cell.height;
                    if (decision.proved()) assertEquals(land, height > water && cell.continentEdge > map.controlPoints().shallowOcean, column);
                    // A limit just past the column is refused exactly when the bound reaches the column.
                    if (land) assertFalse(query.provedWithin(Math.nextUp(height), Float.POSITIVE_INFINITY)
                        || query.provedWithin(Float.NEGATIVE_INFINITY, Math.nextDown(height)), column);
                    if (land && j == 0 && cell.terrainRegionEdge < 0.5F) {
                        betweenRegions++;
                        if (cell.terrain.getName().contains("-")) mixtures++;
                    }
                    if (certified) assertTrue(height > water, column);
                    if (envelope) {
                        map.applyTerrainForFilters(filterInput.reset(), bx, bz);
                        assertTrue(filterInput.height >= 0 && filterInput.height <= 32 && Float.isFinite(filterInput.terrainRegionEdge), column);
                    }
                }
            }
            String counts = Arrays.toString(answers) + " answers, " + betweenRegions + " between regions, " + mixtures + " of them mixtures, " + dry + " dry, "
                + enveloped + " enveloped";
            int proved = answers[InlandTerrainBounds.Decision.WATER.ordinal()] + answers[InlandTerrainBounds.Decision.LAND.ordinal()];
            assertTrue(proved > 4500 && betweenRegions > 100 && mixtures > 50 && dry > 1000 && enveloped > 1000, counts);
        } finally {
            context.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWarmQueryMakesNoObjects(boolean crossFade) {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.terrain().general.crossFadeRegionBorders = crossFade;
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 1, 2, null);
        try {
            var query = InlandTerrainBounds.newQuery(context.generator.getHeightmap());
            var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
            int[] answers = new int[InlandTerrainBounds.Decision.values().length];
            // The first walk also makes the recipe bounds of the map.
            for (int walk = 0, squares = 0; walk < 2; walk++) {
                long before = threads.getCurrentThreadAllocatedBytes();
                for (int z = -16384; z < 16384; z += 1056) for (int x = -16384; x < 16384; x += 1056) {
                    answers[query.waterline(x, z, 32).ordinal()]++;
                    for (int half = 0; half < 4; half++) {
                        answers[query.waterline(x + 16 * (half & 1), z + 8 * (half & 2), 16).ordinal()]++;
                        answers[query.waterline(x + 16 * (half & 1), z + 8 * (half & 2), 8).ordinal()]++;
                        squares += 2;
                    }
                }
                long made = threads.getCurrentThreadAllocatedBytes() - before;
                if (walk == 1) assertTrue(made < squares, made + " bytes for " + squares + " squares");
            }
            assertTrue(answers[InlandTerrainBounds.Decision.WATER.ordinal()] > 0 && answers[InlandTerrainBounds.Decision.LAND.ordinal()] > 0,
                "squares of both kinds");
        } finally {
            context.close();
        }
    }
}
