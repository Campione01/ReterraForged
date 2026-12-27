package raccoonman.reterraforged.mixin;

import java.util.List;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import raccoonman.reterraforged.world.worldgen.structure.MonumentPlacement;

@Mixin(OceanMonumentPieces.MonumentBuilding.class)
abstract class MixinOceanMonumentBuilding implements MonumentPlacement.Building {
	@Shadow @Final private List<StructurePiece> childPieces;

	@Override
	public List<StructurePiece> reterraforged$children() {
		return childPieces;
	}

	// Only new RTF worlds bypass the vanilla minimum of 64 when clearing the building's water box.
	@ModifyExpressionValue(method = "postProcess", at = @At(value = "INVOKE", target = "Ljava/lang/Math;max(II)I"), require = 0)
	private int reterraforged$clearToSea(int original, WorldGenLevel level) {
		return MonumentPlacement.seaLevel(level, original);
	}
}
