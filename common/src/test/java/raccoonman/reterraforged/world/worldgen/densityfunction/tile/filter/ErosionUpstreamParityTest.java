package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;

/** Regression checks against the Phacelle implementation at upstream commit 9055574501ad0caa4ab7869d56ef0b7fdda64521. */
class ErosionUpstreamParityTest {
    private static final int SEED_OFFSET = 12_768;
    private static final float TAU = 6.2831855F;

    @Test
    void requiredRadiusMatchesBlockStencilAndEachConfiguredSmoothingIteration() {
        FilterSettings settings = new FilterSettings(new FilterSettings.Erosion(),
            new FilterSettings.Smoothing(0, 1.8F, 0.9F));
        assertEquals(5, Erosion.requiredRadius(settings), "erosion reads five blocks beyond the published sample");
        settings.smoothing.iterations = 1;
        assertEquals(7, Erosion.requiredRadius(settings), "one smoothing iteration adds its rounded radius of two");
        settings.smoothing.iterations = 3;
        assertEquals(11, Erosion.requiredRadius(settings), "each later iteration adds another two-block dependency");
    }

    @Test
    void fullLongWorldSeedUsesThePinnedUpstreamConversionBeforeSalt() {
        for (long seed : new long[] {0L, 1234L, 0x1234ABCD5678EF90L, Long.MIN_VALUE, -1L}) {
            assertEquals(erosionSeed(seed), Erosion.seedForWorld(seed), "world seed " + seed);
        }
        long highWordSeed = 0x1234ABCD5678EF90L;
        assertNotEquals((int) highWordSeed, Erosion.seedForWorld(highWordSeed), "high seed bits contribute to the Phacelle seed");
        assertEquals(erosionSeed(highWordSeed), Erosion.seedForWorld(highWordSeed),
            "the factory adds the upstream fixed salt after the long-seed conversion");
    }

    @Test
    void phacelleVectorsMatchThePinnedUpstreamSamplingEquation() throws Exception {
        Method sampler = Erosion.class.getDeclaredMethod("samplePhacelleNoise", float.class, float.class,
            float.class, float.class, float.class, float.class, float.class, int.class, float[].class);
        sampler.setAccessible(true);
        float[][] inputs = {
            {0.125F, -2.75F, 0.6F, 0.8F, 1.918F, 0.5F, 0.0F},
            {-17.25F, 31.5F, -0.8F, 0.6F, 0.75F, 0.125F, 0.35F},
            {4.0F, 9.0F, 0.0F, 0.0F, 2.5F, 0.0F, 1.0F},
            {100.375F, -80.125F, 0.3F, -0.9539392F, 0.01F, 0.875F, 0.6F}
        };
        int[] seeds = {0, 12_768, -1, 0x76543210};
        for (int i = 0; i < inputs.length; ++i) {
            float[] expected = upstreamPhacelle(inputs[i], seeds[i]);
            float[] actual = new float[4];
            sampler.invoke(null, inputs[i][0], inputs[i][1], inputs[i][2], inputs[i][3], inputs[i][4],
                inputs[i][5], inputs[i][6], seeds[i], actual);
            assertArrayEquals(expected, actual, 1.0e-7F, "pinned upstream Phacelle vector " + i);
        }
    }

    @Test
    void blockSpacedMapsAgreeAtTheSameAbsoluteCoordinatesDespiteDifferentHalos() {
        Levels levels = new Levels(256, 63);
        FilterSettings.Erosion settings = new FilterSettings.Erosion();
        TestMap narrow = new TestMap(40, -8, -8);
        TestMap wide = new TestMap(44, -10, -10);
        Erosion a = new Erosion(erosionSeed(0x1234ABCD5678EF90L), narrow.size.total(),
            Modifier.range(levels.ground, levels.ground(15)), levels, settings);
        Erosion b = new Erosion(erosionSeed(0x1234ABCD5678EF90L), wide.size.total(),
            Modifier.range(levels.ground, levels.ground(15)), levels, settings);
        a.apply(narrow, 0, 0, 1);
        b.apply(wide, 0, 0, 1);

        // Compare cells at world coordinates 0..19: both maps contain the full five-cell erosion stencil.
        for (int worldZ = 0; worldZ < 20; ++worldZ) {
            for (int worldX = 0; worldX < 20; ++worldX) {
                Cell left = narrow.cellAtWorld(worldX, worldZ);
                Cell right = wide.cellAtWorld(worldX, worldZ);
                assertEquals(left.height, right.height, 1.0e-6F, "height at block " + worldX + "," + worldZ);
                assertEquals(left.heightErosion, right.heightErosion, 1.0e-6F,
                    "heightErosion at block " + worldX + "," + worldZ);
                assertEquals(left.sediment, right.sediment, 1.0e-6F, "sediment at block " + worldX + "," + worldZ);
            }
        }
    }

    @Test
    void fluvialWaterSurfaceProtectsChannelsAndWetlandsFromSedimentDrift() {
        Levels levels = new Levels(256, 63);
        TestMap map = new TestMap(12, 0, 0);
        for (Cell cell : map.getBacking()) cell.height = 0.30F;
        Cell river = map.cell(5, 5);
        river.terrain = TerrainType.RIVER;
        river.fluvialWaterLevel = 0.60F;
        Cell wetland = map.cell(6, 5);
        wetland.terrain = TerrainType.WETLAND;
        wetland.fluvialWaterLevel = 0.60F;
        Cell dryWetland = map.cell(7, 5);
        dryWetland.terrain = TerrainType.WETLAND;
        dryWetland.sediment = 0.25F;

        new Erosion(0, map.size.total(), Modifier.range(levels.ground, levels.ground(15)), levels,
            new FilterSettings.Erosion()).apply(map, 0, 0, 1);

        assertEquals(-0.5F, river.sediment, "a river bed below its effective fluvial water surface is protected");
        assertEquals(-0.5F, wetland.sediment, "a wetland below its effective fluvial water surface is protected");
        assertEquals(-0.15F, dryWetland.sediment, 1.0e-6F,
            "a dry wetland above the sea fallback keeps its ordinary flat-terrain sediment update");
    }

    @Test
    void executableResourcesCarryTheModifiedSourceAndFullMplText() throws Exception {
        String source = resource("/META-INF/licenses/Phacelle/Erosion.java");
        String license = resource("/META-INF/licenses/LICENSE-MPL-2.0.txt");
        assertTrue(source.contains("SPDX-License-Identifier: MPL-2.0"));
        assertTrue(source.contains("Modified for ReTerraForged"));
        assertTrue(license.contains("Mozilla Public License Version 2.0"));
        assertTrue(license.contains("3.1. Distribution of Source Form"));
        assertTrue(license.contains("3.2. Distribution of Executable Form"));
        assertTrue(license.contains("Exhibit B - \"Incompatible With Secondary Licenses\" Notice"));
    }

    private static int upstreamSeedToInt(long seed) {
        if (seed == (int) seed) return (int) seed;
        long mixed = seed;
        mixed = (mixed ^ (mixed >>> 33)) * -49064778989728563L;
        mixed = (mixed ^ (mixed >>> 33)) * -4265267296055464877L;
        mixed ^= mixed >>> 33;
        return (int) (mixed ^ (mixed >>> 32));
    }

    private static int erosionSeed(long worldSeed) {
        return upstreamSeedToInt(worldSeed) + SEED_OFFSET;
    }

    /** Independent transcription of the pinned source's Phacelle sampler and integer hash. */
    private static float[] upstreamPhacelle(float[] in, int seed) {
        float sideX = -in[3] * in[4] * TAU;
        float sideZ = in[2] * in[4] * TAU;
        float phaseOffset = in[5] * TAU;
        int integerX = (int) Math.floor(in[0]), integerZ = (int) Math.floor(in[1]);
        float fractionX = in[0] - integerX, fractionZ = in[1] - integerZ;
        float phaseX = 0.0F, phaseZ = 0.0F, weightSum = 0.0F;
        for (int i = -1; i <= 2; ++i) {
            for (int j = -1; j <= 2; ++j) {
                int cellX = integerX + i, cellZ = integerZ + j;
                float hashX = upstreamHash(cellX, cellZ, seed) * 0.5F;
                float hashZ = upstreamHash(cellX, cellZ, seed + 1013) * 0.5F;
                float vectorX = fractionX - i - hashX, vectorZ = fractionZ - j - hashZ;
                float distance = vectorX * vectorX + vectorZ * vectorZ;
                if (distance >= 2.25F) continue;
                float weight = (float) Math.exp(-distance * 2.0F) - 0.01111F;
                if (weight <= 0.0F) continue;
                weightSum += weight;
                float input = vectorX * sideX + vectorZ * sideZ + phaseOffset;
                phaseX += NoiseUtil.cos(input) * weight;
                phaseZ += NoiseUtil.sin(input) * weight;
            }
        }
        float inverseWeight = 1.0F / Math.max(weightSum, 1.0e-5F);
        float interpolatedX = phaseX * inverseWeight, interpolatedZ = phaseZ * inverseWeight;
        float magnitude = Math.max(1.0F - in[6], (float) Math.sqrt(interpolatedX * interpolatedX + interpolatedZ * interpolatedZ));
        return new float[] {interpolatedX / magnitude, interpolatedZ / magnitude,
            sideX / (in[4] * TAU + 1.0e-5F), sideZ / (in[4] * TAU + 1.0e-5F)};
    }

    private static float upstreamHash(int x, int z, int seed) {
        int value = x * 374761393 + z * 668265263 + seed * 144677219;
        value = (value ^ (value >> 13)) * 1274126177;
        return ((value ^ (value >> 16)) & 0x7FFFFFFF) / (float) 0x7FFFFFFF - 0.5F;
    }

    private static String resource(String name) throws Exception {
        try (InputStream input = ErosionUpstreamParityTest.class.getResourceAsStream(name)) {
            if (input == null) throw new AssertionError("Missing packaged license resource " + name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static float height(int x, int z) {
        return 0.46F + 0.16F * (float) Math.sin(x * 0.21F) + 0.10F * (float) Math.cos(z * 0.17F)
            + 0.05F * (float) Math.sin((x + z) * 0.13F);
    }

    private static final class TestMap implements Filterable {
        private final Size size;
        private final int blockX;
        private final int blockZ;
        private final Cell[] cells;

        private TestMap(int totalSize, int blockX, int blockZ) {
            this.size = Size.make(totalSize, 0);
            this.blockX = blockX;
            this.blockZ = blockZ;
            this.cells = new Cell[this.size.arraySize()];
            for (int z = 0; z < this.size.total(); ++z) {
                for (int x = 0; x < this.size.total(); ++x) {
                    Cell cell = this.cells[z * this.size.total() + x] = new Cell();
                    int worldX = blockX + x, worldZ = blockZ + z;
                    cell.terrain = TerrainType.FLATS;
                    cell.height = height(worldX, worldZ);
                    cell.riverMask = 1.0F;
                    cell.sediment = 0.0F;
                }
            }
        }

        private Cell cell(int x, int z) { return this.cells[z * this.size.total() + x]; }
        private Cell cellAtWorld(int x, int z) { return this.cell(x - this.blockX, z - this.blockZ); }
        @Override public int getBlockX() { return this.blockX; }
        @Override public int getBlockZ() { return this.blockZ; }
        @Override public Size getBlockSize() { return this.size; }
        @Override public Cell[] getBacking() { return this.cells; }
        @Override public Cell getCellRaw(int x, int z) {
            return x < 0 || z < 0 || x >= this.size.total() || z >= this.size.total()
                ? Cell.empty() : this.cell(x, z);
        }
    }
}
