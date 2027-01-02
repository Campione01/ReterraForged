package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper2;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper3;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.AdvancedContinentGenerator;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.module.CensusNoiseBatch;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class CensusTerrainBatchTest {
    private final Field[] cellFields = Arrays.stream(Cell.class.getFields())
            .filter(field -> !Modifier.isStatic(field.getModifiers())).toArray(Field[]::new);

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void bothContinentAxesUseTheWideSixthOctaveFromRulesNine() {
        for (int rules : new int[] {8, 9}) {
            var preset = TestContexts.withRules(TestContexts.preset(), rules);
            var settings = preset.world().continent;
            settings.continentType = ContinentType.MULTI_IMPROVED;
            settings.continentScale = 100;
            settings.continentNoiseOctaves = 6;
            settings.continentNoiseLacunarity = 10;
            settings.continentNoiseGain = 0.5F;
            settings.continentSkipping = settings.continentSizeVariance = 0;
            var world = context(preset, 0);
            try {
                var continent = (AdvancedContinentGenerator) world.generator.getHeightmap().continent();
                var warp = continent.censusWarp();
                float x = 13_500_000F;
                float wx = warp.getX(x, 0, 0), wz = warp.getZ(x, 0, 0);
                var cell = new Cell();
                continent.apply(cell, x, 0);
                if (rules == 8) {
                    assertTrue(Float.isNaN(wx));
                    assertTrue(Float.isNaN(wz));
                    assertEquals(-1, cell.continentCellX);
                    assertEquals(-1, cell.continentCellZ);
                } else {
                    assertTrue(Float.isFinite(wx));
                    assertTrue(Float.isFinite(wz));
                    assertTrue(Math.abs(cell.continentCellX - 33_750) <= 2);
                    assertTrue(Math.abs(cell.continentCellZ) <= 2);
                    float[] u = new float[1], v = new float[1];
                    new CensusNoiseBatch(1).warp(warp, new float[] {x}, new float[] {0}, 0, 1, u, v);
                    assertEquals(wx, u[0]);
                    assertEquals(wz, v[0]);
                }
            } finally {
                world.close();
            }
        }
    }

	@Test
	void enhancedOutlineMatchesSinglePoints() throws Exception {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.ISLAND_OUTLINE);
		preset.island().enableArchipelago = true;
		preset.island().generationMode = IslandGenerationMode.ENHANCED;
		preset.island().islandDensity = 0.9F;
		var cells = compareNative(preset);
		assertTrue(Arrays.stream(cells).anyMatch(cell -> IslandGenerationPolicy.isIslandTerrain(cell.terrain)));
	}

	@Test
	void mountainProfilesMatchSinglePointsWithBothScaleConventions() throws Exception {
		for (float variation : new float[] {0.5F, 1.0F}) {
			for (boolean legacy : new boolean[] {false, true}) {
				var preset = TestContexts.preset().forNewWorld();
				preset.terrain().general.regionalMountainVariation = variation;
				preset.terrain().general.legacyMountainScaling = legacy;
				compareNative(preset);
			}
		}
	}

	@Test
	void extendedReliefMatchesSinglePointsAcrossRegionBorders() throws Exception {
		for (boolean fade : new boolean[] {false, true}) {
			var preset = TestContexts.preset().forNewWorld();
			preset.world().properties.worldHeight = 128;
			preset.island().enableArchipelago = true;
			preset.island().islandDensity = 0.9F;
			var general = preset.terrain().general;
			general.extendedRelief = true;
			general.crossFadeRegionBorders = fade;
			general.regionalMountainVariation = 1.0F;
			compareNative(preset);
		}
	}

	@Test
	void zeroShelfWithoutMarineSeedsKeepsTheScalarCoastalHeights() throws Exception {
		var preset = TestContexts.preset().forNewWorld();
		preset.terrain().general.crossFadeRegionBorders = true;
		preset.world().properties.shoreProfile = ShoreProfileMode.COASTAL;
		preset.island().enableArchipelago = true;
		preset.island().generationMode = IslandGenerationMode.ENHANCED;
		var points = preset.world().controlPoints;
		points.deepOcean = points.shallowOcean = points.islandCoast = points.islandInland = 0;
		var oracle = context(preset, 29);
		try {
			var map = oracle.generator.getHeightmap();
			assertTrue(InlandTerrainBounds.noMarineSeeds(map));
			map.controlPoints().islandCoast = 0.2F;
			assertFalse(InlandTerrainBounds.noMarineSeeds(map));
			map.controlPoints().islandCoast = 0;
		} finally {
			oracle.close();
		}
		compareNative(preset);
	}

	@Test
	void ownerTerrainMatchesSinglePoints() throws Exception {
		var file = System.getenv("RTF_OWNER_PRESET");
		org.junit.jupiter.api.Assumptions.assumeTrue(file != null && !file.isBlank());
		var json = JsonParser.parseString(Files.readString(Path.of(file)));
		compareNative(Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow());
	}

	@Test
	void stretchedLandAndShelfMatchThePointSampler() throws Exception {
		var preset = TestContexts.preset().forNewWorld();
		preset.terrain().general.globalHorizontalScale = 4;
		preset.terrain().general.extendedRelief = true;
		preset.terrain().general.regionalMountainVariation = 0.5F;
		preset.terrain().mountains.horizontalScale = 2.0F;
		preset.terrain().volcano.horizontalScale = 2.0F;
		preset.island().enableArchipelago = true;
		preset.island().generationMode = IslandGenerationMode.ENHANCED;
		preset.island().islandSize = 400;
		preset.island().islandDensity = 0.9F;
		assertTrue(preset.subOctaveDetailEnabled());
		compareNative(preset);
	}

	private Cell[] compareNative(Preset preset) throws IllegalAccessException {
		var oracle = context(preset, 29);
		var world = context(preset.copy(), 29);
		try {
			var x = new float[256];
			var z = new float[256];
			for (int i = 0; i < x.length; i++) {
				x[i] = -32013 + (i % 16) * 4319;
				z[i] = -31283 + (i / 16) * 4001;
			}
			var batch = new TerrainBatch(world.generator.getHeightmap(), 256, true);
			var point = oracle.generator.getHeightmap();
			var geometry = compare(point, batch, x, z, 256, true);
			assertEquals(0, batch.scalarColumns());
			var cells = compare(point, batch, x, z, 256, false);
			assertEquals(0, batch.scalarColumns());
			// Shore shaping only changes submerged ground. The worker chooses the same cell type as the point oracle.
			var scratch = new Cell[x.length];
			Arrays.setAll(scratch, i -> new Cell());
			batch.placement(scratch, x, z, x.length);
			for (int i = 0; i < x.length; i++) {
				assertEquals(Float.floatToRawIntBits(cells[i].height), Float.floatToRawIntBits(scratch[i].height));
				assertEquals(Float.floatToRawIntBits(cells[i].terrainRegionEdge), Float.floatToRawIntBits(scratch[i].terrainRegionEdge));
				assertEquals(cells[i].terrain, scratch[i].terrain);
			}
			Arrays.setAll(scratch, i -> point.coastalProfile() == null ? new Cell() : new Cell.GeometrySample());
			var dry = new boolean[x.length];
			Arrays.fill(dry, true);
			batch.ownership(scratch, x, z, dry.length, dry);
			for (int i = 0; i < dry.length; i++) {
				var sample = point.coastalProfile() == null ? cells[i] : geometry[i];
				assertEquals(sample.continentEdge > point.controlPoints().shallowOcean && sample.height > point.levels().water,
					dry[i], "ownership at " + x[i] + "," + z[i]);
			}
			return cells;
		} finally {
			world.close();
			oracle.close();
		}
	}

    @Test
    void sharedGroundCacheAcrossShiftedSeedsMatchesPointSampling() {
        var pointMap = inlandHeightmap();
        var batch = new CensusTerrainBatch(inlandHeightmap(), 256);
        var cells = new Cell[256];
        var x = new float[256];
        var z = new float[256];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = new Cell.GeometrySample();
            x[i] = i % 16;
            z[i] = i / 16;
        }
        batch.lattice(cells, x, z, cells.length);
        var point = new Cell.GeometrySample();
        for (int i = 0; i < cells.length; i++) {
            pointMap.applyLatticeTerrain(point.reset(), x[i], z[i]);
            assertEquals(Float.floatToRawIntBits(point.height), Float.floatToRawIntBits(cells[i].height),
                    "ground at " + x[i] + "," + z[i]);
        }
    }

    @Test
    void latticeShapesTheBayWhileFiltersKeepTheOriginalBed() throws Exception {
        var preset = CoastalProfileContinuityTest.bayPreset();
        var oracle = context(preset, 42);
        var world = context(preset.copy(), 42);
        try {
            var point = oracle.generator.getHeightmap();
            var batch = world.generator.getHeightmap().terrainBatch(256);
            var x = new float[256];
            var z = new float[256];
            for (int i = 0; i < x.length; i++) {
                x[i] = -57008 + i % 16;
                z[i] = 64145 + i / 16;
            }
            var lattice = compare(point, batch, x, z, 256, true);
            var filters = compare(point, batch, x, z, 256, false);
            assertTrue(lattice[0].height > filters[0].height + point.levels().scale(5), "active wet-bed profile");
        } finally {
            world.close();
            oracle.close();
        }
    }

    @Test
    void denseAndClippedRowsKeepCallerOrderAcrossStridesAndResets() throws Exception {
        var preset = TestContexts.preset();
        preset.world().properties.oceanDepth = 160;
        preset.island().enableArchipelago = true;
        preset.island().generationMode = IslandGenerationMode.ENHANCED;
        preset.island().islandDensity = 0.9F;
        var oracle = context(preset, 29);
        var world = context(preset.copy(), 29);
        try {
            var point = oracle.generator.getHeightmap();
            var map = world.generator.getHeightmap();
            var x = new float[256];
            var z = new float[256];
            // Cross continent, terrain-region and gradient-cell boundaries in the same batch.
            for (int i = 0; i < x.length; i++) {
                int lane = (73 * i + 19) & 255;
                x[i] = -32013 + (lane % 16) * 4319;
                z[i] = -31283 + (lane / 16) * 4001;
            }
            // A zoomed, off-grid pair takes this batch beyond the 16-axis cache.
            x[0] += 0.25F;
            z[0] -= 0.5F;
            var nativeBatch = map.terrainBatch(256);
            var lattice = compare(point, nativeBatch, x, z, 256, true);
            var filters = compare(point, nativeBatch, x, z, 256, false);
            assertTrue(Arrays.stream(lattice).anyMatch(c -> c.height < 0 && c.seabedHeight < 0), "exposed deep floor");
            assertTrue(Arrays.stream(filters).anyMatch(c -> c.height == 0 && c.seabedHeight < 0), "retained deep floor");
            assertTrue(Arrays.stream(filters).anyMatch(c -> IslandGenerationPolicy.isIslandTerrain(c.terrain)));
            assertTrue(Arrays.stream(filters).anyMatch(c -> c.continentCellX != filters[0].continentCellX));

            // Both beach octaves fit inside one gradient cell, even at the largest stride.
            var reference = withBeach(point, 50);
            var batch = new TerrainBatch(withBeach(map, 50), 256, true);
            for (int stride : new int[] {12, 16, 64}) {
                for (int i = 0; i < x.length; i++) {
                    x[i] = -1920 + (i % 16) * stride;
                    z[i] = -1920 + (i / 16) * stride;
                }
                compare(reference, batch, x, z, 256, true);
                compare(reference, batch, x, z, 256, false);
                assertTrue(batch.rowCacheHits() >= 2, "dense stride " + stride);
                assertEquals(0, batch.duplicateEvaluations());

                // Permute a clipped 13 x 11 window, leave holes and retain the old tail.
                for (int i = 0; i < 79; i++) {
                    int lane = (73 * i + 11) % (13 * 11);
                    x[i] = -1920 + (2 + lane % 13) * stride;
                    z[i] = -1920 + (3 + lane / 13) * stride;
                }
                batch.reset();
                compare(reference, batch, x, z, 79, false);
                assertTrue(batch.rowCacheHits() >= 2, "clipped stride " + stride);
                assertEquals(0, batch.duplicateEvaluations());
                compare(reference, batch, x, z, 79, true);
            }
            x[2] = x[0];
            z[2] = z[0];
            compare(reference, batch, x, z, 3, false);
            assertEquals(1, batch.duplicateEvaluations());
            compare(reference, batch, x, z, 0, true);
            assertEquals(0, batch.duplicateEvaluations());
            batch.reset();
            compare(reference, batch, x, z, 1, false);

            // Change only the actual beach seed, keeping all other terrain inputs fixed.
            var mutated = withBeach(map, 51).terrainBatch(256);
            var mismatch = assertThrows(AssertionError.class, () -> compare(reference, mutated, x, z, 79, false));
            assertTrue(mismatch.getMessage().contains("beachNoise"), mismatch::getMessage);
        } finally {
            world.close();
            oracle.close();
        }
    }

    @Test
    void mixturesWithTheScalesOfTheirLandformsMatchThePointSampler() throws Exception {
        var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.MIXTURE_SCALES);
        scaleLandforms(preset.terrain());
        preset.terrain().general.terrainRegionSize = 300;
        var oracle = context(preset, 5);
        var world = context(preset.copy(), 5);
        try {
            var point = oracle.generator.getHeightmap();
            var batch = world.generator.getHeightmap().terrainBatch(256);
            var x = new float[256];
            var z = new float[256];
            int mixtures = 0, volcanoes = 0;
            for (int stride : new int[] {12, 40, 150}) {
                for (int i = 0; i < x.length; i++) {
                    x[i] = (i % 16 - 8) * stride;
                    z[i] = (i / 16 - 8) * stride;
                }
                compare(point, batch, x, z, 256, true);
                for (var cell : compare(point, batch, x, z, 256, false)) {
                    if (cell.terrain.getName().contains("-")) mixtures++;
                    if (cell.terrain == TerrainType.VOLCANO || cell.terrain == TerrainType.VOLCANO_PIPE) volcanoes++;
                }
            }
            assertTrue(mixtures > 50 && volcanoes > 5, "columns of a mixture: " + mixtures + ", of a volcano: " + volcanoes);
        } finally {
            world.close();
            oracle.close();
        }
    }

    // Small continents and regions, so that dense batches cross their borders, the coast band and skipped continents.
    @Test
    void siteSearchesOverTheLanesMatchThePointSampler() throws Exception {
        for (int variant = 0; variant < 3; variant++) {
            var preset = TestContexts.preset();
            var continent = preset.world().continent;
            continent.continentScale = 400;
            continent.continentSkipping = variant == 0 ? 0.0F : 0.4F;
            continent.continentSizeVariance = variant == 1 ? 0.0F : 0.3F;
            preset.terrain().general.terrainRegionSize = 300;
            preset.island().enableArchipelago = variant != 0;
            preset.island().generationMode = variant == 2 ? IslandGenerationMode.LEGACY : IslandGenerationMode.ENHANCED;
            preset.rivers().hydrologyMode = variant == 2 ? HydrologyMode.FLAT : HydrologyMode.REALISTIC;
            var oracle = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 5, TestContexts.TILE_SIZE, 1,
                TestContexts.BATCH_COUNT, null);
            var world = GeneratorContext.makeUncached(preset.copy(), TestContexts.noise(preset), 5, TestContexts.TILE_SIZE, 1,
                TestContexts.BATCH_COUNT, null);
            try {
                var point = oracle.generator.getHeightmap();
                var batch = world.generator.getHeightmap().terrainBatch(256);
                var random = new Random(variant);
                var x = new float[256];
                var z = new float[256];
                int regionBorders = 0, centreBorders = 0, coasts = 0, skipped = 0;
                for (int round = 0; round < 240; round++) {
                    int stride = new int[] {1, 12, 40}[round % 3], left = random.nextInt(20_000) - 10_000, top = random.nextInt(20_000) - 10_000;
                    int n = round % 5 == 0 ? 1 + random.nextInt(256) : 256;
                    for (int i = 0; i < x.length; i++) {
                        x[i] = left + i % 16 * stride;
                        z[i] = top + i / 16 * stride;
                    }
                    var cells = compare(point, batch, x, z, n, round % 2 == 0);
                    boolean region = false, centre = false;
                    for (int i = 0; i < n; i++) {
                        var cell = cells[i];
                        region |= cell.terrainRegionId != cells[0].terrainRegionId;
                        centre |= cell.continentX != cells[0].continentX;
                        if (cell.continentEdge > point.controlPoints().shallowOcean && cell.continentEdge < point.controlPoints().inland) coasts++;
                        if (cell.continentId == 0.0F && cell.continentDistance > 0.1F) skipped++;
                    }
                    if (region) regionBorders++;
                    if (centre) centreBorders++;
                }
                String seen = "variant " + variant + ": " + regionBorders + ", " + centreBorders + ", " + coasts + ", " + skipped;
                assertTrue(regionBorders > 20 && centreBorders > 20 && coasts > 1_000, seen);
                assertEquals(variant != 0, skipped > 1_000, seen);
            } finally {
                world.close();
                oracle.close();
            }
        }
    }

    // Small regions, so that a batch crosses several borders and junctions. The widest stride is too wide to group the lanes.
    // The coastal round is a world whose mixtures have the scales of their landforms and whose volcanoes stand in the middle of their regions.
    @Test
    void crossFadedRegionsMatchThePointSampler() throws Exception {
        for (var shore : new ShoreProfileMode[] {ShoreProfileMode.COASTAL, ShoreProfileMode.LEGACY_DEPTH}) {
            var preset = TestContexts.preset();
            if (shore == ShoreProfileMode.COASTAL) {
                preset = TestContexts.withRules(preset, WorldRules.MIXTURE_SCALES);
                scaleLandforms(preset.terrain());
            }
            preset.terrain().general.crossFadeRegionBorders = true;
            preset.terrain().general.terrainRegionSize = 300;
            preset.terrain().volcano.weight = 8.0F;
            preset.world().properties.shoreProfile = shore;
            var oracle = context(preset, 7);
            var world = context(preset.copy(), 7);
            try {
                var point = oracle.generator.getHeightmap();
                var batch = new TerrainBatch(world.generator.getHeightmap(), 256, true);
                var random = new Random(shore.ordinal());
                var x = new float[256];
                var z = new float[256];
                int faded = 0, fadedMixtures = 0, whole = 0, volcanoes = 0;
                for (int round = 0; round < 240; round++) {
                    int stride = new int[] {1, 12, 40, 400}[round % 4], left = random.nextInt(20_000) - 10_000, top = random.nextInt(20_000) - 10_000;
                    int n = round % 5 == 0 ? 1 + random.nextInt(256) : 256;
                    for (int i = 0; i < x.length; i++) {
                        x[i] = left + i % 16 * stride;
                        z[i] = top + i / 16 * stride;
                    }
                    var cells = compare(point, batch, x, z, n, round / 4 % 2 == 0);
                    // The point sampler has no octaves to share.
                    if (stride == 1 && n == 256) assertTrue(batch.rowCacheHits() > 0, "round " + round + " left the kernel");
                    for (int i = 0; i < n; i++) {
                        var cell = cells[i];
                        if (cell.continentEdge < point.controlPoints().inland) continue;
                        if (cell.terrainRegionEdge == 1.0F) whole++;
                        else {
                            faded++;
                            if (cell.terrain.getName().contains("-")) fadedMixtures++;
                        }
                        if (cell.terrain == TerrainType.VOLCANO || cell.terrain == TerrainType.VOLCANO_PIPE) volcanoes++;
                    }
                }
                assertTrue(faded > 10_000 && fadedMixtures > 1_000 && whole > 1_000 && volcanoes > 100,
                        shore + ": " + faded + ", " + fadedMixtures + ", " + whole + ", " + volcanoes);
            } finally {
                world.close();
                oracle.close();
            }
        }
    }

    @Test
    void invalidLengthsAreRejectedBeforeSampling() {
        var map = inlandHeightmap();
        var batch = map.terrainBatch(1);
        var cells = new Cell[] {new Cell(), new Cell()};
        var x = new float[2];
        var z = new float[2];
        assertThrows(IllegalArgumentException.class, () -> batch.filters(cells, x, z, -1));
        assertThrows(IllegalArgumentException.class, () -> batch.filters(cells, x, z, 2));
        assertThrows(IllegalArgumentException.class, () -> batch.lattice(cells, x, z, -1));
        assertThrows(IllegalArgumentException.class, () -> batch.lattice(cells, x, z, 2));
        assertThrows(IllegalArgumentException.class, () -> batch.filters(cells, new float[0], z, 1));
        assertThrows(IllegalArgumentException.class, () -> batch.lattice(cells, x, new float[0], 1));
        assertThrows(IllegalArgumentException.class, () -> batch.filters(new Cell[0], x, z, 1));
        assertThrows(IllegalStateException.class, () -> map.terrainBatch(256).cost(null, -1));
    }

    // Each landform with another height and lift. They act in its mixtures from WorldRules.MIXTURE_SCALES on.
    private static void scaleLandforms(TerrainSettings terrain) {
        float scale = 0.6F;
        for (var landform : List.of(terrain.steppe, terrain.plains, terrain.hills, terrain.dales, terrain.torridonian, terrain.plateau, terrain.badlands)) {
            landform.baseScale = scale;
            landform.verticalScale = 3 * scale;
            scale += 0.2F;
        }
    }

    private static GeneratorContext context(Preset preset, int seed) {
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed,
                TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
    }

    private static Heightmap withBeach(Heightmap map, int seed) {
        return new Heightmap(map.terrain(), map.region(), map.continent(), map.climate(), map.levels(),
                map.controlPoints(), map.terrainFrequency(), Noises.perlin2(seed, 9000, 2), map.fakeWaterBiomeResolver(),
                map.skipsIslandRivers(), map.shoreDepth(), map.unclampedSeabed(), map.coastalProfile());
    }

    private Cell[] compare(Heightmap point, TerrainBatch batch, float[] x, float[] z, int n, boolean lattice)
            throws IllegalAccessException {
        var cells = new Cell[x.length];
        var tail = new Cell();
        tail.height = -1234.5F;
        for (int i = 0; i < cells.length; i++) {
            cells[i] = lattice ? new Cell.GeometrySample() : new Cell();
            if (i >= n) cells[i].copyFrom(tail);
        }
        var owned = cells.clone();
        var beforeX = x.clone();
        var beforeZ = z.clone();
        if (lattice) batch.lattice(cells, x, z, n);
        else batch.filters(cells, x, z, n);
        assertArrayEquals(beforeX, x);
        assertArrayEquals(beforeZ, z);
        for (int i = 0; i < cells.length; i++) {
            assertSame(owned[i], cells[i]);
            Cell expected = tail;
            if (i < n) {
                expected = lattice ? new Cell.GeometrySample() : new Cell();
                if (lattice) point.applyLatticeTerrain(expected, x[i], z[i]);
                else point.applyTerrainForFilters(expected, x[i], z[i]);
            }
            String where = (lattice ? "lattice" : "filters") + " lane " + i + "/" + n + " at " + x[i] + "," + z[i];
            for (Field field : cellFields) {
                if (field.getType() == float.class) {
                    assertEquals(Float.floatToRawIntBits(field.getFloat(expected)),
                            Float.floatToRawIntBits(field.getFloat(cells[i])), () -> where + " " + field.getName());
                } else {
                    assertEquals(field.get(expected), field.get(cells[i]), () -> where + " " + field.getName());
                }
            }
        }
        return cells;
    }

    @SuppressWarnings("deprecation")
    private static Heightmap inlandHeightmap() {
        // At the origin the first read caches zero. The shifted seed alone would give nonzero noise.
        Noise cached = Noises.cache2d(Noises.white(0, 1));
        var registry = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
        var ground = registry.register(PresetTerrainTypeNoise.GROUND,
                Noises.add(cached, Noises.shiftSeed(cached, 32)), RegistrationInfo.BUILT_IN);
        registry.freeze();

        var zero = Noises.zero();
        var recipe = new TerrainPopulator(TerrainType.FLATS, new Noises.HolderHolder(ground), zero, zero, zero, 1.0F);
        var regional = new RegionLerper(recipe, new RegionSelector(List.of(recipe)));
        var land = new Blender(zero, regional, recipe, 0.3F, 0.8F, 0.5F);
        var ocean = new OceanPopulator(TerrainType.DEEP_OCEAN, zero);
        var points = TestContexts.preset().world().controlPoints;
        var sea = new ContinentLerper3(ocean, ocean, ocean, points.deepOcean, points.shallowOcean, points.coast);
        var terrain = new ContinentLerper2(sea, land, points.shallowOcean, points.inland);
        var continent = new Continent() {
            @Override public void apply(Cell cell, float x, float z) { cell.continentEdge = 1.0F; }
            @Override public float getEdgeValue(float x, float z) { return 1.0F; }
            @Override public long getNearestCenter(float x, float z) { throw new UnsupportedOperationException(); }
            @Override public Rivermap getRivermap(int x, int z) { throw new UnsupportedOperationException(); }
        };
        return new Heightmap(terrain, (cell, x, z) -> cell.terrainRegionEdge = 1.0F, continent, null,
                new Levels(256, 63), points, 0.5F, zero, null);
    }
}
