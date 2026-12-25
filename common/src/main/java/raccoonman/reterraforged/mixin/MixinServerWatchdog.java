package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.dedicated.ServerWatchdog;
import raccoonman.reterraforged.server.ExplorationHooks;

@Mixin(ServerWatchdog.class)
class MixinServerWatchdog {
	@Shadow
	@Final
	private DedicatedServer server;
	@Shadow
	@Final
	private long maxTickTimeNanos;

	// REALISTIC: time the server thread spent in this tick waiting for a landmass is not counted against max-tick-time, up to 5 minutes
	// a tick (ExplorationHooks.watchdogGrace). The check and the sleep until the next one both read this time, so the sleep lengthens
	// with it and never goes negative. Without a world that follows exploration the grace is 0 and the watchdog is the game's.
	@ModifyExpressionValue(method = "run", at = @At(value = "INVOKE", target = "Lnet/minecraft/Util;getNanos()J"))
	private long reterraforged$landmassWaitsAreNoHang(long now, @Local(ordinal = 0) long nextTickTime) {
		return now - ExplorationHooks.watchdogGrace(this.server, nextTickTime, now, this.maxTickTimeNanos);
	}

	@ModifyArg(method = "run", index = 0, require = 0,
		at = @At(value = "INVOKE", target = "Ljava/lang/Thread;sleep(J)V", remap = false))
	private long reterraforged$sampleChunkWait(long sleepMillis) {
		return ExplorationHooks.watchdogSleep(this.server, sleepMillis, this.maxTickTimeNanos);
	}
}
