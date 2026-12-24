package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Set;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;

/**
 * The pages and rows the preset editor leaves out, because changing them changes nothing in a world on NeoForge. Only the editor
 * leaves them out: the preset keeps their keys and values, and their texts stay. Removing a line here brings its page or row back.
 */
final class HiddenSettings {
	private static final Set<PresetEditorRoute> PAGES = Set.of(
		// Rock, dirt and scree of ErodeFeature. Only RTF's biome modifiers place it, and those never reach the data pack.
		PresetEditorRoute.SURFACE,
		// Nothing reads the values of the structure sets, and the data pack holds no structure set.
		PresetEditorRoute.STRUCTURE
	);

	// A row is named by its translation key, after the key of the label above it where several sections use the same name.
	private static final Set<List<String>> ROWS = Set.of(
		// Read only by Heightmap.makeIslandPopulator, which nothing calls.
		List.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_INLAND),
		// Populators builds these landforms without it.
		List.of(RTFTranslationKeys.GUI_LABEL_HILLS, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE),
		List.of(RTFTranslationKeys.GUI_LABEL_DALES, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE),
		List.of(RTFTranslationKeys.GUI_LABEL_PLATEAU, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE),
		List.of(RTFTranslationKeys.GUI_LABEL_BADLANDS, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE),
		List.of(RTFTranslationKeys.GUI_LABEL_TORRIDONIAN, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE),
		// TerrainProvider gives VolcanoPopulator only the weight.
		List.of(RTFTranslationKeys.GUI_LABEL_VOLCANO, RTFTranslationKeys.GUI_SLIDER_TERRAIN_BASE_SCALE),
		List.of(RTFTranslationKeys.GUI_LABEL_VOLCANO, RTFTranslationKeys.GUI_SLIDER_TERRAIN_VERTICAL_SCALE),
		List.of(RTFTranslationKeys.GUI_LABEL_VOLCANO, RTFTranslationKeys.GUI_SLIDER_TERRAIN_HORIZONTAL_SCALE),
		// Features that only RTF's biome modifiers place, like ErodeFeature above.
		List.of(RTFTranslationKeys.GUI_BUTTON_SMOOTH_LAYER_DECORATOR),
		List.of(RTFTranslationKeys.GUI_BUTTON_NATURAL_SNOW_DECORATOR),
		List.of(RTFTranslationKeys.GUI_BUTTON_EROSION_DECORATOR),
		// Read by nothing.
		List.of(RTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY),
		List.of(RTFTranslationKeys.GUI_BUTTON_PLAIN_STONE_EROSION),
		List.of(RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE),
		List.of(RTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE)
	);

	private HiddenSettings() {
	}

	static boolean hides(PresetEditorRoute page) {
		return PAGES.contains(page);
	}

	/** Whether the row is listed above under exactly this name. */
	static boolean hides(String... name) {
		return ROWS.contains(List.of(name));
	}
}
