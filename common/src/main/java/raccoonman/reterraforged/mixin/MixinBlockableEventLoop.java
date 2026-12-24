package raccoonman.reterraforged.mixin;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.util.thread.BlockableEventLoop;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTrace;

@Mixin(BlockableEventLoop.class)
abstract class MixinBlockableEventLoop {
	@WrapMethod(method = "managedBlock")
	private void reterraforged$suspendSearchWhilePumping(BooleanSupplier stop, Operation<Void> original) {
		LocateTrace.managedBlock();
		try (var suspended = HydrologySearch.suspend()) {
			original.call(stop);
		}
	}

	@WrapOperation(method = {"doRunTask", "execute", "executeBlocking", "submit(Ljava/lang/Runnable;)Ljava/util/concurrent/CompletableFuture;"},
		at = @At(value = "INVOKE", target = "Ljava/lang/Runnable;run()V"), require = 4)
	private void reterraforged$suspendSearchWhileRunning(Runnable task, Operation<Void> original) {
		try (var suspended = HydrologySearch.suspend()) {
			original.call(task);
		}
	}

	@WrapOperation(method = "submit(Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;",
		at = @At(value = "INVOKE", target = "Ljava/util/function/Supplier;get()Ljava/lang/Object;"))
	private <V> V reterraforged$suspendSearchWhileSupplying(Supplier<V> supplier, Operation<V> original) {
		try (var suspended = HydrologySearch.suspend()) {
			return original.call(supplier);
		}
	}
}
