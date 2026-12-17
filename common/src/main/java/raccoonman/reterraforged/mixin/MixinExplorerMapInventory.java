package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(Inventory.class)
abstract class MixinExplorerMapInventory {
	@Shadow @Final public Player player;
	@Shadow public abstract void setItem(int slot, ItemStack stack);

	@ModifyReturnValue(method = "getItem", at = @At("RETURN"))
	private ItemStack reterraforged$resolveExplorerMap(ItemStack stack, int slot) {
		if (this.player.level() instanceof ServerLevel level && ExplorerMapMarker.isPending(stack)) {
			try (var scope = LocateTickAccounting.open(level)) {
				ItemStack result = PendingExplorerMaps.resolve(level, stack);
				if (result != stack) this.setItem(slot, result);
				return result;
			}
		}
		return stack;
	}
}
