package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import raccoonman.reterraforged.world.worldgen.structure.CartographerMap;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService.Query;

@Mixin(targets = "net.minecraft.world.entity.npc.VillagerTrades$TreasureMapForEmeralds")
abstract class MixinExplorerMapTrade implements CartographerTradeState.MapListing {
	@Shadow @Final private TagKey<Structure> destination;
	@Shadow @Final private int emeraldCost;
	@Shadow @Final private String displayName;
	@Shadow @Final private Holder<MapDecorationType> destinationType;
	@Shadow @Final private int maxUses;
	@Shadow @Final private int villagerXp;

	@Override
	public TagKey<Structure> reterraforged$mapDestination() {
		return this.destination;
	}

	@WrapOperation(method = "getOffer", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerLevel;findNearestMapStructure(Lnet/minecraft/tags/TagKey;Lnet/minecraft/core/BlockPos;IZ)Lnet/minecraft/core/BlockPos;"))
	private BlockPos reterraforged$prepareSelectedMap(ServerLevel level, TagKey<Structure> destination, BlockPos origin,
			int radius, boolean skipKnown, Operation<BlockPos> original, @Local(argsOnly = true) Entity trader) {
		if (trader instanceof Villager villager && villager.level() == level) {
			CartographerTradeState trades = CartographerTradeState.get(villager, false);
			var draw = trades == null ? null : trades.currentDraw();
			var work = draw == null ? null : CartographerMap.work(level);
			// A transferred roll can continue in a dimension without an async locator.
			if (draw != null && work == null) return null;
			ResourceLocation icon = this.destinationType.unwrapKey().map(key -> key.location()).orElse(null);
			if (work != null && icon != null) {
				Query query = new Query(destination, draw.origin(origin, villager), radius, skipKnown);
				CartographerMap map = new CartographerMap(query, level.dimension().location(), this.emeraldCost,
					this.displayName, icon, this.maxUses, this.villagerXp);
				return draw.locate(map, level, work);
			}
		}
		return original.call(level, destination, origin, radius, skipKnown);
	}

	@WrapOperation(method = "getOffer", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/item/MapItem;renderBiomePreviewMap(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;)V"))
	private void reterraforged$deferPreview(ServerLevel level, ItemStack map, Operation<Void> original,
			@Local(argsOnly = true) Entity trader) {
		if (trader instanceof Villager villager) {
			CartographerTradeState trades = CartographerTradeState.get(villager, false);
			var draw = trades == null ? null : trades.currentDraw();
			if (draw != null && draw.hasTarget()) return;
		}
		original.call(level, map);
	}
}
