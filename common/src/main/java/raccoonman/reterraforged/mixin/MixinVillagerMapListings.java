package raccoonman.reterraforged.mixin;

import java.util.ArrayList;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerTrades.ItemListing;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import raccoonman.reterraforged.world.worldgen.structure.CartographerMap;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;

@Mixin(AbstractVillager.class)
abstract class MixinVillagerMapListings {
	@WrapMethod(method = "addOffersFromItemListings")
	private void reterraforged$trackCartographerRoll(MerchantOffers offers, ItemListing[] listings, int count, Operation<Void> original) {
		if (!((Object) this instanceof Villager villager) || !CartographerTradeState.isCartographer(villager)
				|| !(villager.level() instanceof ServerLevel level) || CartographerMap.work(level) == null) {
			original.call(offers, listings, count);
			return;
		}
		try (var timing = LocateTickAccounting.open(level)) {
			CartographerTradeState trades = CartographerTradeState.get(villager, true);
			if (trades == null) {
				original.call(offers, listings, count);
				return;
			}
			var roll = trades.beginRoll(villager, offers, listings);
			try {
				original.call(offers, listings, count);
			} finally {
				trades.endRoll(roll);
			}
		}
	}

	@WrapOperation(method = "addOffersFromItemListings", at = @At(value = "INVOKE",
		target = "Ljava/util/ArrayList;remove(I)Ljava/lang/Object;", remap = false))
	private Object reterraforged$recordListingDraw(ArrayList<?> remaining, int index, Operation<Object> original) {
		Object listing = original.call(remaining, index);
		if ((Object) this instanceof Villager villager) {
			CartographerTradeState trades = CartographerTradeState.get(villager, false);
			if (trades != null) trades.selected(index);
		}
		return listing;
	}

	@WrapOperation(method = "addOffersFromItemListings", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/npc/VillagerTrades$ItemListing;getOffer(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/util/RandomSource;)Lnet/minecraft/world/item/trading/MerchantOffer;"))
	private MerchantOffer reterraforged$reserveSelectedSlot(ItemListing listing, Entity trader, RandomSource random,
			Operation<MerchantOffer> original, @Local(index = 5) LocalIntRef selected) {
		CartographerTradeState trades = trader instanceof Villager villager ? CartographerTradeState.get(villager, false) : null;
		var draw = trades == null ? null : trades.beginDraw(random);
		if (draw == null) return original.call(listing, trader, random);
		MerchantOffer offer;
		try {
			offer = original.call(listing, trader, random);
		} catch (RuntimeException | Error failure) {
			trades.abortDraw(draw);
			throw failure;
		}
		if (trades.endDraw((Villager) trader, draw, offer)) selected.set(selected.get() + 1);
		return offer;
	}
}
