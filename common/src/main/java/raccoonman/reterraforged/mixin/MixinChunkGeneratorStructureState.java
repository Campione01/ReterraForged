package raccoonman.reterraforged.mixin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.core.Holder;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;

@Mixin(ChunkGeneratorStructureState.class)
class MixinChunkGeneratorStructureState {
	@Shadow
	@Final
	private RandomState randomState;

	// REALISTIC: each stronghold ring position's biome search runs from RTF's own terrain (StrongholdRingLookup) on the executor thread
	// that runs it; with REALISTIC off, for other ring structures and outside these searches the search is handed on unchanged.
	@WrapOperation(
		method = "generateRingPositions",
		at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")
	)
	private CompletableFuture<?> reterraforged$placeStrongholdsFromOwnTerrain(Supplier<?> search, Executor executor, Operation<CompletableFuture<?>> original,
		@Local(argsOnly = true) Holder<StructureSet> set) {
		GeneratorContext context = (Object) this.randomState instanceof RTFRandomState rtfRandomState ? rtfRandomState.generatorContext() : null;
		return original.call(StrongholdRingLookup.forRings(context == null ? null : context.lookup, set.is(BuiltinStructureSets.STRONGHOLDS), search), executor);
	}
}
