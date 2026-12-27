package raccoonman.reterraforged.world.worldgen.terrablender;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.DimensionType;
import terrablender.api.RegionType;
import terrablender.util.LevelUtils;
import terrablender.worldgen.IExtendedParameterList;

/** A table of climates with the regions that TerraBlender puts into it, before there is a server. Loaded only while that mod is there. */
public final class TBBiomeTable {
	private TBBiomeTable() {
	}

	/**
	 * What a biome source with this table answers in a world, for places at the surface and samplers that carry a region
	 * ({@link TBClimateSampler}).
	 *
	 * @param type of the dimension
	 * @param table stays as it is: TerraBlender fills a table once, and that of a biome source belongs to the world that is made of it
	 * @param unknown the answer in the heights where TerraBlender chooses the region by the seed of the world
	 */
	@SuppressWarnings("unchecked")
	public static BiomeResolver of(RegistryAccess registries, Holder<DimensionType> type, Climate.ParameterList<Holder<Biome>> table, Holder<Biome> unknown) {
		var own = new Climate.ParameterList<>(table.values());
		if (LevelUtils.getRegionTypeForDimension(type) != RegionType.OVERWORLD) {
			return (x, y, z, sampler) -> own.findValue(sampler.sample(x, y, z));
		}
		var regions = (IExtendedParameterList<Holder<Biome>>) (Object) own;
		// The seed only counts where the answer is unknown.
		regions.initializeForTerraBlender(registries, RegionType.OVERWORLD, 0L);
		return (x, y, z, sampler) -> TBCompat.hasUndergroundBiomeCompatTarget() && QuartPos.toBlock(y) < TBCompat.CAVE_BIOME_COMPAT_Y_MAX ? unknown
			: regions.findValuePositional(sampler.sample(x, y, z), x, y, z);
	}
}
