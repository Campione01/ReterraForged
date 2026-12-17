package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DivideLiteralTest {
    private static final int WIDTH = 9;
    private static final int RIDGE = 3 * WIDTH + 4;

    @Test
    void countsBothSidesOfAMovedDivideEvenWhenTheLowestPassStaysPut() {
        for (int threads : new int[]{1, 4}) {
            var state = twoOutlets();
            var graph = new EpochDrainage(state, new FlowRouting(state.lattice));
            try (var workers = new RowParallel(threads)) {
                rebuild(graph, workers, 0);
                assertEquals(7, graph.divideEdges());
                assertEquals(0, graph.changedDivides());
                assertEquals(1, graph.saddleCount());
                var pass = graph.saddle(0);
                long west = graph.basinKey(RIDGE);
                long east = graph.basinKey(RIDGE + 1);
                assertNotEquals(west, east);
                var ranks = graph.refundRanks();
                for (int at = 0; at < graph.orderedCount(); at++) {
                    assertEquals(at, ranks.applyAsInt(graph.downstreamFirst(at)));
                }
                assertEquals(-1, ranks.applyAsInt(0));

                state.z[RIDGE + 1] = 6.5f;
                rebuild(graph, workers, 1);
                assertEquals(east, graph.basinKey(RIDGE));
                assertEquals(1, graph.changedBasins());
                assertEquals(pass, graph.saddle(0));
                assertEquals(8, graph.divideEdges());
                // The south ridge cell loses two east contacts and gains three west contacts.
                assertEquals(5, graph.changedDivides());
                rebuild(graph, workers, 1);
                assertEquals(0, graph.changedReceivers());
                assertEquals(0, graph.changedBasins());
                assertEquals(5, graph.changedDivides());

                var saved = graph.changes();
                state.z[RIDGE + 1] = 9f;
                rebuild(graph, workers, 1);
                assertEquals(west, graph.basinKey(RIDGE));
                assertEquals(0, graph.changedDivides());
                state.z[RIDGE + 1] = 6.5f;
                graph.restore(graph.key(), saved);
                rebuild(graph, workers, 1);
                assertEquals(5, graph.changedDivides());
                rebuild(graph, workers, 2);
                assertEquals(0, graph.changedDivides());
            }
        }
    }

    @Test
    void movingOnlyTheLowestPassLeavesTheDivideUnchanged() {
        var state = twoOutlets();
        var graph = new EpochDrainage(state, new FlowRouting(state.lattice));
        try (var workers = new RowParallel(2)) {
            rebuild(graph, workers, 0);
            var pass = graph.saddle(0);
            state.z[2 * WIDTH + 4] = 3.8f;
            state.z[2 * WIDTH + 5] = 3.5f;
            rebuild(graph, workers, 1);
            assertNotEquals(pass.firstNode(), graph.saddle(0).firstNode());
            assertEquals(0, graph.changedBasins());
            assertEquals(7, graph.divideEdges());
            assertEquals(0, graph.changedDivides());
        }
    }

    private static void rebuild(EpochDrainage graph, RowParallel workers, int epoch) {
        graph.rebuild(new Round6Contracts.EpochKey("divide", 15, epoch), workers,
            SolveControl.NONE, new StageTimer(), 1.0);
    }

    private static ErosionState twoOutlets() {
        var lattice = new Lattice(WIDTH, 5, 8.0);
        float[] ground = new float[lattice.size];
        float[] rain = new float[lattice.size];
        byte[] land = new byte[lattice.size];
        Arrays.fill(rain, 1f);
        for (int z = 1; z <= 3; z++) {
            for (int x = 1; x <= 7; x++) {
                int i = z * WIDTH + x;
                land[i] = 1;
                ground[i] = 3 * (z - 1) + Math.min(x, 8 - x);
            }
        }
        var state = new ErosionState(lattice, ground, land, rain, rain, 0.0);
        for (int i = 0; i < lattice.size; i++) if (!state.active(i)) state.makeWall(i);
        state.makeFixedOutlet(2 * WIDTH, 0f);
        state.makeFixedOutlet(2 * WIDTH + 8, 0f);
        return state;
    }
}
