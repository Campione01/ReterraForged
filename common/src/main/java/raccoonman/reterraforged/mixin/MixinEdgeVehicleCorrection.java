package raccoonman.reterraforged.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.ClientEdge;

@Mixin(ClientPacketListener.class)
abstract class MixinEdgeVehicleCorrection {
	@Inject(method = "handleMoveVehicle", at = @At("RETURN"))
	private void reterraforged$reseat(ClientboundMoveVehiclePacket packet, CallbackInfo ci) {
		var player = Minecraft.getInstance().player;
		if ((Object) player instanceof ClientEdge.Receiver client && player.connection == (Object) this && player.isPassenger()) {
			client.reterraforged$vehicleCorrection(player.getRootVehicle());
		}
	}
}
