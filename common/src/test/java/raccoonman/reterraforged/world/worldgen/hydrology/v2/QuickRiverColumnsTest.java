package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class QuickRiverColumnsTest {
    @Test void lakeAndFloorColumnsReachTheSurveyAndPackingWithoutAnotherCopy() {
        var grid = new Lattice(11, 9, 12);
        float[] ground = new float[grid.size];
        Arrays.fill(ground, 82);
        var state = new ErosionState(grid, ground, new byte[grid.size], ground, ground, 63);
        var slope = state.baseSlope;
        var rock = new byte[grid.size];
        var shared = new QuickRiverColumns(state, rock);
        var lakes = shared.lakes();
        assertSame(rock, lakes.scratchMarks());
        assertSame(slope, lakes.scratchHeights());
        Arrays.fill(slope, 8f);
        assertArrayEquals(new float[grid.size], shared.sediment());
        var parent = lakes.scratchNodes();
        assertSame(parent, shared.lakeCells());
        float[] before = shared.beforePlaning(state.z);
        assertArrayEquals(state.z, before);
        assertNotSame(slope, before);
        shared.toNetwork(state);
        assertSame(parent, state.packColumns.streams());
        assertSame(slope, shared.surface(state));
        assertNull(state.packColumns);
        assertSame(before, shared.changes());
        assertArrayEquals(state.z, slope);
    }
}
