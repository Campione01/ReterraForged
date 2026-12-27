package net.shiroha233.roadweaver.mixin.neoforge;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.shiroha233.roadweaver.beardifier.RoadBeardifierAccess;
import net.shiroha233.roadweaver.worldgen.road.RoadChunkPlan;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.TestBeards;

@Mixin(Beardifier.class)
abstract class BeardifierMixin implements RoadBeardifierAccess {
	@Override
	public RoadChunkPlan roadweaver$getRoadChunkPlan() {
		return TestBeards.road;
	}

	@ModifyReturnValue(method = "compute", at = @At("RETURN"))
	private double roadweaver$addRoadDensity(double original, DensityFunction.FunctionContext at) {
		return original + TestBeards.road(at);
	}
}
