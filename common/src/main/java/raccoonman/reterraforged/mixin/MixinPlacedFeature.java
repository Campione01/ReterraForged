package raccoonman.reterraforged.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import raccoonman.reterraforged.world.worldgen.feature.placement.DynamicFeaturePlacement;

@Mixin(PlacedFeature.class)
abstract class MixinPlacedFeature {
	// Adapt only the list read by this invocation. Keep vanilla's feature identity, lazy flatMap order and biome tests.
	@ModifyExpressionValue(method = "placeWithContext", require = 1,
		at = @At(value = "FIELD", target = "Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;placement:Ljava/util/List;"))
	private List<PlacementModifier> reterraforged$verticalPlacement(List<PlacementModifier> original, PlacementContext context) {
		return DynamicFeaturePlacement.modifiers((PlacedFeature) (Object) this, original, context);
	}
}
