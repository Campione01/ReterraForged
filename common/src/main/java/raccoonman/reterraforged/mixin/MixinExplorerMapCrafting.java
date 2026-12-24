package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.MapExtendingRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(MapExtendingRecipe.class)
abstract class MixinExplorerMapCrafting {
	@WrapOperation(method = "matches", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/item/MapItem;getSavedData(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;)Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;"))
	private MapItemSavedData reterraforged$pendingRecipeData(ItemStack stack, Level level, Operation<MapItemSavedData> original) {
		if (ExplorerMapMarker.isPending(stack)) {
			var data = PendingExplorerMaps.craftingData(stack, level);
			if (data != null) return data;
		}
		return original.call(stack, level);
	}
}
