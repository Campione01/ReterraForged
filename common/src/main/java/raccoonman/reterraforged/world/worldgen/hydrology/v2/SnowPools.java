package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Widen level reaches before packing the line. Only the bed writer needs to remember the centres. */
final class SnowPools {
    private SnowPools() {}

    static BitSet shape(ChannelNetwork net, ErosionState ground, Stream s, double[] arc, BitSet pins,
                        double[] lip, double[] foot, int drops, int seed) {
        if (s.kinds == null) return null;
        RiverRhythm rhythm = null;
        BitSet pools = null;
        int cycle = 0, fall = 0;
        double next = 0, last = Double.NEGATIVE_INFINITY, far = last;
        for (int i = 1; i < s.mouthVertex; i++) {
            double at = arc[i], w = s.width[i];
            if (w >= 14 || w < 2 || at - last < 12 || at < next && arc[i + 1] - last <= 45) continue;
            if (s.kinds.typeAt(s.param[i]) != RiverTypes.SNOW) continue;
            // Only its drawn sizes and distances are asked.
            if (rhythm == null) rhythm = RiverRhythm.of(seed, s, RiverCrossings.NONE);
            double radius = 0.5 * rhythm.snowDiameter(cycle, w);
            if (at - radius < far + 2) continue;
            double room = 3 * w + radius;
            if (at - arc[pins.previousSetBit(i)] < room || arc[pins.nextSetBit(i)] - at < room) continue;
            while (fall < drops && foot[fall] <= at) fall++;
            if (fall > 0 && at - foot[fall - 1] < room || fall < drops && lip[fall] - at < room) continue;
            if (ground.lakeCount > 0 && nearLake(ground, net.nearestNode(s.x[i], s.z[i]), room)) continue;

            int a = i, b = i;
            while (a > 0 && at - arc[a] < radius) a--;
            while (b < s.mouthVertex && arc[b] - at < radius) b++;
            if (s.width[a] >= 14 || s.width[b] >= 14 || s.kinds.typeAt(s.param[a]) != RiverTypes.SNOW
                    || s.kinds.typeAt(s.param[b]) != RiverTypes.SNOW) continue;
            for (int j = a + 1; j < b; j++) {
                double d = arc[j] - at;
                s.width[j] = Math.max(s.width[j], 2 * Math.sqrt(radius * radius - d * d));
            }
            if (pools == null) pools = new BitSet(1 + (int) Math.ceil(arc[s.mouthVertex] / RiverTable.ROW_BLOCKS));
            double deep = Math.max(0.5 * RiverTable.ROW_BLOCKS, radius * 0.65);
            pools.set((int) Math.ceil((at - deep) / RiverTable.ROW_BLOCKS),
                1 + (int) Math.floor((at + deep) / RiverTable.ROW_BLOCKS));
            last = at;
            far = at + radius;
            next = at + rhythm.snowPeriod(cycle++);
        }
        return pools;
    }

    static boolean nearLake(ErosionState ground, int node, double room) {
        if (node < 0) return true;
        var grid = ground.lattice;
        int x = node % grid.width, z = node / grid.width;
        int r = 1 + (int) Math.ceil(room / grid.spacing);
        for (int j = Math.max(0, z - r); j <= Math.min(grid.height - 1, z + r); j++) {
            for (int i = Math.max(0, x - r); i <= Math.min(grid.width - 1, x + r); i++) {
                if (ground.lakeId.get(j * grid.width + i) >= 0) return true;
            }
        }
        return false;
    }

    static boolean section(RiverTable table, int row, int index, BitSet pools, double width, double depth) {
        boolean centre = pools.get(index);
        if (!centre && !(index > 0 && pools.get(index - 1)) && !pools.get(index + 1)) return false;
        double target = centre ? Math.clamp(0.5 * width, 3, 5) : 1;
        table.deepBy[row] = (byte) Math.clamp(Math.round((target - depth) / RiverTable.FINE_BLOCKS), -128, 127);
        table.deepAt[row] = 0;
        table.reach[row] = (byte) (centre ? ColumnClass.PLACE_POOL : ColumnClass.PLACE_RIFFLE);
        table.bankLeft[row] = table.bankRight[row] = 8;
        return true;
    }
}
