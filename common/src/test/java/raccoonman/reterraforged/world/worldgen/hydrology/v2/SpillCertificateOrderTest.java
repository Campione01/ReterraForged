package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCertificateOrder.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillColumnOrder.*;

class SpillCertificateOrderTest {
    private record Plateau(long[] columns, float[] levels, int[][] edges, Exit[][] proposals) implements Graph {
        public int size() { return columns.length; }
        public long column(int slot) { return columns[slot]; }
        public float escape(int slot) { return levels[slot]; }
        public int degree(int slot) { return edges[slot].length; }
        public int neighbor(int slot, int edge) { return edges[slot][edge]; }
        public int exits(int slot) { return proposals[slot].length; }
        public Exit exit(int slot, int index) { return proposals[slot][index]; }
    }

    private record Witness(Identity identity, long component, int bits, Exit exit, long next, int rank) {}

    private static Map<Long, Witness> resolve(SpillCertificateOrder pass, Identity identity, Graph graph) {
        Map<Long, Witness> result = new HashMap<>();
        pass.resolve(identity, graph, (version, component, column, bits, exit, next, rank) ->
            assertNull(result.put(column, new Witness(version, component, bits, exit, next, rank))));
        assertEquals(graph.size(), result.size());
        return result;
    }

    @Test
    void sharedColumnSeesBothPanelsBeforeSelectingItsWitness() {
        assertEquals(Long.MIN_VALUE, key(Integer.MIN_VALUE, Integer.MIN_VALUE));
        assertEquals(Long.MAX_VALUE, key(Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertTrue(key(Integer.MAX_VALUE, -1) < key(Integer.MIN_VALUE, 0));
        assertTrue(compareHeight(Float.NEGATIVE_INFINITY, -3) < 0);
        assertEquals(0, compareHeight(-0f, 0f));
        assertThrows(IllegalArgumentException.class, () -> compareHeight(Float.NaN, 1));

        long seam = key(0, -1), east = key(1, -1), west = key(-1, -1), south = key(0, 0);
        long outlet = key(0, -3), step = key(-1, -2);
        var left = new Exit(true, outlet, SEA, step, 3, 7);
        var right = new Exit(true, outlet, SEA, key(1, -2), 1, 1);
        var other = new Exit(true, key(1, -3), SEA, key(0, 1), 1, 1);
        var graph = new Plateau(new long[]{seam, east, west, south, key(8, 1)},
            new float[]{-0f, 0f, -0f, 0f, -3f}, new int[][]{{1, 2, 3}, {0}, {0}, {0}, {}},
            new Exit[][]{
                {new Exit(false, Long.MIN_VALUE, SEA, seam, 0, 0),
                 new Exit(true, outlet, FOREIGN_FIXED, key(0, -2), 0, 0)},
                {right},
                {new Exit(true, outlet, SEA, step, 4, 1), new Exit(true, outlet, SEA, step, 3, 9), left},
                {other}, {new Exit(true, key(9, 1), SEA, key(9, 1), 0, 5)}
            });
        var identity = new Identity(9, 4, 3, 2, 1);
        var pass = new SpillCertificateOrder(5);
        assertEquals(64 + 4 * 64, SpillCertificateOrder.workspaceBytes(5));
        var actual = resolve(pass, identity, graph);
        assertEquals(new Witness(identity, west, Integer.MIN_VALUE, left, west, 1), actual.get(seam));
        assertEquals(new Witness(identity, west, 0, left, seam, 2), actual.get(south));
        assertEquals(new Witness(identity, west, Integer.MIN_VALUE, left, step, 0), actual.get(west));
        assertEquals(new Witness(identity, west, 0, right, right.continuation(), 0), actual.get(east));
        assertEquals(key(8, 1), actual.get(key(8, 1)).component());

        // Omitting the world key would keep the first equal-rank proposal from the east.
        long firstWins = graph.column(graph.neighbor(0, 0));
        assertNotEquals(firstWins, actual.get(seam).next());
        graph.edges()[0] = new int[]{3, 2, 1};
        assertEquals(actual, resolve(pass, identity, graph));
        var changed = new Identity(9, 5, 3, 2, 1);
        assertNotEquals(actual, resolve(pass, changed, graph));
        assertThrows(IllegalArgumentException.class, () -> resolve(new SpillCertificateOrder(4), identity, graph));
        graph.levels()[0] = Float.POSITIVE_INFINITY;
        assertThrows(IllegalArgumentException.class, () -> resolve(pass, identity, graph));
        graph.levels()[0] = 0f;
        graph.proposals()[4] = new Exit[]{new Exit(true, outlet, NONE, step, 0, 0)};
        assertThrows(IllegalArgumentException.class, () -> resolve(pass, identity, graph));
    }
}
