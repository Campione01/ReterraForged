package raccoonman.reterraforged.world.worldgen.biome;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.DensityFunctions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeShape;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;

class UndergroundBiomeBandingTest {
    private static Climate.ParameterList<Holder<Biome>> overworld;
    private static Holder<Biome> plains, lush, dripstone, dark;
    private static Climate.Sampler sampler;
    private GeneratorContext context;
    private BiomeShape shape;
    private int coldQueries;

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
        var registries = VanillaRegistries.createLookup();
        overworld = registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
            .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).value().parameters();
        var biomes = registries.lookupOrThrow(Registries.BIOME);
        plains = biomes.getOrThrow(Biomes.PLAINS);
        lush = biomes.getOrThrow(Biomes.LUSH_CAVES);
        dripstone = biomes.getOrThrow(Biomes.DRIPSTONE_CAVES);
        dark = biomes.getOrThrow(Biomes.DEEP_DARK);
        var zero = DensityFunctions.zero();
        // Simulate a compatibility router that reports the same climate depth even above ground.
        sampler = new Climate.Sampler(zero, zero, zero, zero, DensityFunctions.constant(0.9), zero, List.of());
    }

    @BeforeEach
    void setup() {
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.world().properties.worldDepth = 1024;
        shape = preset.climate().biomeShape;
        shape.undergroundBiomeClimateInfluence = 0;
        shape.undergroundBiomeCoverage = 1;
        shape.undergroundBiomeVerticalSize = 32;
        context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0x1234567800000001L, 2, 1, false, null);
        context.lookup = new WorldLookup(context) {
            @Override
            public boolean applyCell(Cell cell, int x, int z, boolean load, boolean climate) {
                assertFalse(load, "a cold biome query must not load a tile");
                coldQueries++;
                cell.height = context.levels.scale(96);
                cell.terrain = TerrainType.STEPPE;
                return false;
            }
        };
    }

    @AfterEach
    void close() {
        CellSampler.clearThreadLocalCache();
        context.close();
    }

    private static Holder<Biome> at(UndergroundBiomeBanding rules, Holder<Biome> original, int blockY) {
        return rules.resolve(overworld, sampler, original, -1, blockY >> 2, -1);
    }

    @Test
    void stackedVanillaCavesRespectShallowDeepAndBuildBounds() {
        var rules = new UndergroundBiomeBanding(context);
        var caves = Set.of(lush, dripstone, dark);
        var seen = new HashSet<Holder<Biome>>();
        for (int y = -1024; y <= -64; y += 4) {
            var value = at(rules, plains, y);
            seen.add(value);
            assertSame(at(rules, plains, Math.floorDiv(y, 32) * 32), value, "negative Y layer at " + y);
        }
        assertEquals(caves, seen);
        assertFalse(caves.contains(at(rules, dark, -1028)));
        for (int y = -44; y <= 40; y += 4) assertTrue(Set.of(lush, dripstone).contains(at(rules, dark, y)));
        for (int y = 68; y <= 384; y += 4) {
            assertFalse(caves.contains(at(rules, lush, y)), "leak at Y=" + y);
            assertSame(plains, at(rules, plains, y));
        }
        assertEquals(1, coldQueries, "the vertical scan reuses a single cold point");
        assertNull(context.cache.provideAtChunkIfPresent(-1, -1));
        assertEquals(Climate.quantizeCoord(0.9F), sampler.sample(-1, 0, -1).depth());
    }

    @Test
    void disabledBandingStopsCyclingAndZeroCoverageRejectsEvenAnOriginalCave() {
        shape.undergroundBiomeBanding = false;
        var rules = new UndergroundBiomeBanding(context);
        var value = at(rules, plains, -128);
        assertNotSame(plains, value);
        for (int y = -1024; y < -128; y += 4) assertSame(value, at(rules, plains, y));
        shape.undergroundBiomeCoverage = 0;
        var none = new UndergroundBiomeBanding(context);
        assertFalse(Set.of(lush, dripstone, dark).contains(at(none, dark, -512)));
        assertSame(plains, at(none, plains, -512));
    }

    @Test
    void horizontalRegionsAndLayerThicknessAreIndependentOfSurfaceSize() {
        shape.undergroundBiomeSize = 64;
        shape.undergroundBiomeVerticalSize = 64;
        var rules = new UndergroundBiomeBanding(context);
        var seen = new HashSet<Holder<Biome>>();
        for (int x = -32; x < 32; x++) {
            var first = rules.resolve(overworld, sampler, plains, x * 16, -128, 0);
            seen.add(first);
            assertSame(first, rules.resolve(overworld, sampler, plains, x * 16 + 15, -113, 15));
            assertNotSame(first, rules.resolve(overworld, sampler, plains, x * 16, -112, 0));
        }
        assertEquals(3, seen.size());
    }

    @Test
    void climateFitnessCanOverrideRotationAndSurfaceDuplicatesAreNotCaves() {
        shape.undergroundBiomeClimateInfluence = 1;
        var rules = new UndergroundBiomeBanding(context);
        var source = new Climate.ParameterList<Holder<Biome>>(List.of(
            Pair.of(Climate.parameters(0, 0, 0, 0, 0, 0, 0), plains),
            Pair.of(Climate.parameters(0, 0, 0, 0, 1, 0, 0), plains),
            Pair.of(Climate.parameters(1, 0, 0, 0, 0.6F, 0, 0), dripstone),
            Pair.of(Climate.parameters(0, 0, 0, 0, 0.6F, 0, 0), lush)));
        for (int y = -1024; y <= 32; y += 4) {
            assertSame(lush, rules.resolve(source, sampler, plains, 0, y >> 2, 0));
        }
    }

    @Test
    void aSingleCandidateStillHonorsCoverageAndCannotWinTheSurfaceFallback() {
        var source = new Climate.ParameterList<Holder<Biome>>(List.of(
            Pair.of(Climate.parameters(1, 0, 0, 0, 0, 0, 0), plains),
            Pair.of(Climate.parameters(0, 0, 0, 0, 0.2F, 0, 0), lush)));
        shape.undergroundBiomeCoverage = 0.5F;
        shape.undergroundBiomeSize = 64;
        var rules = new UndergroundBiomeBanding(context);
        var values = new HashSet<Holder<Biome>>();
        for (int x = -32; x < 32; x++) {
            values.add(rules.resolve(source, sampler, lush, x * 16, -100, 0));
            assertSame(plains, rules.resolve(source, sampler, lush, x * 16, 24, 0));
        }
        assertEquals(Set.of(plains, lush), values);
    }

    @Test
    void filteredTileUsesLowestCornerAndProtectionFadesOver24Blocks() {
        assertEquals(0F, UndergroundBiomeSurfaceProtection.coverageFactor(29));
        assertEquals(0.5F, UndergroundBiomeSurfaceProtection.coverageFactor(41));
        assertEquals(1F, UndergroundBiomeSurfaceProtection.coverageFactor(53));
        var tile = context.cache.provideAtChunk(0, 0);
        for (int x : new int[]{0, 3}) for (int z : new int[]{0, 3}) tile.lookup(x, z).height = context.levels.scale(320);
        var protection = new UndergroundBiomeSurfaceProtection(context);
        assertEquals(320, protection.minimumSurfaceY(0, 0));
        tile.lookup(3, 3).height = context.levels.scale(20);
        assertEquals(20, protection.minimumSurfaceY(0, 0));
        var rules = new UndergroundBiomeBanding(context);
        assertFalse(Set.of(lush, dripstone, dark).contains(rules.resolve(overworld, sampler, dark, 0, 0, 0)));
        assertEquals(0, coldQueries);
    }
}
