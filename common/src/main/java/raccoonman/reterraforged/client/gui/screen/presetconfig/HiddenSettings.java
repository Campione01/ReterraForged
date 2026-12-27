package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Set;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;

/**
 * The settings the preset editor leaves out, because changing them changes nothing in a world on NeoForge. Only the editor leaves them
 * out: the preset keeps their keys and values, and their texts stay. The spacing of the structures is not here, it has no row at all:
 * nothing reads the values of the structure sets, and the data pack holds no structure set.
 */
final class HiddenSettings {
	// A row is named by its translation key, after the key of the heading above it where several groups use the same name.
	private static final Set<List<String>> ROWS = Set.of(
		// Read only by Heightmap.makeIslandPopulator, which nothing calls.
		List.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_INLAND)
	);

	// Settings without an effect of their own that have a row all the same: BaseRiverGenerator gives a branch the measures of the river it
	// flows into, no lake asks how far it is from the source, and the greater one of deep ocean and island coast counts.
	private static final Set<List<String>> ROWS_WITHOUT_EFFECT = Set.of(
		List.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_COAST),
		List.of(RTFTranslationKeys.GUI_LABEL_BRANCH_RIVERS, RTFTranslationKeys.GUI_SLIDER_RIVER_BED_DEPTH),
		List.of(RTFTranslationKeys.GUI_LABEL_BRANCH_RIVERS, RTFTranslationKeys.GUI_SLIDER_RIVER_MIN_BANK_HEIGHT),
		List.of(RTFTranslationKeys.GUI_LABEL_BRANCH_RIVERS, RTFTranslationKeys.GUI_SLIDER_RIVER_MAX_BANK_HEIGHT),
		List.of(RTFTranslationKeys.GUI_LABEL_BRANCH_RIVERS, RTFTranslationKeys.GUI_SLIDER_RIVER_BED_WIDTH),
		List.of(RTFTranslationKeys.GUI_LABEL_BRANCH_RIVERS, RTFTranslationKeys.GUI_SLIDER_RIVER_BANK_WIDTH),
		List.of(RTFTranslationKeys.GUI_LABEL_LAKES, RTFTranslationKeys.GUI_SLIDER_LAKE_MIN_START_DISTANCE),
		List.of(RTFTranslationKeys.GUI_LABEL_LAKES, RTFTranslationKeys.GUI_SLIDER_LAKE_MAX_START_DISTANCE)
	);
	private static final boolean SHOWS_ROWS_WITHOUT_EFFECT = true;

	// ClimateModule.apply asks ContinentalClimate instead of the noises that these shape.
	private static final Set<String> ROWS_WHILE_BIOMES_ARE_MANAGED = Set.of(
		RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_SCALE,
		RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_FALLOFF,
		RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_MIN,
		RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_MAX,
		RTFTranslationKeys.GUI_SLIDER_TEMPERATURE_BIAS,
		RTFTranslationKeys.GUI_SLIDER_MOISTURE_SCALE,
		RTFTranslationKeys.GUI_SLIDER_MOISTURE_FALLOFF,
		RTFTranslationKeys.GUI_SLIDER_MOISTURE_MIN,
		RTFTranslationKeys.GUI_SLIDER_MOISTURE_MAX,
		RTFTranslationKeys.GUI_SLIDER_MOISTURE_BIAS,
		RTFTranslationKeys.GUI_SLIDER_MACRO_NOISE_SIZE
	);

	// Read only by SurfaceBiomes.Snapshot.
	private static final Set<String> ROWS_WHILE_BIOMES_ARE_NOT_MANAGED = Set.of(
		RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE,
		RTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE,
		RTFTranslationKeys.GUI_LABEL_UNDERGROUND_BIOMES,
		RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_SIZE,
		RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_VERTICAL_SIZE,
		RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_COVERAGE,
		RTFTranslationKeys.GUI_SLIDER_UNDERGROUND_BIOME_CLIMATE_INFLUENCE,
		RTFTranslationKeys.GUI_BUTTON_UNDERGROUND_BIOME_BANDING
	);

	private HiddenSettings() {
	}

	/** Whether the row is listed above under exactly this name. */
	static boolean hides(String... name) {
		return ROWS.contains(List.of(name)) || !SHOWS_ROWS_WITHOUT_EFFECT && ROWS_WITHOUT_EFFECT.contains(List.of(name));
	}

	/** Whether the row changes nothing in a world of this preset because RTF shares its land out among the biome mods, or because it does not. */
	static boolean hides(Preset preset, String name) {
		return (preset.managesBiomes() ? ROWS_WHILE_BIOMES_ARE_MANAGED : ROWS_WHILE_BIOMES_ARE_NOT_MANAGED).contains(name);
	}
}
