package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;

@Mixin(targets = "net.minecraft.world.level.levelgen.feature.LargeDripstoneFeature$LargeDripstone")
class MixinLargeDripstone {

	// The loop has already applied wind to the target. Clip its REALISTIC footprint at the generating region's write boundary.
	@WrapOperation(
		method = "placeBlocks",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/WorldGenLevel;setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z")
	)
	private boolean reterraforged$clipLargeDripstone(WorldGenLevel level, BlockPos target, BlockState state, int flags, Operation<Boolean> original) {
		if (level instanceof WorldGenRegion region) {
			int writeRadius = ((WorldGenRegionAccessor) region).reterraforged$getGeneratingStep().blockStateWriteRadius();
			if (reterraforged$isOutsideWriteRadius(region.getCenter(), writeRadius, target)) {
				RandomState randomState = region.getLevel().getChunkSource().randomState();
				if ((Object) randomState instanceof RTFRandomState rtfRandomState) {
					GeneratorContext context = rtfRandomState.generatorContext();
					if (context != null && context.fluvialOverlay() != null) {
						return false;
					}
				}
			}
		}
		return original.call(level, target, state, flags);
	}

	@Unique
	private static boolean reterraforged$isOutsideWriteRadius(ChunkPos center, int writeRadius, BlockPos target) {
		int targetX = SectionPos.blockToSectionCoord(target.getX());
		int targetZ = SectionPos.blockToSectionCoord(target.getZ());
		return center.getChessboardDistance(targetX, targetZ) > writeRadius;
	}
}
