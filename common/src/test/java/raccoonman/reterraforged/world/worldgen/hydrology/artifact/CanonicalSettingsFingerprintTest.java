package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata.Model;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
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
    void theCourseRuleIsNamedInTheIdentity() {
        isNamedInTheIdentity("naturalCourses", "rtf.fluvial.course");
    }

    @Test
    void theReceiverRuleIsNamedInTheIdentity() {
        isNamedInTheIdentity("naturalReceivers", "rtf.fluvial.receivers");
    }

    @Test
    void theDeltaRuleIsNamedInTheIdentity() {
        isNamedInTheIdentity("riverDeltas", "rtf.fluvial.deltas");
    }

    @Test
    void aRiverPieceIsNamedInTheIdentityWhereItIsOn() {
        var settings = TestContexts.preset().fluvialErosion();
        for (var piece : RiverPieces.values()) {
            String property = "rtf.fluvial." + piece.key(), given = System.getProperty(property);
            try {
                System.setProperty(property, "false");
                assertFalse(piece.on(), piece.key());
                assertFalse(CanonicalSettingsFingerprint.modelOverrides(Model.active()).has(piece.key()));
                var without = CanonicalSettingsFingerprint.of(settings);
                var control = CanonicalSettingsFingerprint.of(settings, ErosionForcing.A);
                var input = FluvialInputFingerprint.settings(settings, ErosionForcing.A);
                System.setProperty(property, "true");
                assertTrue(piece.on(), piece.key());
                assertTrue(CanonicalSettingsFingerprint.modelOverrides(Model.active()).get(piece.key()).getAsBoolean());
                assertNotEquals(without, CanonicalSettingsFingerprint.of(settings), piece.key());
                assertNotEquals(control, CanonicalSettingsFingerprint.of(settings, ErosionForcing.A), piece.key());
                assertNotEquals(input, FluvialInputFingerprint.settings(settings, ErosionForcing.A), piece.key());
            } finally {
                if (given == null) System.clearProperty(property);
                else System.setProperty(property, given);
            }
        }
    }

    @Test
    void newRiversLeaveTheTwoEarlierShapingKeysAlone() {
        var settings = TestContexts.preset().fluvialErosion();
        var plan = CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION);
        var lips = CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION);
        assertEquals(ReleasedSettingsFingerprint.ofRiverPlan(settings), plan);
        assertEquals(ReleasedSettingsFingerprint.ofPoolLips(settings), lips);
        assertNotEquals(plan, lips);
        assertNotEquals(plan, CanonicalSettingsFingerprint.of(settings));
        try (var ignored = raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.open()) {
            assertEquals(plan, CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION));
            assertEquals(lips, CanonicalSettingsFingerprint.ofWorld(settings, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION));
        }
    }

    private static void isNamedInTheIdentity(String entry, String property) {
        var settings = TestContexts.preset().fluvialErosion();
        String given = System.getProperty(property);
        try {
            System.clearProperty(property);
            var identity = CanonicalSettingsFingerprint.of(settings);
            var control = CanonicalSettingsFingerprint.of(settings, ErosionForcing.A);
            // Named also at its default, so the entry stays the same once the switch is gone.
            assertTrue(CanonicalSettingsFingerprint.modelOverrides(new Model(0.20, false, "LEGACY", true)).get(entry).getAsBoolean());
            System.setProperty(property, "true");
            assertEquals(identity, CanonicalSettingsFingerprint.of(settings), "the rule is on without the property");
            System.setProperty(property, "false");
            assertNotEquals(identity, CanonicalSettingsFingerprint.of(settings), "without the rule it is another world");
            assertEquals(control, CanonicalSettingsFingerprint.of(settings, ErosionForcing.A), "the control does not know the rule");
        } finally {
            if (given == null) System.clearProperty(property);
            else System.setProperty(property, given);
        }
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
