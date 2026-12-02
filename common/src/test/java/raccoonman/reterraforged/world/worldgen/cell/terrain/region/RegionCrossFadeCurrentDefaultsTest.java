package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Crossfade off preserves the pre-crossfade terrain with the current shore, floor and island defaults. */
class RegionCrossFadeCurrentDefaultsTest {
    private static final String PINS = "/gates/crossfade-off-53b6015.properties";

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void absentAndFalseKeepTheCurrentDefaultTerrain() throws IOException {
        compare("default", RegionBorderFixtures.json(TestContexts.preset()));
    }

    @Test
    void absentAndFalseKeepTheCurrentOwnerTerrain() throws IOException {
        assumeTrue(RegionBorderFixtures.ownerPresetFile().isPresent(), RegionBorderFixtures.OWNER_PRESET + " is not set");
        compare("owner", RegionBorderFixtures.ownerJson());
    }

    private static void compare(String name, JsonObject base) throws IOException {
        Properties pins = new Properties();
        try (var input = RegionCrossFadeCurrentDefaultsTest.class.getResourceAsStream(PINS)) {
            assertNotNull(input, PINS);
            pins.load(input);
        }
        for (int seed : RegionCrossFadeParityTest.SEEDS) {
            for (HydrologyMode mode : List.of(HydrologyMode.FLAT, HydrologyMode.REALISTIC)) {
                String key = RegionCrossFadeParityTest.key(name, seed, mode);
                String expected = pins.getProperty(key);
                assertNotNull(expected, key);
                for (Boolean state : new Boolean[] { null, false }) {
                    assertEquals(expected, sample(base, seed, mode, state), key + "/" + (state == null ? "absent" : "false"));
                }
            }
        }
    }

    private static String sample(JsonObject base, int seed, HydrologyMode mode, Boolean crossFade) {
        Preset preset = RegionBorderFixtures.currentVariant(base, mode, crossFade);
        assertEquals(SeabedMode.UNCLAMPED, preset.world().properties.seabedMode);
        assertEquals(ShoreProfileMode.COASTAL, preset.world().properties.shoreProfile);
        assertEquals(IslandGenerationMode.ENHANCED, preset.island().generationMode);
        return RegionCrossFadeParityTest.latticeHash(preset, seed);
    }

    /** Capture the source pins on the sealed 53b6015 runtime. */
    public static void main(String[] args) throws IOException {
        try {
            TerrainSettings.General.class.getDeclaredField("crossFadeRegionBorders");
            throw new IllegalStateException("Capture requires the pre-crossfade runtime");
        } catch (NoSuchFieldException expected) {
            bootstrap();
            printPins("default", RegionBorderFixtures.json(TestContexts.preset()));
            printPins("owner", RegionBorderFixtures.ownerJson());
        }
        System.exit(0);
    }

    private static void printPins(String name, JsonObject base) {
        for (int seed : RegionCrossFadeParityTest.SEEDS) {
            for (HydrologyMode mode : List.of(HydrologyMode.FLAT, HydrologyMode.REALISTIC)) {
                System.out.printf("CURRENT_PIN %s=%s%n", RegionCrossFadeParityTest.key(name, seed, mode),
                    sample(base, seed, mode, null));
            }
        }
    }
}
