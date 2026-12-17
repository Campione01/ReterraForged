package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.inventory.MerchantContainer;

@Mixin(MerchantContainer.class)
interface AccessorCartographerMerchantContainer {
	@Accessor("selectionHint")
	int reterraforged$selectionHint();
}
