package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.trading.MerchantOffers;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;

@Mixin(Villager.class)
abstract class MixinCartographerOffers implements CartographerTradeState.Host {
	@Unique
	private @Nullable CartographerTradeState reterraforged$mapTrades;
	@Unique
	private boolean reterraforged$levelingUp;

	@Override
	public @Nullable CartographerTradeState reterraforged$cartographerTrades(boolean create) {
		if (create && this.reterraforged$mapTrades == null) {
			this.reterraforged$mapTrades = new CartographerTradeState((Villager) (Object) this);
		}
		return this.reterraforged$mapTrades;
	}

	@WrapMethod(method = "setVillagerData")
	private void reterraforged$changeCartographerData(VillagerData next, Operation<Void> original) {
		Villager villager = (Villager) (Object) this;
		VillagerData previous = villager.getVillagerData();
		boolean professionChanged = previous.getProfession() != next.getProfession();
		if (professionChanged && this.reterraforged$mapTrades != null) this.reterraforged$mapTrades.reset();
		original.call(next);
		if (!this.reterraforged$levelingUp && (professionChanged || previous.getLevel() != next.getLevel()
				|| previous.getType() != next.getType())) this.reterraforged$refreshPrefetch();
	}

	@WrapMethod(method = "increaseMerchantCareer")
	private void reterraforged$refreshPrefetchAfterUnlock(Operation<Void> original) {
		this.reterraforged$levelingUp = true;
		try {
			original.call();
		} finally {
			this.reterraforged$levelingUp = false;
		}
		this.reterraforged$refreshPrefetch();
	}

	@Inject(method = "tick", at = @At("TAIL"))
	private void reterraforged$retryPrefetch(CallbackInfo callback) {
		Villager villager = (Villager) (Object) this;
		if (this.reterraforged$mapTrades != null) this.reterraforged$mapTrades.continueFallback(villager);
		if (villager.tickCount % 20 == 0) this.reterraforged$refreshPrefetch();
	}

	@Unique
	private void reterraforged$refreshPrefetch() {
		Villager villager = (Villager) (Object) this;
		if (CartographerTradeState.isCartographer(villager) && villager.level() instanceof ServerLevel level
				&& level.getEntity(villager.getUUID()) == villager && LevelStructureLocateService.enabled(level)) {
			this.reterraforged$cartographerTrades(true).updatePrefetch(villager, level);
		}
	}

	@WrapOperation(method = "mobInteract", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/npc/Villager;getOffers()Lnet/minecraft/world/item/trading/MerchantOffers;"))
	private MerchantOffers reterraforged$checkMapsBeforeOpening(Villager villager, Operation<MerchantOffers> original) {
		MerchantOffers offers = original.call(villager);
		if (CartographerTradeState.isCartographer(villager) && villager.level() instanceof ServerLevel level) {
			if (this.reterraforged$mapTrades != null) this.reterraforged$mapTrades.checkReady(villager, level);
		}
		return offers;
	}

	@Inject(method = "restock", at = @At("HEAD"))
	private void reterraforged$checkMapsBeforeRestock(CallbackInfo callback) {
		Villager villager = (Villager) (Object) this;
		if (this.reterraforged$mapTrades != null && villager.level() instanceof ServerLevel level) {
			this.reterraforged$mapTrades.checkReady(villager, level);
		}
	}

	@Inject(method = "setTradingPlayer", at = @At("RETURN"))
	private void reterraforged$orderFinishedMapsAfterTrading(@Nullable Player player, CallbackInfo callback) {
		if (player == null && this.reterraforged$mapTrades != null) this.reterraforged$mapTrades.closeMenu((Villager) (Object) this);
	}

	// Zombie.killedEntity copies the offers inside super.die.
	@Inject(method = "die", at = @At("RETURN"))
	private void reterraforged$cancelDeadCartographer(DamageSource reason, CallbackInfo callback) {
		if (this.reterraforged$mapTrades != null) this.reterraforged$mapTrades.reset();
	}

	@Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
	private void reterraforged$writeMapSlots(CompoundTag tag, CallbackInfo callback) {
		if (this.reterraforged$mapTrades != null) this.reterraforged$mapTrades.save((Villager) (Object) this, tag);
	}

	@Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
	private void reterraforged$readMapSlots(CompoundTag tag, CallbackInfo callback) {
		Villager villager = (Villager) (Object) this;
		if (CartographerTradeState.hasSavedState(tag) && CartographerTradeState.isCartographer(villager)
				&& villager.level() instanceof ServerLevel level) {
			try (var timing = LevelStructureLocateService.enabled(level) ? LocateTickAccounting.open(level) : null) {
				this.reterraforged$cartographerTrades(true).load(villager, level, tag);
			}
		}
	}
}
