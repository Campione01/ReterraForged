package raccoonman.reterraforged.world.worldgen.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class NoiseFillHeightLimitTest {
    @Test
    void preservesTerrainSeaLevelAndSurfaceHeadroom() {
        assertEquals(14, NoiseFillHeightLimit.cellCount(-4, 32, 8, 40, 63));
    }

    @Test
    void capsTheResultAtRequestedCells() {
        assertEquals(32, NoiseFillHeightLimit.cellCount(-4, 32, 8, 300, 63));
    }

    @Test
    void alwaysKeepsAtLeastOneCellAboveTheStartingCell() {
        assertEquals(1, NoiseFillHeightLimit.cellCount(-4, 32, 8, -100, -64));
    }

    @Test
    void leavesInvalidOrEmptyRequestsUnchanged() {
        assertEquals(0, NoiseFillHeightLimit.cellCount(0, 0, 8, 10, 0));
        assertEquals(4, NoiseFillHeightLimit.cellCount(0, 4, 0, 10, 0));
    }
}
