package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Where one river passes from a bend into the opposite one. There its water spreads over a shallow, and the bends on both sides hold the
 * pools. The rows of a river, its steps, its bars and its banks ask here, so that all of them mean the same place. The line is read every
 * {@link RiverTable#ROW_BLOCKS} blocks: a line and its thinned copy give the same answer.
 */
final class RiverCrossings {
    /** The current carries a bend on over this many widths, down the river and seen from below. */
    private static final double MEMORY_WIDTHS = 1.2;
    /** Least mean of width over radius of both bends. Between weaker ones the river counts as straight. */
    private static final double LEAST = 0.03;
    /** The current reaches the other bank this many widths below the turn of the line. */
    private static final double LAG_WIDTHS = 0.5;

    /** Width over radius from which on the river lies in a bend and keeps its pool. */
    private static final double BEND = 0.1;

    static final RiverCrossings NONE = new RiverCrossings(new double[0], new byte[0], new BitSet());

    /** Blocks from the beginning of the river, ascending. */
    private final double[] at;
    /** 1 where the river turns to the right below, else -1. */
    private final byte[] turn;
    /** Rows in a bend. */
    private final BitSet bends;
    /** For every row width over radius as the current remembers it from above, positive for a turn to the right, and {@link #strength}. */
    private final double[] above, strength;

    private RiverCrossings(double[] at, byte[] turn, BitSet bends) { this(at, turn, bends, new double[1], new double[1]); }

    private RiverCrossings(double[] at, byte[] turn, BitSet bends, double[] above, double[] strength) {
        this.at = at;
        this.turn = turn;
        this.bends = bends;
        this.above = above;
        this.strength = strength;
    }

    /** Values of one river at its stations, by index from its first one. */
    interface Column {
        double get(int station);
    }

    /** Heap bytes of the scratch and the result for a river of this length. */
    static long bytes(double blocks) {
        long rows = 2 + (long) Math.ceil(blocks / RiverTable.ROW_BLOCKS);
        return 6 * AdaptiveLeaves.arrayBytes(8L * rows) + AdaptiveLeaves.arrayBytes(rows) + 256;
    }

    /** @param arc blocks from the first station, ascending; {@code last} is the last station that belongs to the river */
    static RiverCrossings of(Column x, Column z, Column width, Column arc, int last) {
        int rows = 1 + (int) Math.floor(arc.get(last) / RiverTable.ROW_BLOCKS);
        if (rows < 5) return NONE;
        var bends = new BitSet(rows);
        double[] px = new double[rows], pz = new double[rows], w = new double[rows], above = new double[rows], below = new double[rows];
        for (int i = 0, q = 0; i < rows; i++) {
            double along = i * (double) RiverTable.ROW_BLOCKS;
            while (q + 1 < last && arc.get(q + 1) <= along) q++;
            double step = arc.get(q + 1) - arc.get(q), t = step > 0 ? Math.clamp((along - arc.get(q)) / step, 0, 1) : 0;
            px[i] = x.get(q) + t * (x.get(q + 1) - x.get(q));
            pz[i] = z.get(q) + t * (z.get(q + 1) - z.get(q));
            w[i] = Math.max(2, width.get(q) + t * (width.get(q + 1) - width.get(q)));
        }
        for (int i = 1; i < rows - 1; i++) {
            // The turn of a brook is measured over eight blocks up and down. Less would be the steps of the stored line.
            int reach = Math.max(2, (int) Math.round(w[i] / RiverTable.ROW_BLOCKS));
            above[i] = below[i] = w[i] * ChannelNetwork.menger(px, pz, Math.max(0, i - reach), i, Math.min(rows - 1, i + reach));
            if (Math.abs(above[i]) >= BEND) bends.set(i);
        }
        for (int i = 1; i < rows; i++) above[i] = remembered(above[i - 1], above[i], w[i]);
        for (int i = rows - 2; i >= 0; i--) below[i] = remembered(below[i + 1], below[i], w[i]);

        double[] at = new double[rows];
        byte[] turn = new byte[rows];
        int count = 0;
        for (int i = 0; i < rows;) {
            if (!(above[i] * below[i] < 0)) {
                i++;
                continue;
            }
            int best = i, sign = above[i] < 0 ? 1 : -1;
            for (; i < rows && above[i] * sign < 0 && below[i] * sign > 0; i++) {
                if (above[i] * below[i] < above[best] * below[best]) best = i;
            }
            if (-above[best] * below[best] < LEAST * LEAST) continue;
            double place = best * (double) RiverTable.ROW_BLOCKS + LAG_WIDTHS * w[best];
            at[count] = count == 0 ? place : Math.max(place, at[count - 1] + RiverTable.ROW_BLOCKS);
            turn[count++] = (byte) sign;
        }
        for (int i = 0; i < rows; i++) below[i] = Math.sqrt(Math.max(0, -above[i] * below[i]));
        // From the end on, so that every row still finds the ones above it as they were.
        for (int i = rows - 1; i >= 0; i--) below[i] = read(below, i - LAG_WIDTHS * w[i] / RiverTable.ROW_BLOCKS);
        return new RiverCrossings(Arrays.copyOf(at, count), Arrays.copyOf(turn, count), bends, above, below);
    }

    private static double read(double[] rows, double row) {
        row = Math.clamp(row, 0, rows.length - 1);
        int i = (int) row;
        return i + 1 < rows.length ? rows[i] + (row - i) * (rows[i + 1] - rows[i]) : rows[i];
    }

    private static double remembered(double before, double bend, double width) {
        double share = RiverTable.ROW_BLOCKS / (MEMORY_WIDTHS * width);
        return (before + share * bend) / (1 + share);
    }

    int count() { return at.length; }

    /** Blocks from the beginning of the river to a crossing, infinite after the last one. */
    double at(int crossing) { return crossing < at.length ? at[crossing] : Double.POSITIVE_INFINITY; }

    /** 1 where the river turns to the right below a crossing, else -1. */
    int turn(int crossing) { return turn[crossing]; }

    /** The last place after one and up to another at which the river runs straight, NaN where it bends all the way. */
    double straight(double after, double upTo) {
        int row = (int) Math.floor(upTo / RiverTable.ROW_BLOCKS);
        if (!bends(upTo)) return upTo;
        double place = bends.previousClearBit(row) * (double) RiverTable.ROW_BLOCKS;
        return place > after ? place : Double.NaN;
    }

    /**
     * How hard the current presses on a bank, as width over radius, 0 on the inner side of a bend. It works most a little below the top.
     *
     * @param blocks from the beginning of the river, before it and behind its end as there
     * @param side   -1 for the left bank and 1 for the right one, looking downstream
     */
    double press(double blocks, int side) {
        // The centre of a turn to the right lies on the right.
        return Math.max(0, -side * read(above, blocks / RiverTable.ROW_BLOCKS));
    }

    /**
     * How much of a crossing the place so many blocks from the beginning is: the mean of width over radius of the bends above and below,
     * largest at {@link #at}, 0 where both turn the same way or there is none.
     */
    double strength(double blocks) { return read(strength, blocks / RiverTable.ROW_BLOCKS); }

    /** Whether the river lies in a bend so many blocks from its beginning. */
    boolean bends(double blocks) { return bends.get((int) Math.round(blocks / RiverTable.ROW_BLOCKS)); }
}
