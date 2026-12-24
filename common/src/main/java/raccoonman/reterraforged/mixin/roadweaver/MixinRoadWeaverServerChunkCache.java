package raccoonman.reterraforged.mixin.roadweaver;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;

@Mixin(ServerChunkCache.class)
abstract class MixinRoadWeaverServerChunkCache {
	@Shadow @Final private ServerLevel level;

	@WrapMethod(method = "getChunk")
	private ChunkAccess reterraforged$publishWarmRoadWeaverStarts(int x, int z, ChunkStatus status, boolean load,
			Operation<ChunkAccess> original) {
		boolean ordinary = load && status.isOrAfter(ChunkStatus.STRUCTURE_STARTS);
		if (ordinary) RoadWeaverPreview.ordinaryDemand(this.level, ChunkPos.asLong(x, z));
		ChunkAccess chunk = original.call(x, z, status, load);
		if (ordinary) RoadWeaverPreview.beforeOrdinaryRead(this.level, chunk);
		return chunk;
	}

	@WrapMethod(method = "getChunkFutureMainThread")
	private CompletableFuture<ChunkResult<ChunkAccess>> reterraforged$publishWarmRoadWeaverFuture(int x, int z,
			ChunkStatus status, boolean load, Operation<CompletableFuture<ChunkResult<ChunkAccess>>> original) {
		// The locate invoker passes false. A genuine request keeps the native future and publishes before its result is read.
		boolean ordinary = load && status.isOrAfter(ChunkStatus.STRUCTURE_STARTS) && RoadWeaverPreview.enabled(this.level);
		if (ordinary) RoadWeaverPreview.ordinaryDemand(this.level, ChunkPos.asLong(x, z));
		CompletableFuture<ChunkResult<ChunkAccess>> future = original.call(x, z, status, load);
		if (!ordinary) return future;
		return future.thenApply(result -> {
			RoadWeaverPreview.beforeOrdinaryRead(this.level, result.orElse(null));
			return result;
		});
	}
}
