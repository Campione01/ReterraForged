package raccoonman.reterraforged.mixin;

import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.commands.TeleportCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.server.ExplorationHooks;

@Mixin(TeleportCommand.class)
class MixinTeleportCommand {
	// The loader's teleport command event has accepted the move and supplied its final coordinates.
	@WrapOperation(method = "performTeleport", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;teleportTo("
			+ "Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FF)Z"))
	private static boolean reterraforged$holdCommandTeleport(Entity entity, ServerLevel target, double x, double y, double z,
			Set<RelativeMovement> relatives, float yaw, float pitch, Operation<Boolean> original,
			@Local(argsOnly = true) CommandSourceStack source, @Local(argsOnly = true) TeleportCommand.LookAt facing) {
		if (entity instanceof ServerPlayer player && ExplorationHooks.holdTeleport(player, target, x, y, z, true,
				() -> reterraforged$finishTeleport(player, target, x, y, z, relatives, yaw, pitch, original, source, facing))) {
			return false;
		}
		return original.call(entity, target, x, y, z, relatives, yaw, pitch);
	}

	private static boolean reterraforged$finishTeleport(ServerPlayer player, ServerLevel target, double x, double y, double z,
			Set<RelativeMovement> relatives, float yaw, float pitch, Operation<Boolean> original, CommandSourceStack source,
			TeleportCommand.LookAt facing) {
		if (!original.call(player, target, x, y, z, relatives, yaw, pitch)
				|| player.serverLevel() != target || player.position().distanceToSqr(new Vec3(x, y, z)) > 0.01) return false;
		if (facing != null) facing.perform(source, player);
		if (!player.isFallFlying()) {
			player.setDeltaMovement(player.getDeltaMovement().multiply(1.0, 0.0, 1.0));
			player.setOnGround(true);
		}
		return true;
	}
}
