package raccoonman.reterraforged.mixin;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentStructure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import raccoonman.reterraforged.world.worldgen.structure.MonumentPlacement;

@Mixin(OceanMonumentStructure.class)
abstract class MixinOceanMonumentStructure {
	@Inject(method = "generatePieces", at = @At("TAIL"), require = 1)
	private static void reterraforged$fit(StructurePiecesBuilder builder, Structure.GenerationContext context, CallbackInfo ci) {
		MonumentPlacement.fit(builder.build(), context);
	}

	@Inject(method = "regeneratePiecesAfterLoad", at = @At("RETURN"), require = 1)
	private static void reterraforged$restore(ChunkPos pos, long seed, PiecesContainer saved, CallbackInfoReturnable<PiecesContainer> cir) {
		MonumentPlacement.restore(saved, cir.getReturnValue());
	}
}
