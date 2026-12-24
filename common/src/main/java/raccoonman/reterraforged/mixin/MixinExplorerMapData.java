package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Mixin;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(MapItemSavedData.class)
abstract class MixinExplorerMapData {
	@WrapMethod(method = "tickCarriedBy")
	private void reterraforged$trackExplorerMapViewer(Player player, ItemStack stack, Operation<Void> original) {
		if (!(player instanceof ServerPlayer viewer)
				|| !PendingExplorerMaps.manages(viewer.serverLevel(), stack.get(DataComponents.MAP_ID))) {
			original.call(player, stack);
			return;
		}
		try (var scope = LocateTickAccounting.open(viewer.serverLevel())) {
			original.call(player, stack);
		}
	}

	@WrapMethod(method = "getUpdatePacket")
	private Packet<?> reterraforged$buildExplorerMapUpdate(MapId id, Player player, Operation<Packet<?>> original) {
		if (!(player instanceof ServerPlayer viewer)
				|| !PendingExplorerMaps.manages(viewer.serverLevel(), id)) {
			return original.call(id, player);
		}
		try (var scope = LocateTickAccounting.open(viewer.serverLevel())) {
			return original.call(id, player);
		}
	}
}
