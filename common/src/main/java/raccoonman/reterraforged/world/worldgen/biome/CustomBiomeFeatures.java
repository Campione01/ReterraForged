package raccoonman.reterraforged.world.worldgen.biome;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.placement.VegetationPlacements;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.PresetPlacedFeatures;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.registries.RTFRegistries;

/** RTF's own trees, bushes and forest grass, and the biomes of the game that list them in place of the game's trees. */
public final class CustomBiomeFeatures {
	/** The only step whose list changes. */
	public static final GenerationStep.Decoration STEP = GenerationStep.Decoration.VEGETAL_DECORATION;

	private static final Map<ResourceKey<Biome>, Change> CHANGES = new HashMap<>();
	/** What the biomes of the running server listed before {@link #change}. Only its thread changes and asks. */
	private static final Map<Holder<Biome>, List<Holder<PlacedFeature>>> FORMER = new HashMap<>();

	static {
		replace(PresetPlacedFeatures.PLAINS_TREES, List.of(VegetationPlacements.TREES_PLAINS), Biomes.RIVER, Biomes.PLAINS, Biomes.SUNFLOWER_PLAINS);
		replace(PresetPlacedFeatures.FOREST_TREES, List.of(VegetationPlacements.TREES_BIRCH_AND_OAK), Biomes.FOREST);
		replace(PresetPlacedFeatures.FLOWER_FOREST_TREES, List.of(VegetationPlacements.TREES_FLOWER_FOREST), Biomes.FOREST, Biomes.FLOWER_FOREST);
		replace(PresetPlacedFeatures.BIRCH_TREES, List.of(VegetationPlacements.TREES_BIRCH, VegetationPlacements.BIRCH_TALL), Biomes.BIRCH_FOREST, Biomes.OLD_GROWTH_BIRCH_FOREST);
		replace(PresetPlacedFeatures.DARK_FOREST_TREES, List.of(VegetationPlacements.DARK_FOREST_VEGETATION), Biomes.DARK_FOREST);
		replace(PresetPlacedFeatures.SAVANNA_TREES, List.of(VegetationPlacements.TREES_SAVANNA), Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU);
		replace(PresetPlacedFeatures.SWAMP_TREES, List.of(VegetationPlacements.TREES_SWAMP), Biomes.SWAMP);
		replace(PresetPlacedFeatures.MEADOW_TREES, List.of(VegetationPlacements.TREES_MEADOW), Biomes.MEADOW);
		replace(PresetPlacedFeatures.FIR_TREES, List.of(VegetationPlacements.TREES_GROVE, VegetationPlacements.TREES_WINDSWEPT_FOREST), Biomes.GROVE, Biomes.WINDSWEPT_FOREST);
		replace(PresetPlacedFeatures.WINDSWEPT_HILLS_FIR_TREES, List.of(VegetationPlacements.TREES_WINDSWEPT_HILLS), Biomes.WINDSWEPT_HILLS, Biomes.WINDSWEPT_GRAVELLY_HILLS);
		replace(PresetPlacedFeatures.PINE_TREES, List.of(VegetationPlacements.TREES_TAIGA, VegetationPlacements.TREES_OLD_GROWTH_SPRUCE_TAIGA), Biomes.TAIGA, Biomes.OLD_GROWTH_SPRUCE_TAIGA);
		replace(PresetPlacedFeatures.SPRUCE_TREES, List.of(VegetationPlacements.TREES_TAIGA), Biomes.SNOWY_TAIGA);
		replace(PresetPlacedFeatures.SPRUCE_TUNDRA_TREES, List.of(VegetationPlacements.TREES_SNOWY), Biomes.SNOWY_PLAINS);
		replace(PresetPlacedFeatures.REDWOOD_TREES, List.of(VegetationPlacements.TREES_OLD_GROWTH_PINE_TAIGA), Biomes.OLD_GROWTH_PINE_TAIGA);
		replace(PresetPlacedFeatures.JUNGLE_TREES, List.of(VegetationPlacements.TREES_JUNGLE, VegetationPlacements.BAMBOO_VEGETATION), Biomes.JUNGLE, Biomes.BAMBOO_JUNGLE);
		replace(PresetPlacedFeatures.JUNGLE_EDGE_TREES, List.of(VegetationPlacements.TREES_SPARSE_JUNGLE), Biomes.SPARSE_JUNGLE);
		replace(PresetPlacedFeatures.BADLANDS_TREES, List.of(VegetationPlacements.TREES_BADLANDS, VegetationPlacements.TREES_WINDSWEPT_SAVANNA), Biomes.WINDSWEPT_SAVANNA);
		replace(PresetPlacedFeatures.WOODED_BADLANDS_TREES, List.of(VegetationPlacements.TREES_BADLANDS), Biomes.WOODED_BADLANDS);

		// Every biome gets its bush before its grass: two biomes with a different order would be a cycle in the game's feature order.
		first(PresetPlacedFeatures.PLAINS_BUSH, Biomes.BIRCH_FOREST, Biomes.OLD_GROWTH_BIRCH_FOREST, Biomes.PLAINS, Biomes.SUNFLOWER_PLAINS, Biomes.WINDSWEPT_HILLS, Biomes.MEADOW);
		first(PresetPlacedFeatures.STEPPE_BUSH, Biomes.SAVANNA, Biomes.WINDSWEPT_SAVANNA, Biomes.SAVANNA_PLATEAU);
		first(PresetPlacedFeatures.TAIGA_SCRUB_BUSH, Biomes.SNOWY_PLAINS, Biomes.TAIGA, Biomes.WINDSWEPT_FOREST, Biomes.WINDSWEPT_GRAVELLY_HILLS);
		first(PresetPlacedFeatures.FOREST_GRASS, Biomes.FOREST, Biomes.DARK_FOREST);
		first(PresetPlacedFeatures.BIRCH_FOREST_GRASS, Biomes.BIRCH_FOREST, Biomes.OLD_GROWTH_BIRCH_FOREST);
	}

	private final HolderLookup.RegistryLookup<PlacedFeature> placedFeatures;

	private CustomBiomeFeatures(HolderLookup.RegistryLookup<PlacedFeature> placedFeatures) {
		this.placedFeatures = placedFeatures;
	}

	/**
	 * Null in a world without RTF's preset, with the setting off or older than the setting's effect: there every list stays as it is.
	 *
	 * @param registries those of the server
	 */
	@Nullable
	public static CustomBiomeFeatures of(HolderLookup.Provider registries) {
		Preset preset = registries.lookup(RTFRegistries.PRESET).flatMap(presets -> presets.get(Preset.KEY)).map(Holder::value).orElse(null);
		if (preset == null || preset.rulesVersion() < WorldRules.SURFACE_SETTINGS || !preset.miscellaneous().customBiomeFeatures) return null;
		return new CustomBiomeFeatures(registries.lookupOrThrow(Registries.PLACED_FEATURE));
	}

	/** Whether {@link #change} has something to do for this biome. */
	public boolean changes(Holder<Biome> biome) {
		return biome.unwrapKey().filter(CHANGES::containsKey).isPresent();
	}

	/**
	 * Puts RTF's features into the list, each in the place of the one it replaces and none twice, and keeps the list of before for {@link #former}.
	 *
	 * @param features what the biome lists in {@link #STEP}, a list that can change
	 */
	public void change(Holder<Biome> biome, List<Holder<PlacedFeature>> features) {
		Change change = biome.unwrapKey().map(CHANGES::get).orElse(null);
		if (change == null) return;
		FORMER.putIfAbsent(biome, List.copyOf(features));
		for (ListIterator<Holder<PlacedFeature>> places = features.listIterator(); places.hasNext();) {
			ResourceKey<PlacedFeature> name = places.next().unwrapKey().map(change.replacements::get).orElse(null);
			Holder<PlacedFeature> feature = name == null ? null : this.find(name, biome);
			if (feature == null) continue;
			if (features.contains(feature)) {
				places.remove();
			} else {
				places.set(feature);
			}
		}
		int place = 0;
		for (ResourceKey<PlacedFeature> name : change.first) {
			Holder<PlacedFeature> feature = this.find(name, biome);
			if (feature != null && !features.contains(feature)) features.add(place++, feature);
		}
	}

	/** What the biome listed in {@link #STEP} before its first {@link #change}, with the features of every mod, or null where nothing was changed. */
	@Nullable
	public static List<Holder<PlacedFeature>> former(Holder<Biome> biome) {
		return FORMER.get(biome);
	}

	/** When a server has stopped: its biomes are never asked for again. */
	public static void forgetFormer() {
		FORMER.clear();
	}

	@Nullable
	private Holder<PlacedFeature> find(ResourceKey<PlacedFeature> name, Holder<Biome> biome) {
		Holder<PlacedFeature> feature = this.placedFeatures.get(name).orElse(null);
		if (feature == null) RTFCommon.LOGGER.warn("The data packs of this world have no placed feature {}, {} goes without it", name.location(), biome.getRegisteredName());
		return feature;
	}

	@SafeVarargs
	private static void replace(ResourceKey<PlacedFeature> feature, List<ResourceKey<PlacedFeature>> replaced, ResourceKey<Biome>... biomes) {
		for (ResourceKey<Biome> biome : biomes) {
			for (ResourceKey<PlacedFeature> name : replaced) changeOf(biome).replacements.put(name, feature);
		}
	}

	@SafeVarargs
	private static void first(ResourceKey<PlacedFeature> feature, ResourceKey<Biome>... biomes) {
		for (ResourceKey<Biome> biome : biomes) changeOf(biome).first.add(feature);
	}

	private static Change changeOf(ResourceKey<Biome> biome) {
		return CHANGES.computeIfAbsent(biome, name -> new Change(new ArrayList<>(), new HashMap<>()));
	}

	/**
	 * @param first what comes before everything else, in this order
	 * @param replacements RTF's feature by the game's
	 */
	private record Change(List<ResourceKey<PlacedFeature>> first, Map<ResourceKey<PlacedFeature>, ResourceKey<PlacedFeature>> replacements) {
	}
}
