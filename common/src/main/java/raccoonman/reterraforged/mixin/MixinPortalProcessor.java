package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PortalProcessor;
import raccoonman.reterraforged.server.ExplorationHooks;

@Mixin(PortalProcessor.class)
class MixinPortalProcessor {
	// Vanilla still resolves and commits the transition, after the target's hydrology is pinned.
	@ModifyReturnValue(method = "processPortalTeleportation(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Z)Z",
		at = @At("RETURN"), require = 0)
	private boolean reterraforged$holdColdArrival(boolean allowed, ServerLevel level, Entity entity, boolean canChangeDimensions) {
		if (!allowed || !(entity instanceof ServerPlayer player)) return allowed;
		return ExplorationHooks.portalArrival(player, level, (PortalProcessor) (Object) this);
	}
}
