package raccoonman.reterraforged.mixin;

import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialCarverShield;

@Mixin(ChunkStatusTasks.class)
class MixinChunkStatusTasks {

	// REALISTIC: the fluvial carver shield joins the chunk's carving mask after the game's old-chunk filter and before the carvers
	// run. Both belong to this chunk's own task; without a fluvial overlay this is a type test and a null check.
	@Inject(
		method = "generateCarvers",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;applyCarvers(Lnet/minecraft/server/level/WorldGenRegion;JLnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/biome/BiomeManager;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/GenerationStep$Carving;)V"
		)
	)
	private static void reterraforged$shieldFluvialLandforms(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache, ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> callback) {
		RandomState randomState = context.level().getChunkSource().randomState();
		if(chunk instanceof ProtoChunk protoChunk && (Object) randomState instanceof RTFRandomState rtfRandomState) {
			GeneratorContext generatorContext = rtfRandomState.generatorContext();
			if(generatorContext != null && generatorContext.fluvialOverlay() != null) {
				FluvialCarverShield shield = FluvialCarverShield.forChunk(protoChunk, generatorContext);
				if(shield != null) {
					CarvingMask mask = protoChunk.getOrCreateCarvingMask(GenerationStep.Carving.AIR);
					mask.setAdditionalMask(FluvialCarverShield.compose(((CarvingMaskAccessor) mask).reterraforged$getAdditionalMask(), shield));
				}
			}
		}
	}
}
