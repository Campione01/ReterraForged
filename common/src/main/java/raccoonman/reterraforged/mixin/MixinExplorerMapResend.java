package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.saveddata.maps.MapId;
import org.spongepowered.asm.mixin.Mixin;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(ServerCommonPacketListenerImpl.class)
abstract class MixinExplorerMapResend {
	@WrapMethod(method = "send(Lnet/minecraft/network/protocol/Packet;)V")
	private void reterraforged$sendExplorerMapUpdate(Packet<?> packet, Operation<Void> original) {
		if (!((Object) this instanceof ServerGamePacketListenerImpl listener)) {
			original.call(packet);
			return;
		}
		MapId id = switch (packet) {
			case ClientboundMapItemDataPacket map -> map.mapId();
			case ClientboundContainerSetSlotPacket slot -> slot.getItem().get(DataComponents.MAP_ID);
			default -> null;
		};
		if (id == null || !PendingExplorerMaps.manages(listener.player.serverLevel(), id)) {
			original.call(packet);
			return;
		}
		try (var scope = LocateTickAccounting.open(listener.player.serverLevel())) {
			original.call(packet);
		}
	}
}
