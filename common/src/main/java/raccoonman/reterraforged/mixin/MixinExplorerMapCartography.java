package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.CartographyTableMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.MapPostProcessing;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(CartographyTableMenu.class)
abstract class MixinExplorerMapCartography {
	@Shadow @Final private ContainerLevelAccess access;
	@Shadow @Final private ResultContainer resultContainer;

	@WrapMethod(method = "setupResultSlot")
	private void reterraforged$setupPendingMapResult(ItemStack map, ItemStack material, ItemStack previous, Operation<Void> original) {
		if (!ExplorerMapMarker.isPending(map)) {
			original.call(map, material, previous);
			return;
		}
		boolean handled = this.access.evaluate((level, pos) -> {
			if (!(level instanceof ServerLevel server) || !PendingExplorerMaps.enabled(server)) return false;
			try (var scope = LocateTickAccounting.open(server)) {
				var metadata = PendingExplorerMaps.craftingData(map, level);
				if (metadata == null) return false;
				ItemStack result;
				if (material.is(Items.PAPER) && !metadata.locked && metadata.scale < 4) {
					result = map.copyWithCount(1);
					result.set(DataComponents.MAP_POST_PROCESSING, MapPostProcessing.SCALE);
				} else if (material.is(Items.GLASS_PANE) && !metadata.locked) {
					result = map.copyWithCount(1);
					result.set(DataComponents.MAP_POST_PROCESSING, MapPostProcessing.LOCK);
				} else if (material.is(Items.MAP)) {
					result = map.copyWithCount(2);
				} else {
					result = ItemStack.EMPTY;
				}
				if (!ItemStack.matches(result, previous)) {
					this.resultContainer.setItem(CartographyTableMenu.RESULT_SLOT, result);
					((CartographyTableMenu) (Object) this).broadcastChanges();
				}
				return true;
			}
		}).orElse(false);
		if (!handled) original.call(map, material, previous);
	}
}
