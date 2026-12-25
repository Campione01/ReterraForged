package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import raccoonman.reterraforged.world.worldgen.structure.MonumentPlacement;

@Mixin(targets = "net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces$OceanMonumentPiece")
abstract class MixinOceanMonumentPiece {
	// Resolve once per box, not once per block. Chunk workers can fill different boxes concurrently.
	@Inject(method = "generateWaterBox", at = @At("HEAD"), require = 1)
	private void reterraforged$waterLimit(WorldGenLevel level, BoundingBox box,
			int x1, int y1, int z1, int x2, int y2, int z2, CallbackInfo ci, @Share("sea") LocalIntRef sea) {
		sea.set(MonumentPlacement.seaLevel(level, Integer.MIN_VALUE));
	}

	@ModifyExpressionValue(method = "generateWaterBox", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/WorldGenLevel;getSeaLevel()I"), require = 1)
	private int reterraforged$fillBelowSea(int original, @Share("sea") LocalIntRef sea) {
		return sea.get() == Integer.MIN_VALUE ? original : sea.get();
	}
}
