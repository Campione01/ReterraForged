package com.finndog.moogs_structures.mixins.terrainadaptation;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.finndog.moogs_structures.world.structures.terrainadaptation.beardifier.EnhancedBeardifierData;
import com.finndog.moogs_structures.world.structures.terrainadaptation.beardifier.EnhancedBeardifierRigid;
import com.finndog.moogs_structures.world.structures.terrainadaptation.beardifier.EnhancedJigsawJunction;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.TestBeards;

@Mixin(Beardifier.class)
abstract class BeardifierMixin implements EnhancedBeardifierData {
	@Override
	public ObjectListIterator<EnhancedBeardifierRigid> moogs_structures_getEnhancedPieceIterator() {
		return TestBeards.moogPieces;
	}

	@Override
	public ObjectListIterator<EnhancedJigsawJunction> moogs_structures_getEnhancedJunctionIterator() {
		return TestBeards.moogJunctions;
	}

	@WrapMethod(method = "compute")
	private double moogs_structures_calculateDensity(DensityFunction.FunctionContext at, Operation<Double> original) {
		return original.call(at) + TestBeards.moog(at);
	}
}
