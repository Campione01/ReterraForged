package raccoonman.reterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;

import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.feature.ErodeFeature.Config;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

class ErodeFeatureScreeTest {
    private static MappedRegistry<Biome> biomes;

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
        var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
        biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
        biomes.freeze();
    }

    private static ScreeMaterials fixedMaterials(float sample) {
        return new ScreeMaterials(Noises.zero(), Noises.constant(sample), Noises.zero(), Noises.zero());
    }

    @Test
    void weightedClustersUseAbsoluteCoordinatesAndKeepBothLayersTogether() {
        var materials = ScreeMaterials.seeded(42);
        var repeat = ScreeMaterials.seeded(42);
        var west = chunk(-1, 0);
        var east = chunk(0, 0);
        var pos = new BlockPos.MutableBlockPos();
        var cell = new Cell();
        cell.gradient = 0.8F;
        cell.sediment = 0.8F;
        for (int x = -16; x < 16; ++x) {
            var target = x < 0 ? west : east;
            seedStoneColumn(target, pos, x, 0, 120);
            ErodeFeature.erodeColumn(null, null, config(0.55F), materials, null, target, cell, pos.set(x, 120, 0), 120);
            assertSame(repeat.scree(x, 0), target.getBlockState(pos.set(x, 120, 0)));
            assertSame(repeat.scree(x, 0), target.getBlockState(pos.set(x, 119, 0)));
            assertSame(Blocks.STONE, target.getBlockState(pos.set(x, 118, 0)).getBlock());
        }
        assertSame(Blocks.GRAVEL, fixedMaterials(0.1F).scree(0, 0).getBlock());
        assertSame(Blocks.COARSE_DIRT, fixedMaterials(0.2F).scree(0, 0).getBlock());
        assertSame(Blocks.ANDESITE, fixedMaterials(0.4F).scree(0, 0).getBlock());
        assertSame(Blocks.TUFF, fixedMaterials(0.7F).scree(0, 0).getBlock());
        assertSame(Blocks.MOSS_BLOCK, fixedMaterials(1.0F).scree(0, 0).getBlock());
        assertSame(Blocks.MOSS_BLOCK, fixedMaterials(0.6F).soil(0, 0).getBlock());
    }

    @Test
    void noiseCannotCreateDepositsAndScreeCannotReplaceWaterOrProtectedSubsoil() {
        assertFalse(ErodeFeature.screePasses(1, 0, 0, 1, config(0)));
        assertFalse(ErodeFeature.screePasses(1, -0.01F, 0, 1, config(0)));
        var chunk = chunk(0, 0);
        var pos = new BlockPos.MutableBlockPos();
        var cell = new Cell();
        cell.gradient = 0.8F;
        cell.sediment = 0.8F;
        for (var block : List.of(Blocks.WATER, Blocks.BEDROCK, Blocks.CHEST)) {
            seedStoneColumn(chunk, pos, 0, 0, 120);
            chunk.setBlockState(pos.set(0, 119, 0), block.defaultBlockState(), false);
            ErodeFeature.erodeColumn(null, null, config(0.55F), fixedMaterials(0.7F), null, chunk, cell, pos.set(0, 120, 0), 120);
            assertSame(block, chunk.getBlockState(pos.set(0, 119, 0)).getBlock());
        }
    }

    private static Config config(float threshold) {
        SurfaceSettings.Erosion settings = new SurfaceSettings.Erosion(30, 256, 40, 95, 0.65F, 0.475F, 0.4F, threshold);
        return Config.from(settings);
    }

    @Test
    void configuredScreeUsesSurfaceThresholdAndSignedSedimentUnits() {
        Config config = config(0.8F);

        assertEquals(0.8F, config.screeValue());
        assertEquals(0.05F, config.sedimentNoise());
        assertEquals(0.05F, config.slopeModifier());
    }

    @Test
    void screeUsesSignedPhacelleDepositUnitsWithoutA256Multiplier() {
        Config config = config(0.55F);
        float depositedSignal = 0.8F;

        assertTrue(ErodeFeature.screePasses(0.5F, depositedSignal, 0.0F, 0.0F, config));
        assertFalse(ErodeFeature.screePasses(0.5F, 0.4F, 0.0F, 0.0F, config));
        assertFalse(ErodeFeature.screePasses(0.5F, 0.003F, 0.0F, 0.0F, config),
            "signed sediment is not magnified back into legacy 0..256 units");
        assertFalse(ErodeFeature.screePasses(0.5F, -0.5F, 0.0F, 1.0F, config),
            "water-level sediment must remain below a positive scree threshold");
        assertFalse(ErodeFeature.screePasses(0.5F, -0.8F, 0.0F, 0.0F, config),
            "negative Phacelle erosion must not create gravel scree");
    }

    @Test
    void theSlopeThresholdGatesScreeAndSlopeNoiseCanMoveAnEligibleColumnAcrossIt() {
        Config config = config(0.55F);

        assertFalse(ErodeFeature.screePasses(0.399F, 0.8F, 0.0F, 0.0F, config));
        assertFalse(ErodeFeature.screePasses(0.395F, 0.8F, 0.0F, 0.0F, config));
        assertFalse(ErodeFeature.screePasses(0.395F, 0.0F, 1.0F, 1.0F, config),
            "slope noise alone cannot replace the sediment requirement");
        assertTrue(ErodeFeature.screePasses(0.395F, 0.8F, 1.0F, 0.0F, config));
    }

    @Test
    void depositNoiseOnlyPerturbsTheThresholdRatherThanScalingTheDeposit() {
        Config config = config(0.55F);
        float depositedSignal = 0.55F;

        assertTrue(ErodeFeature.screePasses(0.5F, depositedSignal, 0.0F, 1.0F, config));
        assertFalse(ErodeFeature.screePasses(0.5F, depositedSignal, 0.0F, -1.0F, config));
    }

    @Test
    void materialThresholdsKeepNormalizedHeightSeparateFromSignedSediment() {
        Config config = Config.from(new SurfaceSettings.Erosion(0, 180, 0, 95, 0.9F, 0.3F, 0.4F, 0.55F));
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(0, 120, 0);
        Cell cell = new Cell();
        cell.gradient = 0.5F;

        cell.height = 0.2F;
        assertSame(Blocks.GRASS_BLOCK,
            ErodeFeature.getMaterial(config, fixedMaterials(0.0F), cell, pos, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.STONE.defaultBlockState()).getBlock());

        cell.height = 0.45F;
        assertSame(Blocks.COARSE_DIRT,
            ErodeFeature.getMaterial(config, fixedMaterials(0.0F), cell, pos, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.STONE.defaultBlockState()).getBlock());

        cell.height = 0.8F;
        assertSame(Blocks.STONE,
            ErodeFeature.getMaterial(config, fixedMaterials(0.0F), cell, pos, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.STONE.defaultBlockState()).getBlock());
    }

    @Test
    void erosionSkipsNonRtfAndUninitializedRandomStates() {
        assertNull(ErodeFeature.generatorContext(null));
        assertNull(ErodeFeature.generatorContext(new Object()));
    }

    @Test
    void placesScreeOnProtoChunksAcrossAChunkBoundaryUsingWorldCoordinates() {
        Config config = config(0.55F);
        ScreeMaterials random = fixedMaterials(0.0F);
        ProtoChunk west = chunk(0, 0);
        ProtoChunk east = chunk(1, 0);
        Cell cell = new Cell();
        cell.gradient = 0.5F;
        cell.sediment = 0.8F;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        seedColumn(west, pos, 15, 0, 120);
        seedColumn(east, pos, 16, 0, 120);

        assertTrue(ErodeFeature.placeScree(config, random, west, cell, pos.set(15, 120, 0), 120));
        assertTrue(ErodeFeature.placeScree(config, random, east, cell, pos.set(16, 120, 0), 120));
        for (int y = 119; y <= 120; y++) {
            assertSame(Blocks.GRAVEL, west.getBlockState(pos.set(15, y, 0)).getBlock());
            assertSame(Blocks.GRAVEL, east.getBlockState(pos.set(16, y, 0)).getBlock());
        }
    }

    @Test
    void screeStillAppliesAfterAColumnIsConvertedToRock() {
        Config config = config(0.55F);
        ProtoChunk chunk = chunk(0, 0);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        seedRockColumn(chunk, pos, 0, 0, 120);
        Cell cell = new Cell();
        cell.height = 0.8F;
        cell.gradient = 0.8F;
        cell.sediment = 0.8F;

        ErodeFeature.erodeColumn(null, null, config, fixedMaterials(0.0F), null, chunk, cell, pos.set(0, 120, 0), 120);

        assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(0, 120, 0)).getBlock(),
            "scree must be placed after the rock material pass");
        assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(0, 119, 0)).getBlock());
        assertSame(Blocks.STONE, chunk.getBlockState(pos.set(0, 118, 0)).getBlock(),
            "the underlying rock pass remains below the two-block scree cap");
    }

    @Test
    void fixedSeedTerrainReportsSignedSedimentSlopeAndScreeCandidateDistribution() {
        var preset = TestContexts.preset();
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0,
            TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
        try {
            var heightmap = context.generator.getHeightmap();
            var levels = context.levels;
            long center = heightmap.continent().getNearestCenter(0, 0);
            int centerX = PosUtil.unpackLeft(center);
            int centerZ = PosUtil.unpackRight(center);
            int[] offsets = { -3072, -1024, 1024, 3072 };
            List<Float> landSediment = new ArrayList<>();
            List<Float> landSlope = new ArrayList<>();
            int waterColumns = 0;
            int screeCandidates = 0;
            Config config = config(SurfaceSettings.DEFAULT_SCREE_VALUE);

            for (int offsetX : offsets) {
                for (int offsetZ : offsets) {
                    int originX = centerX + offsetX;
                    int originZ = centerZ + offsetZ;
                    Cell[][] cells = new Cell[19][19];
                    for (int z = 0; z < cells.length; z++) {
                        for (int x = 0; x < cells[z].length; x++) {
                            Cell cell = new Cell();
                            heightmap.applyTerrain(cell, originX + x - 1, originZ + z - 1);
                            cells[z][x] = cell;
                        }
                    }
                    for (int z = 1; z <= 16; z++) {
                        for (int x = 1; x <= 16; x++) {
                            Cell cell = cells[z][x];
                            assertTrue(cell.sediment >= -1.0F && cell.sediment <= 1.0F,
                                "real Phacelle sediment must remain in its signed range");
                            if (cell.height <= levels.water) {
                                waterColumns++;
                                assertEquals(-0.5F, cell.sediment, 1.0e-6F,
                                    "water columns carry the documented signed sediment sentinel");
                                continue;
                            }
                            landSediment.add(cell.sediment);
                            float gradient = 0.0F;
                            for (int dz = -1; dz <= 2; dz++) {
                                for (int dx = -1; dx <= 2; dx++) {
                                    if (dx == 0 && dz == 0) continue;
                                    Cell neighbour = cells[z + dz][x + dx];
                                    gradient += Math.abs(cell.height - Math.max(neighbour.height, levels.water));
                                }
                            }
                            gradient *= 10.0F;
                            landSlope.add(gradient);
                            if (ErodeFeature.screePasses(gradient, cell.sediment, 0.0F, 0.0F, config)) {
                                screeCandidates++;
                            }
                        }
                    }
                }
            }

            assertTrue(landSediment.size() > 0, "fixed-seed sample includes dry terrain");
            Collections.sort(landSediment);
            Collections.sort(landSlope);
            System.out.printf("RTF terrain sample seed=0 land=%d water=%d scree=%d sediment[p10,p50,p90]=[%.3f,%.3f,%.3f] slope[p10,p50,p90]=[%.3f,%.3f,%.3f]%n",
                landSediment.size(), waterColumns, screeCandidates, percentile(landSediment, 0.10), percentile(landSediment, 0.50), percentile(landSediment, 0.90),
                percentile(landSlope, 0.10), percentile(landSlope, 0.50), percentile(landSlope, 0.90));
            assertTrue(screeCandidates > 0, "fixed-seed sample includes terrain meeting the default scree material threshold");
        } finally {
            context.close();
        }
    }

    private static float percentile(List<Float> values, double percentile) {
        int index = (int) Math.round(percentile * (values.size() - 1));
        return values.get(index);
    }

    @Test
    void ordinaryLegacyRiverBanksSkipTheRockMaterialPassWithoutRealisticHydrology() {
        ProtoChunk chunk = chunk(0, 0);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        seedColumn(chunk, pos, 2, 0, 120);
        seedColumn(chunk, pos, 3, 0, 120);
        Cell bank = new Cell();
        bank.riverMask = 0.5F;
        bank.gradient = 0.8F;
        Cell outsideBank = new Cell();
        outsideBank.gradient = 0.8F;

        ErodeFeature.erodeColumn(null, null, config(0.55F), fixedMaterials(0.0F), null, chunk, bank, pos.set(2, 120, 0), 120);
        ErodeFeature.erodeColumn(null, null, config(0.55F), fixedMaterials(0.0F), null, chunk, outsideBank, pos.set(3, 120, 0), 120);

        assertSame(Blocks.DIRT, chunk.getBlockState(pos.set(2, 120, 0)).getBlock(),
            "the ordinary river valley mask protects its dry bank without a fluvial overlay");
    }

    @Test
    void exposedRockReceivesScreeWithoutBeingRunThroughTheSoilMaterialPass() {
        ProtoChunk chunk = chunk(0, 0);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        seedStoneColumn(chunk, pos, 0, 0, 120);
        Cell cell = new Cell();
        cell.gradient = 0.8F;
        cell.sediment = 0.8F;

        ErodeFeature.erodeColumn(null, null, config(0.55F), fixedMaterials(0.0F), null, chunk, cell, pos.set(0, 120, 0), 120);

        assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(0, 120, 0)).getBlock());
        assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(0, 119, 0)).getBlock());
        assertSame(Blocks.STONE, chunk.getBlockState(pos.set(0, 118, 0)).getBlock(),
            "the exposed rock's underlying geology is not rewritten as surface soil");
    }

    @Test
    void realisticWaterClearancePreservesBankSoilBeforeRockMaterialConversion() {
        var preset = TestContexts.preset();
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0,
            TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, new WetColumnOverlay());
        try {
            var fluvial = ErodeFeature.fluvialContext(context, ChunkPos.ZERO);
            assertTrue(ErodeFeature.protectedNearRealisticWater(fluvial, 2, 0),
                "the material pass must honor the same two-block clearance as the scree cap");
            assertFalse(ErodeFeature.protectedNearRealisticWater(fluvial, 3, 0),
                "the material-pass clearance must stop beyond the configured bank radius");
            ProtoChunk chunk = chunk(0, 0);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            seedColumn(chunk, pos, 2, 0, 120);
            Cell cell = new Cell();
            cell.gradient = 0.8F;
            cell.sediment = 0.0F;

            ErodeFeature.erodeColumn(fluvial, new Cell(), config(0.55F), fixedMaterials(0.0F), null, chunk, cell, pos.set(2, 120, 0), 120);

            assertSame(Blocks.DIRT, chunk.getBlockState(pos.set(2, 120, 0)).getBlock(),
                "the water clearance must cover rock-material conversion on the dry bank");
        } finally {
            context.close();
        }
    }

    @Test
    void realisticWaterClearanceKeepsScreeOffTheImmediateBank() {
        var preset = TestContexts.preset();
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0,
            TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, new WetColumnOverlay());
        try {
            var fluvial = ErodeFeature.fluvialContext(context, ChunkPos.ZERO);
            ProtoChunk chunk = chunk(0, 0);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            seedStoneColumn(chunk, pos, 2, 0, 120);
            seedStoneColumn(chunk, pos, 3, 0, 120);
            Cell cell = new Cell();
            cell.gradient = 0.5F;
            cell.sediment = 0.8F;

            ErodeFeature.erodeColumn(fluvial, new Cell(), config(0.55F), fixedMaterials(0.0F), null, chunk, cell, pos.set(2, 120, 0), 120);
            ErodeFeature.erodeColumn(fluvial, new Cell(), config(0.55F), fixedMaterials(0.0F), null, chunk, cell, pos.set(3, 120, 0), 120);

            assertSame(Blocks.STONE, chunk.getBlockState(pos.set(2, 120, 0)).getBlock(),
                "the two-block bank clearance must retain the natural surface");
            assertSame(Blocks.STONE, chunk.getBlockState(pos.set(2, 119, 0)).getBlock(),
                "the two-block bank clearance must leave the lower block unchanged");
            assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(3, 120, 0)).getBlock(),
                "scree clearance must not suppress eligible slopes farther from water");
            assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(3, 119, 0)).getBlock(),
                "an eligible slope beyond the clearance must receive the scree cap");
        } finally {
            context.close();
        }
    }

    @Test
    void screeClearanceIncludesWaterInTheAdjacentChunk() {
        var preset = TestContexts.preset();
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0,
            TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, new NeighborWetColumnOverlay());
        try {
            var fluvial = ErodeFeature.fluvialContext(context, new ChunkPos(1, 0));
            assertSame(context, fluvial, "the adjacent water lies inside the scree clearance envelope");
            ProtoChunk chunk = chunk(1, 0);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            seedStoneColumn(chunk, pos, 17, 0, 120);
            seedStoneColumn(chunk, pos, 18, 0, 120);
            Cell cell = new Cell();
            cell.gradient = 0.5F;
            cell.sediment = 0.8F;

            ErodeFeature.erodeColumn(fluvial, new Cell(), config(0.55F), fixedMaterials(0.0F), null, chunk, cell, pos.set(17, 120, 0), 120);
            ErodeFeature.erodeColumn(fluvial, new Cell(), config(0.55F), fixedMaterials(0.0F), null, chunk, cell, pos.set(18, 120, 0), 120);

            assertSame(Blocks.STONE, chunk.getBlockState(pos.set(17, 120, 0)).getBlock(),
                "a water column two blocks across the chunk edge protects the natural surface");
            assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(18, 120, 0)).getBlock(),
                "a slope outside the bank clearance still receives scree");
            assertSame(Blocks.GRAVEL, chunk.getBlockState(pos.set(18, 119, 0)).getBlock());
        } finally {
            context.close();
        }
    }

    @Test
    void realisticWaterProtectsAWettedColumnBeforeScreePlacement() {
        var preset = TestContexts.preset();
        var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0,
            TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, new WetColumnOverlay());
        try {
            var fluvial = ErodeFeature.fluvialContext(context, ChunkPos.ZERO);
            assertSame(context, fluvial);
            ProtoChunk chunk = chunk(0, 0);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            seedColumn(chunk, pos, 0, 0, 120);
            Cell cell = new Cell();
            cell.gradient = 0.5F;
            cell.sediment = 0.8F;
            ErodeFeature.erodeColumn(fluvial, new Cell(), config(0.55F), fixedMaterials(0.0F), null, chunk, cell, pos.set(0, 120, 0), 120);
            assertSame(Blocks.DIRT, chunk.getBlockState(pos.set(0, 120, 0)).getBlock());
            assertSame(Blocks.DIRT, chunk.getBlockState(pos.set(0, 119, 0)).getBlock());
        } finally {
            context.close();
        }
    }

    private static ProtoChunk chunk(int chunkX, int chunkZ) {
        return new ProtoChunk(new ChunkPos(chunkX, chunkZ), UpgradeData.EMPTY,
            LevelHeightAccessor.create(0, 256), biomes, null);
    }

    private static void seedColumn(ProtoChunk chunk, BlockPos.MutableBlockPos pos, int x, int z, int surfaceY) {
        chunk.setBlockState(pos.set(x, surfaceY, z), Blocks.DIRT.defaultBlockState(), false);
        chunk.setBlockState(pos.set(x, surfaceY - 1, z), Blocks.DIRT.defaultBlockState(), false);
    }

    private static void seedStoneColumn(ProtoChunk chunk, BlockPos.MutableBlockPos pos, int x, int z, int surfaceY) {
        for (int y = surfaceY - 3; y <= surfaceY; y++) {
            chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
        }
    }

    private static void seedRockColumn(ProtoChunk chunk, BlockPos.MutableBlockPos pos, int x, int z, int surfaceY) {
        for (int y = surfaceY - 3; y <= surfaceY; y++) {
            chunk.setBlockState(pos.set(x, y, z), Blocks.GRAVEL.defaultBlockState(), false);
        }
        chunk.setBlockState(pos.set(x, surfaceY - 4, z), Blocks.STONE.defaultBlockState(), false);
    }

    private static final class NeighborWetColumnOverlay implements FluvialOverlay {
        @Override
        public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
            return minX <= 15.0F && maxX >= 15.0F && minZ <= 0.0F && maxZ >= 0.0F;
        }

        @Override
        public boolean owns(float x, float z) {
            return x == 15.0F && z == 0.0F;
        }

        @Override
        public void mark(Cell cell, float x, float z) {
            FluvialMarks.lake(cell, true, 0.5F);
        }

        @Override
        public boolean compose(Cell cell, float x, float z) {
            cell.height = 0.1F;
            cell.fluvialWaterLevel = 0.5F;
            return true;
        }
    }

    private static final class WetColumnOverlay implements FluvialOverlay {
        @Override
        public boolean owns(float x, float z) {
            return x == 0.0F && z == 0.0F;
        }

        @Override
        public void mark(Cell cell, float x, float z) {
            FluvialMarks.lake(cell, true, 0.5F);
        }

        @Override
        public boolean compose(Cell cell, float x, float z) {
            cell.height = 0.1F;
            cell.fluvialWaterLevel = 0.5F;
            return true;
        }
    }
}
