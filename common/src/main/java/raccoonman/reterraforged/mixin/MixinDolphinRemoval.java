package raccoonman.reterraforged.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Dolphin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.structure.locate.DolphinTreasureSearch;

@Mixin(Entity.class)
abstract class MixinDolphinRemoval {
	@Inject(method = "setRemoved", at = @At("HEAD"))
	private void reterraforged$detachTreasureRequest(Entity.RemovalReason reason, CallbackInfo ci) {
		if ((Object) this instanceof Dolphin dolphin && !dolphin.level().isClientSide()
				&& ((DolphinTreasureSearch.Host) dolphin).reterraforged$treasureSearch() != null) {
			DolphinTreasureSearch.detach(dolphin);
		}
	}
}
