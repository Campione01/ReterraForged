package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RiverLoadTest {
    @Test void upstreamLossIsReducedByWhatTheLakeKeeps() {
        var grid = new Lattice(6, 3, 8);
        float[] ground = new float[grid.size], ones = new float[grid.size];
        byte[] land = new byte[grid.size];
        Arrays.fill(ones, 1f);
        Arrays.fill(land, (byte) 1);
        var state = new ErosionState(grid, ground, land, ones, ones, 0);
        var routing = new FlowRouting(grid);
        Arrays.fill(routing.receiver, -1);
        Arrays.fill(routing.direction, (byte) -1);
        for (int x = 1; x < 5; x++) {
            routing.receiver[6 + x] = 7 + x;
            routing.direction[6 + x] = 0;
        }
        state.flags[8] |= NodeFlags.LAKE;
        state.flags[9] |= NodeFlags.FILLED;
        var load = new float[grid.size];
        try (var rows = new RowParallel(1)) {
            routing.buildStack(state, rows);
            RiverLoad.sum(state, routing, i -> i == 7 ? -7f : i == 8 ? 4f : i == 9 ? 5f : 0f, load, rows);
        }
        assertEquals(3f, load[10]);
    }
}
