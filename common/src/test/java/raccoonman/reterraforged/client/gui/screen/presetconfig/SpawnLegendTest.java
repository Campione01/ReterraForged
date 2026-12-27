package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import net.minecraft.locale.Language;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;

/** E2: the text below the preview names the spawn type as its button does, in the game's language, not by its serialized id. */
class SpawnLegendTest {
	private final Language previous = Language.getInstance();

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	@Test
	void theTextNamesTheSpawnTypeInTheGamesLanguage() throws Exception {
		var english = TranslationCoverageTest.lang("en_us");
		var chinese = TranslationCoverageTest.lang("zh_cn");
		WorldSettings.Properties properties = new WorldSettings.Properties(SpawnType.CONTINENT_CENTER, 256, 64, 63, -64);
		for (SpawnType type : SpawnType.values()) {
			if (type == SpawnType.USER_SELECTED) continue;
			properties.spawnType = type;
			String key = RTFTranslationKeys.enumValue(type);
			GameLanguage.use("zh_cn");
			assertEquals(chinese.get(key).getAsString(), PreviewInfo.spawnPlace(properties), type.name());
			assertNotEquals(type.getSerializedName().toLowerCase(), PreviewInfo.spawnPlace(properties), type.name());
			assertEquals("\u51FA\u751F\u70B9\uFF1A" + chinese.get(key).getAsString(), PreviewInfo.spawn(properties), type.name());
			GameLanguage.use("en_us");
			assertEquals(english.get(key).getAsString(), PreviewInfo.spawnPlace(properties), type.name());
		}
		properties.spawnType = SpawnType.USER_SELECTED;
		properties.spawnX = 120;
		properties.spawnZ = -64;
		assertEquals("(120, -64)", PreviewInfo.spawnPlace(properties), "a chosen spawn is its block");
	}

	@Test
	void thePlaceUnderTheMouseIsNamedInOneLine() throws Exception {
		var hill = new PreviewCanvas.Place(860, -420, "hills", "218", "");
		GameLanguage.use("en_us");
		assertEquals("Area 12800\u00D712800", PreviewInfo.area(12800));
		assertEquals("hills \u00B7 Y 218 \u00B7 (860, -420)", place(RenderMode.HYPSOMETRIC, hill));
		GameLanguage.use("zh_cn");
		assertEquals("\u533A\u57DF 12800\u00D712800", PreviewInfo.area(12800));
		assertEquals("hills \u00B7 \u9AD8\u5EA6 218 \u00B7 (860, -420)", place(RenderMode.HYPSOMETRIC, hill));
		assertEquals("hills \u00B7 Maple Forest \u00B7 (1, 2)", place(RenderMode.BIOME_TYPE, new PreviewCanvas.Place(1, 2, "hills", "Maple Forest", "")), "a biome needs no name in front of it");
		assertEquals("Maple Forest \u00B7 A Mod \u00B7 (1, 2)", place(RenderMode.BIOME_MOD, new PreviewCanvas.Place(1, 2, "hills", "Maple Forest", "A Mod")));
		assertEquals("(1, 2)", place(RenderMode.BIOME_MOD, new PreviewCanvas.Place(1, 2, "ocean", "", "")), "a place without a biome of a mod");
		assertEquals("\u6CB3\u6D41 \u00B7 (1, 2)", place(RenderMode.BIOME_TYPE, new PreviewCanvas.Place(1, 2, "\u6CB3\u6D41", "\u6CB3\u6D41", "")), "one name for both is said once");
		assertEquals("(1, 2)", place(RenderMode.TRANSITION_POINTS, new PreviewCanvas.Place(1, 2, "", "", "")), "what has no name is left out, its label too");
		assertEquals("\u6DF1\u6D77 \u00B7 (1, 2)", place(RenderMode.TRANSITION_POINTS, new PreviewCanvas.Place(1, 2, "\u6DF1\u6D77", "\u6DF1\u6D77", "")), "a zone with the name of the terrain is said once");
		assertEquals("hills \u00B7 \u5730\u5E26 \u6DF1\u6D77 \u00B7 (1, 2)", place(RenderMode.TRANSITION_POINTS, new PreviewCanvas.Place(1, 2, "hills", "\u6DF1\u6D77", "")));
	}

	/** With room for all of it. */
	private static String place(RenderMode view, PreviewCanvas.Place place) {
		return PreviewInfo.place(view, place, EditorLayout.of(640, 400).sideWidth(), GameFontWidth.INSTANCE).text();
	}
}
