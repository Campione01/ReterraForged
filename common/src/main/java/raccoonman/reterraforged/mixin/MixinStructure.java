package raccoonman.reterraforged.mixin;

import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup.RegistryLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.structure.FluvialStructureFootprint;
import raccoonman.reterraforged.world.worldgen.structure.rule.StructureRule;

@Mixin(Structure.class)
public class MixinStructure {

	@Inject(
		at = @At("HEAD"), 
		method = "isValidBiome",
		cancellable = true
	)
    private static void isValidBiome(GenerationStub generationStub, GenerationContext generationContext, CallbackInfoReturnable<Boolean> callback) {
		RegistryAccess registry = generationContext.registryAccess();
		RegistryLookup<StructureRule> structureRules = registry.lookupOrThrow(RTFRegistries.STRUCTURE_RULE);
		for(StructureRule structureRule : structureRules.listElements().map(Holder::value).toList()) {
			if(!structureRule.test(generationContext.randomState(), generationStub.position())) {
				callback.setReturnValue(false);
			}
		}
    }

	// The start already contains its final pieces, and ChunkGenerator has yet to register it.
	@Inject(method = "generate", at = @At("RETURN"), cancellable = true)
	private void reterraforged$clearFluvialFootprint(RegistryAccess registry, ChunkGenerator generator, BiomeSource biomes,
			RandomState randomState, StructureTemplateManager templates, long seed, ChunkPos chunk, int references,
			LevelHeightAccessor height, Predicate<Holder<Biome>> validBiome, CallbackInfoReturnable<StructureStart> callback) {
		if ((Object) randomState instanceof RTFRandomState rtf) {
			GeneratorContext context = rtf.generatorContext();
			if (context != null && FluvialStructureFootprint.overlapsWater(callback.getReturnValue(), context.fluvialOverlay())) {
				callback.setReturnValue(StructureStart.INVALID_START);
			}
		}
	}
}
