package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(RiverLine.class)
class RiverPiecesTest {
    @Test void oneDefaultAndTheComparisonLine() {
        assertFalse(RiverPieces.table());
        assertFalse(RiverPieces.guidedJoins());
        assertFalse(RiverPieces.headHollows());
        assertFalse(RiverPieces.riffleFronts());
        assertFalse(RiverPieces.looseBanks());
        assertFalse(RiverPieces.lakeRidges());
        RiverPieces.check();
        var keys = new java.util.HashSet<String>();
        for (var piece : RiverPieces.values()) {
            System.clearProperty("rtf.fluvial." + piece.key());
            assertTrue(piece.on(), piece.key());
            keys.add(piece.key());
        }
        assertEquals(Set.of("widths", "dryPath", "floors", "fans", "starts", "types", "bends", "levees",
            "creeks", "lakes", "mouths", "surface", "gorges", "sides", "plants", "poolLips", "middleBars", "bayGrass", "longArms", "shortRims"), keys);
        assertTrue(RiverPieces.guidedJoins());
        assertTrue(RiverPieces.headHollows());
        assertTrue(RiverPieces.riffleFronts());
        assertTrue(RiverPieces.looseBanks());
        assertTrue(RiverPieces.lakeRidges());
        RiverPieces.check();
        assertTrue(RiverPieces.table());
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
