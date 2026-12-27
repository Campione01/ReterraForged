package raccoonman.reterraforged.mixin.lithostitched;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;

/** Lithostitched puts this source around that of a generator and replaces biomes in what the inner one gives, the land of RTF among them. */
@Pseudo
@Mixin(targets = "dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource", remap = false)
class MixinInjectorBiomeSource {
	@Inject(method = "getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;", at = @At("HEAD"), cancellable = true)
	private void reterraforged$shareOutTheLand(int quartX, int quartY, int quartZ, Climate.Sampler sampler, CallbackInfoReturnable<Holder<Biome>> callback) {
		ManagedClimate climate = ManagedClimate.of(sampler);
		if (climate != null) {
			callback.setReturnValue(climate.biome(quartX, quartY, quartZ, (BiomeResolver) (Object) this));
		}
	}
}
