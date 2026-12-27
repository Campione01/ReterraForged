package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RiverKindRowsTest {
    @Test void everyKindWritesTheSameRowsWithOneWorkerAndEight() {
        var network = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var grid = new Lattice(241, 151, 8);
        var zeros = new float[grid.size];
        var state = new ErosionState(grid, zeros, new byte[grid.size], zeros, zeros, 63);
        var read = new ReadParameters();
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, grid.width, grid.height, 63, read);
        for (int kind = RiverTypes.STEP_POOL; kind <= RiverTypes.MOUTH; kind++) add(network, kind);
        var vectors = ChannelVectors.build(network, state, read, 0, 0);
        var form = new StoredForm(header, new StoredForm.Tile[4], vectors);
        String property = "rtf.fluvial." + RiverPieces.TYPES.key(), previous = System.setProperty(property, "true");
        try {
            var packed = RiverTable.lay(form, network.streams, SolveControl.NONE, network, 1, null).vectors;
            var one = packed.table;
            var eight = RiverTable.lay(form, network.streams, SolveControl.NONE, network, 8, null).vectors.table;
            assertEquals(one, eight);
            assertNotNull(one.island2Half);
            // Active lines precede dry beds. The wadi's pools have their own rows after the bed.
            int rivers = network.streams.size();
            var seen = new java.util.BitSet(rivers);
            for (int s = 0; s < rivers; s++) {
                int source = packed.sourceStream(s);
                assertTrue(source >= 0 && source < rivers);
                seen.set(source);
                check(one, s, source + 1);
            }
            assertEquals(rivers, seen.cardinality());
            assertTrue(packed.streamCount > rivers, "the wadi retains its pools");
            for (int s = rivers; s < packed.streamCount; s++) {
                assertEquals(ChannelVectors.KIND_OXBOW, packed.kind[s]);
                assertEquals(ChannelVectors.KIND_DRY_RIVER, packed.kind[packed.parent[s]]);
                assertEquals(RiverTypes.WADI, packed.sourceStream(packed.parent[s]) + 1);
                for (int row = one.start[s]; row < one.start[s + 1]; row++) {
                    assertEquals(ColumnClass.PLACE_POOL, one.reach[row]);
                }
            }
            assertEquals(ColumnClass.PLACE_ROCK, one.reach[0], "lake sill");
            assertEquals(ColumnClass.PLACE_RIFFLE, one.reach[1], "outlet below the sill");
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    private static void add(ChannelNetwork network, int kind) {
        var stream = new ChannelNetwork.Stream();
        var reach = new ChannelNetwork.Reach();
        reach.oceanMouth = true;
        if (kind == RiverTypes.STEP_POOL) reach.fromLake = 0;
        stream.reaches = new int[] {network.reaches.size()};
        network.reaches.add(reach);
        network.streams.add(stream);
        double width = switch (kind) {
            case RiverTypes.STEP_POOL, RiverTypes.SNOW -> 6;
            case RiverTypes.BRAIDED, RiverTypes.MEANDERING, RiverTypes.ANASTOMOSING -> 36;
            default -> 14;
        };
        stream.x = new double[] {80, 600, 660, 1120, 1700};
        double z = kind * 96;
        stream.z = new double[] {z, z, z + 40, z + 40, z + 40};
        int n = stream.x.length;
        stream.mouthVertex = n - 1;
        stream.param = new double[n];
        stream.water = new double[n];
        stream.bed = new double[n];
        stream.width = new double[n];
        var types = new byte[n];
        Arrays.fill(types, (byte) kind);
        for (int i = 0; i < n; i++) {
            stream.param[i] = i;
            stream.water[i] = 200 - stream.x[i] * (kind <= RiverTypes.BEDROCK ? 0.055 : 0.001);
            stream.bed[i] = stream.water[i] - 3;
            stream.width[i] = width;
        }
        stream.kinds = new RiverKinds(stream.param, stream.x, stream.width, types, new byte[n], types);
    }

    private static void check(RiverTable table, int s, int kind) {
        int start = table.start[s], end = table.start[s + 1];
        assertEquals(kind, table.types.type()[table.types.pieceAt(start)]);
        assertEquals(table.bankLeft[start], table.bankRight[start]);
        assertEquals(table.bankLeft[end - 1], table.bankRight[end - 1]);
        int pools = 0, riffles = 0, steps = 0, dry = 0, wooded = 0, pairs = 0, beaches = 0;
        int last = -1, interval = -1;
        boolean varied = false, shifted = false, deep = false;
        for (int i = start; i < end; i++) {
            assertNotEquals(0, table.grain[i] & 7);
            if (table.reach[i] == ColumnClass.PLACE_POOL) pools++;
            if (table.reach[i] == ColumnClass.PLACE_RIFFLE) riffles++;
            if (table.reach[i] == ColumnClass.PLACE_STEP) steps++;
            if (table.reach[i] == ColumnClass.PLACE_DRY_BED) dry++;
            if (table.islandHalf[i] != 0 && (table.islandTop[i] & RiverTable.ISLAND_WOODED) != 0) {
                assertEquals(16, table.islandTop[i] & 127);
                wooded++;
            }
            if (table.island2Half[i] != 0) pairs++;
            if (table.barLeft[i] != 0 || table.barRight[i] != 0) beaches++;
            shifted |= table.deepAt[i] != 0;
            deep |= table.deepBy[i] != 0;
            if (i != start && (table.phase[i] & 255) < (table.phase[i - 1] & 255)) {
                if (interval > 0 && i - last != interval) varied = true;
                if (last >= 0) interval = i - last;
                last = i;
            }
        }
        assertTrue(shifted && deep && varied, "section and rhythm of " + kind);
        if (kind == RiverTypes.WADI) assertEquals(end - start, dry);
        else if (kind == RiverTypes.STEP_POOL || kind == RiverTypes.BEDROCK) assertTrue(steps > 0 && pools > 0);
        else assertTrue(pools > 0 && riffles > 0, "alternating reaches of " + kind);
        if (kind == RiverTypes.BRAIDED) assertTrue(pairs > 0);
        else assertEquals(0, pairs);
        if (kind == RiverTypes.ANASTOMOSING) assertTrue(wooded > 0);
        if (kind == RiverTypes.MEANDERING || kind == RiverTypes.DESERT_GUEST) assertTrue(beaches > 0);
        if (kind == RiverTypes.BEDROCK) assertEquals(255, table.bankLeft[start] & 255);
    }
}
