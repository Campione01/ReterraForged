package raccoonman.reterraforged.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CartographyTableMenu;
import net.minecraft.world.inventory.ClickType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;

@Mixin(AbstractContainerMenu.class)
abstract class MixinExplorerMapClick {
	@Inject(method = "clicked", at = @At("HEAD"))
	private void reterraforged$refreshBeforeTake(int slot, int button, ClickType type, Player player, CallbackInfo ci) {
		if (slot == CartographyTableMenu.RESULT_SLOT && (Object) this instanceof CartographyTableMenu table
				&& player instanceof ServerPlayer viewer) {
			PendingExplorerMaps.refreshTable(viewer, table);
		}
	}
}
