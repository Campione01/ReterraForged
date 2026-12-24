package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import raccoonman.reterraforged.world.worldgen.HydrologySearch;

@Mixin(targets = "net.minecraft.server.level.ServerChunkCache$MainThreadExecutor")
abstract class MixinChunkCacheExecutor {
	// This override also runs generation and lighting work before the ordinary event-loop task.
	@WrapMethod(method = "pollTask")
	private boolean reterraforged$suspendSearchWhilePollingChunks(Operation<Boolean> original) {
		try (var suspended = HydrologySearch.suspend()) {
			return original.call();
		}
	}
}
