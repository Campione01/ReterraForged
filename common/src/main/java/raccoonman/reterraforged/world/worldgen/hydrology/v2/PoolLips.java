package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** How much of a riffle's shallow bed carries into the pool on each side. One unsigned fraction per river row. */
final class PoolLips {
    private static final int STEP = RiverTable.ROW_BLOCKS;
    private static final int FULL = 255;

    private PoolLips() {}

    static long bytes(int rows) {
        return AdaptiveLeaves.arrayBytes(rows);
    }

    // Work along the stored chords once. A tributary's scour can already deepen the
    // last rows of a riffle, although the classified bed there is still only three deep.
    static byte[] build(ChannelVectors v, double[] arc) {
        var table = v.table;
        byte[] weights = new byte[table.rows()];
        for (int s = 0; s < v.streamCount; s++) {
            if (v.isDry(s) || v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) continue;
            int q = v.start[s], last = v.start[s + 1] - 1;
            int start = table.start[s], end = table.start[s + 1];
            int i = start;
            while (i < end) {
                if (!hollow(table.reach[i])) {
                    i++;
                    continue;
                }
                int first = i, peak = i, plateau = i;
                double depth = 0, headWidth = 0, tailWidth = 0;
                boolean pool = false;
                while (i < end && hollow(table.reach[i])) {
                    pool |= table.reach[i] == ColumnClass.PLACE_POOL;
                    double at = Math.min(arc[last], arc[v.start[s]] + (i - start) * (double) STEP);
                    while (q + 1 < last && arc[q + 1] <= at) q++;
                    double span = arc[q + 1] - arc[q];
                    double t = span > 0 ? (at - arc[q]) / span : 0;
                    tailWidth = RiverSection.width(v, q, t);
                    if (i == first) headWidth = tailWidth;
                    double target = RiverSection.depth(v, q, t) + table.deepBy[i] * RiverTable.FINE_BLOCKS;
                    if (target > depth) {
                        depth = target;
                        peak = plateau = i;
                    } else if (target == depth) plateau = i;
                    i++;
                }
                if (!pool || depth <= 3) continue;
                // On a flat bed reserve more of the length for the tail.
                peak += (plateau - peak) / 3;
                if (first > start && shallow(table, first - 1) && headWidth >= 8) {
                    ramp(weights, first, i - 1, 1, headWidth * 0.55, (peak - first) * STEP, depth);
                }
                if (i < end && shallow(table, i) && tailWidth >= 8) {
                    ramp(weights, i - 1, first, -1, tailWidth * 1.5, (i - 1 - peak) * STEP, depth);
                }
            }
        }
        return weights;
    }

    private static boolean hollow(int place) {
        return place == ColumnClass.PLACE_POOL || place == ColumnClass.PLACE_BED;
    }

    private static boolean shallow(RiverTable table, int i) {
        return table.reach[i] == ColumnClass.PLACE_RIFFLE || table.reach[i] == ColumnClass.PLACE_STEP
            && !RiverSill.crest(table, i);
    }

    private static void ramp(byte[] weights, int start, int limit, int direction, double length, double room, double depth) {
        double run = Math.max(2 * (depth - 3), Math.min(length, room));
        for (int i = start, distance = 0; distance < run; i += direction, distance += STEP) {
            int weight = (int) Math.round(FULL * (1 - distance / run));
            weights[i] = (byte) Math.max(weights[i] & 255, weight);
            if (i == limit) break;
        }
    }

    static double bed(FluvialReader r, int s, double at, double across, double width, double water, double bed) {
        double excess = water - bed - 3;
        if (excess <= 0) return bed;
        int i = (int) at, j = Math.min(i + 1, r.v.table.start[s + 1] - 1);
        byte[] weights = r.derived().poolLips();
        int a = weights[i] & 255, b = weights[j] & 255;
        if ((a | b) == 0) return bed;
        // Carry the shallow plane to the first row of the hollow. The change
        // of the nearest row halfway between stations must never make a wall.
        if (!hollow(r.v.table.reach[i]) || !hollow(r.v.table.reach[j])) {
            return hollow(r.v.table.reach[(int) Math.round(at)]) ? water - 3 : bed;
        }
        double progress = 1 - (a + (at - i) * (b - a)) / FULL;
        if (progress >= 1) return bed;
        double side = 2 * across / width;
        int start = r.v.table.start[s];
        int seed = r.rp.riffleFronts ? r.v.table.phase[start] & 255 : r.v.start[s] * 31 + s;
        double skew = ((seed & 1) == 0 ? 0.13 : -0.13) * side;
        double bow = 0.09 * side * side;
        double sweep = 0.12 + skew + bow;
        // Noise moves the crest by at most 0.06. Below its earliest position the share is zero.
        if (progress <= sweep - 0.06 && sweep + 0.06 < 1) return water - 3;
        double station = r.rp.riffleFronts ? at - start : at;
        sweep += 0.12 * (ValueNoise.at(seed, station / 8, across / 6) - 0.5);
        double share = Planform.smooth((progress - sweep) / (1 - sweep));
        return water - 3 - excess * share;
    }
}
