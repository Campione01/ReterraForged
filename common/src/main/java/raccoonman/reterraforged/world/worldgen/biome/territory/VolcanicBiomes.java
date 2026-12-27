package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;

/** The biomes that show the ground of a volcano. No tag and no climate says so, so a file names them. */
final class VolcanicBiomes {
	/** By name: the climates that they fit into. */
	private static final Map<ResourceLocation, List<LandClimate>> NAMED = NamedBiomes.read("volcanic.json",
		entry -> entry.getAsJsonArray("climates").asList().stream().map(climate -> LandClimate.valueOf(climate.getAsString())).sorted().toList());

	private VolcanicBiomes() {
	}

	/** Those that are there, ordered by their full names. All of them count the same in their climates, so they have no other number. */
	static List<LandBiome> find(Registry<Biome> registry) {
		List<Integer> none = Collections.nCopies(LandClimate.values().length, 0);
		return NAMED.entrySet().stream()
			.filter(entry -> registry.containsKey(entry.getKey()))
			.sorted(Comparator.comparing(entry -> entry.getKey().toString()))
			.map(entry -> new LandBiome(ResourceKey.create(Registries.BIOME, entry.getKey()), entry.getKey().getNamespace(), 0, entry.getValue(), none, none, List.of()))
			.toList();
	}
}
