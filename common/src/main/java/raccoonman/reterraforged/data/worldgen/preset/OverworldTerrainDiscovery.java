package raccoonman.reterraforged.data.worldgen.preset;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.NoiseSettings;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.Bounds;
import raccoonman.reterraforged.data.worldgen.preset.OverworldTerrainHeights.StockLoader;
import raccoonman.reterraforged.data.worldgen.preset.settings.OverworldTerrainOverride;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;

final class OverworldTerrainDiscovery {

	private static final ResourceLocation NOISE_GENERATOR = ResourceLocation.withDefaultNamespace("noise");
	private static final ResourceLocation CELL_SAMPLER = ResourceLocation.fromNamespaceAndPath("reterraforged", "cell");
	private static final Decoder<JsonElement> RAW = Codec.PASSTHROUGH.map(dynamic -> dynamic.convert(JsonOps.INSTANCE).getValue());

	record Stem(ResourceLocation typeId, boolean inlineType, boolean noiseGenerator, ResourceLocation noiseSettingsId, boolean inlineSettings) {
		boolean directOverworldNoise() {
			return this.noiseGenerator && OverworldTerrainHeights.OVERWORLD.equals(this.noiseSettingsId);
		}
	}

	record Scan(Map<ResourceLocation, Stem> stems, boolean complete, Bounds owner, Bounds lowerOverworldType,
			boolean replacedOverworldType, Map<ResourceLocation, OverworldTerrainOverride> overrides) {
		static final Scan EMPTY = new Scan(Map.of(), false, null, null, false, Map.of());
	}

	static Scan scan(ResourceManager resources, RegistryOps.RegistryInfoLookup lookup, StockLoader loader) {
		var rawStems = project(resources, lookup, loader, Registries.LEVEL_STEM, RAW.map(OverworldTerrainDiscovery::stem));
		var noiseFile = file(Registries.NOISE_SETTINGS, OverworldTerrainHeights.OVERWORLD);
		var noiseSource = winningResource(resources, Registries.NOISE_SETTINGS, noiseFile);
		if (noiseSource == null) {
			return new Scan(rawStems.values(), rawStems.complete(), null, null, false, Map.of());
		}
		var noise = read(noiseSource, noiseFile, lookup, loader, Registries.NOISE_SETTINGS, RAW);
		var router = member(noise, "noise_router");
		if (!marker(member(router, "temperature"), "temperature") && !marker(member(router, "vegetation"), "moisture")) {
			return new Scan(rawStems.values(), rawStems.complete(), null, null, false, Map.of());
		}
		var noiseValue = member(noise, "noise");
		NoiseSettings settings = noiseValue == null ? null : NoiseSettings.CODEC.parse(JsonOps.INSTANCE, noiseValue).result().orElse(null);
		if (settings == null || settings.height() < DimensionType.MIN_HEIGHT) {
			return new Scan(rawStems.values(), rawStems.complete(), null, null, false, Map.of());
		}

		var typeFile = file(Registries.DIMENSION_TYPE, BuiltinDimensionTypes.OVERWORLD.location());
		var typeSource = winningResource(resources, Registries.DIMENSION_TYPE, typeFile);
		boolean replacedType = typeSource != null && typeSource.source() == noiseSource.source();
		Bounds lowerType = null;
		if (replacedType) {
			// Use the next resource still visible after pack filters. Its condition is evaluated by the stock loader.
			var stack = resources.getResourceStack(typeFile);
			if (stack.size() > 1 && stack.getLast().source() == typeSource.source()) {
				var lower = read(stack.get(stack.size() - 2), typeFile, lookup, loader, Registries.DIMENSION_TYPE, DimensionType.DIRECT_CODEC);
				lowerType = lower == null ? null : Bounds.of(lower);
			}
		}
		var presetFile = file(RTFRegistries.PRESET, Preset.KEY.location());
		var presetSource = winningResource(resources, RTFRegistries.PRESET, presetFile);
		var preset = presetSource == null ? null : read(presetSource, presetFile, lookup, loader, RTFRegistries.PRESET, Preset.DIRECT_CODEC);
		var owner = new Bounds(settings.minY(), settings.minY() + settings.height(), settings.height());
		return new Scan(rawStems.values(), rawStems.complete(), owner, lowerType, replacedType,
			preset == null ? Map.of() : Map.copyOf(preset.overworldTerrainOverrides()));
	}

	static Stem stem(JsonElement json) {
		var type = member(json, "type");
		var generator = member(json, "generator");
		var settings = member(generator, "settings");
		return new Stem(id(type), type != null && type.isJsonObject(), NOISE_GENERATOR.equals(id(member(generator, "type"))),
			id(settings), settings != null && settings.isJsonObject());
	}

	private static boolean marker(JsonElement json, String field) {
		var value = member(json, "field");
		return CELL_SAMPLER.equals(id(member(json, "type"))) && value != null && value.isJsonPrimitive()
			&& value.getAsJsonPrimitive().isString() && field.equals(value.getAsString());
	}

	private static JsonElement member(JsonElement json, String key) {
		return json != null && json.isJsonObject() ? json.getAsJsonObject().get(key) : null;
	}

	private static ResourceLocation id(JsonElement json) {
		return json != null && json.isJsonPrimitive() && json.getAsJsonPrimitive().isString() ? ResourceLocation.tryParse(json.getAsString()) : null;
	}

	private static ResourceLocation file(ResourceKey<? extends Registry<?>> registryKey, ResourceLocation id) {
		return FileToIdConverter.json(Registries.elementsDirPath(registryKey)).idToFile(id);
	}

	private static Resource winningResource(ResourceManager resources, ResourceKey<? extends Registry<?>> registryKey, ResourceLocation file) {
		return resources.listResources(Registries.elementsDirPath(registryKey), file::equals).get(file);
	}

	private static <T> T read(Resource resource, ResourceLocation file, RegistryOps.RegistryInfoLookup lookup, StockLoader loader,
			ResourceKey<? extends Registry<?>> registryKey, Decoder<T> decoder) {
		var result = project(new SingleResource(file, resource), lookup, loader, registryKey, decoder);
		return result.values().values().stream().findFirst().orElse(null);
	}

	private static <T> Projection<T> project(ResourceManager resources, RegistryOps.RegistryInfoLookup lookup, StockLoader loader,
			ResourceKey<? extends Registry<?>> registryKey, Decoder<T> decoder) {
		var registry = new ProjectionRegistry<T>(registryKey);
		Map<ResourceKey<?>, Exception> errors = new LinkedHashMap<>();
		loader.load(resources, lookup, registry, decoder, errors);
		registry.freeze();
		Map<ResourceLocation, T> values = new LinkedHashMap<>();
		registry.entrySet().forEach(entry -> values.put(entry.getKey().location(), entry.getValue()));
		return new Projection<>(Map.copyOf(values), errors.isEmpty());
	}

	static boolean isProjection(WritableRegistry<?> registry) {
		return registry instanceof ProjectionRegistry<?>;
	}

	private record Projection<T>(Map<ResourceLocation, T> values, boolean complete) {}

	private static final class ProjectionRegistry<T> extends MappedRegistry<T> {
		@SuppressWarnings("unchecked")
		ProjectionRegistry(ResourceKey<? extends Registry<?>> key) {
			// The original key gives the stock loader the correct registry path and entry keys.
			super((ResourceKey<? extends Registry<T>>) (ResourceKey<?>) key, Lifecycle.stable());
		}
	}

	private record SingleResource(ResourceLocation path, Resource resource) implements ResourceManager {
		@Override
		public Optional<Resource> getResource(ResourceLocation id) {
			return this.path.equals(id) ? Optional.of(this.resource) : Optional.empty();
		}

		@Override
		public List<Resource> getResourceStack(ResourceLocation id) {
			return this.path.equals(id) ? List.of(this.resource) : List.of();
		}

		@Override
		public Set<String> getNamespaces() {
			return Set.of(this.path.getNamespace());
		}

		@Override
		public Map<ResourceLocation, Resource> listResources(String directory, Predicate<ResourceLocation> filter) {
			return this.path.getPath().startsWith(directory + "/") && filter.test(this.path) ? Map.of(this.path, this.resource) : Map.of();
		}

		@Override
		public Map<ResourceLocation, List<Resource>> listResourceStacks(String directory, Predicate<ResourceLocation> filter) {
			return this.listResources(directory, filter).isEmpty() ? Map.of() : Map.of(this.path, List.of(this.resource));
		}

		@Override
		public Stream<PackResources> listPacks() {
			return Stream.of(this.resource.source());
		}
	}

	private OverworldTerrainDiscovery() {}
}
