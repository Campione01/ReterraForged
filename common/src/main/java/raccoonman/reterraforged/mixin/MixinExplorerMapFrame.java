package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.structure.locate.ExplorerMapMarker;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(ItemFrame.class)
abstract class MixinExplorerMapFrame {
	@Shadow @Final private static EntityDataAccessor<ItemStack> DATA_ITEM;

	@ModifyReturnValue(method = "getItem", at = @At("RETURN"))
	private ItemStack reterraforged$resolveFramedMap(ItemStack stack) {
		var frame = (ItemFrame) (Object) this;
		if (frame.level() instanceof ServerLevel level && ExplorerMapMarker.isPending(stack)) {
			try (var scope = LocateTickAccounting.open(level)) {
				ItemStack result = PendingExplorerMaps.resolve(level, stack);
				if (result != stack) frame.getEntityData().set(DATA_ITEM, result);
				return result;
			}
		}
		return stack;
	}
}
