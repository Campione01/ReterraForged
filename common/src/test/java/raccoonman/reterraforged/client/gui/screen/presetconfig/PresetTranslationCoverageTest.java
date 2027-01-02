package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.data.PackOutput;
import raccoonman.reterraforged.client.data.RTFLanguageProvider;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;

/**
 * Love's Stage J gate for the preset editor, in both directions: every key the editor declares is in English and Chinese, every
 * preset control explains itself in both, the English datagen writes exactly the shipped English file, and the page titles and
 * group names are the exact wording chosen for them.
 */
class PresetTranslationCoverageTest {
	// Keys only ever completed with a suffix ("<prefix>" + value).
	private static final Set<String> PREFIXES = Set.of("GUI_LABEL_FLUVIAL_GROUP_PREFIX", "GUI_FLUVIAL_QUALITY_PREFIX", "GUI_VALUE_CAVE_COMPATIBILITY_MODE");
	// Love's list of buttons that act on the list or are values, not preset settings, so they carry no help.
	private static final Set<String> NOT_SETTINGS = Set.of("GUI_BUTTON_TRUE", "GUI_BUTTON_FALSE", "GUI_BUTTON_CREATE", "GUI_BUTTON_COPY", "GUI_BUTTON_RENAME", "GUI_BUTTON_DELETE",
		"GUI_BUTTON_OPEN_PRESET_FOLDER", "GUI_BUTTON_OPEN_EXPORT_FOLDER", "GUI_BUTTON_EXPORT_AS_DATAPACK", "GUI_BUTTON_EXPORT_SUCCESS",
		"GUI_BUTTON_EXPORT_PROGRESS", "GUI_BUTTON_VIEW_2D", "GUI_BUTTON_VIEW_3D", "GUI_BUTTON_VIEW_SPLIT");

	@Test
	void everyDeclaredEditorKeyIsInEnglishAndChinese() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		List<String> missing = new ArrayList<>();
		for (Map.Entry<String, String> declared : guiKeys().entrySet()) {
			String key = declared.getValue();
			if (PREFIXES.contains(declared.getKey()) || declared.getKey().endsWith("_PREFIX")) {
				if (english.keySet().stream().noneMatch(k -> k.startsWith(key))) missing.add("en_us " + key + "*");
				if (chinese.keySet().stream().noneMatch(k -> k.startsWith(key))) missing.add("zh_cn " + key + "*");
				continue;
			}
			if (!english.has(key)) missing.add("en_us " + key);
			if (!chinese.has(key)) missing.add("zh_cn " + key);
		}
		assertTrue(missing.isEmpty(), "untranslated: " + missing);
	}

	@Test
	void chineseHasExactlyTheEnglishKeysWithTheirPlaceholders() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		Set<String> onlyEnglish = new TreeSet<>(english.keySet());
		onlyEnglish.removeAll(chinese.keySet());
		Set<String> onlyChinese = new TreeSet<>(chinese.keySet());
		onlyChinese.removeAll(english.keySet());
		assertTrue(onlyEnglish.isEmpty(), "English keys without Chinese: " + onlyEnglish);
		assertTrue(onlyChinese.isEmpty(), "Chinese keys without English: " + onlyChinese);
		for (String key : english.keySet()) {
			assertEquals(TranslationCoverageTest.placeholders(english.get(key).getAsString()), TranslationCoverageTest.placeholders(chinese.get(key).getAsString()),
				"placeholders of " + key);
		}
	}

	@Test
	void everyPresetControlExplainsItselfInBothLanguages() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		List<String> controls = new ArrayList<>();
		guiKeys().forEach((name, key) -> {
			if (name.startsWith("GUI_SLIDER_") || (name.startsWith("GUI_BUTTON_") && !NOT_SETTINGS.contains(name))) controls.add(key);
		});
		for (FluvialSettingDescriptor setting : FluvialSettingDescriptor.SETTINGS) {
			controls.add(setting.translationKey());
		}
		List<String> missing = new ArrayList<>();
		for (String control : controls) {
			String help = Tooltips.translationKey(control);
			if (!english.has(help)) missing.add("en_us " + help);
			if (!chinese.has(help)) missing.add("zh_cn " + help);
			if (english.has(help) && chinese.has(help) && english.get(help).equals(chinese.get(help))) missing.add("zh_cn " + help + " (still English)");
		}
		assertTrue(missing.isEmpty(), "controls without help: " + missing);
	}

	/** A control asks for its help by a key made from its name, so one that has none has to be on the list. */
	@Test
	void aSettingHasHelpUnlessItsNameSaysAll() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		List<String> settings = guiKeys().entrySet().stream().filter(key -> key.getKey().matches("GUI_(GLACIERS|STRATOVOLCANO|RIVERS|STRUCTURES)_.*|GUI_TERRAIN_SUB_OCTAVE_DETAIL"))
			.map(Map.Entry::getValue).toList();
		assertEquals(24, settings.size());
		for (String setting : settings) assertEquals(PresetWidgets.NEEDS_NO_HELP.contains(setting), !english.has(Tooltips.translationKey(setting)), setting);
		assertTrue(settings.containsAll(PresetWidgets.NEEDS_NO_HELP));
	}

	@Test
	void theEnglishDatagenWritesTheShippedEnglishFile(@TempDir Path output) throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		AtomicReference<JsonObject> generated = new AtomicReference<>();
		new RTFLanguageProvider.EnglishUS(new PackOutput(output)).run((file, bytes, hash) ->
			generated.set(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject())).join();
		assertNotNull(generated.get());
		Set<String> onlyShipped = new TreeSet<>(english.keySet());
		onlyShipped.removeAll(generated.get().keySet());
		Set<String> onlyGenerated = new TreeSet<>(generated.get().keySet());
		onlyGenerated.removeAll(english.keySet());
		assertTrue(onlyShipped.isEmpty(), "shipped English the datagen would drop: " + onlyShipped);
		assertTrue(onlyGenerated.isEmpty(), "datagen English the shipped file lacks: " + onlyGenerated);
		List<String> differ = new ArrayList<>();
		for (String key : english.keySet()) {
			if (!english.get(key).equals(generated.get().get(key))) differ.add(key);
		}
		assertTrue(differ.isEmpty(), "datagen and shipped English differ: " + differ);
	}

	@Test
	void pageTitlesAndGroupNamesAreTheirExactWording() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		Map<String, String[]> exact = new LinkedHashMap<>();
		exact.put(RTFTranslationKeys.GUI_SELECT_PRESET_TITLE, new String[] { "Presets & Defaults", "预设与默认配置" });
		exact.put(RTFTranslationKeys.GUI_WORLD_SETTINGS_TITLE, new String[] { "World Settings", "世界设置" });
		exact.put(RTFTranslationKeys.GUI_SURFACE_SETTINGS_TITLE, new String[] { "Surface Settings", "地表设置" });
		exact.put(RTFTranslationKeys.GUI_CAVE_SETTINGS_TITLE, new String[] { "Cave Settings", "洞穴设置" });
		exact.put(RTFTranslationKeys.GUI_CLIMATE_SETTINGS_TITLE, new String[] { "Climate Settings", "气候设置" });
		exact.put(RTFTranslationKeys.GUI_BIOME_SETTINGS_TITLE, new String[] { "Biome Settings", "生物群系设置" });
		exact.put(RTFTranslationKeys.GUI_TERRAIN_SETTINGS_TITLE, new String[] { "Terrain Settings", "地形设置" });
		exact.put(RTFTranslationKeys.GUI_RIVER_SETTINGS_TITLE, new String[] { "River Settings", "河流设置" });
		exact.put(RTFTranslationKeys.GUI_FILTER_SETTINGS_TITLE, new String[] { "Filter Settings", "滤镜设置" });
		exact.put(RTFTranslationKeys.GUI_STRUCTURE_SETTINGS_TITLE, new String[] { "Structure Settings", "结构设置" });
		exact.put(RTFTranslationKeys.GUI_MISCELLANEOUS_SETTINGS_TITLE, new String[] { "Miscellaneous Settings", "杂项设置" });
		exact.put(RTFTranslationKeys.GUI_FAKE_WATER_BIOME_SETTINGS_TITLE, new String[] { "Fake Water Biomes", "假水体生物群系设置" });
		exact.put(RTFTranslationKeys.GUI_ISLAND_SETTINGS_TITLE, new String[] { "Island Settings", "群岛设置" });
		exact.put(RTFTranslationKeys.GUI_REALISTIC_SETTINGS_TITLE, new String[] { "Realistic Hydrology", "真实水文" });
		exact.put(RTFTranslationKeys.GUI_LABEL_TRANSITIONS, new String[] { "Transitions", "地表过渡" });
		exact.put(RTFTranslationKeys.GUI_LABEL_ISLAND, new String[] { "Island", "群岛" });
		exact.put(RTFTranslationKeys.GUI_LABEL_FAKE_WATER_BIOMES, new String[] { "Fake Water Biomes", "假水体生物群系" });
		for (Map.Entry<String, String[]> title : exact.entrySet()) {
			assertEquals(title.getValue()[0], english.get(title.getKey()).getAsString(), "en_us " + title.getKey());
			assertEquals(title.getValue()[1], chinese.get(title.getKey()).getAsString(), "zh_cn " + title.getKey());
		}
		for (String key : english.keySet()) {
			if (key.endsWith(".title")) assertNotEquals(english.get(key), chinese.get(key), "zh_cn " + key + " is translated");
		}
	}

	// RTFTranslationKeys' GUI_ constants by name, in declaration order.
	private static Map<String, String> guiKeys() throws IllegalAccessException {
		Map<String, String> keys = new LinkedHashMap<>();
		for (Field field : RTFTranslationKeys.class.getFields()) {
			if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class && field.getName().startsWith("GUI_")) {
				keys.put(field.getName(), (String) field.get(null));
			}
		}
		return keys;
	}
}
