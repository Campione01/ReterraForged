package raccoonman.reterraforged.mixin;

import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;

@Mixin(BiomeSource.class)
class MixinBiomeSource {
	@WrapOperation(method = "findClosestBiome3d", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/biome/BiomeSource;getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;"))
	private Holder<Biome> reterraforged$sampleReadyBiome(BiomeSource source, int x, int y, int z, Climate.Sampler sampler,
			Operation<Holder<Biome>> original) {
		if (!HydrologySearch.active((BiomeSource) (Object) this)) {
			return original.call(source, x, y, z, sampler);
		}
		HydrologySearch.checkTime();
		try {
			return original.call(source, x, y, z, sampler);
		} catch (HydrologySearch.Unavailable unavailable) {
			return null;
		}
	}

	// The immutable set used by vanilla can reject null. An unavailable sample cannot match any requested biome.
	@WrapOperation(method = "findClosestBiome3d", at = @At(value = "INVOKE",
		target = "Ljava/util/Set;contains(Ljava/lang/Object;)Z", remap = false))
	private boolean reterraforged$skipUnavailableBiome(Set<?> requested, Object candidate, Operation<Boolean> original) {
		return (candidate != null || !HydrologySearch.active((BiomeSource) (Object) this)) && original.call(requested, candidate);
	}
}
