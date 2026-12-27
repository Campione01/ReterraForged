package raccoonman.reterraforged.test.othermod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;

/** Another mod that adds a road to every beard, where no piece of a structure says so. */
@Mixin(Beardifier.class)
abstract class MixinRoadInTheSky {
	private static final int ROAD_Y = 350;

	@Inject(method = "compute", at = @At("RETURN"), cancellable = true)
	private void othermod$addRoad(DensityFunction.FunctionContext at, CallbackInfoReturnable<Double> callback) {
		if (at.blockY() == ROAD_Y) {
			callback.setReturnValue(callback.getReturnValueD() + 1.0E6);
		}
	}
}
