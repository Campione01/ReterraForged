package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.world.worldgen.surface.SurfaceSections;

/** The column that the surface step of the game writes through. A mod with a column of its own writes in its own way. */
@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceSystem$1")
abstract class MixinSurfaceColumn {
	@WrapOperation(
		method = "setBlock",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/ChunkAccess;setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;")
	)
	private BlockState reterraforged$writeToHeldSection(ChunkAccess chunk, BlockPos pos, BlockState state, boolean moving, Operation<BlockState> original) {
		SurfaceSections sections = SurfaceSections.ofColumn(chunk);
		return sections == null ? original.call(chunk, pos, state, moving) : sections.setBlockState(pos, state);
	}
}
