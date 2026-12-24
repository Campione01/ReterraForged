package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.AbstractMinecartContainer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(AbstractMinecartContainer.class)
abstract class MixinExplorerMapMinecart {
	@ModifyReturnValue(method = "getItem", at = @At("RETURN"))
	private ItemStack reterraforged$resolveCartMap(ItemStack stack, int slot) {
		var cart = (AbstractMinecartContainer) (Object) this;
		if (cart.level() instanceof ServerLevel level && ExplorerMapMarker.isPending(stack)) {
			try (var scope = LocateTickAccounting.open(level)) {
				ItemStack result = PendingExplorerMaps.resolve(level, stack);
				if (result != stack) cart.setItem(slot, result);
				return result;
			}
		}
		return stack;
	}
}
