package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/**
 * The base temperature of the biome the world's biome source gives a climate point (FluvialMarks.afterClimate asks it for the
 * interior cells of lakes only).
 */
@FunctionalInterface
public interface LandTemperature {
	float baseTemperature(Climate.TargetPoint target);

	/** The land biome when the source supplies one, for its exact precipitation at the lake's elevation. */
	@Nullable
	default Biome biome(Climate.TargetPoint target) {
		return null;
	}
}
