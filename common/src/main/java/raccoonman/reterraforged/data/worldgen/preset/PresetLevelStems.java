package raccoonman.reterraforged.data.worldgen.preset;

import java.util.ArrayList;
import java.util.Optional;

import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import raccoonman.reterraforged.platform.ModLoaderUtil;

/**
 * The preset's dimension stems, rebuilt from the stems the world being created already has.
 *
 * <p>The overworld keeps its generator settings and biome source, so a preset only replaces the parts it actually describes. The
 * biome source is round-tripped through JSON so its biome references are written as resource keys; reading them back resolves
 * each key against the world's biome registry and only falls back to the preset's own holders for keys the world does not have.
 */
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
		bootstrap(ctx, registries, false);
	}

	/** Builds a source whose registry references belong to the generated patch, as required by datapack serialization. */
	public static void bootstrap(BootstrapContext<LevelStem> ctx, RegistryAccess registries, boolean datapackSerialization) {
		BiomeSource biomes = registries.registry(Registries.LEVEL_STEM)
			.flatMap(stems -> stems.getOptional(LevelStem.OVERWORLD))
			.map(stem -> rebindBiomeSource(stem.generator().getBiomeSource(), registries, ctx, datapackSerialization))
			.orElseGet(() -> MultiNoiseBiomeSource.createFromPreset(overworldParameters(registries, ctx, datapackSerialization)));
		var dimensionType = ctx.lookup(Registries.DIMENSION_TYPE).getOrThrow(PresetDimensionTypes.OVERWORLD);
		var noiseSettings = ctx.lookup(Registries.NOISE_SETTINGS).getOrThrow(PresetNoiseGeneratorSettings.OVERWORLD);
		ctx.register(LevelStem.OVERWORLD, new LevelStem(dimensionType, new NoiseBasedChunkGenerator(biomes, noiseSettings)));
	}

	/**
	 * The overworld parameter list a stem built without a world stem resolves its biomes through.
	 *
	 * <p>The patch context only owns the registries the preset registers, and the parameter list is not one of them: its lookup
	 * answers with stand-alone holders that carry no value, which the biome source would hit the first time it reads its table.
	 * The world's registries hold the bound list, so that holder is used whenever the world has one. The exported JSON does not
	 * change either way, because the source writes the preset reference rather than the table.
	 */
	static Holder<MultiNoiseBiomeSourceParameterList> overworldParameters(RegistryAccess registries, BootstrapContext<LevelStem> ctx) {
		return overworldParameters(registries, ctx, false);
	}

	static Holder<MultiNoiseBiomeSourceParameterList> overworldParameters(RegistryAccess registries, BootstrapContext<LevelStem> ctx,
		boolean datapackSerialization) {
		if (datapackSerialization) {
			var fromPatch = ctx.lookup(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
				.get(MultiNoiseBiomeSourceParameterLists.OVERWORLD).orElse(null);
			if (fromPatch != null) return fromPatch;
		}
		Holder.Reference<MultiNoiseBiomeSourceParameterList> fromWorld = registries
			.registry(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.flatMap(parameters -> parameters.getHolder(MultiNoiseBiomeSourceParameterLists.OVERWORLD))
			.orElse(null);
		if (fromWorld != null) {
			return fromWorld;
		}
		return ctx.lookup(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
	}

	static BiomeSource rebindBiomeSource(BiomeSource source, RegistryAccess registries, BootstrapContext<LevelStem> ctx) {
		return rebindBiomeSource(source, registries, ctx, false);
	}

	private static BiomeSource rebindBiomeSource(BiomeSource source, RegistryAccess registries, BootstrapContext<LevelStem> ctx,
		boolean datapackSerialization) {
		// Biolith augments MultiNoiseBiomeSource at runtime, while Lithostitched may wrap it in a custom source.
		// A runtime codec round trip can drop those add-on-owned injections; keep the live source instance for world generation.
		// Datapack publication still round-trips against the patch-owned registries to emit portable biome keys.
		if (!datapackSerialization && shouldKeepAddonSource(source,
			ModLoaderUtil.isLoaded("biolith"), ModLoaderUtil.isLoaded("lithostitched"))) {
			return source;
		}
		// Write the world's biome source as keys, then read it back against the world's registries.
		var sourceOps = registries.createSerializationContext(JsonOps.INSTANCE);
		var patchOps = RegistryOps.create(JsonOps.INSTANCE, new RegistryInfoLookup(registries, ctx, datapackSerialization));
		return BiomeSource.CODEC.encodeStart(sourceOps, source)
			.flatMap(json -> BiomeSource.CODEC.parse(patchOps, json))
			.getOrThrow();
	}

	static boolean shouldKeepAddonSource(BiomeSource source, boolean biolithLoaded, boolean lithostitchedLoaded) {
		if (biolithLoaded && source instanceof MultiNoiseBiomeSource) {
			return true;
		}
		if (!lithostitchedLoaded) {
			return false;
		}
		return isLithostitchedSourceClass(source.getClass().getName());
	}

	static boolean isLithostitchedSourceClass(String className) {
		return className.startsWith("dev.worldgen.lithostitched.impl.worldgen.biomeinjector.");
	}

	/** Presents, for every registry the world has, the lookup a stem is read against. */
	private record RegistryInfoLookup(RegistryAccess registries, BootstrapContext<LevelStem> ctx, boolean datapackSerialization) implements RegistryOps.RegistryInfoLookup {

		@Override
		public <T> Optional<RegistryOps.RegistryInfo<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
			return this.registries.lookup(key).map(world -> registryInfo(world, this.ctx.lookup(key), this.datapackSerialization));
		}
	}

	/**
	 * How a registry is read while rebuilding a stem. Keys the world's registry has keep the world's holders, so a biome the
	 * preset says nothing about stays a holder with a value instead of becoming a stand-alone holder with none. Only a key the
	 * world lacks falls back to the preset's holder. Both owners are accepted when writing, so every reference is written as a
	 * resource key and never as an inlined value.
	 */
	static <T> RegistryOps.RegistryInfo<T> registryInfo(HolderLookup.RegistryLookup<T> world, HolderGetter<T> patch) {
		return registryInfo(world, patch, false);
	}

	private static <T> RegistryOps.RegistryInfo<T> registryInfo(HolderLookup.RegistryLookup<T> world, HolderGetter<T> patch,
		boolean datapackSerialization) {
		return new RegistryOps.RegistryInfo<>(new EitherOwner<>(world), prefersWorld(world, patch, datapackSerialization), world.registryLifecycle());
	}

	static <T> HolderGetter<T> prefersWorld(HolderLookup.RegistryLookup<T> world, HolderGetter<T> patch) {
		return prefersWorld(world, patch, false);
	}

	private static <T> HolderGetter<T> prefersWorld(HolderLookup.RegistryLookup<T> world, HolderGetter<T> patch, boolean datapackSerialization) {
		return new HolderGetter<T>() {

			@Override
			public Optional<Holder.Reference<T>> get(ResourceKey<T> key) {
				return datapackSerialization ? patch.get(key).or(() -> world.get(key)) : world.get(key).or(() -> patch.get(key));
			}

			@Override
			public Optional<HolderSet.Named<T>> get(TagKey<T> tag) {
				return datapackSerialization ? patch.get(tag).or(() -> world.get(tag)) : world.get(tag).or(() -> patch.get(tag));
			}
		};
	}

	/** An owner for holders taken from either the world or the preset patch: a key is a safe reference for both. */
	private record EitherOwner<T>(HolderLookup.RegistryLookup<T> world) implements HolderOwner<T> {

		@Override
		public boolean canSerializeIn(HolderOwner<T> candidate) {
			return true;
		}
	}
}
