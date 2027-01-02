package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The order in which the sites of one stage settle. Every site is decided with the coefficients all earlier ones leave
 * behind, although many are decided at once: an answer waits while an earlier open site can still change what it was
 * read from, and is taken back when one has. The owner answers the sites {@link #split} and {@link #pick} name from the
 * present coefficients, and {@link #commit} settles what it can.
 *
 * <p>All of this rests on the reach of {@link #begin}. The distance between two sites has one knot to spare, the square
 * around a written knot has none. A decision that reads farther needs a wider {@link ReliefPanel#reach}.
 */
final class ReliefWindow {
    static final int SIZE = 4096;
    static final long BYTES = 256L << 10;
    // A site waits for a scan, for a dense panel, or for its turn, and is then settled.
    static final byte OPEN = 0, DEEP = 1, READY = 2, SETTLED = 3;

    interface Owner {
        /** The site settles with its answer. Every knot it writes is reported with {@link #changed}. */
        void settle(int site);

        /** The answer of this site no longer counts. */
        void withdraw(int site);

        /** Once for every site, in their order. */
        void settled(int site);
    }

    /** Knots of the sites, ascending. */
    final int[] anchors = new int[SIZE];
    final int[] picked = new int[SIZE], runs = new int[SIZE + 1];
    final long[] order = new long[SIZE];
    final byte[] state = new byte[SIZE];
    /** Whether the last scan asked for a dense panel. Until such a site has settled it probably writes. */
    final boolean[] deep = new boolean[SIZE];
    // What the owner remembers of an answer.
    final byte[] reason = new byte[SIZE];
    final boolean[] exit = new boolean[SIZE];
    final ReliefPanel.Outcome[] outcome = new ReliefPanel.Outcome[SIZE];
    int size;
    private final int width;
    private final int[] waiting = new int[SIZE];
    private int reach, left, passed;

    /** Nodes per row of the lattice. */
    ReliefWindow(int width) { this.width = width; }

    /** Every site is open. The reach is the knots a decision may read or write on each side of its anchor. */
    void begin(int reach) {
        this.reach = reach;
        Arrays.fill(state, 0, size, OPEN);
        Arrays.fill(deep, 0, size, false);
        left = size;
        passed = 0;
    }

    boolean done() { return left == 0; }

    int open() { return left; }

    /**
     * Lists the sites to scan: {@link #order} holds them in its low bits, run {@code r} from {@link #runs}{@code [r]} on.
     * Neighbouring sites read the same columns. One lane gets them, but in runs that others can take over. A site that
     * an earlier deep one can still change is scanned after that one has settled, or it would be scanned over and over.
     *
     * @return the number of runs
     */
    int split() {
        int square = 16, across = width / square + 1, n = 0, count = 0, waits = 0;
        for (int i = 0; i < size; i++) {
            if (state[i] == SETTLED) continue;
            int anchor = anchors[i];
            if (state[i] == OPEN && free(i, waits)) {
                order[n++] = (long) (anchor / width / square * across + anchor % width / square) << 32 | i;
            }
            if (deep[i]) waiting[waits++] = i;
        }
        Arrays.sort(order, 0, n);
        for (int j = 0, start = 0; j < n; j++) {
            if (j == 0 || j - start == 8 || order[j] >> 32 != order[j - 1] >> 32) runs[count++] = start = j;
        }
        runs[count] = n;
        return count;
    }

    /** The answer of a scan takes the place of all that was known before. */
    void scanned(int site, int why, boolean dry, boolean dense) {
        reason[site] = (byte) why;
        exit[site] = dry;
        outcome[site] = null;
        deep[site] = dense;
        state[site] = dense ? DEEP : READY;
    }

    /**
     * Lists the sites to solve in {@link #picked} and returns their number. A panel an earlier one can still reach would
     * mostly be solved in vain. It waits for the next round.
     */
    int pick() {
        int n = 0, waits = 0;
        for (int i = 0; i < size; i++) {
            if (state[i] == SETTLED || !deep[i]) continue;
            if (state[i] == DEEP && free(i, waits)) picked[n++] = i;
            waiting[waits++] = i;
        }
        return n;
    }

    /** In site order, an answered site settles unless an earlier one that is still open could reach its panel. */
    void commit(Owner owner) {
        int waits = 0;
        for (int i = 0; i < size; i++) {
            if (state[i] == SETTLED) continue;
            if (state[i] != READY || !free(i, waits)) {
                waiting[waits++] = i;
                continue;
            }
            state[i] = SETTLED;
            left--;
            owner.settle(i);
        }
        for (; passed < size && state[passed] == SETTLED; passed++) owner.settled(passed);
    }

    /** A settling site has written this knot. Later sites whose panel reads it start again. */
    void changed(int site, int node, Owner owner) {
        for (int i = site + 1; i < size && anchors[i] / width - node / width <= reach; i++) {
            if (state[i] == OPEN || state[i] == SETTLED || Math.abs(anchors[i] % width - node % width) > reach) continue;
            state[i] = OPEN;
            owner.withdraw(i);
        }
    }

    // Whether none of the first waiting sites, which all come before this one, can write what it reads or read what it
    // writes.
    private boolean free(int site, int waits) {
        int row = anchors[site] / width, column = anchors[site] % width;
        for (int j = waits - 1; j >= 0; j--) {
            int other = anchors[waiting[j]];
            if (row - other / width > 2 * reach) return true;
            if (Math.abs(column - other % width) <= 2 * reach) return false;
        }
        return true;
    }
}
