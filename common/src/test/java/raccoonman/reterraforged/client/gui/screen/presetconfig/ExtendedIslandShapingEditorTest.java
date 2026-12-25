package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import com.mojang.serialization.JsonOps;
import net.minecraft.client.gui.components.CycleButton;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;

class ExtendedIslandShapingEditorTest {
    @Test
    void toggleDefaultsOffWritesPresetAndRegenerates() {
        var general = Presets.makeRTFDefault().terrain().general;
        assertFalse(general.extendedRelief);
        AtomicInteger regenerations = new AtomicInteger();
        CycleButton<Boolean> toggle = TerrainSettingsPage.extendedIslandShapingToggle(general, regenerations::incrementAndGet);
        assertFalse(toggle.getValue());

        toggle.mouseScrolled(0, 0, 0, -1);
        assertTrue(toggle.getValue());
        assertTrue(general.extendedRelief);
        assertEquals(1, regenerations.get());

        var encoded = TerrainSettings.General.CODEC.encodeStart(JsonOps.INSTANCE, general).getOrThrow();
        var restored = TerrainSettings.General.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertTrue(restored.extendedRelief, "the enabled value survives preset encoding");
        assertTrue(restored.copy().extendedRelief, "the enabled value survives preset copies");
    }

    @Test
    void toggleHasChineseAndEnglishLabelAndExplanation() throws Exception {
        var english = TranslationCoverageTest.lang("en_us");
        var chinese = TranslationCoverageTest.lang("zh_cn");
        for (String key : new String[] { RTFTranslationKeys.GUI_BUTTON_EXTENDED_ISLAND_SHAPING,
                Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_EXTENDED_ISLAND_SHAPING) }) {
            assertTrue(english.has(key), "en_us " + key);
            assertTrue(chinese.has(key), "zh_cn " + key);
            assertFalse(english.get(key).getAsString().equals(chinese.get(key).getAsString()), "Chinese translation for " + key);
        }
    }
}
