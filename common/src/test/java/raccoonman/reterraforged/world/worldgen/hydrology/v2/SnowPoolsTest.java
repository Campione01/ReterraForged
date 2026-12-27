package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.BitSet;

import org.junit.jupiter.api.Test;

class SnowPoolsTest {
    private static ErosionState ground() {
        var grid = new Lattice(32, 32, 4);
        float[] z = new float[grid.size];
        return new ErosionState(grid, z, new byte[grid.size], z, z, 0);
    }

    private static ChannelNetwork.Stream stream(int kind, double width) {
        var s = new ChannelNetwork.Stream();
        int n = 401;
        s.x = new double[n];
        s.z = new double[n];
        s.water = new double[n];
        s.width = new double[n];
        s.param = new double[n];
        for (int i = 0; i < n; i++) s.param[i] = s.x[i] = i;
        Arrays.fill(s.width, width);
        Arrays.fill(s.water, 80);
        s.mouthVertex = n - 1;
        byte[] kinds = new byte[n];
        Arrays.fill(kinds, (byte) kind);
        s.kinds = new RiverKinds(s.param, s.x, s.width.clone(), kinds, new byte[n], kinds);
        return s;
    }

    private static BitSet shape(ChannelNetwork.Stream s, boolean obstacles) {
        var pins = new BitSet();
        pins.set(0);
        pins.set(s.mouthVertex);
        if (obstacles) pins.set(100);
        return SnowPools.shape(null, ground(), s, s.x, pins, new double[] {250}, new double[] {252}, obstacles ? 1 : 0, 42);
    }

    @Test void roundPoolsWithNarrowNecksOnlyOnSmallSnowStreams() {
        assertNull(shape(stream(RiverTypes.POOL_RIFFLE, 6), false));
        assertNull(shape(stream(RiverTypes.SNOW, 14), false));
        var s = stream(RiverTypes.SNOW, 6);
        assertNotNull(shape(s, false));
        int last = -1, count = 0;
        for (int i = 1; i < s.mouthVertex; i++) {
            double w = s.width[i];
            if (w <= s.width[i - 1] || w <= s.width[i + 1]) continue;
            assertTrue(w >= 9 && w <= 12);
            assertEquals(w * w - 4, s.width[i + 1] * s.width[i + 1], 1e-8);
            if (last >= 0) {
                assertTrue(i - last >= 12 && i - last <= 45);
                assertEquals(6, s.width[(i + last) / 2]);
            }
            count++;
            last = i;
        }
        assertTrue(count >= 8);
    }

    @Test void threeWidthsClearOfPinsFallsAndLakes() {
        var s = stream(RiverTypes.SNOW, 6);
        assertNotNull(shape(s, true));
        for (int i = -18; i <= 18; i++) {
            assertEquals(6, s.width[100 + i]);
            assertEquals(6, s.width[250 + i]);
            assertEquals(6, s.width[252 + i]);
        }
        var ground = ground();
        int node = 16 * ground.lattice.width + 16;
        ground.lakeId.set(node, 0);
        assertTrue(SnowPools.nearLake(ground, node + 4, 18));
        assertFalse(SnowPools.nearLake(ground, node + 10, 18));
    }

    @Test void stillDeepCentreBetweenRaisedBanks() {
        var table = RiverTable.of(new int[] {0, 2}, new float[] {0, 16}, new float[2],
            RiverTable.neutralColumns(5, 1), new int[] {0}, new byte[] {RiverTypes.SNOW}, new byte[] {1});
        var pools = new BitSet();
        pools.set(2);
        assertTrue(SnowPools.section(table, 2, 2, pools, 10, 2));
        assertTrue(SnowPools.section(table, 1, 1, pools, 6, 2));
        assertEquals(ColumnClass.PLACE_POOL, table.reach[2]);
        assertEquals(ColumnClass.PLACE_RIFFLE, table.reach[1]);
        assertTrue(table.deepBy[2] > table.deepBy[1]);
        assertTrue(table.bankLeft[2] > 0 && table.bankRight[2] > 0);
    }
}
