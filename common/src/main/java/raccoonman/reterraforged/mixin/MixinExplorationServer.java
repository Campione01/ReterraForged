package raccoonman.reterraforged.mixin;

import java.util.function.BooleanSupplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.MinecraftServer;
import raccoonman.reterraforged.server.ExplorationHooks;

// Every server tick that runs (an integrated server that is paused skips it): start-ahead samples the players once a second.
@Mixin(MinecraftServer.class)
class MixinExplorationServer {

	@Inject(at = @At("HEAD"), method = "tickServer")
	private void reterraforged$exploreTick(BooleanSupplier hasTimeLeft, CallbackInfo callback) {
		ExplorationHooks.serverTick((MinecraftServer) (Object) this);
	}
}
