package raccoonman.reterraforged.world.worldgen.biome;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/** Implemented by every MultiNoiseBiomeSource (MixinMultiNoiseBiomeSource). */
public interface RTFMultiNoiseBiomeSource {
	/** The source's table of climates, as it uses it itself; another mod may have added to it. */
	Climate.ParameterList<Holder<Biome>> reterraforged$parameters();
}
