package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import raccoonman.reterraforged.world.worldgen.structure.CartographerMap;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;

@Mixin(targets = "net.minecraft.server.level.ServerLevel$EntityCallbacks")
abstract class MixinCartographerEntities {
	@Inject(method = "onTrackingStart(Lnet/minecraft/world/entity/Entity;)V", at = @At("TAIL"))
	private void reterraforged$resumeTrackedCartographer(Entity entity, CallbackInfo callback) {
		if (entity instanceof Villager villager && CartographerTradeState.isCartographer(villager)
				&& entity.level() instanceof ServerLevel level) {
			CartographerTradeState trades = CartographerTradeState.get(villager, CartographerMap.work(level) != null);
			if (trades == null) return;
			try (var timing = LocateTickAccounting.open(level)) {
				trades.loaded(villager, level);
			}
		}
	}

	@Inject(method = "onTrackingEnd(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"))
	private void reterraforged$suspendUntrackedCartographer(Entity entity, CallbackInfo callback) {
		if (entity instanceof Villager villager) {
			CartographerTradeState trades = CartographerTradeState.get(villager, false);
			if (trades != null) {
				try (var timing = villager.level() instanceof ServerLevel level && LevelStructureLocateService.enabled(level)
						? LocateTickAccounting.open(level) : null) {
					trades.unloaded();
				}
			}
		}
	}
}
