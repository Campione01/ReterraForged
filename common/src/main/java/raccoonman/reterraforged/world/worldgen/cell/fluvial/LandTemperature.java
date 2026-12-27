package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

/**
 * The base temperature of the biome the world's biome source gives a climate point (FluvialMarks.afterClimate asks it for the
 * interior cells of lakes only), and the biome itself, which it also asks for on the wetland of deltas in the coldest climates.
 */
@FunctionalInterface
public interface LandTemperature {
	float baseTemperature(Climate.TargetPoint target);

	/** Whether the unmodified land climate gives red sand in this biome source. */
	default boolean badlands(Climate.TargetPoint target) { return false; }

	/** The land biome when the source supplies one, for its exact precipitation at the lake's elevation. */
	@Nullable
	default Biome biome(Climate.TargetPoint target) {
		return null;
	}

	/** The same where more than the climate decides: from the cell of a lake after its climate, whose water level is set. */
	@Nullable
	default Biome biome(Climate.TargetPoint target, Cell cell, Heightmap heightmap) {
		return this.biome(target);
	}
}
