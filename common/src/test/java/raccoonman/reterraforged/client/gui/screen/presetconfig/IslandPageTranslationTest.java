package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;

/** The island page's mode button and mushroom slider are named and explained in English and Chinese. */
class IslandPageTranslationTest {
	@Test
	void theModeButtonAndTheMushroomSliderAreTranslated() throws Exception {
		List<String> keys = new ArrayList<>(List.of(RTFTranslationKeys.GUI_BUTTON_ISLAND_GENERATION_MODE, Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_ISLAND_GENERATION_MODE),
			RTFTranslationKeys.GUI_SLIDER_MUSHROOM_ISLAND_CHANCE, Tooltips.translationKey(RTFTranslationKeys.GUI_SLIDER_MUSHROOM_ISLAND_CHANCE)));
		for (IslandGenerationMode mode : IslandGenerationMode.values()) {
			keys.add(RTFTranslationKeys.enumValue(mode));
		}
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		for (String key : keys) {
			assertTrue(english.has(key), "en_us " + key);
			assertTrue(chinese.has(key), "zh_cn " + key);
			assertNotEquals(english.get(key).getAsString(), chinese.get(key).getAsString(), "zh_cn " + key + " is translated");
		}
		String modeKey = Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_ISLAND_GENERATION_MODE);
		String englishMode = english.get(modeKey).getAsString();
		String chineseMode = chinese.get(modeKey).getAsString();
		assertTrue(englishMode.startsWith("Enhanced (default)"), englishMode);
		assertTrue(englishMode.contains("Legacy keeps") && englishMode.contains("seams at explored borders"), englishMode);
		assertTrue(chineseMode.startsWith("增强（默认）"), chineseMode);
		assertTrue(chineseMode.contains("旧版保留") && chineseMode.contains("边界形成接缝"), chineseMode);
		String mushroom = english.get(Tooltips.translationKey(RTFTranslationKeys.GUI_SLIDER_MUSHROOM_ISLAND_CHANCE)).getAsString();
		assertTrue(mushroom.startsWith("Enhanced only"), mushroom);
		// LEGACY uses every other island slider: no tooltip of this page may claim otherwise.
		for (String slider : List.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_DENSITY, RTFTranslationKeys.GUI_SLIDER_ISLAND_SIZE, RTFTranslationKeys.GUI_SLIDER_ISLAND_HEIGHT,
			RTFTranslationKeys.GUI_SLIDER_ISLAND_BASE_SCALE, RTFTranslationKeys.GUI_SLIDER_ISLAND_VERTICAL_SCALE, RTFTranslationKeys.GUI_SLIDER_ISLAND_HORIZONTAL_SCALE,
			RTFTranslationKeys.GUI_SLIDER_ISLAND_MOUNTAIN_CHANCE, RTFTranslationKeys.GUI_SLIDER_ISLAND_VOLCANO_CHANCE, RTFTranslationKeys.GUI_SLIDER_ISLAND_OFFSHORE_DEPTH,
			RTFTranslationKeys.GUI_SLIDER_ISLAND_BEACH_WIDTH, RTFTranslationKeys.GUI_SLIDER_ISLAND_BEACH_COVERAGE)) {
			String key = Tooltips.translationKey(slider);
			assertFalse(english.get(key).getAsString().contains("Legacy"), key);
			assertFalse(chinese.get(key).getAsString().contains("旧版"), key);
		}
	}
}
