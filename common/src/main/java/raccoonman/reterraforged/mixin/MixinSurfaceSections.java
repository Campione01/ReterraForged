package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.densityfunction.NoiseRows;
import raccoonman.reterraforged.world.worldgen.surface.CornerBiomes;
import raccoonman.reterraforged.world.worldgen.surface.SurfaceSections;

/** Where a column of the surface step begins and ends for {@link SurfaceSections}, with RTF terrain only. */
@Mixin(SurfaceSystem.class)
abstract class MixinSurfaceSections {
	@WrapMethod(method = "buildSurface")
	private void reterraforged$openSurfaceSections(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, Operation<Void> original) {
		boolean terrain = (Object) randomState instanceof RTFRandomState rtfRandomState && rtfRandomState.generatorContext() != null;
		if (terrain) {
			NoiseRows.reportMissingHook(((RTFRandomState) (Object) randomState).airProof(), chunk, noiseChunk);
			biomeManager = CornerBiomes.forChunk(biomeManager, chunk);
		}
		try (SurfaceSections sections = terrain ? SurfaceSections.open(chunk) : null) {
			original.call(randomState, biomeManager, biomes, useLegacyRandom, context, chunk, noiseChunk, ruleSource);
		}
	}

	@Inject(
		method = "buildSurface",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/SurfaceRules$Context;updateXZ(II)V")
	)
	private void reterraforged$beginSurfaceColumn(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, CallbackInfo callback) {
		SurfaceSections sections = reterraforged$sections(chunk);
		if (sections != null) {
			sections.beginColumn();
		}
	}

	// The first of the two questions for a frozen ocean, asked in every column right after its last block.
	@Inject(
		method = "buildSurface",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/core/Holder;is(Lnet/minecraft/resources/ResourceKey;)Z", ordinal = 1)
	)
	private void reterraforged$endSurfaceColumn(RandomState randomState, BiomeManager biomeManager, Registry<Biome> biomes, boolean useLegacyRandom, WorldGenerationContext context, ChunkAccess chunk, NoiseChunk noiseChunk, SurfaceRules.RuleSource ruleSource, CallbackInfo callback) {
		SurfaceSections sections = reterraforged$sections(chunk);
		if (sections != null) {
			sections.endColumn();
		}
	}

	@Unique
	private static SurfaceSections reterraforged$sections(ChunkAccess chunk) {
		return (Object) chunk instanceof SurfaceSections.Slot slot ? slot.reterraforged$surfaceSections() : null;
	}
}
