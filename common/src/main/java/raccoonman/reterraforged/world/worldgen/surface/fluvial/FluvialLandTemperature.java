package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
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
			return new LandTemperature() {
				@Override
				public float baseTemperature(Climate.TargetPoint target) {
					return this.biome(target).getBaseTemperature();
				}

				@Override
				public Biome biome(Climate.TargetPoint target) {
					return multiNoise.getNoiseBiome(target).value();
				}
			};
		}
		return null;
	}
}
