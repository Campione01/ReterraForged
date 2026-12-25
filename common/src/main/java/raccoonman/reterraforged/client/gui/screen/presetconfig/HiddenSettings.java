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
		// Nothing reads the values of the structure sets, and the data pack holds no structure set.
		PresetEditorRoute.STRUCTURE
	);

	// A row is named by its translation key, after the key of the label above it where several sections use the same name.
	private static final Set<List<String>> ROWS = Set.of(
		// Read only by Heightmap.makeIslandPopulator, which nothing calls.
		List.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_INLAND),
		// Read by nothing.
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
