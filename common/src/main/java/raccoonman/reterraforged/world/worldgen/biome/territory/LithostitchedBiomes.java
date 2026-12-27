package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.jetbrains.annotations.Nullable;

import com.mojang.datafixers.util.Either;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.InclusiveRange;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.dimension.LevelStem;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;

/**
 * The layouts, points and replacements that datapacks and mods give to Lithostitched. The members named here are those that
 * {@link OptionalHooks#lithostitchedInjectors} looks for.
 */
final class LithostitchedBiomes {
	private static final String ROOT = "dev.worldgen.lithostitched.";
	private static final String INJECTORS = ROOT + "impl.worldgen.biomeinjector.";
	/** The game accepts no climate value beyond this one. */
	private static final double MAX_CLIMATE = 2.0;

	private LithostitchedBiomes() {
	}

	/**
	 * A region that injectors can be bound to.
	 *
	 * @param biomes those that it covers; each of them has its places shared out among all regions that cover it
	 */
	private record Zone(BiomeOffers.Region region, Set<ResourceKey<Biome>> biomes) {
		private static Zone of(ResourceLocation name, HolderSet<Biome> biomes, int weight) {
			return new Zone(new BiomeOffers.Region(OptionalHooks.LITHOSTITCHED, name, weight), keys(biomes));
		}

		/** The part of a biome's places that this region has among those of its own mod, as in a world without another one. */
		private double share(ResourceKey<Biome> biome, Map<ResourceLocation, Zone> zones) {
			if (!this.biomes.contains(biome)) {
				return 0;
			}
			int all = zones.values().stream().filter(zone -> zone.region.name().getNamespace().equals(this.region.name().getNamespace()) && zone.biomes.contains(biome))
				.mapToInt(zone -> zone.region.weight()).sum();
			return (double) this.region.weight() / all;
		}
	}

	static void read(RegistryAccess registries, ResourceKey<LevelStem> dimension, BiomeOffers offers) throws ReflectiveOperationException {
		Map<ResourceLocation, Zone> zones = zones(registries, dimension);
		for (var injector : injectors(registries, dimension).entrySet()) {
			offers.add("the Lithostitched injector " + injector.getKey(), part -> read(injector.getKey(), injector.getValue(), zones, part));
		}
	}

	/** By name. As in Lithostitched itself, the datapacks' own come before those of the mods with the same name. */
	private static Map<ResourceLocation, Object> injectors(RegistryAccess registries, ResourceKey<LevelStem> dimension) throws ReflectiveOperationException {
		Class<?> type = Members.type(ROOT + "api.worldgen.biomeinjector.BiomeInjector");
		Map<ResourceLocation, Object> found = new TreeMap<>(registered(registries, "BIOME_INJECTOR"));
		BiConsumer<ResourceLocation, Object> consumer = found::putIfAbsent;
		Class<?> event = Members.type(ROOT + "api.event.AddBiomeInjectorsEvent");
		event.getMethod("addInjectors", RegistryAccess.class, BiConsumer.class).invoke(invoker(event), registries, consumer);
		Map<ResourceLocation, Object> injectors = new TreeMap<>();
		for (var entry : found.entrySet()) {
			if (isFor(dimension, Members.call(type, entry.getValue(), "dimension"))) {
				injectors.put(entry.getKey(), entry.getValue());
			}
		}
		return injectors;
	}

	/** The regions with a weight, by name. */
	@SuppressWarnings("unchecked")
	private static Map<ResourceLocation, Zone> zones(RegistryAccess registries, ResourceKey<LevelStem> dimension) throws ReflectiveOperationException {
		Class<?> type = Members.type(INJECTORS + "region.Region");
		Map<ResourceLocation, Zone> zones = new HashMap<>();
		for (var entry : registered(registries, "REGION").entrySet()) {
			if (isFor(dimension, Members.call(type, entry.getValue(), "dimension"))) {
				zones.put(entry.getKey(), Zone.of(entry.getKey(), (HolderSet<Biome>) Members.call(type, entry.getValue(), "biomes"), (Integer) Members.call(type, entry.getValue(), "weight")));
			}
		}
		Class<?> event = Members.type(ROOT + "api.event.AddRegionsEvent");
		Class<?> consumerType = Members.type(ROOT + "api.event.AddRegionsEvent$RegionConsumer");
		Object consumer = Proxy.newProxyInstance(consumerType.getClassLoader(), new Class<?>[] {consumerType}, (proxy, method, arguments) -> {
			if (method.getDeclaringClass() == consumerType && isFor(dimension, arguments[1])) {
				ResourceLocation name = ((ResourceKey<?>) arguments[0]).location();
				zones.putIfAbsent(name, Zone.of(name, (HolderSet<Biome>) arguments[2], (Integer) arguments[3]));
			}
			return null;
		});
		event.getMethod("addRegions", RegistryAccess.class, consumerType).invoke(invoker(event), registries, consumer);
		zones.values().removeIf(zone -> zone.region.weight() <= 0);
		return zones;
	}

	private static Object invoker(Class<?> event) throws ReflectiveOperationException {
		return Members.call(Members.type(ROOT + "impl.event.LithostitchedEvent"), Members.constant(event, "EVENT"), "invoker");
	}

	/** The entries of one of Lithostitched's datapack registries. */
	@SuppressWarnings("unchecked")
	private static Map<ResourceLocation, Object> registered(RegistryAccess registries, String registryName) throws ReflectiveOperationException {
		var key = (ResourceKey<Registry<Object>>) Members.constant(Members.type(ROOT + "api.registry.LithostitchedRegistries"), registryName);
		Map<ResourceLocation, Object> entries = new HashMap<>();
		registries.registry(key).ifPresent(registry -> registry.entrySet().forEach(entry -> entries.put(entry.getKey().location(), entry.getValue())));
		return entries;
	}

	/** Mods name a dimension by its level or by its stem; both have the same location. */
	private static boolean isFor(ResourceKey<LevelStem> dimension, Object key) {
		return ((ResourceKey<?>) key).location().equals(dimension.location());
	}

	@SuppressWarnings("unchecked")
	private static void read(ResourceLocation id, Object injector, Map<ResourceLocation, Zone> zones, BiomeOffers offers) throws ReflectiveOperationException {
		Class<?> type = injector.getClass();
		String kind = type.getName().startsWith(INJECTORS) ? type.getName().substring(INJECTORS.length()) : "";
		switch (kind) {
			case "AddPoints" -> offers.points(BiomeTable.rows((Climate.ParameterList<Holder<Biome>>) Members.call(type, injector, "points")));
			case "DispatchAlternateLayout" -> {
				Object parameters = Members.call(type, injector, "parameters");
				if (!isOff(parameters, zones)) {
					Climate.ParameterPoint limits = limits(parameters);
					Zone zone = zone(parameters, zones);
					var points = (Climate.ParameterList<Holder<Biome>>) Members.call(type, injector, "points");
					offers.table(id.getNamespace(), zone == null ? null : zone.region, BiomeTable.rows(points).stream().map(row -> row.within(limits)).filter(Objects::nonNull).toList());
				}
			}
			case "ReplacePartially" -> {
				Object parameters = Members.call(type, injector, "parameters");
				if (!isOff(parameters, zones)) {
					Zone zone = zone(parameters, zones);
					Function<ResourceKey<Biome>, Double> share = target -> zone == null ? 1 : zone.share(target, zones);
					offers.replace(id.getNamespace(), targets(type, injector).stream().collect(Collectors.toMap(Function.identity(), share)), replacement(type, injector), limits(parameters));
				}
			}
			case "ReplaceFully" -> {
				ResourceKey<Biome> replacement = replacement(type, injector);
				Set<ResourceKey<Biome>> targets = targets(type, injector);
				offers.replace(id.getNamespace(), targets.stream().collect(Collectors.toMap(Function.identity(), target -> 1.0)), replacement, BiomeTable.ANY_CLIMATE);
				targets.stream().filter(target -> !target.equals(replacement)).forEach(offers::remove);
			}
			case "ForcePlacement" -> {
				Object parameters = Members.call(type, injector, "parameters");
				if (!isOff(parameters, zones)) {
					offers.leaveAlone(id.toString());
					offers.keep(name((Holder<Biome>) Members.call(type, injector, "biome")), null, limits(parameters));
				}
			}
			default -> {
				offers.leaveAlone(id.toString());
				for (var biome : (List<Holder<Biome>>) Members.call(Members.type(ROOT + "api.worldgen.biomeinjector.BiomeInjector"), injector, "possibleBiomes")) {
					offers.keep(name(biome), null, BiomeTable.ANY_CLIMATE);
				}
			}
		}
	}

	@SuppressWarnings("unchecked")
	private static Set<ResourceKey<Biome>> targets(Class<?> type, Object injector) throws ReflectiveOperationException {
		return keys((HolderSet<Biome>) Members.call(type, injector, "targets"));
	}

	private static Set<ResourceKey<Biome>> keys(HolderSet<Biome> biomes) {
		Set<ResourceKey<Biome>> keys = new HashSet<>();
		for (Holder<Biome> biome : biomes) {
			biome.unwrapKey().ifPresent(keys::add);
		}
		return keys;
	}

	@SuppressWarnings("unchecked")
	private static ResourceKey<Biome> replacement(Class<?> type, Object injector) throws ReflectiveOperationException {
		return name((Holder<Biome>) Members.call(type, injector, "replacement"));
	}

	private static ResourceKey<Biome> name(Holder<Biome> biome) {
		return biome.unwrapKey().orElseThrow();
	}

	/** An injector bound to a region that is not there or has no weight never does anything. */
	private static boolean isOff(Object parameters, Map<ResourceLocation, Zone> zones) throws ReflectiveOperationException {
		return region(parameters).isPresent() && zone(parameters, zones) == null;
	}

	/** The region an injector is bound to; null for none, and for one that is not there. */
	@Nullable
	private static Zone zone(Object parameters, Map<ResourceLocation, Zone> zones) throws ReflectiveOperationException {
		return region(parameters).map(region -> zones.get(((ResourceKey<?>) region).location())).orElse(null);
	}

	private static Optional<?> region(Object parameters) throws ReflectiveOperationException {
		return (Optional<?>) Members.field(parameters.getClass(), parameters, "region");
	}

	/** The limits of an injector on the climate. One on a density function says nothing about it and is passed over. */
	private static Climate.ParameterPoint limits(Object parameters) throws ReflectiveOperationException {
		Map<String, Climate.Parameter> limits = new HashMap<>();
		for (var entry : ((Map<?, ?>) Members.field(parameters.getClass(), parameters, "parameters")).entrySet()) {
			var range = (InclusiveRange<?>) entry.getValue();
			((Either<?, ?>) entry.getKey()).left().ifPresent(axis -> limits.put(((Enum<?>) axis).name(),
				new Climate.Parameter(quantized(range.minInclusive()), quantized(range.maxInclusive()))));
		}
		return new Climate.ParameterPoint(
			limits.getOrDefault("TEMPERATURE", BiomeTable.ANY),
			limits.getOrDefault("HUMIDITY", BiomeTable.ANY),
			limits.getOrDefault("CONTINENTALNESS", BiomeTable.ANY),
			limits.getOrDefault("EROSION", BiomeTable.ANY),
			limits.getOrDefault("DEPTH", BiomeTable.ANY),
			limits.getOrDefault("WEIRDNESS", BiomeTable.ANY), 0L);
	}

	private static long quantized(Object climateValue) {
		return Climate.quantizeCoord((float) Math.clamp(((Number) climateValue).doubleValue(), -MAX_CLIMATE, MAX_CLIMATE));
	}
}
