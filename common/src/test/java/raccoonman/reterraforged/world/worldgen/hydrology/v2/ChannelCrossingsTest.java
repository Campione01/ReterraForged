package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ChannelCrossingsTest {
    @Test
    void smallerChannelJoinsAcrossTheCellAndOnlyItsDischargeMoves() {
        for (int workers : new int[] {1, 4}) {
            check(workers, 900_000, 1_200_000, 9);
            check(workers, 900_000, 900_000, 10);
            check(workers, 1_000, 900_000, -1);
        }
    }

    private static void check(int workers, int west, int east, int join) {
        var grid = new Lattice(4, 4, 32);
        float[] base = new float[grid.size], ones = new float[grid.size];
        byte[] land = new byte[grid.size], owned = new byte[grid.size];
        Arrays.fill(ones, 1);
        Arrays.fill(owned, (byte) 1);
        for (int node : new int[] {5, 6, 9, 10}) {
            land[node] = HydrologyInput.LAND;
            base[node] = node < 9 ? 10 : 5;
        }
        var state = new ErosionState(grid, base, land, ones, ones, 0);
        var flow = new FlowRouting(grid);
        Arrays.fill(flow.receiver, -1);
        Arrays.fill(flow.direction, (byte) -1);
        // 5 goes southeast to 10, 6 southwest to 9. Each row below adds one cell.
        for (int i : new int[] {5, 6, 9, 10}) {
            flow.direction[i] = (byte) (i == 5 ? 1 : i == 6 ? 3 : 2);
            flow.receiver[i] = i + grid.offset[flow.direction[i]];
        }
        flow.area[5] = west;
        flow.area[6] = east;
        flow.area[9] = flow.area[13] = east + 1024;
        flow.area[10] = flow.area[14] = west + 1024;
        try (var rows = new RowParallel(workers)) {
            flow.buildStack(state, rows);
        }
        var erosion = ErosionParameters.builder().set("threads", Integer.toString(workers)).build();
        var input = new HydrologyInput(0, 0, 32, 4, 4, 0, base, land, owned, ones, ones, erosion,
            new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
        ChannelStarts.prepare(input, state, flow);
        if (join < 0) {
            assertEquals(10, flow.receiver[5]);
            assertEquals(9, flow.receiver[6]);
            return;
        }
        assertEquals(join, flow.receiver[5]);
        assertEquals(join, flow.receiver[6]);
        assertEquals(west + east + 1024, flow.area[join]);
        assertEquals(1024, flow.area[19 - join]);
        assertTrue(state.starts.drawn(join));
        assertFalse(state.starts.drawn(19 - join));
        var order = Arrays.stream(flow.stack, 0, flow.stackSize).boxed().toList();
        for (int i : new int[] {5, 6}) {
            assertEquals(join, i + grid.offset[flow.direction[i]]);
            assertTrue(order.indexOf(join) < order.indexOf(i));
        }
    }
}
