package raccoonman.reterraforged.mixin;

import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.level.portal.DimensionTransition;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.ServerEdge;

@Mixin(ServerPlayer.class)
class MixinServerPlayerTeleport {
	@Inject(method = { "die", "disconnect" }, at = @At("HEAD"))
	private void reterraforged$leaveEdge(CallbackInfo callback) {
		raccoonman.reterraforged.world.worldgen.hydrology.edge.ServerEdge.leave((ServerPlayer) (Object) this);
	}
	// Programmatic calls reach this entry before the native ticket, dismount and wake-up.
	@Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FF)Z", require = 0,
		at = @At("HEAD"), cancellable = true)
	private void reterraforged$holdTeleport(ServerLevel target, double x, double y, double z, Set<RelativeMovement> relatives, float yaw, float pitch,
			CallbackInfoReturnable<Boolean> callback) {
		ServerPlayer player = (ServerPlayer) (Object) this;
		Set<RelativeMovement> flags = Set.copyOf(relatives);
		if (ExplorationHooks.holdTeleport(player, target, x, y, z, true, () -> player.teleportTo(target, x, y, z, flags, yaw, pitch))) {
			callback.setReturnValue(false);
		}
	}

	@Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDFF)V", require = 0,
		at = @At("HEAD"), cancellable = true)
	private void reterraforged$holdLevelTeleport(ServerLevel target, double x, double y, double z, float yaw, float pitch, CallbackInfo callback) {
		ServerPlayer player = (ServerPlayer) (Object) this;
		if (ExplorationHooks.holdTeleport(player, target, x, y, z, true, () -> {
			player.teleportTo(target, x, y, z, yaw, pitch);
			return true;
		})) callback.cancel();
	}

	// Keep the locality hint for moves that run immediately on either loader.
	@Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FF)Z", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;teleport(DDDFFLjava/util/Set;)V"))
	private void reterraforged$exploreTeleport(ServerLevel target, double x, double y, double z, Set<RelativeMovement> relatives, float yaw, float pitch,
		CallbackInfoReturnable<Boolean> callback) {
		ExplorationHooks.teleport((ServerPlayer) (Object) this, target, x, z);
	}

	@Inject(method = "teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDFF)V", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;teleport(DDDFF)V"))
	private void reterraforged$exploreTeleportToLevel(ServerLevel target, double x, double y, double z, float yaw, float pitch, CallbackInfo callback) {
		ExplorationHooks.teleport((ServerPlayer) (Object) this, target, x, z);
	}

	// The transfer has passed NeoForge's travel event and the removed-player check. Portals carry their resolved destination here.
	@Inject(method = "changeDimension(Lnet/minecraft/world/level/portal/DimensionTransition;)Lnet/minecraft/world/entity/Entity;", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;serverLevel()Lnet/minecraft/server/level/ServerLevel;"))
	private void reterraforged$exploreTransfer(DimensionTransition transition, CallbackInfoReturnable<Entity> callback) {
		ExplorationHooks.acceptedDimensionTransfer((ServerPlayer) (Object) this, transition);
	}

	// Defer before dispatch so other mods' travel handlers run once, when the transition can take effect.
	@Inject(method = "changeDimension(Lnet/minecraft/world/level/portal/DimensionTransition;)Lnet/minecraft/world/entity/Entity;", require = 0,
		at = @At("HEAD"), cancellable = true)
	private void reterraforged$holdDimensionTransfer(DimensionTransition transition, CallbackInfoReturnable<Entity> callback) {
		ServerPlayer player = (ServerPlayer) (Object) this;
		if (player.connection instanceof ServerEdge.Owner owner) ServerEdge.teleported(owner);
		var position = transition.pos();
		if (ExplorationHooks.holdTeleport(player, transition.newLevel(), position.x(), position.y(), position.z(), true,
				() -> player.changeDimension(transition) != null)) callback.setReturnValue(null);
	}
}
