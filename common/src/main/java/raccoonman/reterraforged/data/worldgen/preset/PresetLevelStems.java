package raccoonman.reterraforged.data.worldgen.preset;

import java.util.ArrayList;
import java.util.Optional;

import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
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
		BiomeSource biomes = registries.registry(Registries.LEVEL_STEM)
			.flatMap(stems -> stems.getOptional(LevelStem.OVERWORLD))
			.map(stem -> rebindBiomeSource(stem.generator().getBiomeSource(), registries, ctx))
			.orElseGet(() -> MultiNoiseBiomeSource.createFromPreset(ctx.lookup(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
				.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)));
		var dimensionType = ctx.lookup(Registries.DIMENSION_TYPE).getOrThrow(PresetDimensionTypes.OVERWORLD);
		var noiseSettings = ctx.lookup(Registries.NOISE_SETTINGS).getOrThrow(PresetNoiseGeneratorSettings.OVERWORLD);
		ctx.register(LevelStem.OVERWORLD, new LevelStem(dimensionType, new NoiseBasedChunkGenerator(biomes, noiseSettings)));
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
		return BiomeSource.CODEC.encodeStart(sourceOps, source)
			.flatMap(json -> BiomeSource.CODEC.parse(patchOps, json))
			.getOrThrow();
	}
}
