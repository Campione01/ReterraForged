package raccoonman.reterraforged.data.worldgen.preset;

import java.util.ArrayList;
import java.util.Optional;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.HolderGetter;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;

public final class PresetLevelStems {
	private PresetLevelStems() {}

	/** World creation supplies its worldgen registries before loading dimension stems. */
	public static RegistryAccess withStemRegistry(RegistryAccess registries) {
		if (registries.registry(Registries.LEVEL_STEM).isPresent()) {
			return registries;
		}
		var inputs = new ArrayList<Registry<?>>();
		registries.registries().forEach(entry -> inputs.add(entry.value()));
		inputs.add(new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable()).freeze());
		return new RegistryAccess.ImmutableRegistryAccess(inputs).freeze();
	}

	public static void bootstrap(BootstrapContext<LevelStem> ctx, RegistryAccess registries) {
		BiomeSource biomes = datapackBiomes(registries)
			.map(source -> rebindBiomeSource(source, registries, ctx))
			.orElseGet(() -> gameBiomes(ctx.lookup(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)));
		var dimensionType = ctx.lookup(Registries.DIMENSION_TYPE).getOrThrow(PresetDimensionTypes.OVERWORLD);
		var noiseSettings = ctx.lookup(Registries.NOISE_SETTINGS).getOrThrow(PresetNoiseGeneratorSettings.OVERWORLD);
		ctx.register(LevelStem.OVERWORLD, new LevelStem(dimensionType, new NoiseBasedChunkGenerator(biomes, noiseSettings)));
	}

	/**
	 * The biome source that the overworld of a preset gets with these registries, to look at before there is such a world. It is a copy:
	 * Biolith works out a source's biomes at the first question and keeps them in it, which must not happen to a world's own source here.
	 */
	public static BiomeSource overworldBiomes(RegistryAccess registries) {
		var ops = registries.createSerializationContext(JsonOps.INSTANCE);
		return datapackBiomes(registries)
			.map(source -> copy(source, ops, ops))
			.orElseGet(() -> gameBiomes(registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)));
	}

	private static Optional<BiomeSource> datapackBiomes(RegistryAccess registries) {
		return registries.registry(Registries.LEVEL_STEM)
			.flatMap(stems -> stems.getOptional(LevelStem.OVERWORLD))
			.map(stem -> stem.generator().getBiomeSource());
	}

	private static BiomeSource gameBiomes(HolderGetter<MultiNoiseBiomeSourceParameterList> lists) {
		return MultiNoiseBiomeSource.createFromPreset(lists.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD));
	}

	private static BiomeSource rebindBiomeSource(BiomeSource source, RegistryAccess registries, BootstrapContext<LevelStem> ctx) {
		// Decode the same biome source with holders owned by the preset patch for datapack export.
		var sourceOps = registries.createSerializationContext(JsonOps.INSTANCE);
		var patchOps = RegistryOps.create(JsonOps.INSTANCE, new RegistryOps.RegistryInfoLookup() {
			@Override
			public <T> Optional<RegistryOps.RegistryInfo<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
				return registries.lookup(key).map(original ->
					new RegistryOps.RegistryInfo<>(original, ctx.lookup(key), original.registryLifecycle()));
			}
		});
		return copy(source, sourceOps, patchOps);
	}

	private static BiomeSource copy(BiomeSource source, DynamicOps<JsonElement> from, DynamicOps<JsonElement> to) {
		return BiomeSource.CODEC.encodeStart(from, source)
			.flatMap(json -> BiomeSource.CODEC.parse(to, json))
			.getOrThrow();
	}
}
