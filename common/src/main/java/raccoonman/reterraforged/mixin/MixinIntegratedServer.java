package raccoonman.reterraforged.mixin;

import java.util.function.BooleanSupplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.server.IntegratedServer;
import raccoonman.reterraforged.server.ExplorationHooks;

// After each tick of a single-player server, paused or not (tickServer returns early after tickPaused): idle while paused.
@Mixin(IntegratedServer.class)
class MixinIntegratedServer {

	@Inject(at = @At("RETURN"), method = "tickServer")
	private void reterraforged$explorePause(BooleanSupplier hasTimeLeft, CallbackInfo callback) {
		IntegratedServer server = (IntegratedServer) (Object) this;
		ExplorationHooks.paused(server, server.isPaused());
	}
}
