package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeShape;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class UndergroundBiomeSettingsTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void controlsWriteIndependentValuesAndAdaptToShortWorlds() {
        var preset = TestContexts.preset();
        var world = preset.world().properties;
        world.worldDepth = 1024;
        var settings = preset.climate().biomeShape;
        int originalSize = settings.biomeSize;
        var controls = ClimateSettingsPage.undergroundControls(preset);
        assertEquals(512, controls.vertical().getMax());
        set(controls.vertical(), 1);
        set(controls.horizontal(), 0);
        set(controls.coverage(), 0.5);
        set(controls.influence(), 1);
        assertTrue(controls.banding().getValue());
        controls.banding().mouseScrolled(0, 0, 0, -1);
        assertFalse(settings.undergroundBiomeBanding);
        assertEquals(512, settings.undergroundBiomeVerticalSize);
        assertEquals(50, settings.undergroundBiomeSize);
        assertEquals(0.5F, settings.undergroundBiomeCoverage);
        assertEquals(1F, settings.undergroundBiomeClimateInfluence);
        assertEquals(originalSize, settings.biomeSize);
        world.worldHeight = 32;
        world.worldDepth = 16;
        assertEquals(48, ClimateSettingsPage.clampUndergroundSize(preset));
        assertEquals(48, settings.undergroundBiomeVerticalSize);
        assertEquals(48, ClimateSettingsPage.undergroundControls(preset).vertical().getMax());
    }

    private static void set(Slider slider, double normalized) {
        slider.setValue(normalized);
        slider.applyValue();
    }

    @Test
    void legacyShapeKeepsItsEncodingAndExplicitSettingsSurviveCopyAndCodec() {
        var legacy = new BiomeShape(402, 5, 180, 110);
        var json = BiomeShape.CODEC.encodeStart(JsonOps.INSTANCE, legacy).getOrThrow().getAsJsonObject();
        assertEquals(4, json.size());
        var decoded = BiomeShape.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(402, decoded.undergroundBiomeSize);
        assertEquals(64, decoded.undergroundBiomeVerticalSize);
        assertEquals(0.25F, decoded.undergroundBiomeCoverage);
        assertEquals(0.75F, decoded.undergroundBiomeClimateInfluence);
        assertTrue(decoded.undergroundBiomeBanding);
        decoded.biomeSize = 100;
        decoded.undergroundBiomeVerticalSize = 2048;
        decoded.undergroundBiomeCoverage = 1;
        decoded.undergroundBiomeClimateInfluence = 0;
        decoded.undergroundBiomeBanding = false;
        var encoded = BiomeShape.CODEC.encodeStart(JsonOps.INSTANCE, decoded.copy()).getOrThrow();
        var restored = BiomeShape.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(402, restored.undergroundBiomeSize);
        assertEquals(2048, restored.undergroundBiomeVerticalSize);
        assertEquals(1F, restored.undergroundBiomeCoverage);
        assertEquals(0F, restored.undergroundBiomeClimateInfluence);
        assertFalse(restored.undergroundBiomeBanding);
    }

    @Test
    void rejectsOutOfBoundsSettings() {
        var input = BiomeShape.CODEC.encodeStart(JsonOps.INSTANCE, new BiomeShape(225, 8, 150, 80)).getOrThrow().getAsJsonObject();
        for (String name : new String[]{"undergroundBiomeSize", "undergroundBiomeVerticalSize", "undergroundBiomeCoverage", "undergroundBiomeClimateInfluence"}) {
            for (int bad : new int[]{-1, 2049}) {
                var json = input.deepCopy();
                json.addProperty(name, bad);
                assertTrue(BiomeShape.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent(), name);
            }
        }
        assertEquals(16, BiomeShape.maximumUndergroundVerticalSize(16, 0));
        assertEquals(2048, BiomeShape.maximumUndergroundVerticalSize(1024, 1024));
    }
}
