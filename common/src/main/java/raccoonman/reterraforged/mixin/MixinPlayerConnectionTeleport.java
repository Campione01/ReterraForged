package raccoonman.reterraforged.mixin;

import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.util.Mth;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.ServerEdge;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Boundary;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.RelativeMovement;
import raccoonman.reterraforged.server.ExplorationHooks;

@Mixin(ServerGamePacketListenerImpl.class)
abstract class MixinPlayerConnectionTeleport implements ServerEdge.Owner {
	@Shadow private boolean clientIsFloating;
	@Shadow private boolean clientVehicleIsFloating;
	@Shadow private double vehicleFirstGoodX;
	@Shadow private double vehicleFirstGoodY;
	@Shadow private double vehicleFirstGoodZ;
	@Shadow private double vehicleLastGoodX;
	@Shadow private double vehicleLastGoodY;
	@Shadow private double vehicleLastGoodZ;
	@Unique private ServerEdge reterraforged$edge;
	@Unique private Boundary reterraforged$notice;

	@Override public ServerPlayer reterraforged$driver() { return ((ServerGamePacketListenerImpl) (Object) this).player; }
	@Override public Boundary reterraforged$notice() { return this.reterraforged$notice; }
	@Override public void reterraforged$notice(Boundary notice) { this.reterraforged$notice = notice; }

	@Override public ServerEdge reterraforged$edge() { return this.reterraforged$edge; }
	@Override public void reterraforged$edge(ServerEdge edge) { this.reterraforged$edge = edge; }

	@Override public void reterraforged$correctEdge() {
		var connection = (ServerGamePacketListenerImpl) (Object) this;
		var player = connection.player;
		if (player.isPassenger()) {
			var root = player.getRootVehicle();
			this.vehicleLastGoodX = this.vehicleFirstGoodX = root.getX();
			this.vehicleLastGoodY = this.vehicleFirstGoodY = root.getY();
			this.vehicleLastGoodZ = this.vehicleFirstGoodZ = root.getZ();
			connection.send(new ClientboundMoveVehiclePacket(root));
			return;
		}
		this.reterraforged$positionCorrection = true;
		try {
			connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(),
				Set.of(RelativeMovement.Y_ROT, RelativeMovement.X_ROT));
			connection.resetPosition();
		} finally {
			this.reterraforged$positionCorrection = false;
		}
	}

	@Inject(method = "handleMovePlayer", cancellable = true, at = @At(value = "FIELD", ordinal = 0,
		target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;lastGoodX:D", opcode = org.objectweb.asm.Opcodes.GETFIELD))
	private void reterraforged$checkStep(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
		var player = ((ServerGamePacketListenerImpl) (Object) this).player;
		if (ServerEdge.packet(this, player, Mth.clamp(packet.getX(player.getX()), -3.0E7, 3.0E7),
				Mth.clamp(packet.getZ(player.getZ()), -3.0E7, 3.0E7),
				Mth.wrapDegrees(packet.getYRot(player.getYRot())), Mth.wrapDegrees(packet.getXRot(player.getXRot())))) ci.cancel();
	}

	@Inject(method = "handleMoveVehicle", cancellable = true, at = @At(value = "INVOKE", ordinal = 0,
		target = "Lnet/minecraft/world/entity/Entity;getBoundingBox()Lnet/minecraft/world/phys/AABB;"))
	private void reterraforged$checkVehicleStep(ServerboundMoveVehiclePacket packet, CallbackInfo ci) {
		if (ServerEdge.vehicle(this, Mth.clamp(packet.getX(), -3.0E7, 3.0E7), Mth.clamp(packet.getZ(), -3.0E7, 3.0E7),
				Mth.wrapDegrees(packet.getYRot()))) ci.cancel();
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void reterraforged$pollEdge(CallbackInfo ci) {
		ServerEdge.tick(this, ((ServerGamePacketListenerImpl) (Object) this).player);
	}

	@Inject(method = "tick", at = @At(value = "FIELD", ordinal = 0,
		target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;clientIsFloating:Z", opcode = org.objectweb.asm.Opcodes.GETFIELD))
	private void reterraforged$keepMotion(CallbackInfo ci) {
		if (this.reterraforged$edge != null) {
			this.reterraforged$edge.restore();
			if (this.reterraforged$edge.mounted()) this.clientVehicleIsFloating = false;
			else this.clientIsFloating = false;
		}
	}

	@Inject(method = "onDisconnect", at = @At("HEAD"))
	private void reterraforged$releaseEdge(CallbackInfo ci) {
		ServerEdge.release(this);
	}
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
		ServerEdge.teleported(this);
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
