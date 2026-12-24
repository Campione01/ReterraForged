package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import net.minecraft.locale.Language;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;

/** E2: the 2D legend names the spawn type as its button does, in the game's language, not by its serialized id. */
class SpawnLegendTest {
	private final Language previous = Language.getInstance();

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	@Test
	void theLegendNamesTheSpawnTypeInTheGamesLanguage() throws Exception {
		var english = TranslationCoverageTest.lang("en_us");
		var chinese = TranslationCoverageTest.lang("zh_cn");
		WorldSettings.Properties properties = new WorldSettings.Properties(SpawnType.CONTINENT_CENTER, 256, 64, 63, -64);
		for (SpawnType type : SpawnType.values()) {
			if (type == SpawnType.USER_SELECTED) continue;
			properties.spawnType = type;
			String key = RTFTranslationKeys.enumValue(type);
			FluvialCalcPanelTest.use("zh_cn");
			assertEquals(chinese.get(key).getAsString(), PresetEditorPage.spawnLegend(properties), type.name());
			assertNotEquals(type.getSerializedName().toLowerCase(), PresetEditorPage.spawnLegend(properties), type.name());
			FluvialCalcPanelTest.use("en_us");
			assertEquals(english.get(key).getAsString(), PresetEditorPage.spawnLegend(properties), type.name());
		}
		properties.spawnType = SpawnType.USER_SELECTED;
		properties.spawnX = 120;
		properties.spawnZ = -64;
		assertEquals("120:-64", PresetEditorPage.spawnLegend(properties), "a chosen spawn keeps its block");
	}
}
