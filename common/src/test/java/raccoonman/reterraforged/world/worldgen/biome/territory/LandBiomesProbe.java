package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import com.mojang.datafixers.util.Either;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.terraformersmc.biolith.impl.biome.BiomeCoordinator;
import com.terraformersmc.biolith.impl.biome.DimensionBiomePlacement;

import dev.worldgen.lithostitched.api.event.AddBiomeInjectorsEvent;
import dev.worldgen.lithostitched.api.event.AddRegionsEvent;
import dev.worldgen.lithostitched.api.registry.LithostitchedRegistries;
import dev.worldgen.lithostitched.api.worldgen.biomeinjector.BiomeInjector;
import dev.worldgen.lithostitched.api.worldgen.biomeinjector.BiomeInjector.ClimateParameter;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.AddPoints;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.DispatchAlternateLayout;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.ForcePlacement;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.ReplaceFully;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.ReplacePartially;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.ParameterMap;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.InclusiveRange;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.Climate.Parameter;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import terrablender.DimensionTypeTags;
import terrablender.api.Region;
import terrablender.api.RegionType;
import terrablender.api.Regions;
import terrablender.config.TerraBlenderConfig;
import terrablender.core.TerraBlender;

/** A program of {@link LandBiomesTest}: several mods place biomes, each through its library, before RTF reads them. */
public final class LandBiomesProbe {
	private static final Parameter ANY = Parameter.span(-1, 1), INLAND = Parameter.span(-0.11F, 1), SURFACE = Parameter.point(0);
	private static final Parameter TEMPERATE = Parameter.span(-0.15F, 0.2F), WARM = Parameter.span(0.2F, 0.55F), HOT = Parameter.span(0.55F, 1);
	private static final Parameter DRY = Parameter.span(-1, -0.1F), WET = Parameter.span(0.1F, 1);

	private final MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());

	private LandBiomesProbe() {}

	public static void main(String[] args) {
		TestContexts.bootstrapMinecraft();
		new LandBiomesProbe().run();
	}

	private void run() {
		for (String name : List.of("minecraft:plains", "minecraft:savanna", "minecraft:beach", "minecraft:river", "minecraft:lush_caves", "placed_mod:prairie", "placed_mod:moor",
			"placed_mod:ledge", "off_mod:never", "layout_mod:never", "layout_mod:in_the_nether", "forced_mod:cliffs", "forced_mod:cavern", "placed_mod:bog", "other_mod:relic",
			"biomeswevegone:crag_gardens")) this.biome(name, 0.8F);
		for (String name : List.of("minecraft:forest", "replacer_mod:rainwood")) this.biome(name, 0.7F);
		for (String name : List.of("minecraft:desert", "replacer_mod:dunes")) this.biome(name, 2.0F);
		this.biome("minecraft:snowy_slopes", -0.3F);
		this.biome("region_mod:grove", 0.3F);
		this.biome("layout_mod:heath", 0.5F);
		this.biome("layout_mod:meadow", 0.95F);
		this.biomes.freeze();
		this.biomes.bindTags(Map.of(
			BiomeTags.IS_RIVER, List.of(this.holder("minecraft:river")),
			BiomeTags.IS_BEACH, List.of(this.holder("minecraft:beach")),
			TagKey.create(Registries.BIOME, ResourceLocation.parse("c:is_cold")), List.of(this.holder("region_mod:grove"))));

		List<Pair<Climate.ParameterPoint, Holder<Biome>>> rows = List.of(
			this.point("minecraft:plains", TEMPERATE, DRY, INLAND, ANY, ANY),
			this.point("minecraft:forest", TEMPERATE, Parameter.span(-0.1F, 1), INLAND, ANY, ANY),
			this.point("minecraft:desert", HOT, ANY, INLAND, ANY, ANY),
			this.point("minecraft:savanna", WARM, DRY, INLAND, ANY, ANY),
			this.point("minecraft:snowy_slopes", Parameter.span(-1, -0.45F), ANY, INLAND, Parameter.span(-1, -0.2225F), Parameter.span(-0.5F, 0.4F)),
			this.point("minecraft:river", ANY, ANY, INLAND, ANY, SURFACE),
			this.point("minecraft:beach", ANY, ANY, Parameter.span(-0.19F, -0.11F), ANY, ANY),
			Pair.of(Climate.parameters(ANY, ANY, INLAND, ANY, Parameter.span(0.2F, 0.9F), ANY, 0), this.holder("minecraft:lush_caves")));
		var game = MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(rows));

		this.terraBlender();
		var injectors = new MappedRegistry<>(LithostitchedRegistries.BIOME_INJECTOR, Lifecycle.stable());
		var regions = new MappedRegistry<>(LithostitchedRegistries.REGION, Lifecycle.stable());
		this.lithostitched(injectors);
		this.biolith();

		RegistryAccess registries = new RegistryAccess.ImmutableRegistryAccess(List.of(this.biomes, injectors.freeze(), regions.freeze())).freeze();
		Map<String, String> found = new LinkedHashMap<>();
		LandBiomes land = LandBiomes.read(registries, LevelStem.OVERWORLD, this.dimension(BuiltinDimensionTypes.OVERWORLD, true), game);
		land.biomes().forEach(biome -> found.put(biome.biome().location().toString(), describe(biome)));

		Map<String, String> expected = new LinkedHashMap<>();
		expected.put("layout_mod:heath", "layout_mod [COLD_OPEN 100%]");
		expected.put("layout_mod:meadow", "layout_mod [WARM_OPEN 100%]");
		expected.put("minecraft:forest", "minecraft [TEMPERATE_WOODED 100%]");
		expected.put("minecraft:plains", "minecraft [TEMPERATE_OPEN 100%]");
		expected.put("minecraft:snowy_slopes", "minecraft [SNOW_OPEN 100%, SNOW_WOODED 100%] erosion -10000..-2225 weirdness -5000..4000");
		expected.put("placed_mod:ledge", "placed_mod [WARM_WOODED 100%] erosion -5001..-4999 weirdness -7001..-6999");
		// The wettest places only: a sixth of the rain of temperate woods, a third of that of the warm ones.
		expected.put("placed_mod:moor","placed_mod [TEMPERATE_WOODED 16%, WARM_WOODED 32%] erosion 5500..10000 weirdness -10000..-500");
		// It takes half of the plains.
		expected.put("placed_mod:prairie", "placed_mod [TEMPERATE_OPEN 50%]");
		// Its mod put it into warm land; its number and its tag say cold. It has half of the rain of woods there, in three quarters of the mod's own world.
		expected.put("region_mod:grove", "region_mod [COLD_WOODED 37%]");
		expected.put("replacer_mod:dunes", "replacer_mod [HOT_AND_DRY 100%]");
		// In one of the two regions that its mod shares the forests out among, with three quarters of the weight.
		expected.put("replacer_mod:rainwood", "replacer_mod [TEMPERATE_WOODED 75%] erosion 4500..10000 weirdness -10000..10000");
		assertEquals(expected, found);
		assertEquals(new ArrayList<>(expected.keySet()), new ArrayList<>(found.keySet()), "the order");
		LandChoice choice = new LandChoice(land, new BiomeSettings(), 1000, 400, this.biomes.asLookup());
		LandChoice.Site ledge = choice.site(Climate.target(0.4F, 0.3F, 0.4F, -0.5F, 0, -0.7F), 40, Formation.NONE);
		assertEquals(this.holder("placed_mod:ledge"), choice.biome(ledge, 0.3F, 0.3F, Formation.NONE, 0.5F), "the only ground that its mod gives it");
		// Without the caves; where a mod takes a biome away there is still land, but the biome does not come back.
		assertEquals(List.of("snowy_slopes true", "beach false", "river false", "plains true", "forest true", "null true", "null true"),
			land.game().stream().map(row -> (row.biome() == null ? null : row.biome().location().getPath()) + " " + row.land()).toList(), "the game's own table");
		assertEquals(List.of("minecraft:beach", "minecraft:desert", "minecraft:river", "minecraft:savanna"), names(land.otherSurface(), biome -> biome), "without land");
		assertEquals(List.of("forced_mod:cavern null " + Long.MIN_VALUE + ".." + Long.MAX_VALUE, "forced_mod:cliffs null -1900..-1100", "other_mod:relic null " + Long.MIN_VALUE + ".." + Long.MAX_VALUE,
			"placed_mod:bog minecraft:forest " + Long.MIN_VALUE + ".." + Long.MAX_VALUE), land.kept().stream().map(LandBiomesProbe::describe).toList(), "placed by other rules");
		assertEquals(List.of("biomeswevegone:crag_gardens"), names(land.volcanic(), LandBiome::biome), "volcanic");
		assertEquals(List.of("minecraft:lush_caves 2000..9000"),
			land.caves().stream().map(cave -> cave.biome().location() + " " + cave.ranges().getFirst().depth().min() + ".." + cave.ranges().getFirst().depth().max()).toList(), "caves");

		LandBiomes elsewhere = LandBiomes.read(registries, LevelStem.OVERWORLD, this.dimension(BuiltinDimensionTypes.OVERWORLD_CAVES, false), game);
		assertEquals(List.of("layout_mod:heath", "layout_mod:meadow", "minecraft:forest", "minecraft:plains", "minecraft:savanna", "minecraft:snowy_slopes",
			"replacer_mod:dunes", "replacer_mod:rainwood"), names(elsewhere.biomes(), LandBiome::biome), "in a dimension that two of the libraries do not know");

		LandBiomes possible = land.within(Set.of(this.holder("minecraft:plains"), this.holder("minecraft:river")));
		assertEquals(List.of("minecraft:plains"), names(possible.biomes(), LandBiome::biome), "what the biome source has");
		assertEquals(List.of(), possible.volcanic());
		assertEquals(List.of(), possible.caves());
		assertEquals(Arrays.asList(null, null, "river false", "plains true", null, null, null),
			possible.game().stream().map(row -> row.biome() == null ? null : row.biome().location().getPath() + " " + row.land()).toList());

		this.theOrderOfTheRowsDoesNotMatter(registries, rows);
		RegistryAccess beforeAWorld = this.beforeAWorld(injectors, regions, game);
		this.theModsAreKnownBeforeThereIsAWorld(beforeAWorld);

		// One broken region was left out above. A library that fails as a whole takes all its biomes along.
		AddBiomeInjectorsEvent.EVENT.register((access, consumer) -> {
			throw new IllegalStateException("not the library that RTF knows");
		});
		assertNull(LandBiomes.read(registries, LevelStem.OVERWORLD, this.dimension(BuiltinDimensionTypes.OVERWORLD, true), game));
		assertNull(InstalledBiomes.read(beforeAWorld));
	}

	/** Some mods hand theirs over in another order at every start. */
	private void theOrderOfTheRowsDoesNotMatter(RegistryAccess registries, List<Pair<Climate.ParameterPoint, Holder<Biome>>> rows) {
		List<Pair<Climate.ParameterPoint, Holder<Biome>>> order = new ArrayList<>(rows);
		// As near to every place of the plains as the plains themselves.
		order.add(this.point("minecraft:beach", TEMPERATE, DRY, INLAND, ANY, ANY));
		Set<String> written = new HashSet<>(), found = new HashSet<>();
		for (int seed = 0; seed < 4; seed++) {
			if (seed == 1) Collections.reverse(order);
			else if (seed > 1) Collections.shuffle(order, new Random(seed));
			LandBiomes land = LandBiomes.read(registries, LevelStem.OVERWORLD, this.dimension(BuiltinDimensionTypes.OVERWORLD, true),
				MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(List.copyOf(order))));
			written.add(SurfaceBiomes.Snapshot.CODEC.encodeStart(JsonOps.INSTANCE, new SurfaceBiomes.Snapshot(land, new BiomeSettings(), 256, 63, 1000, 400, null)).getOrThrow().toString());
			LandChoice.Site site = new LandChoice(land, new BiomeSettings(), 1000, 400, this.biomes.asLookup()).site(Climate.target(0, -0.5F, 0.4F, 0.2F, 0, -0.3F), 40, Formation.NONE);
			found.add(site.game().unwrapKey().orElseThrow().location() + " " + site.land());
		}
		assertEquals(1, written.size(), "the data that a world is written with");
		assertEquals(Set.of("minecraft:beach false"), found);
	}

	private static <T> List<String> names(List<T> entries, Function<T, ResourceKey<Biome>> biome) {
		return entries.stream().map(entry -> biome.apply(entry).location().toString()).toList();
	}

	private static String describe(LandBiomes.Kept kept) {
		return kept.biome().location() + " " + (kept.target() == null ? null : kept.target().location()) + " "
			+ kept.range().continentalness().min() + ".." + kept.range().continentalness().max();
	}

	/** The same mods as the page lists them before there is a world: each with its name, its belts and its biomes by name, the volcanic ones among them. */
	private void theModsAreKnownBeforeThereIsAWorld(RegistryAccess registries) {
		Map<String, String> found = new LinkedHashMap<>();
		InstalledBiomes installed = InstalledBiomes.read(registries);
		installed.mods().forEach(mod -> found.put(mod.id(), mod.name() + " " + new TreeSet<>(mod.climates()) + " " + names(mod.biomes(), biome -> biome)));

		Map<String, String> expected = new LinkedHashMap<>();
		expected.put("biomeswevegone", "biomeswevegone [WARM] [biomeswevegone:crag_gardens]");
		expected.put("layout_mod", "layout_mod [COLD, WARM] [layout_mod:heath, layout_mod:meadow]");
		expected.put("minecraft", "minecraft [SNOW, TEMPERATE] [minecraft:forest, minecraft:plains, minecraft:snowy_slopes]");
		expected.put("placed_mod", "placed_mod [TEMPERATE, WARM] [placed_mod:ledge, placed_mod:moor, placed_mod:prairie]");
		expected.put("region_mod", "The Region Mod [COLD] [region_mod:grove]");
		expected.put("replacer_mod", "replacer_mod [TEMPERATE, HOT_AND_DRY] [replacer_mod:dunes, replacer_mod:rainwood]");
		assertEquals(expected, found);
		assertEquals("The Region Mod", installed.modName(key("region_mod:grove")));
		assertEquals("minecraft", installed.modName(key("minecraft:river")), "a biome without land");
	}

	/** As the Create World screen has them: the overworld that a datapack gives, and its type with its tags. */
	private RegistryAccess beforeAWorld(Registry<?> injectors, Registry<?> regions, BiomeSource biomes) {
		Registry<DimensionType> types = this.dimensionTypes(BuiltinDimensionTypes.OVERWORLD, true);
		var stems = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
		stems.register(LevelStem.OVERWORLD, new LevelStem(types.getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD),
			new NoiseBasedChunkGenerator(biomes, Holder.direct(NoiseGeneratorSettings.dummy()))), RegistrationInfo.BUILT_IN);
		return new RegistryAccess.ImmutableRegistryAccess(List.of(this.biomes, injectors, regions, types, stems.freeze())).freeze();
	}

	private Holder<DimensionType> dimension(ResourceKey<DimensionType> name, boolean isForRegions) {
		return this.dimensionTypes(name, isForRegions).getHolderOrThrow(name);
	}

	private Registry<DimensionType> dimensionTypes(ResourceKey<DimensionType> name, boolean isForRegions) {
		var types = new MappedRegistry<>(Registries.DIMENSION_TYPE, Lifecycle.stable());
		Holder<DimensionType> type = types.register(name, new DimensionType(OptionalLong.empty(), true, false, false, true, 1, true, false, -64, 384, 384,
			BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0, new DimensionType.MonsterSettings(false, true, ConstantInt.of(0), 0)), RegistrationInfo.BUILT_IN);
		types.freeze();
		types.bindTags(Map.of(DimensionTypeTags.OVERWORLD_REGIONS, isForRegions ? List.of(type) : List.of()));
		return types;
	}

	/** With its part of each climate in the world of its own mod: of the plains, or of the one ground that it is made for. */
	private static String describe(LandBiome biome) {
		List<Integer> parts = biome.grounds().isEmpty() ? biome.plains() : biome.grounds().getFirst().parts();
		var climates = Stream.of(LandClimate.values()).filter(biome::isAtHomeIn).map(climate -> climate + " " + Math.round(100.0 * parts.get(climate.ordinal()) / LandBiome.MILLIONTHS) + "%").toList();
		var text = new StringBuilder(biome.modId()).append(' ').append(climates);
		for (LandBiome.Ground ground : biome.grounds()) {
			text.append(" erosion ").append(ground.erosion().min()).append("..").append(ground.erosion().max())
				.append(" weirdness ").append(ground.weirdness().min()).append("..").append(ground.weirdness().max());
		}
		return text.toString();
	}

	private void terraBlender() {
		// The list of regions begins with the game's own one, whose weight is an option.
		TerraBlender.CONFIG = new TerraBlenderConfig(Path.of("config/terrablender.toml"));
		Regions.register(new TestRegion("region_mod:overworld", 3, List.of(
			this.named("region_mod:grove", WARM, WET),
			this.named("minecraft:plains", HOT, WET),
			this.named("terrablender:deferred_placeholder", TEMPERATE, DRY))));
		// Here the mod leaves everything to the game.
		Regions.register(new TestRegion("region_mod:hills", 1, List.of(this.named("terrablender:deferred_placeholder", ANY, ANY))));
		Regions.register(new TestRegion("off_mod:overworld", 0, List.of(this.named("off_mod:never", TEMPERATE, DRY))));
		Regions.register(new TestRegion("broken_mod:overworld", 1, null));
	}

	private Pair<Climate.ParameterPoint, ResourceKey<Biome>> named(String biome, Parameter temperature, Parameter humidity) {
		return Pair.of(Climate.parameters(temperature, humidity, INLAND, ANY, SURFACE, ANY, 0), key(biome));
	}

	private void lithostitched(MappedRegistry<BiomeInjector> datapack) {
		var on = ResourceKey.create(LithostitchedRegistries.REGION, ResourceLocation.parse("layout_mod:on"));
		var off = ResourceKey.create(LithostitchedRegistries.REGION, ResourceLocation.parse("layout_mod:off"));
		var old = ResourceKey.create(LithostitchedRegistries.REGION, ResourceLocation.parse("replacer_mod:old"));
		var young = ResourceKey.create(LithostitchedRegistries.REGION, ResourceLocation.parse("replacer_mod:young"));
		HolderSet<Biome> forests = HolderSet.direct(this.holder("minecraft:forest"));
		AddRegionsEvent.EVENT.register((registries, consumer) -> {
			consumer.accept(on, Level.OVERWORLD, forests, 5);
			consumer.accept(off, Level.OVERWORLD, HolderSet.empty(), 0);
			consumer.accept(old, Level.OVERWORLD, forests, 3);
			consumer.accept(young, Level.OVERWORLD, forests, 1);
		});
		var heath = new DispatchAlternateLayout(LevelStem.OVERWORLD, limits(ClimateParameter.TEMPERATURE, -Double.MAX_VALUE, 0.2, on),
			new Climate.ParameterList<>(List.of(this.point("layout_mod:heath", ANY, DRY, INLAND, ANY, ANY))));
		// The datapack's entry of a name wins over that of the mod's code.
		datapack.register(ResourceKey.create(LithostitchedRegistries.BIOME_INJECTOR, ResourceLocation.parse("layout_mod:layout")), heath, RegistrationInfo.BUILT_IN);
		AddBiomeInjectorsEvent.EVENT.register((registries, consumer) -> {
			consumer.accept(ResourceLocation.parse("layout_mod:layout"), this.layout(LevelStem.OVERWORLD, on, "layout_mod:never"));
			consumer.accept(ResourceLocation.parse("layout_mod:switched_off"), this.layout(LevelStem.OVERWORLD, off, "layout_mod:never"));
			consumer.accept(ResourceLocation.parse("layout_mod:elsewhere"), this.layout(LevelStem.NETHER, on, "layout_mod:in_the_nether"));
			consumer.accept(ResourceLocation.parse("layout_mod:points"), new AddPoints(LevelStem.OVERWORLD, new Climate.ParameterList<>(List.of(
				this.point("layout_mod:meadow", WARM, Parameter.span(-1, 0.1F), INLAND, ANY, ANY)))));
			consumer.accept(ResourceLocation.parse("replacer_mod:rainwood"), new ReplacePartially(LevelStem.OVERWORLD, forests,
				this.holder("replacer_mod:rainwood"), limits(ClimateParameter.EROSION, 0.45, Double.MAX_VALUE, old)));
			consumer.accept(ResourceLocation.parse("replacer_mod:dunes"), new ReplaceFully(LevelStem.OVERWORLD, HolderSet.direct(this.holder("minecraft:desert")), this.holder("replacer_mod:dunes")));
			consumer.accept(ResourceLocation.parse("forced_mod:cliffs"), new ForcePlacement(LevelStem.OVERWORLD, this.holder("forced_mod:cliffs"),
				limits(ClimateParameter.CONTINENTALNESS, -0.19, -0.11, null)));
			consumer.accept(ResourceLocation.parse("forced_mod:cavern"), new ForcePlacement(LevelStem.OVERWORLD, this.holder("forced_mod:cavern"),
				limits(ClimateParameter.DEPTH, 0.2, Double.MAX_VALUE, null)));
			consumer.accept(ResourceLocation.parse("other_mod:unknown"), new UnknownInjector(LevelStem.OVERWORLD, List.of(this.holder("other_mod:relic"))));
		});
	}

	private DispatchAlternateLayout layout(ResourceKey<LevelStem> dimension, ResourceKey<dev.worldgen.lithostitched.impl.worldgen.biomeinjector.region.Region> region, String biome) {
		return new DispatchAlternateLayout(dimension, new ParameterMap(Map.of(), Optional.of(region)),
			new Climate.ParameterList<>(List.of(this.point(biome, TEMPERATE, DRY, INLAND, ANY, ANY))));
	}

	private static ParameterMap limits(ClimateParameter axis, double min, double max, ResourceKey<dev.worldgen.lithostitched.impl.worldgen.biomeinjector.region.Region> region) {
		return new ParameterMap(Map.of(Either.left(axis), new InclusiveRange<>(min, max)), Optional.ofNullable(region));
	}

	private void biolith() {
		BiomeCoordinator.OVERWORLD.addPlacement(key("placed_mod:moor"),
			Climate.parameters(Parameter.span(-0.15F, 0.55F), Parameter.span(0.3F, 1), INLAND, Parameter.span(0.55F, 1), SURFACE, Parameter.span(-1, -0.05F), 0));
		BiomeCoordinator.OVERWORLD.addPlacement(key("placed_mod:ledge"), Climate.parameters(WARM, WET, INLAND, Parameter.point(-0.5F), SURFACE, Parameter.point(-0.7F), 0));
		BiomeCoordinator.OVERWORLD.addReplacement(key("minecraft:plains"), DimensionBiomePlacement.VANILLA_PLACEHOLDER, 0.5);
		BiomeCoordinator.OVERWORLD.addReplacement(key("minecraft:plains"), key("placed_mod:prairie"), 0.5);
		BiomeCoordinator.OVERWORLD.addRemoval(key("minecraft:savanna"));
		BiomeCoordinator.OVERWORLD.addSubBiome(key("minecraft:forest"), key("placed_mod:bog"));
	}

	private Pair<Climate.ParameterPoint, Holder<Biome>> point(String biome, Parameter temperature, Parameter humidity, Parameter continentalness, Parameter erosion, Parameter weirdness) {
		return Pair.of(Climate.parameters(temperature, humidity, continentalness, erosion, SURFACE, weirdness, 0), this.holder(biome));
	}

	private Holder<Biome> holder(String name) {
		return this.biomes.getHolderOrThrow(key(name));
	}

	private static ResourceKey<Biome> key(String name) {
		return ResourceKey.create(Registries.BIOME, ResourceLocation.parse(name));
	}

	private void biome(String name, float temperature) {
		var effects = new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build();
		this.biomes.register(key(name), new Biome.BiomeBuilder().hasPrecipitation(true).temperature(temperature).downfall(0.5F).specialEffects(effects)
			.mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build(), RegistrationInfo.BUILT_IN);
	}

	private record UnknownInjector(ResourceKey<LevelStem> dimension, List<Holder<Biome>> possibleBiomes) implements BiomeInjector {
	}

	private static final class TestRegion extends Region {
		private final List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> points;

		TestRegion(String name, int weight, List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> points) {
			super(ResourceLocation.parse(name), RegionType.OVERWORLD, weight);
			this.points = points;
		}

		@Override
		public void addBiomes(Registry<Biome> registry, Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> mapper) {
			if (this.points == null) throw new IllegalStateException("a mod with a mistake");
			this.points.forEach(mapper);
		}
	}
}
