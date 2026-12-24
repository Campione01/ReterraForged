package raccoonman.reterraforged.mixin;

import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.RelativeMovement;
import raccoonman.reterraforged.server.ExplorationHooks;

@Mixin(ServerGamePacketListenerImpl.class)
class MixinPlayerConnectionTeleport {
	@Unique
	private boolean reterraforged$positionCorrection;

	// Rollback of a rejected movement and resending an unacknowledged position must remain synchronous.
	@WrapOperation(method = { "handleMovePlayer", "updateAwaitingTeleport" }, require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;teleport(DDDFF)V"))
	private void reterraforged$correctPosition(ServerGamePacketListenerImpl connection, double x, double y, double z,
			float yaw, float pitch, Operation<Void> original) {
		boolean wasCorrecting = this.reterraforged$positionCorrection;
		this.reterraforged$positionCorrection = true;
		try {
			original.call(connection, x, y, z, yaw, pitch);
		} finally {
			this.reterraforged$positionCorrection = wasCorrecting;
		}
	}

	// The lower-level API receives absolute positions even when its packet encodes relative movement.
	@Inject(method = "teleport(DDDFFLjava/util/Set;)V", require = 0, at = @At("HEAD"), cancellable = true)
	private void reterraforged$holdConnectionTeleport(double x, double y, double z, float yaw, float pitch,
			Set<RelativeMovement> relatives, CallbackInfo callback) {
		if (this.reterraforged$positionCorrection) return;
		var connection = (ServerGamePacketListenerImpl) (Object) this;
		var player = connection.player;
		var target = player.serverLevel();
		Set<RelativeMovement> flags = Set.copyOf(relatives);
		if (ExplorationHooks.holdTeleport(player, target, x, y, z, false, () -> {
			connection.teleport(x, y, z, yaw, pitch, flags);
			return true;
		})) callback.cancel();
	}
}
