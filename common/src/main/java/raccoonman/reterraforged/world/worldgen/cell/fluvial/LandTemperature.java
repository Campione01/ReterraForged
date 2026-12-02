package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import net.minecraft.world.level.biome.Climate;

/**
 * The base temperature of the biome the world's biome source gives a climate point (FluvialMarks.afterClimate asks it for the
 * interior cells of lakes only).
 */
@FunctionalInterface
public interface LandTemperature {
	float baseTemperature(Climate.TargetPoint target);
}
