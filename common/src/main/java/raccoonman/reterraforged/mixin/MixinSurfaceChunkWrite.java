package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import raccoonman.reterraforged.world.worldgen.surface.SurfaceSections;

/** A write through the chunk while a column holds its sections, by a surface rule of another mod, would wait for the lock of its own thread for ever. */
@Mixin(ProtoChunk.class)
abstract class MixinSurfaceChunkWrite {
	@Inject(method = "setBlockState", at = @At("HEAD"))
	private void reterraforged$releaseSurfaceColumn(BlockPos pos, BlockState state, boolean moving, CallbackInfoReturnable<BlockState> callback) {
		SurfaceSections sections = SurfaceSections.ofColumn((ChunkAccess) (Object) this);
		if (sections != null) {
			sections.endColumn();
		}
	}
}
