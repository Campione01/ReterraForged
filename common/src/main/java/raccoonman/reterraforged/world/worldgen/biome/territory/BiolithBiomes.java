package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;

/**
 * What mods and datapacks have asked of Biolith for the overworld. The members named here are those that
 * {@link OptionalHooks#biolithPlacements} looks for.
 */
final class BiolithBiomes {
	private static final String BIOMES = "com.terraformersmc.biolith.impl.biome.";

	private BiolithBiomes() {
	}

	static void read(BiomeOffers offers) throws ReflectiveOperationException {
		Class<?> requests = Members.type(BIOMES + "DimensionBiomePlacement");
		Object overworld = Members.constant(Members.type(BIOMES + "BiomeCoordinator"), "OVERWORLD");

		List<BiomeTable.Row> rows = new ArrayList<>();
		for (Object request : (Collection<?>) Members.field(requests, overworld, "placementRequests")) {
			rows.add(new BiomeTable.Row((Climate.ParameterPoint) Members.call(request.getClass(), request, "hypercube"), biome(request)));
		}
		offers.points(rows);

		for (Object request : (Collection<?>) Members.field(requests, overworld, "removalRequests")) {
			offers.remove(biome(request));
		}

		Object placeholder = Members.constant(requests, "VANILLA_PLACEHOLDER");
		for (var entry : byTarget(requests, overworld, "replacementRequests").entrySet()) {
			ResourceKey<Biome> target = entry.getKey();
			for (Object request : (List<?>) Members.field(entry.getValue().getClass(), entry.getValue(), "requests")) {
				ResourceKey<Biome> biome = biome(request);
				// The placeholder is the part of the target that stays.
				if (biome.equals(placeholder)) {
					continue;
				}
				double rate = Math.min((Double) Members.call(request.getClass(), request, "rate"), 1);
				offers.replace(null, Map.of(target, rate), biome, BiomeTable.ANY_CLIMATE);
				if (rate == 1 && !biome.equals(target)) {
					offers.remove(target);
				}
			}
		}

		for (var entry : byTarget(requests, overworld, "subBiomeRequests").entrySet()) {
			offers.leaveAlone("sub-biomes of " + entry.getKey().location());
			for (Object request : (List<?>) Members.field(entry.getValue().getClass(), entry.getValue(), "requests")) {
				offers.keep(biome(request), entry.getKey(), BiomeTable.ANY_CLIMATE);
			}
		}
	}

	@SuppressWarnings("unchecked")
	private static ResourceKey<Biome> biome(Object request) throws ReflectiveOperationException {
		return (ResourceKey<Biome>) Members.call(request.getClass(), request, "biome");
	}

	/** Biolith keeps these in the order of their hash, which differs from start to start. */
	@SuppressWarnings("unchecked")
	private static Map<ResourceKey<Biome>, Object> byTarget(Class<?> requests, Object overworld, String field) throws ReflectiveOperationException {
		Map<ResourceKey<Biome>, Object> sorted = new TreeMap<>(Comparator.comparing(ResourceKey::location));
		sorted.putAll((Map<ResourceKey<Biome>, Object>) Members.field(requests, overworld, field));
		return sorted;
	}
}
