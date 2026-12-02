package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;

@Mixin({ LevelChunk.class, ProtoChunk.class })
abstract class MixinFluvialChunkWater {
	@Inject(method = "setBlockState", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
		target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;"))
	private void reterraforged$forgetReplacedFluvialWater(BlockPos pos, BlockState state, boolean moving, CallbackInfoReturnable<BlockState> cir) {
		if (!state.is(Blocks.WATER)) {
			FluvialFreezeProtection.discard((ChunkAccess) (Object) this, pos);
		}
	}
}
