package raccoonman.reterraforged.data.worldgen.preset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * The overworld stem a preset exports has to name biomes in a way the pack can satisfy: a biome the world already has keeps the
 * world's holder, and only a biome the world lacks falls back to the preset patch's holder.
 */
class PresetLevelStemsTest {
	private static final ResourceKey<Biome> PLAINS = key("plains");
	private static final ResourceKey<Biome> DESERT = key("desert");
	private static final ResourceKey<Biome> PRESET_ONLY = ResourceKey.create(Registries.BIOME,
		ResourceLocation.fromNamespaceAndPath("reterraforged", "cold_steppe"));

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aBiomeTheWorldHasKeepsTheWorldHolder() {
		MappedRegistry<Biome> world = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		Holder.Reference<Biome> worldPlains = register(world, PLAINS);
		world.freeze();

		assertSame(worldPlains, PresetLevelStems.prefersWorld(world.asLookup(), new PatchLookup().get).getOrThrow(PLAINS),
			"a biome the world already has keeps the world's holder, so it still carries a value");
	}

	@Test
	void aBiomeTheWorldLacksFallsBackToThePresetHolder() {
		MappedRegistry<Biome> world = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		world.freeze();
		PatchLookup patch = new PatchLookup();
		Holder.Reference<Biome> fromPatch = patch.bind(PRESET_ONLY);

		assertSame(fromPatch, PresetLevelStems.prefersWorld(world.asLookup(), patch.get).getOrThrow(PRESET_ONLY),
			"a biome the world does not have resolves to the preset's own holder");
	}

	@Test
	void rebindingLeavesEveryWorldBiomeBoundToItsOwnHolder() {
		MappedRegistry<Biome> world = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		Holder.Reference<Biome> plains = register(world, PLAINS);
		Holder.Reference<Biome> desert = register(world, DESERT);
		world.freeze();
		RegistryAccess registries = new RegistryAccess.ImmutableRegistryAccess(List.of(world)).freeze();

		BiomeSource rebound = PresetLevelStems.rebindBiomeSource(source(plains, desert), registries,
			new StemContext(new PatchLookup().get));

		assertEquals(2, rebound.possibleBiomes().size(), "both biomes survive the round trip");
		assertTrue(rebound.possibleBiomes().stream().allMatch(Holder::isBound),
			"no biome becomes a stand-alone holder without a value");
		assertTrue(rebound.possibleBiomes().stream().allMatch(holder -> holder == plains || holder == desert),
			"every biome is still the world's own holder");
	}

	@Test
	void anInstalledBiolithKeepsItsAugmentedMultiNoiseSourceForRuntimeGeneration() {
		Holder.Reference<Biome> plains = Holder.Reference.createStandAlone(new HolderOwner<Biome>() {}, PLAINS);
		BiomeSource source = source(plains);

		assertTrue(PresetLevelStems.shouldKeepAddonSource(source, true, false),
			"Biolith's runtime MultiNoiseBiomeSource may carry injected points that a codec round trip would erase");
		assertFalse(PresetLevelStems.shouldKeepAddonSource(source, false, false),
			"without Biolith the normal holder-rebinding path remains active");
	}

	@Test
	void lithostitchedInjectorSourcesAreKeptWithoutLinkingItsOptionalClasses() {
		assertTrue(PresetLevelStems.isLithostitchedSourceClass(
			"dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource"));
		assertFalse(PresetLevelStems.isLithostitchedSourceClass("net.minecraft.world.level.biome.MultiNoiseBiomeSource"));
	}

	@Test
	void aReboundStemWritesBiomesAsIdsRatherThanInlinedValues() {
		MappedRegistry<Biome> world = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		Holder.Reference<Biome> plains = register(world, PLAINS);
		world.freeze();
		RegistryAccess registries = new RegistryAccess.ImmutableRegistryAccess(List.of(world)).freeze();

		BiomeSource rebound = PresetLevelStems.rebindBiomeSource(source(plains), registries, new StemContext(new PatchLookup().get));

		JsonElement written = BiomeSource.CODEC
			.encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), rebound)
			.getOrThrow();
		assertEquals("minecraft:plains", biomeEntry(written).get("biome").getAsString(),
			"the exported stem names the biome by id, so the pack does not inline a biome value it does not ship");
	}

	@Test
	void theStemRegistryIsSuppliedOnlyWhenTheWorldgenAccessLacksIt() {
		MappedRegistry<Biome> world = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		world.freeze();
		RegistryAccess withoutStems = new RegistryAccess.ImmutableRegistryAccess(List.of(world)).freeze();

		RegistryAccess patched = PresetLevelStems.withStemRegistry(withoutStems);

		Registry<LevelStem> stems = patched.registryOrThrow(Registries.LEVEL_STEM);
		assertTrue(stems.entrySet().isEmpty(), "the supplied stem registry starts empty so the patch fills it");
		assertSame(patched, PresetLevelStems.withStemRegistry(patched), "an access that already has stems is returned unchanged");
	}

	@Test
	void aStemBuiltWithoutAWorldStemUsesTheWorldsBoundParameterList() {
		HolderLookup.RegistryLookup<Biome> vanillaBiomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		MappedRegistry<MultiNoiseBiomeSourceParameterList> parameters = new MappedRegistry<>(
			Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST, Lifecycle.stable());
		parameters.register(MultiNoiseBiomeSourceParameterLists.OVERWORLD,
			new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD, vanillaBiomes),
			RegistrationInfo.BUILT_IN);
		parameters.freeze();
		RegistryAccess registries = new RegistryAccess.ImmutableRegistryAccess(List.of(parameters)).freeze();
		PatchContext ctx = new PatchContext();

		PresetLevelStems.bootstrap(ctx, registries);

		assertNotNull(ctx.stem, "the patch registers an overworld stem");
		MultiNoiseBiomeSource source = assertInstanceOf(MultiNoiseBiomeSource.class, ctx.stem.generator().getBiomeSource(),
			"a stem built without a world stem still reads the overworld parameter list");
		assertFalse(source.possibleBiomes().isEmpty(),
			"the source reads the world's bound parameter list instead of a stand-alone holder the patch context handed out");
		assertTrue(source.possibleBiomes().stream().allMatch(Holder::isBound),
			"every biome the parameter list names carries a value");
		assertTrue(source.getNoiseBiome(Climate.target(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F)).isBound(),
			"sampling the rebuilt source resolves a real biome");
		JsonElement written = BiomeSource.CODEC
			.encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), source)
			.getOrThrow();
		assertEquals("minecraft:overworld", written.getAsJsonObject().get("preset").getAsString(),
			"the exported stem still names the preset instead of inlining the table the world bound it to");
	}

	@Test
	void datapackStemUsesParameterListHolderOwnedByThePatch() {
		MappedRegistry<MultiNoiseBiomeSourceParameterList> parameters = new MappedRegistry<>(
			Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST, Lifecycle.stable());
		Holder.Reference<MultiNoiseBiomeSourceParameterList> worldHolder = parameters.register(MultiNoiseBiomeSourceParameterLists.OVERWORLD,
			new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD,
				VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME)), RegistrationInfo.BUILT_IN);
		parameters.freeze();
		RegistryAccess registries = new RegistryAccess.ImmutableRegistryAccess(List.of(parameters)).freeze();
		Holder.Reference<MultiNoiseBiomeSourceParameterList> patchHolder = Holder.Reference.createStandAlone(new HolderOwner<>() {},
			MultiNoiseBiomeSourceParameterLists.OVERWORLD);
		BootstrapContext<LevelStem> ctx = new BootstrapContext<>() {
			@Override
			public Holder.Reference<LevelStem> register(ResourceKey<LevelStem> key, LevelStem value, Lifecycle lifecycle) {
				throw new UnsupportedOperationException();
			}

			@Override
			@SuppressWarnings("unchecked")
			public <T> HolderGetter<T> lookup(ResourceKey<? extends Registry<? extends T>> key) {
				if (Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST.equals(key)) {
					return (HolderGetter<T>) new HolderGetter<MultiNoiseBiomeSourceParameterList>() {
						@Override
						public Optional<Holder.Reference<MultiNoiseBiomeSourceParameterList>> get(ResourceKey<MultiNoiseBiomeSourceParameterList> requested) {
							return MultiNoiseBiomeSourceParameterLists.OVERWORLD.equals(requested) ? Optional.of(patchHolder) : Optional.empty();
						}

						@Override
						public Optional<HolderSet.Named<MultiNoiseBiomeSourceParameterList>> get(TagKey<MultiNoiseBiomeSourceParameterList> tag) {
							return Optional.empty();
						}
					};
				}
				return new EmptyGetter<>();
			}
		};

		assertSame(worldHolder, PresetLevelStems.overworldParameters(registries, ctx, false),
			"world generation uses its bound parameter list so biome sampling has values");
		assertSame(patchHolder, PresetLevelStems.overworldParameters(registries, ctx, true),
			"datapack serialization uses a holder owned by the registry patch being written");
	}

	@Test
	void aStemBuiltFromTheWorldsStemKeepsTheWorldsBiomeHolders() {
		MappedRegistry<Biome> world = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		Holder.Reference<Biome> plains = register(world, PLAINS);
		Holder.Reference<Biome> desert = register(world, DESERT);
		world.freeze();
		MappedRegistry<LevelStem> stems = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
		stems.register(LevelStem.OVERWORLD, new LevelStem(standalone(Registries.DIMENSION_TYPE, "overworld"),
			new NoiseBasedChunkGenerator(source(plains, desert), standalone(Registries.NOISE_SETTINGS, "overworld"))),
			RegistrationInfo.BUILT_IN);
		stems.freeze();
		RegistryAccess registries = new RegistryAccess.ImmutableRegistryAccess(List.of(world, stems)).freeze();
		PatchContext ctx = new PatchContext();

		PresetLevelStems.bootstrap(ctx, registries);

		MultiNoiseBiomeSource source = assertInstanceOf(MultiNoiseBiomeSource.class, ctx.stem.generator().getBiomeSource(),
			"the patch registers a biome source rebuilt from the world's stem");
		assertEquals(2, source.possibleBiomes().size(), "both biomes of the world's stem survive the rebuild");
		assertTrue(source.possibleBiomes().stream().allMatch(holder -> holder == plains || holder == desert),
			"the rebuilt stem still resolves to the world's own biome holders");
		Holder<Biome> sampled = source.getNoiseBiome(Climate.target(0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F));
		assertTrue(sampled == plains || sampled == desert, "sampling the rebuilt source answers a world biome");
	}

	private static <T> Holder<T> standalone(ResourceKey<? extends Registry<T>> registry, String path) {
		return Holder.Reference.createStandAlone(new HolderOwner<T>() {},
			ResourceKey.create(registry, ResourceLocation.withDefaultNamespace(path)));
	}

	private static JsonObject biomeEntry(JsonElement written) {
		JsonElement biomes = written.getAsJsonObject().get("biomes");
		assertInstanceOf(com.google.gson.JsonArray.class, biomes, "a list of biome entries is written");
		return biomes.getAsJsonArray().get(0).getAsJsonObject();
	}

	private static Holder.Reference<Biome> register(MappedRegistry<Biome> registry, ResourceKey<Biome> key) {
		return registry.register(key, biome(), RegistrationInfo.BUILT_IN);
	}

	private static Biome biome() {
		return new Biome.BiomeBuilder()
			.hasPrecipitation(true)
			.temperature(0.8F)
			.downfall(0.4F)
			.specialEffects(new BiomeSpecialEffects.Builder()
				.waterColor(0x3F76E4)
				.waterFogColor(0x050533)
				.fogColor(0xC0D8FF)
				.skyColor(0x78A7FF)
				.build())
			.mobSpawnSettings(MobSpawnSettings.EMPTY)
			.generationSettings(BiomeGenerationSettings.EMPTY)
			.build();
	}

	@SafeVarargs
	private static MultiNoiseBiomeSource source(Holder<Biome>... biomes) {
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> entries = new ArrayList<>();
		for (int i = 0; i < biomes.length; i++) {
			Climate.Parameter all = Climate.Parameter.span(-1.0F, 1.0F);
			entries.add(Pair.of(new Climate.ParameterPoint(all, all, all, all, all, all, i), biomes[i]));
		}
		return MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(entries));
	}

	private static ResourceKey<Biome> key(String path) {
		return ResourceKey.create(Registries.BIOME, ResourceLocation.withDefaultNamespace(path));
	}

	/** The preset patch's half of a registry: holders it defines, plus unbound stand-alone holders for keys it never registers. */
	private static final class PatchLookup {
		private final MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		private final Map<ResourceKey<Biome>, Holder.Reference<Biome>> unbound = new HashMap<>();
		final HolderGetter<Biome> get = new HolderGetter<Biome>() {

			@Override
			public Optional<Holder.Reference<Biome>> get(ResourceKey<Biome> key) {
				Optional<Holder.Reference<Biome>> defined = PatchLookup.this.registry.getHolder(key);
				return defined.isPresent() ? defined : Optional.of(PatchLookup.this.unbound.computeIfAbsent(key,
					missing -> Holder.Reference.createStandAlone(PatchLookup.this.registry.holderOwner(), missing)));
			}

			@Override
			public Optional<HolderSet.Named<Biome>> get(TagKey<Biome> tag) {
				return Optional.of(HolderSet.emptyNamed(PatchLookup.this.registry.holderOwner(), tag));
			}
		};

		/** A biome the patch actually defines, so its holder has a value. */
		Holder.Reference<Biome> bind(ResourceKey<Biome> key) {
			return this.registry.register(key, biome(), RegistrationInfo.BUILT_IN);
		}
	}

	/** A build context that answers biome lookups with the preset patch and nothing else. */
	private record StemContext(HolderGetter<Biome> patch) implements BootstrapContext<LevelStem> {

		@Override
		public Holder.Reference<LevelStem> register(ResourceKey<LevelStem> key, LevelStem value, Lifecycle lifecycle) {
			throw new UnsupportedOperationException("this test only reads a biome source");
		}

		@Override
		public <T> HolderGetter<T> lookup(ResourceKey<? extends Registry<? extends T>> key) {
			return Registries.BIOME.equals(key) ? cast() : new EmptyGetter<>();
		}

		@SuppressWarnings("unchecked")
		private <T> HolderGetter<T> cast() {
			return (HolderGetter<T>) this.patch;
		}
	}

	private static final class EmptyGetter<T> implements HolderGetter<T> {

		@Override
		public Optional<Holder.Reference<T>> get(ResourceKey<T> key) {
			return Optional.empty();
		}

		@Override
		public Optional<HolderSet.Named<T>> get(TagKey<T> tag) {
			return Optional.empty();
		}
	}

	/**
	 * A patch context shaped like the preset patch builder's: it captures the registered stem, and a lookup for any registry the
	 * patch does not itself register answers stand-alone holders that carry no value.
	 */
	private static final class PatchContext implements BootstrapContext<LevelStem> {
		LevelStem stem;

		@Override
		public Holder.Reference<LevelStem> register(ResourceKey<LevelStem> key, LevelStem value, Lifecycle lifecycle) {
			this.stem = value;
			return Holder.Reference.createStandAlone(new HolderOwner<LevelStem>() {}, key);
		}

		@Override
		public <T> HolderGetter<T> lookup(ResourceKey<? extends Registry<? extends T>> key) {
			return new UnboundLookup<>();
		}
	}

	private static final class UnboundLookup<T> implements HolderGetter<T> {
		private final HolderOwner<T> owner = new HolderOwner<T>() {};

		@Override
		public Optional<Holder.Reference<T>> get(ResourceKey<T> key) {
			return Optional.of(Holder.Reference.createStandAlone(this.owner, key));
		}

		@Override
		public Optional<HolderSet.Named<T>> get(TagKey<T> tag) {
			return Optional.empty();
		}
	}
}
