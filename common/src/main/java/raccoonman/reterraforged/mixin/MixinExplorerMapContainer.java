package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(RandomizableContainerBlockEntity.class)
abstract class MixinExplorerMapContainer {
	@ModifyReturnValue(method = "getItem", at = @At("RETURN"))
	private ItemStack reterraforged$resolveContainerMap(ItemStack stack, int slot) {
		var container = (RandomizableContainerBlockEntity) (Object) this;
		if (container.getLevel() instanceof ServerLevel level && ExplorerMapMarker.isPending(stack)) {
			try (var scope = LocateTickAccounting.open(level)) {
				ItemStack result = PendingExplorerMaps.resolve(level, stack);
				if (result != stack) container.setItem(slot, result);
				return result;
			}
		}
		return stack;
	}
}
