package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;

/**
 * Comes before Biolith, whose mixin of priority 900 answers this method at its head as well. It is asked again from here, with a sampler
 * that leaves RTF out.
 */
@Mixin(value = MultiNoiseBiomeSource.class, priority = 800)
class MixinManagedBiomeSource {
	@Inject(method = "getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;", at = @At("HEAD"), cancellable = true)
	private void reterraforged$shareOutTheLand(int quartX, int quartY, int quartZ, Climate.Sampler sampler, CallbackInfoReturnable<Holder<Biome>> callback) {
		ManagedClimate climate = ManagedClimate.of(sampler);
		if (climate != null) {
			callback.setReturnValue(climate.biome(quartX, quartY, quartZ, (MultiNoiseBiomeSource) (Object) this));
		}
	}
}
