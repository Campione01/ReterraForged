package raccoonman.reterraforged.mixin;

import java.util.function.Consumer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.DrivenVehicle;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.ClientEdge;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Boundary;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Proposal;

@Mixin(LocalPlayer.class)
abstract class MixinLocalPlayerEdge implements ClientEdge.Receiver {
	@Unique private ClientEdge reterraforged$prediction;

	@Override public void reterraforged$boundary(Boundary boundary, Consumer<Proposal> reply) {
		if (this.reterraforged$prediction == null) this.reterraforged$prediction = new ClientEdge();
		var player = (LocalPlayer) (Object) this;
		if (player.isPassenger() && !DrivenVehicle.controlled(player.getRootVehicle(), player)) return;
		this.reterraforged$prediction.accept(player.getRootVehicle(), boundary, reply);
	}

	@Override public boolean reterraforged$vehicleTravel(Entity root, Vec3 delta) {
		return this.reterraforged$prediction != null && DrivenVehicle.controlled(root, (LocalPlayer) (Object) this)
			&& this.reterraforged$prediction.stop(root, delta);
	}

	@Override public void reterraforged$vehicleCorrection(Entity root) {
		if (this.reterraforged$prediction != null && DrivenVehicle.controlled(root, (LocalPlayer) (Object) this)) {
			this.reterraforged$prediction.corrected(root);
		}
	}

	@Override public void reterraforged$dismount() {
		if (this.reterraforged$prediction != null) this.reterraforged$prediction.reset();
	}

	@Inject(method = "move", at = @At("HEAD"), cancellable = true)
	private void reterraforged$beforeLocalStep(MoverType type, Vec3 delta, CallbackInfo ci) {
		var player = (LocalPlayer) (Object) this;
		if (this.reterraforged$prediction != null && type == MoverType.SELF && !player.isPassenger()
				&& this.reterraforged$prediction.stop(player, delta)) ci.cancel();
	}

	@Inject(method = "tick", at = @At("RETURN"))
	private void reterraforged$settleLocalStep(CallbackInfo ci) {
		if (this.reterraforged$prediction == null) return;
		var player = (LocalPlayer) (Object) this;
		var root = player.getRootVehicle();
		if (root != player && !DrivenVehicle.controlled(root, player)) this.reterraforged$prediction.reset();
		else this.reterraforged$prediction.finish(root);
	}
}
