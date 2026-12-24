package raccoonman.reterraforged.mixin.roadweaver;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;

@Mixin(ServerLevel.class)
abstract class MixinRoadWeaverServerLevel implements RoadWeaverPreview.Host {
	@Shadow @Final private StructureCheck structureCheck;
	@Unique @Nullable private volatile RoadWeaverPreview reterraforged$roadWeaverPreview;

	@Inject(method = "<init>", at = @At("RETURN"))
	private void reterraforged$loadRoadWeaverDeferredStarts(CallbackInfo callback) {
		ServerLevel level = (ServerLevel) (Object) this;
		if (level.dimension() == Level.OVERWORLD && HydrologySearch.enabled(level)) {
			this.reterraforged$roadWeaverPreview = RoadWeaverPreview.open(level);
		}
	}

	@Override
	public RoadWeaverPreview reterraforged$roadWeaverPreview() {
		return this.reterraforged$roadWeaverPreview;
	}

	@Override
	public void reterraforged$roadWeaverStartsChanged(ChunkAccess chunk, boolean updateStructureCheck) {
		ServerLevel level = (ServerLevel) (Object) this;
		level.getServer().execute(() -> {
			if (updateStructureCheck) this.structureCheck.onStructureLoad(chunk.getPos(), chunk.getAllStarts());
			LevelStructureLocateService.roadWeaverStartsChanged(level, chunk);
		});
	}
}
