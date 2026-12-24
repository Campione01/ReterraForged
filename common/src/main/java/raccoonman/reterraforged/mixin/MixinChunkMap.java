package raccoonman.reterraforged.mixin;

import java.util.concurrent.Executor;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.datafixers.DataFixer;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.entity.ChunkStatusUpdateListener;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.DimensionDataStorage;
import net.minecraft.world.level.storage.LevelStorageSource;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.surface.StrataModeReporter;

@Mixin(ChunkMap.class)
public class MixinChunkMap {
	@Shadow
    private RandomState randomState;
	@Shadow
	@Final
	ServerLevel level;
	
	@Inject(
		at = @At("TAIL"),
		method = "<init>"
	)
	public void ChunkMap(ServerLevel serverLevel, LevelStorageSource.LevelStorageAccess storageAccess, DataFixer dataFixer, StructureTemplateManager templateLoader, Executor executor, BlockableEventLoop<Runnable> eventLoop, LightChunkGetter lightChunkGetter, ChunkGenerator chunkGenerator, ChunkProgressListener chunkProgressListener, ChunkStatusUpdateListener chunkStatusListener, Supplier<DimensionDataStorage> dimensionStorage, int viewDistance, boolean syncChunkWrites, CallbackInfo callback) {
		if((Object) this.randomState instanceof RTFRandomState rtfRandomState) {
			rtfRandomState.initialize(serverLevel, chunkGenerator);
			StrataModeReporter.arm(this.randomState, serverLevel.dimension(), rtfRandomState.generatorContext() != null,
				serverLevel.getServer());
		}
	}

	@Inject(
		at = @At("TAIL"),
		method = "close"
	)
	public void close(CallbackInfo callback) {
		if ((Object) this.randomState instanceof RTFRandomState rtfRandomState) {
			rtfRandomState.closeGeneratorContext();
		}
	}

	// Every way a chunk reaches the disk goes through save; its callers take false for a chunk that needs no saving.
	@Inject(method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z", at = @At("HEAD"), cancellable = true)
	private void reterraforged$leaveChunkOut(ChunkAccess chunk, CallbackInfoReturnable<Boolean> callback) {
		if (!ExplorationHooks.mayStore(this.level, chunk)) callback.setReturnValue(false);
	}

	@WrapMethod(method = "close")
	private void reterraforged$closeGeneratorContext(Operation<Void> original) {
		boolean completed = false;
		try {
			original.call();
			completed = true;
		} finally {
			if (!completed && (Object) this.randomState instanceof RTFRandomState rtfRandomState) {
				rtfRandomState.closeGeneratorContext();
			}
		}
	}
}
