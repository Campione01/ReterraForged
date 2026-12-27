package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import raccoonman.reterraforged.world.worldgen.biome.RTFMultiNoiseBiomeSource;

@Mixin(MultiNoiseBiomeSource.class)
abstract class MixinMultiNoiseBiomeSource implements RTFMultiNoiseBiomeSource {

	@Shadow
	private Climate.ParameterList<Holder<Biome>> parameters() {
		throw new AssertionError();
	}

	@Override
	public Climate.ParameterList<Holder<Biome>> reterraforged$parameters() {
		return this.parameters();
	}
}
