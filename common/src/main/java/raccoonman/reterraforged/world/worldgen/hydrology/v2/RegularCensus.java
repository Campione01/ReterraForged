package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Native column counts of every regular control. A support of nothing but land, of nothing but water, or with neither land,
 * water nor foreign ground takes two bits. Only the others, the coast and the edge of the frame, are listed with their counts.
 */
final class RegularCensus {
    static final int LAND = 0, WATER = 1, OTHER = 2;
    /** Control rows of one band. A band is counted and stored by one worker. */
    static final int BAND_ROWS = 8;
    // Per band: its place in {@code start} and in the lists, and the header and padding of its list.
    private static final long BAND_BYTES = 32;

    private final int cells, bandCells;
    private final long full;
    private final boolean narrow;
    private final CellBits land, water;
    private final int[] before, start;
    private final int[][] packed;
    private final long[][] wide;
    private int listed;

    RegularCensus(int width, int height, int s) {
        cells = Math.multiplyExact(width, height);
        bandCells = Math.multiplyExact(width, BAND_ROWS);
        full = (long) s * s;
        narrow = narrow(s);
        land = new CellBits(cells);
        water = new CellBits(cells);
        before = new int[land.words()];
        start = new int[bands()];
        packed = narrow ? new int[bands()][] : null;
        wide = narrow ? null : new long[bands()][];
    }

    // Ten bits hold the 961 columns of a support of 31.
    private static boolean narrow(int s) { return s <= 31; }
    private static long listBytes(int s) { return narrow(s) ? Integer.BYTES : 3L * Long.BYTES; }

    /** Largest payload of a census of this size: every support is listed. */
    static long bound(int cells, int width, int s) {
        return 2 * CellBits.payload(cells) + (long) Integer.BYTES * CellBits.words(cells)
            + BAND_BYTES * Math.ceilDiv(cells, (long) BAND_ROWS * width) + listBytes(s) * cells;
    }

    /** Bytes of the counts that {@code workers} threads hold while the census is built. */
    static long buildBytes(int width, int s, int workers) { return workers * (32 + listBytes(s) * BAND_ROWS * width); }

    /** Bytes held after {@link #seal}. */
    long payload() {
        return 2 * CellBits.payload(cells) + (long) Integer.BYTES * before.length + BAND_BYTES * start.length
            + (narrow ? Integer.BYTES : 3L * Long.BYTES) * listed;
    }

    int bands() { return Math.ceilDiv(cells, bandCells); }
    Tally tally() { return new Tally(bandCells, narrow); }

    /** Plain counts of one band, indexed from its first control, or their changes along a row until {@link #sum}. One thread at a time. */
    static final class Tally {
        private final int[] packed;
        private final long[] wide;

        private Tally(int cells, boolean narrow) {
            packed = narrow ? new int[cells] : null;
            wide = narrow ? null : new long[3 * cells];
        }

        void add(int cell, int count, long columns) {
            if (packed != null) packed[cell] += (int) columns << 10 * count;
            else wide[3 * cell + count] += columns;
        }

        long get(int cell, int count) {
            return packed != null ? packed[cell] >>> 10 * count & 1023 : wide[3 * cell + count];
        }

        /** Adds up the changes along each row of {@code width} cells. The packed counts add up together, borrows cancel out. */
        void sum(int width) {
            int cells = packed != null ? packed.length : wide.length / 3;
            for (int row = 0; row < cells; row += width) {
                if (packed != null) for (int k = row + 1; k < row + width; k++) packed[k] += packed[k - 1];
                else for (int k = 3 * row + 3; k < 3 * (row + width); k++) wide[k] += wide[k - 3];
            }
        }

        void clear() {
            if (packed != null) java.util.Arrays.fill(packed, 0);
            else java.util.Arrays.fill(wide, 0);
        }
    }

    private static final int EMPTY = 0, ALL_LAND = 1, ALL_WATER = 2, LISTED = 3;

    private int type(Tally tally, int cell) {
        long own = tally.get(cell, LAND), sea = tally.get(cell, WATER), other = tally.get(cell, OTHER);
        if (other != 0) return LISTED;
        if (sea == 0) return own == 0 ? EMPTY : own == full ? ALL_LAND : LISTED;
        return own == 0 && sea == full ? ALL_WATER : LISTED;
    }

    /** Stores one band. Any worker, once per band, before {@link #seal}. The tally can be reused afterwards. */
    void put(int band, Tally tally) {
        int first = band * bandCells, n = Math.min(cells - first, bandCells), size = 0;
        for (int k = 0; k < n; k++) if (type(tally, k) == LISTED) size++;
        int[] row = narrow ? packed[band] = new int[size] : null;
        long[] counts = narrow ? null : (wide[band] = new long[3 * size]);
        int at = 0;
        long own = 0, sea = 0;
        for (int k = 0; k < n; k++) {
            int p = first + k, type = type(tally, k);
            if ((type & ALL_LAND) != 0) own |= 1L << p;
            if ((type & ALL_WATER) != 0) sea |= 1L << p;
            if (type == LISTED) {
                if (narrow) row[at++] = tally.packed[k];
                else for (int c = 0; c < 3; c++) counts[at++] = tally.wide[3 * k + c];
            }
            if ((p & 63) == 63 || k == n - 1) {
                land.or(p >>> 6, own);
                water.or(p >>> 6, sea);
                own = sea = 0;
            }
        }
    }

    /** Coordinator, once, after the last {@link #put} and before the first count is read. */
    void seal() {
        for (int band = 0, at = 0; band < start.length; band++) {
            start[band] = at;
            at += narrow ? packed[band].length : wide[band].length / 3;
        }
        for (int w = 0; w < before.length; w++) {
            before[w] = listed;
            listed += Long.bitCount(land.word(w) & water.word(w));
        }
    }

    private long listed(int p, int count) {
        int w = p >>> 6, band = p / bandCells;
        int at = before[w] + Long.bitCount(land.word(w) & water.word(w) & (1L << p) - 1) - start[band];
        return narrow ? packed[band][at] >>> 10 * count & 1023 : wide[band][3 * at + count];
    }

    /** Owned native columns of the support. */
    long land(int p) { return !land.get(p) ? 0 : water.get(p) ? listed(p, LAND) : full; }
    /** Sea columns of the support. */
    long water(int p) { return !water.get(p) ? 0 : land.get(p) ? listed(p, WATER) : full; }
    /** Foreign columns of the support. */
    long other(int p) { return land.get(p) && water.get(p) ? listed(p, OTHER) : 0; }
}
