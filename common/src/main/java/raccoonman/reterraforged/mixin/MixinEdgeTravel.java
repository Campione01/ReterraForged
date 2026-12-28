package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.ServerEdge;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.ClientEdge;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.DrivenVehicle;

@Mixin(Entity.class)
abstract class MixinEdgeTravel {
	@Inject(method = "move", at = @At("HEAD"), cancellable = true)
	private void reterraforged$stopSelfTravel(MoverType type, Vec3 delta, CallbackInfo ci) {
		if (type != MoverType.SELF) return;
		var root = (Entity) (Object) this;
		if (root instanceof ServerPlayer player) {
			if (ServerEdge.self(player, delta)) ci.cancel();
		} else if (root.isVehicle() && DrivenVehicle.eligible(root)) {
			var driver = root.getControllingPassenger();
			if (driver instanceof ServerPlayer player && ServerEdge.vehicleTravel(player, root, delta)) ci.cancel();
			else if (driver instanceof ClientEdge.Receiver client && client.reterraforged$vehicleTravel(root, delta)) ci.cancel();
		}
	}

	@Inject(method = "removeVehicle", at = @At("RETURN"))
	private void reterraforged$releaseDismounted(CallbackInfo ci) {
		var entity = (Entity) (Object) this;
		if (entity.isPassenger()) return;
		if (entity instanceof ServerPlayer player && player.connection instanceof ServerEdge.Owner owner
				&& owner.reterraforged$edge() != null && owner.reterraforged$edge().mounted()) ServerEdge.dismounted(owner);
		if (entity instanceof ClientEdge.Receiver client) client.reterraforged$dismount();
	}
}
