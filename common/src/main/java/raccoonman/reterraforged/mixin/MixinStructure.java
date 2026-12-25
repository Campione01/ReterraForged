package raccoonman.reterraforged.mixin;

import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;

import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import raccoonman.reterraforged.world.worldgen.structure.rule.VillageFluvialClearance;

@Mixin(Structure.class)
public class MixinStructure {

	// Kept as a no-op to preserve the existing injector signature (and the published mixin contract). isValidBiome is static
	// and has no Structure instance, so scanning structure rules here applied every rule to every structure (including swamp
	// huts, whose locate search must stay untouched) and threw for non-RTF random states. Village clearance lives on the
	// per-structure hook below.
	@Inject(
		at = @At("HEAD"),
		method = "isValidBiome",
		cancellable = true
	)
	private static void isValidBiome(GenerationStub generationStub, GenerationContext generationContext, CallbackInfoReturnable<Boolean> callback) {
	}

	// REALISTIC only, village structures only: refuse a village generation point too close to a REALISTIC channel or lake.
	@ModifyReturnValue(
		method = "findValidGenerationPoint(Lnet/minecraft/world/level/levelgen/structure/Structure$GenerationContext;)Ljava/util/Optional;",
		at = @At("RETURN"),
		require = 1
	)
	private Optional<GenerationStub> reterraforged$keepVillagesOffRealisticWater(Optional<GenerationStub> original, GenerationContext generationContext) {
		if (original == null || original.isEmpty()) {
			return original;
		}
		Structure structure = (Structure) (Object) this;
		GenerationStub stub = original.get();
		return VillageFluvialClearance.allows(structure, generationContext, stub.position()) ? original : Optional.empty();
	}
}
