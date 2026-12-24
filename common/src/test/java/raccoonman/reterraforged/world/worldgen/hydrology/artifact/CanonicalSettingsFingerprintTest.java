package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata.Model;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;

class CanonicalSettingsFingerprintTest {
    @Test
    void eachNonDefaultBankSettingSeparatesPersistedWorlds() {
        var settings = TestContexts.preset().fluvialErosion();
        var modes = java.util.List.of(new Model(0.20, false, "LEGACY", true),
            new Model(0.55, false, "LEGACY", true), new Model(0.20, true, "LEGACY", true),
            new Model(0.20, false, "SECTION", true), new Model(0.55, true, "SECTION", true),
            new Model(0.20, false, "LEGACY", false));
        assertEquals(modes.size(), modes.stream().map(m -> CanonicalSettingsFingerprint.of(settings,
            ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, m)).distinct().count());
        assertEquals(CanonicalSettingsFingerprint.of(settings, ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION,
            Model.active()), CanonicalSettingsFingerprint.of(settings));
    }

    @Test
    void detailedPreparationAndBalancedExplorationHaveTheSameShapingIdentity() {
        var detailed = TestContexts.preset();
        detailed.fluvialErosion().quality = FluvialQuality.DETAILED;
        var balanced = detailed.copy();
        balanced.fluvialErosion().quality = FluvialQuality.BALANCED;
        balanced.fluvialErosion().maximumComputedIslands = 5;
        assertEquals(CanonicalSettingsFingerprint.of(detailed.fluvialErosion()), CanonicalSettingsFingerprint.of(balanced.fluvialErosion()));
        assertEquals(FluvialRepository.Identity.of(detailed, 42), FluvialRepository.Identity.of(balanced, 42));
        assertNotEquals(FluvialInputFingerprint.settings(detailed.fluvialErosion()), FluvialInputFingerprint.settings(balanced.fluvialErosion()),
            "Legacy/editor job fingerprints still distinguish requested quality");
    }

    @Test
    void everyShapingSettingRemainsPartOfTheExportIdentity() {
        var preset = TestContexts.preset();
        var baseline = CanonicalSettingsFingerprint.of(preset.fluvialErosion());
        for (int field = 0; field < 4; field++) {
            var settings = preset.copy().fluvialErosion();
            switch (field) {
                case 0 -> settings.erosionStrength = settings.erosionStrength == 0.75 ? 0.8 : 0.75;
                case 1 -> settings.valleyWidth = settings.valleyWidth == 1.2 ? 1.3 : 1.2;
                case 2 -> settings.lakeAmount = settings.lakeAmount == 1.2 ? 1.3 : 1.2;
                case 3 -> settings.evolutionSeed++;
            }
            assertNotEquals(baseline, CanonicalSettingsFingerprint.of(settings), "shaping field " + field);
        }
    }
}
