package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.trading.Merchant;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState;

@Mixin(MerchantMenu.class)
abstract class MixinCartographerMenu implements CartographerTradeState.OpenMenu {
	@Shadow @Final private Merchant trader;
	@Shadow @Final private MerchantContainer tradeContainer;

	@Override
	public boolean reterraforged$usesMerchant(Merchant merchant) {
		return this.trader == merchant;
	}

	@Override
	public int reterraforged$merchantSelection() {
		return ((AccessorCartographerMerchantContainer) this.tradeContainer).reterraforged$selectionHint();
	}

	@Override
	public void reterraforged$updateMerchantResult(int selection) {
		this.tradeContainer.setSelectionHint(selection);
	}
}
