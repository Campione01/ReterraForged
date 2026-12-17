package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.monster.ZombieVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.trading.MerchantOffers;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState;

@Mixin(Zombie.class)
abstract class MixinCartographerZombification {
	@WrapOperation(method = "killedEntity", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/monster/ZombieVillager;setTradeOffers(Lnet/minecraft/world/item/trading/MerchantOffers;)V"))
	private void reterraforged$copyReservations(ZombieVillager zombie, MerchantOffers offers, Operation<Void> original,
			@Local(argsOnly = true) LivingEntity victim) {
		original.call(zombie, offers);
		if (victim instanceof Villager villager && CartographerTradeState.isCartographer(villager)
				&& zombie instanceof CartographerTradeState.ZombieHost host) {
			host.reterraforged$copyCartographerTrades(villager);
		}
	}
}
