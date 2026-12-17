package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.monster.ZombieVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.item.trading.MerchantOffers;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState;

@Mixin(ZombieVillager.class)
abstract class MixinCartographerZombie implements CartographerTradeState.ZombieHost {
	@Shadow private @Nullable MerchantOffers tradeOffers;
	@Unique private @Nullable CompoundTag reterraforged$reservations;

	@Override
	public void reterraforged$copyCartographerTrades(Villager source) {
		CartographerTradeState trades = CartographerTradeState.get(source, false);
		ZombieVillager zombie = (ZombieVillager) (Object) this;
		this.reterraforged$reservations = trades == null ? null : trades.zombify(source, zombie.getUUID());
	}

	@Inject(method = "setVillagerData", at = @At("HEAD"))
	private void reterraforged$clearChangedProfession(VillagerData data, CallbackInfo callback) {
		if (data.getProfession() != VillagerProfession.CARTOGRAPHER) this.reterraforged$reservations = null;
	}

	@Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
	private void reterraforged$saveReservations(CompoundTag tag, CallbackInfo callback) {
		if (this.reterraforged$reservations != null) tag.put(CartographerTradeState.SAVE_KEY, this.reterraforged$reservations.copy());
	}

	@Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
	private void reterraforged$readReservations(CompoundTag tag, CallbackInfo callback) {
		ZombieVillager zombie = (ZombieVillager) (Object) this;
		this.reterraforged$reservations = null;
		if (zombie.getVillagerData().getProfession() == VillagerProfession.CARTOGRAPHER && CartographerTradeState.hasSavedState(tag)) {
			this.reterraforged$reservations = CartographerTradeState.readReservations(tag.getCompound(CartographerTradeState.SAVE_KEY),
				zombie.getUUID(), zombie.level().dimension().location().toString());
		}
	}

	// The XP copy follows the optional offer copy, even when every slot is pending.
	@WrapOperation(method = "finishConversion", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/npc/Villager;setVillagerXp(I)V"))
	private void reterraforged$restoreReservations(Villager villager, int xp, Operation<Void> original) {
		original.call(villager, xp);
		if (this.reterraforged$reservations == null || !CartographerTradeState.isCartographer(villager)
				|| !(villager.level() instanceof ServerLevel level)) return;
		CartographerTradeState trades = CartographerTradeState.get(villager, true);
		if (trades == null) return;
		if (this.tradeOffers == null && this.reterraforged$reservations.getLongArray("offer_order").length == 0) {
			villager.setOffers(new MerchantOffers());
		}
		ZombieVillager zombie = (ZombieVillager) (Object) this;
		trades.cure(villager, level, this.reterraforged$reservations, zombie.getUUID(), this.tradeOffers == null ? 0 : this.tradeOffers.size());
	}
}
