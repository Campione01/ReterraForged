package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyClient;

/** The start of every client frame: the frame report samples the time from one start to the next, limiter wait included. */
@Mixin(Minecraft.class)
abstract class MixinMinecraftFrameTiming {
	@Inject(method = "runTick(Z)V", at = @At("HEAD"), require = 1)
	private void reterraforged$frameStarted(boolean renderLevel, CallbackInfo callback) {
		HydrologyClient.frame(System.nanoTime());
	}
}
