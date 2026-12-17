package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(ItemEntity.class)
abstract class MixinExplorerMapDrop {
	@ModifyReturnValue(method = "getItem", at = @At("RETURN"))
	private ItemStack reterraforged$resolveDroppedMap(ItemStack stack) {
		var drop = (ItemEntity) (Object) this;
		if (drop.level() instanceof ServerLevel level && ExplorerMapMarker.isPending(stack)) {
			try (var scope = LocateTickAccounting.open(level)) {
				ItemStack result = PendingExplorerMaps.resolve(level, stack);
				if (result != stack) drop.setItem(result);
				return result;
			}
		}
		return stack;
	}
}
