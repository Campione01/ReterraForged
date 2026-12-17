package raccoonman.reterraforged.mixin;

import java.util.Map;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.world.entity.npc.VillagerTrades.ItemListing;
import net.minecraft.world.entity.npc.VillagerType;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState.TypeSpecificListing;

@Mixin(targets = "net.minecraft.world.entity.npc.VillagerTrades$TypeSpecificTrade")
abstract class MixinTypeSpecificVillagerTrade implements TypeSpecificListing {
	@Shadow @Final private Map<VillagerType, ItemListing> trades;

	@Override
	public @Nullable ItemListing reterraforged$tradeForType(VillagerType type) {
		return this.trades.get(type);
	}
}
