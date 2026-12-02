package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezePolicy;

@Mixin(Biome.class)
class MixinBiome {
	// Both SnowAndFreezeFeature and ServerLevel's precipitation tick reach this overload. Their snow placement is independent.
	@ModifyReturnValue(method = "shouldFreeze(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Z)Z", at = @At("RETURN"))
	private boolean reterraforged$keepFluvialWaterLiquid(boolean freezes, LevelReader level, BlockPos water, boolean mustBeAtEdge) {
		return freezes && FluvialFreezePolicy.allowsVanillaFreeze(level, water);
	}
}
