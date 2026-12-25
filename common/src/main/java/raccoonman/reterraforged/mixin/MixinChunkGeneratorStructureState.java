package raccoonman.reterraforged.mixin;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateChunkAccess;

@Mixin(ChunkGeneratorStructureState.class)
class MixinChunkGeneratorStructureState implements LocateChunkAccess.Rings {
	@Shadow
	@Final
	private RandomState randomState;

	@Shadow
	@Final
	private Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> ringPositions;

	@Shadow
	private boolean hasGeneratedPositions;

	@Override
	public List<ChunkPos> reterraforged$readyLocateRings(ConcentricRingsStructurePlacement placement) {
		CompletableFuture<List<ChunkPos>> future = this.ringPositions.get(placement);
		return future == null || future.isCompletedExceptionally() ? null : future.getNow(null);
	}

	@Override
	public Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> reterraforged$locateRings() {
		return Map.copyOf(this.ringPositions);
	}

	@Inject(method = "ensureStructuresGenerated", at = @At("HEAD"))
	private void reterraforged$skipUninitializedPlacements(CallbackInfo callback) {
		if (HydrologySearch.active((ChunkGeneratorStructureState) (Object) this)) {
			HydrologySearch.checkTime();
			if (!this.hasGeneratedPositions) {
				HydrologySearch.skip();
			}
		}
	}

	@Inject(method = "getRingPositionsFor", at = @At("HEAD"))
	private void reterraforged$skipPendingRing(ConcentricRingsStructurePlacement placement, CallbackInfoReturnable<List<ChunkPos>> callback) {
		if (HydrologySearch.active((ChunkGeneratorStructureState) (Object) this)) {
			HydrologySearch.checkTime();
			CompletableFuture<List<ChunkPos>> future = this.ringPositions.get(placement);
			if (future != null && !future.isDone()) {
				HydrologySearch.skip();
			}
		}
	}

	// REALISTIC: the biome search for each ring position of any structure set runs from RTF's own terrain (StrongholdRingLookup) on the
	// executor thread that runs it; with REALISTIC off the search is handed on unchanged.
	@WrapOperation(
		method = "generateRingPositions",
		at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")
	)
	private CompletableFuture<?> reterraforged$placeRingsFromOwnTerrain(Supplier<?> search, Executor executor, Operation<CompletableFuture<?>> original) {
		GeneratorContext context = (Object) this.randomState instanceof RTFRandomState rtfRandomState ? rtfRandomState.generatorContext() : null;
		return original.call(StrongholdRingLookup.forRings(context == null ? null : context.lookup, search), executor);
	}
}
