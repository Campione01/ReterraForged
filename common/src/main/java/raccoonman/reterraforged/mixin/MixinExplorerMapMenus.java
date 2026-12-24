package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.vehicle.ChestBoat;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CartographyTableMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.HorseInventoryMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(ServerPlayer.class)
abstract class MixinExplorerMapMenus {
	@Inject(method = "initMenu", at = @At("HEAD"))
	private void reterraforged$resolveInitialMenuMaps(AbstractContainerMenu menu, CallbackInfo ci) {
		this.reterraforged$resolveMaps(menu);
	}

	@WrapOperation(method = "tick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;broadcastChanges()V"))
	private void reterraforged$resolveVisibleMaps(AbstractContainerMenu menu, Operation<Void> original) {
		this.reterraforged$resolveMaps(menu);
		original.call(menu);
	}

	@org.spongepowered.asm.mixin.Unique
	private void reterraforged$resolveMaps(AbstractContainerMenu menu) {
		var player = (ServerPlayer) (Object) this;
		ItemStack cursor = menu.getCarried();
		if (ExplorerMapMarker.isPending(cursor)) {
			try (var scope = LocateTickAccounting.open(player.serverLevel())) {
				var resolved = PendingExplorerMaps.resolve(player.serverLevel(), cursor);
				if (resolved != cursor) menu.setCarried(resolved);
			}
		}
		if (menu instanceof CartographyTableMenu table) {
			PendingExplorerMaps.refreshTable(player, table);
		} else if (menu instanceof HorseInventoryMenu || menu instanceof ChestMenu chest
				&& (chest.getContainer() == player.getEnderChestInventory() || chest.getContainer() instanceof ChestBoat)) {
			for (var slot : menu.slots) {
				if (slot.container == player.getInventory()) continue;
				var stack = slot.getItem();
				if (!ExplorerMapMarker.isPending(stack)) continue;
				var resolved = PendingExplorerMaps.resolve(player.serverLevel(), stack);
				if (resolved != stack) slot.set(resolved);
			}
		}
	}
}
