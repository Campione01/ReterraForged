package raccoonman.reterraforged.mixin;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.logging.LogUtils;

import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement;

@Mixin(PlacedFeature.class)
abstract class MixinPlacedFeature {
	@Unique
	private static final AtomicBoolean reterraforged$placementChecked = new AtomicBoolean();

	@ModifyExpressionValue(method = "placeWithContext", require = 0, expect = 0,
		at = @At(value = "FIELD", target = "Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;placement:Ljava/util/List;"))
	private List<PlacementModifier> reterraforged$verticalPlacement(List<PlacementModifier> original, PlacementContext context) {
		if (!reterraforged$placementChecked.get()) reterraforged$placementChecked.set(true);
		return DynamicFeaturePlacement.modifiers((PlacedFeature) (Object) this, original, context);
	}

	// A replacement of placeWithContext can remove the field read. Check its caller without changing the result.
	@ModifyReturnValue(method = "placeWithBiomeCheck", at = @At("RETURN"), require = 0, expect = 0)
	private boolean reterraforged$reportMissingPlacement(boolean placed) {
		if (!reterraforged$placementChecked.get() && reterraforged$placementChecked.compareAndSet(false, true)) {
			LogUtils.getLogger().warn("[reterraforged] hook unavailable: feature heights -> PlacedFeature.placeWithContext (missing placement read)");
		}
		return placed;
	}
}
