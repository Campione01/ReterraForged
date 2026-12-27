package com.yungnickyoung.minecraft.yungsapi.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier.EnhancedBeardifierData;
import com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier.EnhancedBeardifierRigid;
import com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier.EnhancedJigsawJunction;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.TestBeards;

@Mixin(Beardifier.class)
abstract class BeardifierMixin implements EnhancedBeardifierData {
	@Override
	public ObjectListIterator<EnhancedBeardifierRigid> yungsapi_getEnhancedPieceIterator() {
		return TestBeards.yungPieces.iterator();
	}

	@Override
	public ObjectListIterator<EnhancedJigsawJunction> yungsapi_getEnhancedJunctionIterator() {
		return TestBeards.yungJunctions.iterator();
	}

	@ModifyReturnValue(method = "compute", at = @At("RETURN"))
	private double yungsapi_calculateDensity(double original, DensityFunction.FunctionContext at) {
		return original + TestBeards.yung(at);
	}
}
