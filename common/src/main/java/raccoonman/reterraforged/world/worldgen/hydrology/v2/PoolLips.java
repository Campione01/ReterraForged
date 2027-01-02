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

    // The grade of the bed about one row, the rows of a submerged shoal there, and the folds on either side of the axis.
    static final class Station {
        static final long BYTES = 104 + AdaptiveLeaves.arrayBytes(9 * 2) + 2 * 64 + 2 * BedTurn.BYTES;
        private BedTurn left, right;
        private final RiverBedRelief.Field broad = new RiverBedRelief.Field(21, 14);
        private final RiverBedRelief.Field fine = new RiverBedRelief.Field(31, 6);
        private Object owner;
        private int row, changes;
        private long shoal;
        private int gradeRow;
        private byte before, after;
        // A depth step of n/8 has cubic weight n*n*(12-n)/256 up to n=8.
        // Keep the exact numerator to pay for the two independent keys.
        private final short[] strength = new short[9];
        private int waveX, waveZ;
        private double wave = Double.NaN;

        double turn(FluvialReader r, int s, double at, double across, int x, int z) {
            // Neither side owns the axis. It must not seed either turn cache.
            if (across == 0) return 0;
            if (across < 0) {
                if (left == null) left = new BedTurn();
                return left.shift(r, s, at, across, x, z);
            }
            if (right == null) right = new BedTurn();
            return right.shift(r, s, at, across, x, z);
        }

        // Folds and the mouths of tributaries ask for the same unscaled wave from different rows.
        // Only world coordinates enter this value.
        double wave(int x, int z) {
            if (x == waveX && z == waveZ && !Double.isNaN(wave)) return wave;
            waveX = x;
            waveZ = z;
            double u = 0.58 * broad.at(x, z) + 0.42 * fine.at(x, z);
            wave = u * (1.5 - 0.5 * u * u);
            return wave;
        }

        Station at(FluvialReader r, int i) {
            if (owner != r.identity || row != i) {
                if (owner != r.identity) gradeRow = -1;
                owner = r.identity;
                row = i;
                shoal = -1;
            }
            return this;
        }

        // The shoulder dies out at a pin in the displaced section.
        private void pins(RiverTable table, int first, int last) {
            if (before >= 0) return;
            before = after = 0;
            while (before <= 2 && row - before >= first && !pinned(table, row - before)) before++;
            while (after <= 2 && row + 1 + after <= last && !pinned(table, row + 1 + after)) after++;
            if (row - before < first) before = 7;
            if (row + 1 + after > last) after = 7;
        }

        private void grades(RiverTable table, int first, int last) {
            // No neighbour beats a whole block of change in this interval.
            if (Math.abs(table.deepBy[row] - table.deepBy[row + 1]) * RiverTable.FINE_BLOCKS >= 1) {
                strength[4] = 256;
                changes = 1 << 4;
                return;
            }
            changes = 0;
            for (int k = Math.max(-4, first - row); k <= Math.min(4, last - 1 - row); k++) {
                if (table.deepBy[row + k] == table.deepBy[row + k + 1]) continue;
                strength[4 + k] = (short) (256 * change(table, row + k));
                changes |= 1 << (4 + k);
            }
        }
    }

    // An underwater shoal inside a pool has no separate arm. Recover
    // the two full-width rows either side of the submerged interval,
    // stopping at islands and at the riffles bounding this pool.
    static long fullRows(FluvialReader r, int s, int i, int j, BlockSample out) {
        RiverTable table = r.v.table;
        if ((table.islandTop[i] | table.islandTop[j]) == 0 || island(table, i) || island(table, j)) return 0;
        Station station = ChannelWindow.edges(out).pool(r, i);
        if (station.shoal < 0) station.shoal = bounds(table, s, i, j);
        return station.shoal;
    }

    private static long bounds(RiverTable table, int s, int i, int j) {
        int first = table.start[s], last = table.start[s + 1] - 1;
        int a = i, b = j;
        while (a > first && submerged(table, a)) a--;
        while (b < last && submerged(table, b)) b++;
        if (a == b) return 0;
        long rows = (long) a << 32 | b;
        if (table.reach[i] == ColumnClass.PLACE_POOL || table.reach[j] == ColumnClass.PLACE_POOL) return rows;
        for (int k = a; k <= b; k++) if (table.reach[k] == ColumnClass.PLACE_POOL) return rows;
        while (a > first && table.reach[a] == ColumnClass.PLACE_BED) a--;
        while (b < last && table.reach[b] == ColumnClass.PLACE_BED) b++;
        return table.reach[a] == ColumnClass.PLACE_POOL || table.reach[b] == ColumnClass.PLACE_POOL ? rows : 0;
    }

    private static boolean island(RiverTable table, int i) {
        return table.islandHalf[i] != 0 || table.island2Half != null && table.island2Half[i] != 0;
    }

    private static boolean submerged(RiverTable table, int i) {
        return table.islandTop[i] != 0 && !island(table, i) && hollow(table.reach[i]);
    }

    private static void ramp(byte[] weights, int start, int limit, int direction, double length, double room, double depth) {
        double run = Math.max(2 * (depth - 3), Math.min(length, room));
        for (int i = start, distance = 0; distance < run; i += direction, distance += STEP) {
            int weight = (int) Math.round(FULL * (1 - distance / run));
            weights[i] = (byte) Math.max(weights[i] & 255, weight);
            if (i == limit) break;
        }
    }

    // An island divides these rows, or the water falls somewhere in them.
    private static boolean locked(FluvialReader r, int s, int i) {
        return island(r.v.table, i) || r.rp.riffleFronts && StepFront.drops(r, r.fronts(s)[i]);
    }

    // The curved shoulder of a level riffle. It runs out within two rows of an island, a drop and the ends of the river.
    static double shelf(FluvialReader r, int s, int i, int j, double f) {
        RiverTable table = r.v.table;
        double from = table.reach[i] == ColumnClass.PLACE_RIFFLE ? 1 : 0;
        double to = table.reach[j] == ColumnClass.PLACE_RIFFLE ? 1 : 0;
        if (from + to == 0) return 0;
        int first = table.start[s], last = table.start[s + 1] - 1, up = 0, down = 0;
        if (i <= first || j >= last || locked(r, s, i) || locked(r, s, j)) return 0;
        while (up < 2 && i - up - 1 > first && !locked(r, s, i - up - 1)) up++;
        while (down < 2 && j + down + 1 < last && !locked(r, s, j + down + 1)) down++;
        return (from + Planform.smooth(f) * (to - from)) * Planform.smooth(0.5 * Math.min(up + f, down + 1 - f));
    }

    private static boolean fixed(RiverTable table, int row) {
        return table.reach[row] == ColumnClass.PLACE_STEP || table.islandTop[row] != 0
            || table.islandHalf[row] != 0 || table.island2Half != null && table.island2Half[row] != 0;
    }

    // A shoulder can stand several blocks above the pool. Let each
    // change of depth carry its shoulder out over four rows, including
    // across a short plateau. Use the stronger of overlapping grades.
    static double grade(FluvialReader r, int s, int i, int j, double f, RiverEdges edges) {
        RiverTable table = r.v.table;
        if (i == j || pinned(table, f < 0.5 ? i : j)) return 0;
        int first = table.start[s], last = table.start[s + 1] - 1;
        Station station = edges.pool(r, i);
        // Water, bed and shoal can ask for different rows on each column.
        // Only the displaced bed row owns these nine grades and its pins.
        if (station.gradeRow != i) {
            station.gradeRow = i;
            station.before = -1;
            station.grades(table, first, last);
        }
        if (station.changes == 0) return 0;
        double amount = (station.changes & 1 << 4) == 0 ? 0 : station.strength[4] / 256.0;
        for (int bits = station.changes & ~(1 << 4); bits != 0 && amount < 1; bits &= bits - 1) {
            int index = Integer.numberOfTrailingZeros(bits);
            int k = index - 4;
            amount = Math.max(amount, station.strength[index] / 256.0 * carried(k, f));
        }
        if (amount == 0) return 0;
        station.pins(table, first, last);
        int up = station.before, down = station.after;
        double gap = 2;
        if (up <= 2) gap = Math.min(gap, up + f - pin(table, i - up));
        if (down <= 2) gap = Math.min(gap, down + 1 - f - pin(table, j + down));
        return amount * Planform.smooth(gap * 0.5);
    }

    /** Share of a change of depth that is left {@code k} rows further on, from -4 to 4 and not 0, for a place {@code f} of a row behind its own. */
    static double carried(int k, double f) {
        return k < 0 ? (5 + k - f) * 0.25 : (4 - k + f) * 0.25;
    }

    private static double change(RiverTable table, int i) {
        return change((table.deepBy[i + 1] - table.deepBy[i]) * RiverTable.FINE_BLOCKS);
    }

    /** How much of a shoulder a change of depth by so many blocks from one row to the next brings, 0 to 1. */
    static double change(double blocks) { return Planform.smooth(Math.abs(blocks)); }

    private static boolean pinned(RiverTable table, int i) {
        return !hollow(table.reach[i]) || fixed(table, i);
    }

    private static double pin(RiverTable table, int i) {
        return submerged(table, i) ? 1 : 0.5;
    }

    static double bed(FluvialReader r, int s, double at, double shift, double across, double width, double water, double bed) {
        double excess = water - bed - 3;
        if (excess <= 0) return bed;
        int i = (int) at;
        double f = at - i + shift;
        int delta = (int) Math.floor(f);
        f -= delta;
        i += delta;
        int j = Math.min(i + 1, r.v.table.start[s + 1] - 1);
        byte[] weights = r.derived().poolLips();
        int a = weights[i] & 255, b = weights[j] & 255;
        if ((a | b) == 0) return bed;
        // Carry the shallow plane to the first row of the hollow. The change
        // of the nearest row halfway between stations must never make a wall.
        if (!hollow(r.v.table.reach[i]) || !hollow(r.v.table.reach[j])) {
            return hollow(r.v.table.reach[f < 0.5 ? i : j]) ? water - 3 : bed;
        }
        double progress = 1 - (a + f * (b - a)) / FULL;
        if (progress >= 1) return bed;
        double side = 2 * across / width;
        double sweep = 0.12 + 0.09 * side * side;
        if (r.rp.softWaters) {
            // A pool ends slantwise by itself, since its deep line crosses to the other side there. Lead with its middle.
            // Advancing the start while keeping the deep end fixed can only lengthen the original ramp.
            if (width > 8) sweep *= 1 - 0.85 * Planform.smooth((width - 8) / 4) * Planform.smooth((5 - Math.abs(across)) / 4);
        } else {
            int start = r.v.table.start[s];
            int seed = r.rp.riffleFronts ? r.v.table.phase[start] & 255 : r.v.start[s] * 31 + s;
            sweep += ((seed & 1) == 0 ? 0.13 : -0.13) * side;
            // Noise moves the crest by at most 0.06. Below its earliest position the share is zero.
            if (progress <= sweep - 0.06 && sweep + 0.06 < 1) return water - 3;
            double station = r.rp.riffleFronts ? i - start + f : i + f;
            sweep += 0.12 * (ValueNoise.at(seed, station / 8, across / 6) - 0.5);
        }
        double share = Planform.smooth((progress - sweep) / (1 - sweep));
        return water - 3 - excess * share;
    }
}
