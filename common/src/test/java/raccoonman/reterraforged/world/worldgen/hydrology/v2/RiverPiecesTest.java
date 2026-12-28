package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(RiverLine.class)
class RiverPiecesTest {
    @Test void oneDefaultAndTheComparisonLine() {
        assertFalse(RiverPieces.table());
        RiverPieces.check();
        var keys = new java.util.HashSet<String>();
        for (var piece : RiverPieces.values()) {
            System.clearProperty("rtf.fluvial." + piece.key());
            assertTrue(piece.on(), piece.key());
            keys.add(piece.key());
        }
        assertEquals(Set.of("widths", "dryPath", "floors", "fans", "starts", "types", "bends", "levees",
            "creeks", "lakes", "mouths", "surface", "gorges", "sides", "plants", "poolLips", "middleBars", "bayGrass", "longArms", "shortRims"), keys);
        assertTrue(RiverPieces.riverPlan());
        RiverPieces.check();
        assertTrue(RiverPieces.table());

        var plan = Set.of(RiverPieces.MIDDLE_BARS, RiverPieces.BAY_GRASS, RiverPieces.LONG_ARMS, RiverPieces.SHORT_RIMS);
        for (var piece : plan) System.setProperty("rtf.fluvial." + piece.key(), "false");
        assertFalse(RiverPieces.riverPlan());
        assertTrue(RiverPieces.table());
        RiverPieces.check();
        for (var piece : plan) {
            String key = "rtf.fluvial." + piece.key();
            System.clearProperty(key);
            assertTrue(RiverPieces.riverPlan(), piece.key());
            System.setProperty(key, "false");
        }
    }

    @Test void incompleteSolvesNameTheMissingInputs() {
        refuses("fans", "starts");
        refuses("bends", "floors");
        refuses("floors", "bends");
        refuses("gorges", "floors", "bends");
        refuses("surface", "types");
        refuses("plants", "surface");
        refuses("middleBars", "types");
        refuses("longArms", "bends");
        refuses("shortRims", "types");
        refuses("bayGrass", "lakes");
    }

    private static void refuses(String key, String... dependencies) {
        System.setProperty("rtf.fluvial." + key, "true");
        var error = assertThrows(IllegalStateException.class, RiverPieces::check);
        assertTrue(error.getMessage().contains("rtf.fluvial." + key));
        for (String dependency : dependencies) assertTrue(error.getMessage().contains("rtf.fluvial." + dependency));
        System.setProperty("rtf.fluvial." + key, "false");
    }
}
