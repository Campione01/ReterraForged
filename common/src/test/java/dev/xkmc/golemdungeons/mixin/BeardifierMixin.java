package dev.xkmc.golemdungeons.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import it.unimi.dsi.fastutil.objects.ObjectList;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.structure.StructurePiece;

@Mixin(Beardifier.class)
abstract class BeardifierMixin {
	@WrapOperation(method = "method_42694", at = @At(value = "INVOKE",
		target = "Lit/unimi/dsi/fastutil/objects/ObjectList;add(Ljava/lang/Object;)Z", ordinal = 1))
	private static boolean golemdungeons$add(ObjectList<Beardifier.Rigid> pieces, Object value, Operation<Boolean> original,
			@Local StructurePiece piece) {
		return original.call(pieces, value);
	}
}
