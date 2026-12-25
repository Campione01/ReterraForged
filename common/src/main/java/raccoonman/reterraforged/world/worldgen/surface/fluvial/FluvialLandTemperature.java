package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;

/** The land temperature of a world's biome source, for the lake climate rule. */
public final class FluvialLandTemperature {
	private FluvialLandTemperature() {
	}

	/**
	 * The biome source's table at a climate point; null for a biome source without a climate table, whose lakes then all take the
	 * river climate.
	 */
	@Nullable
	public static LandTemperature of(@Nullable BiomeSource source) {
		if (source instanceof MultiNoiseBiomeSource multiNoise) {
			return target -> multiNoise.getNoiseBiome(target).value().getBaseTemperature();
		}
		return null;
	}
}
