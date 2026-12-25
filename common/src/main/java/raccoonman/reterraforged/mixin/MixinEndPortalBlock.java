package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.EndPortalBlock;
import raccoonman.reterraforged.server.ExplorationHooks;

@Mixin(EndPortalBlock.class)
class MixinEndPortalBlock {
	// Entry can touch destination terrain before the player receives its DimensionTransition.
	@WrapOperation(method = "getPortalDestination", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/feature/EndPlatformFeature;createEndPlatform("
			+ "Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Z)V"))
	private void reterraforged$exploreEndEntry(ServerLevelAccessor platformLevel, BlockPos platform, boolean clear, Operation<Void> original,
		ServerLevel source, Entity entity, BlockPos portal) {
		if (platformLevel instanceof ServerLevel target) {
			ExplorationHooks.teleport(entity, target, platform.getX() + 0.5, platform.getZ() + 0.5);
		}
		original.call(platformLevel, platform, clear);
	}
}
