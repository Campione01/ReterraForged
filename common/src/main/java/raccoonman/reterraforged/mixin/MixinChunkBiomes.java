package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;

@Mixin(NoiseBasedChunkGenerator.class)
class MixinChunkBiomes {
	@WrapOperation(method = "doCreateBiomes", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/chunk/ChunkAccess;fillBiomesFromNoise(Lnet/minecraft/world/level/biome/BiomeResolver;Lnet/minecraft/world/level/biome/Climate$Sampler;)V"))
	private void reterraforged$shareOutTheLand(ChunkAccess chunk, BiomeResolver resolver, Climate.Sampler sampler, Operation<Void> original,
			@Local(argsOnly = true) RandomState state, @Local NoiseChunk noise) {
		original.call(chunk, resolver, ManagedClimate.forChunk(sampler, state, noise));
	}
}
