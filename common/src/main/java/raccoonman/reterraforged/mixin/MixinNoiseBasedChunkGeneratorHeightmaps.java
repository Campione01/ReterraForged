package raccoonman.reterraforged.mixin;

import java.util.EnumSet;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import raccoonman.reterraforged.config.WorldgenOptions;

@Mixin(NoiseBasedChunkGenerator.class)
abstract class MixinNoiseBasedChunkGeneratorHeightmaps {
    // Decide once per invocation, before the first block is written. Preserve vanilla for upgrades and partial fills.
    @Inject(method = "doFill", at = @At("HEAD"))
    private void reterraforged$selectBatch(Blender blender, StructureManager structures, RandomState state,
            ChunkAccess chunk, int minY, int cells, CallbackInfoReturnable<ChunkAccess> cir, @Share("rtfBatch") LocalBooleanRef batch) {
        if (!WorldgenOptions.batchHeightmaps() || chunk.getClass() != ProtoChunk.class || chunk.isUpgrading()
                || !chunk.getUpgradeData().isEmpty() || chunk.getHighestFilledSectionIndex() >= 0) return;
        int height = ((NoiseBasedChunkGenerator) (Object) this).generatorSettings().value().noiseSettings().getCellHeight();
        batch.set(minY * height == chunk.getMinBuildHeight() && cells * height == chunk.getHeight());
    }

    @WrapOperation(method = "doFill", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/Heightmap;update(IIILnet/minecraft/world/level/block/state/BlockState;)Z"), require = 2)
    private boolean reterraforged$update(Heightmap map, int x, int y, int z, BlockState state,
            Operation<Boolean> original, @Share("rtfBatch") LocalBooleanRef batch) {
        return !batch.get() && original.call(map, x, y, z, state);
    }

    @Inject(method = "doFill", at = @At("RETURN"))
    private void reterraforged$prime(CallbackInfoReturnable<ChunkAccess> cir, @Share("rtfBatch") LocalBooleanRef batch) {
        if (batch.get()) Heightmap.primeHeightmaps(cir.getReturnValue(), EnumSet.of(Heightmap.Types.OCEAN_FLOOR_WG, Heightmap.Types.WORLD_SURFACE_WG));
        if (raccoonman.reterraforged.world.worldgen.util.NoiseFillFingerprint.ENABLED) {
            raccoonman.reterraforged.world.worldgen.util.NoiseFillFingerprint.log(cir.getReturnValue(), batch.get());
        }
    }
}
