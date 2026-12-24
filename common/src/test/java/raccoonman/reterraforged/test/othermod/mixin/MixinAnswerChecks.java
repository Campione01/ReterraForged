package raccoonman.reterraforged.test.othermod.mixin;

import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import raccoonman.reterraforged.test.othermod.OtherMod;

@Mixin(StructureCheck.class)
abstract class MixinAnswerChecks {
	@WrapOperation(method = "canCreateStructure", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/levelgen/structure/Structure;findValidGenerationPoint(Lnet/minecraft/world/level/levelgen/structure/Structure$GenerationContext;)Ljava/util/Optional;"))
	private Optional<GenerationStub> otherMod$answer(Structure structure, GenerationContext context, Operation<Optional<GenerationStub>> original) {
		return OtherMod.answersChecks ? structure.findValidGenerationPoint(context) : original.call(structure, context);
	}
}
