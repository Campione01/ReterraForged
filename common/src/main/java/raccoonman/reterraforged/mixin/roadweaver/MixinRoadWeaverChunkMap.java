package raccoonman.reterraforged.mixin.roadweaver;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.server.level.ChunkGenerationTask;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;

// Observe scheduling before C2ME substitutes its chunk system through a cancellable HEAD hook.
@Mixin(value = ChunkMap.class, priority = 1200)
abstract class MixinRoadWeaverChunkMap {
	@Shadow @Final private ServerLevel level;

	@Inject(method = "updateChunkScheduling", at = @At("HEAD"))
	private void reterraforged$observeStrongerRoadWeaverDemand(long position, int newLevel, ChunkHolder holder, int oldLevel,
			CallbackInfoReturnable<ChunkHolder> callback) {
		if (newLevel < ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS)) RoadWeaverPreview.ordinaryDemand(this.level, position);
	}

	@Inject(method = "scheduleGenerationTask", at = @At("HEAD"))
	private void reterraforged$observeRoadWeaverDependencies(ChunkStatus status, ChunkPos center,
			CallbackInfoReturnable<ChunkGenerationTask> callback) {
		if (status == ChunkStatus.STRUCTURE_STARTS || !status.isOrAfter(ChunkStatus.STRUCTURE_STARTS)) return;
		int radius = ChunkPyramid.GENERATION_PYRAMID.getStepTo(status).getAccumulatedRadiusOf(ChunkStatus.STRUCTURE_STARTS);
		RoadWeaverPreview.ordinaryDependencies(this.level, center, radius);
	}
}
