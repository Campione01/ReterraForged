package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import raccoonman.reterraforged.concurrent.Resource;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.util.NoiseFillHeightLimit;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker.Stage;

@Mixin(NoiseBasedChunkGenerator.class)
abstract class MixinNoiseGenerationTiming {
    @WrapMethod(method = "doFill", require = 1)
    private ChunkAccess reterraforged$noise(Blender blender, StructureManager structures, RandomState state,
            ChunkAccess chunk, int minY, int cells, Operation<ChunkAccess> original) {
        WorldGenTracker tracker = WorldGenTracker.of(structures.level.getServer());
        long start = tracker == null ? 0 : tracker.begin();
        boolean success = false;
        try {
            int effectiveCells = reterraforged$terrainAwareCellCount(state, chunk, minY, cells);
            if (tracker != null) tracker.recordNoiseCellCounts(cells, effectiveCells);
            ChunkAccess result = original.call(blender, structures, state, chunk, minY, effectiveCells);
            success = true;
            return result;
        } finally {
            if (tracker != null) tracker.end(Stage.NOISE, start, success, chunk);
        }
    }

    @WrapMethod(method = "buildSurface(Lnet/minecraft/server/level/WorldGenRegion;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/chunk/ChunkAccess;)V", require = 1)
    private void reterraforged$surface(WorldGenRegion region, StructureManager structures, RandomState state,
            ChunkAccess chunk, Operation<Void> original) {
        WorldGenTracker tracker = WorldGenTracker.of(region.getServer());
        long start = tracker == null ? 0 : tracker.begin();
        boolean success = false;
        try {
            original.call(region, structures, state, chunk);
            success = true;
        } finally {
            if (tracker != null) tracker.end(Stage.SURFACE, start, success, chunk);
        }
    }

    private int reterraforged$terrainAwareCellCount(RandomState state, ChunkAccess chunk, int minCellY, int cellCount) {
        if (!((Object) state instanceof RTFRandomState rtfState)) return cellCount;
        GeneratorContext context = rtfState.generatorContext();
        if (context == null) return cellCount;

        NoiseBasedChunkGenerator generator = (NoiseBasedChunkGenerator) (Object) this;
        // Context lookup uses the same terrain (including a registered REALISTIC overlay) as generation.
        int cellHeight = generator.generatorSettings().value().noiseSettings().getCellHeight();
        int terrainMaxY = Integer.MIN_VALUE;
        try (Resource<Cell> resource = Cell.getResource()) {
            Cell cell = resource.get();
            int startX = chunk.getPos().getMinBlockX();
            int startZ = chunk.getPos().getMinBlockZ();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    context.lookup.applyCell(cell.reset(), startX + x, startZ + z, false, false);
                    terrainMaxY = Math.max(terrainMaxY, context.levels.scale(cell.height));
                }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            return cellCount;
        }
        int seaLevel = generator.getSeaLevel();
        return NoiseFillHeightLimit.cellCount(minCellY, cellCount, cellHeight, terrainMaxY, seaLevel);
    }
}
