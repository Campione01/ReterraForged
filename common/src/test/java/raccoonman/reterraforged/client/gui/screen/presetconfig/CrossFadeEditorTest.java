package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;

import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The continent-octaves slider reaches 6, so a preset with 6 octaves keeps them through the editor; the cross-fade toggle is translated. */
class CrossFadeEditorTest {

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aPresetWithSixContinentOctavesKeepsThemWhenOpenedAndSaved() {
		JsonObject json = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, Presets.makeRTFDefault()).getOrThrow().getAsJsonObject();
		JsonObject continent = json.getAsJsonObject("world").getAsJsonObject("continent");
		continent.addProperty("continentNoiseOctaves", 6);
		Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		assertEquals(6, preset.world().continent.continentNoiseOctaves);
		String opened = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().toString();

		var editor = new EditorStandIn(preset);
		Slider slider = octaves(editor);
		assertEquals(CommonComponents.optionNameValue(Component.translatable(RTFTranslationKeys.GUI_SLIDER_CONTINENT_NOISE_OCTAVES), Component.literal("6")), slider.getMessage());
		// Releasing the slider where it opened writes its value back.
		slider.applyValue();
		assertEquals(6, preset.world().continent.continentNoiseOctaves);
		assertEquals(List.of(SettingsHost.Change.MAP), editor.changes);
		JsonObject saved = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().getAsJsonObject();
		assertEquals(6, saved.getAsJsonObject("world").getAsJsonObject("continent").get("continentNoiseOctaves").getAsInt());
		assertEquals(opened, saved.toString());

		for (int octaves = 1; octaves <= 6; octaves++) {
			preset.world().continent.continentNoiseOctaves = octaves;
			octaves(editor).applyValue();
			assertEquals(octaves, preset.world().continent.continentNoiseOctaves);
		}
	}

	private static Slider octaves(EditorStandIn editor) {
		return (Slider) EditorStandIn.row(EditorStandIn.rows(new WorldGroup(editor)), RTFTranslationKeys.GUI_SLIDER_CONTINENT_NOISE_OCTAVES);
	}

	@Test
	void theCrossFadeToggleHasEnglishAndChineseText() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		for (String key : List.of(RTFTranslationKeys.GUI_BUTTON_CROSS_FADE_REGION_BORDERS, Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_CROSS_FADE_REGION_BORDERS))) {
			assertTrue(english.has(key), "en_us " + key);
			assertTrue(chinese.has(key), "zh_cn " + key);
			assertNotEquals(english.get(key).getAsString(), chinese.get(key).getAsString(), "zh_cn " + key + " is translated");
		}
	}
}
