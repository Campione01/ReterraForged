package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.DimensionType;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import terrablender.DimensionTypeTags;
import terrablender.api.Region;
import terrablender.api.RegionType;
import terrablender.api.Regions;

/** The tables that mods have registered with TerraBlender. Loaded only while that mod is there. */
final class TerraBlenderBiomes {
	/** TerraBlender's copy of the game's own table. */
	private static final ResourceLocation VANILLA_REGION = ResourceLocation.withDefaultNamespace("overworld");

	private TerraBlenderBiomes() {
	}

	static void read(Registry<Biome> biomes, Holder<DimensionType> type, BiomeOffers offers) {
		if (!type.is(DimensionTypeTags.OVERWORLD_REGIONS)) {
			return;
		}
		List<Region> regions = new ArrayList<>(Regions.get(RegionType.OVERWORLD));
		regions.removeIf(region -> region.getWeight() <= 0 || region.getName().equals(VANILLA_REGION));
		regions.sort(Comparator.comparing(Region::getName));
		for (Region region : regions) {
			offers.add("the TerraBlender region " + region.getName(), part -> {
				List<BiomeTable.Row> rows = new ArrayList<>();
				region.addBiomes(biomes, point -> {
					// The placeholder says that the game's own biome stays there.
					if (!point.getSecond().equals(Region.DEFERRED_PLACEHOLDER)) {
						rows.add(new BiomeTable.Row(point.getFirst(), point.getSecond()));
					}
				});
				part.table(region.getName().getNamespace(), new BiomeOffers.Region(OptionalHooks.TERRABLENDER, region.getName(), region.getWeight()), rows);
			});
		}
	}
}
