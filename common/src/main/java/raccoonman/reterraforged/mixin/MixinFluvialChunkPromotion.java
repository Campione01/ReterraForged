package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;

@Mixin(LevelChunk.class)
abstract class MixinFluvialChunkPromotion {
	@Inject(method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V",
		at = @At("RETURN"))
	private void reterraforged$copyFluvialFreezeProtection(ServerLevel level, ProtoChunk source, LevelChunk.PostLoadProcessor postLoad, CallbackInfo ci) {
		FluvialFreezeProtection.copy(source, (LevelChunk) (Object) this);
	}

	// The carvers of the chunks around ask for the biome at this chunk's corner, and the answer reads the terrain tile there. Only where that
	// read always loads the tile the answer depends on nothing but the place, and may stay when the chunk becomes full.
	@Inject(method = "<init>(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V",
		at = @At("RETURN"))
	private void reterraforged$keepCarverBiome(ServerLevel level, ProtoChunk source, LevelChunk.PostLoadProcessor postLoad, CallbackInfo ci) {
		BiomeGenerationSettings carvers = ((CarverBiomeAccessor) source).reterraforged$getCarverBiome();
		if (carvers != null && (Object) level.getChunkSource().randomState() instanceof RTFRandomState rtfRandomState) {
			GeneratorContext context = rtfRandomState.generatorContext();
			if (context != null && context.lookup.requiresSamplerTile(false)) {
				((CarverBiomeAccessor) this).reterraforged$setCarverBiome(carvers);
			}
		}
	}
}
