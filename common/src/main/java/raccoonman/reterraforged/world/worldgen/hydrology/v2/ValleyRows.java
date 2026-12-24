package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * The corrections of one group of valley windows and the demands on them. A demand asks that a low rises against its
 * saddle, its shares are what the controls under both of them contribute. A pair of low and saddle has one demand, the
 * strictest that any trial has made. One lane at a time uses it.
 */
final class ValleyRows {
    /** One step of a correction, in blocks. */
    static final double UNIT = StoredForm.Z_QUANTUM;
    private static final int PASSES = 96;
    // Sixteen controls bear on a column, so on a low and its saddle at most twice as many.
    private static final int SHARES = 32;

    /** The lattice nodes that may be corrected, ascending. */
    final int[] node;
    /** The corrections of the present trial and the best ones so far, in steps. */
    final int[] ticks, best;
    private final double[] limit, outlet, dual, mobility, amount;

    // The rows in the order they came. The shares of a row begin at from[row] and end where the next one begins.
    private long[] low, high;
    private double[] right, norm, multiplier;
    private int[] from, control;
    private double[] share;
    // The rows in the order of the sweep, the first ones are sorted already. The slots find a row by its pair.
    private int[] order, slots;
    private int count, sorted, end;

    /** The nodes ascend, each with the largest correction it may take, in blocks. */
    ValleyRows(int[] node, double[] most) {
        this.node = node;
        int n = node.length;
        ticks = new int[n];
        best = new int[n];
        limit = new double[n];
        for (int v = 0; v < n; v++) limit[v] = Math.floor(most[v] / UNIT) * UNIT;
        outlet = new double[n];
        dual = new double[n];
        mobility = new double[n];
        amount = new double[n];
        low = new long[0];
        high = new long[0];
        right = new double[0];
        norm = new double[0];
        multiplier = new double[0];
        from = new int[1];
        order = new int[0];
        slots = new int[1];
        control = new int[0];
        share = new double[0];
    }

    private static final long ROW_BYTES = 64, SHARE_BYTES = 12;

    long bytes() { return 1024 + 56L * node.length + ROW_BYTES * low.length + SHARE_BYTES * share.length; }

    /** Bytes of the arrays {@link #grow} makes, 0 when that many further rows fit already. */
    long growth(int more) {
        int rows = rows(more), shares = shares(more);
        return (rows > low.length ? ROW_BYTES * rows : 0) + (shares > share.length ? SHARE_BYTES * shares : 0);
    }

    /** Bytes of the arrays that {@link #grow} gives up for those of {@link #growth}. */
    long outgrown(int more) {
        return (rows(more) > low.length ? ROW_BYTES * low.length : 0) + (shares(more) > share.length ? SHARE_BYTES * share.length : 0);
    }

    private int rows(int more) {
        return count + more <= low.length ? low.length : Math.max(count + more, low.length + low.length / 2);
    }

    private int shares(int more) {
        int need = Math.addExact(from[count], Math.multiplyExact(more, SHARES));
        return need <= share.length ? share.length : Math.max(need, share.length + share.length / 2);
    }

    /** Makes room for further rows. Until it returns, the old and the new arrays are both in use. */
    void grow(int more) {
        int rows = rows(more), shares = shares(more);
        if (rows > low.length) {
            low = Arrays.copyOf(low, rows);
            high = Arrays.copyOf(high, rows);
            right = Arrays.copyOf(right, rows);
            norm = Arrays.copyOf(norm, rows);
            multiplier = Arrays.copyOf(multiplier, rows);
            from = Arrays.copyOf(from, rows + 1);
            order = Arrays.copyOf(order, rows);
            slots = new int[2 * Integer.highestOneBit(2 * rows - 1)];
            for (int row = 0; row < count; row++) slots[~find(low[row], high[row])] = row + 1;
        }
        if (shares > share.length) {
            control = Arrays.copyOf(control, shares);
            share = Arrays.copyOf(share, shares);
        }
    }

    int count() { return count; }

    void clear() {
        count = sorted = 0;
        Arrays.fill(slots, 0);
        Arrays.fill(outlet, 0);
    }

    /** Whether there is a demand on this pair. */
    boolean holds(long lowKey, long highKey) { return find(lowKey, highKey) >= 0; }

    // The row, or the complement of the slot where it would go.
    private int find(long a, long b) {
        int mask = slots.length - 1;
        int at = (int) ((a * 0x9e3779b97f4a7c15L ^ b) * 0xc2b2ae3d27d4eb4fL >>> 33) & mask;
        for (; slots[at] != 0; at = at + 1 & mask) {
            int row = slots[at] - 1;
            if (low[row] == a && high[row] == b) return row;
        }
        return ~at;
    }

    /** Starts the shares of the next demand. There must be room for it. */
    void open() { end = from[count]; }

    /** What a control adds under the low or under the saddle when it rises by one block. */
    void add(int v, double response, boolean saddle) {
        if (saddle) outlet[v] = Math.max(outlet[v], response);
        if (!(response > 0)) return;
        double value = saddle ? -response : response;
        for (int e = from[count]; e < end; e++) {
            if (control[e] == v) {
                share[e] += value;
                return;
            }
        }
        control[end] = v;
        share[end++] = value;
    }

    /**
     * Demands that the low rises by {@code excess} blocks more against the saddle than it does with the present
     * corrections, with the shares since {@link #open}. True when this is stricter than an earlier demand on the pair.
     */
    boolean close(long lowKey, long highKey, double excess) {
        double square = 0, most = 0;
        for (int e = from[count]; e < end; e++) {
            double a = share[e];
            square += a * a;
            excess += a * ticks[control[e]] * UNIT;
            most += Math.max(a, 0) * limit[control[e]];
        }
        if (!(square > 0)) return false;
        // What the controls cannot reach stays unsatisfied in the common dual problem.
        double demand = Math.min(excess, most);
        int row = find(lowKey, highKey);
        if (row >= 0) {
            if (demand <= right[row]) return false;
            right[row] = demand;
            return true;
        }
        slots[~row] = count + 1;
        low[count] = lowKey;
        high[count] = highKey;
        right[count++] = demand;
        from[count] = end;
        return false;
    }

    /** Takes the rows since the last call into the order of the sweep. Their lows must ascend. */
    void merge() {
        int old = sorted - 1, next = count - 1;
        for (int k = count - 1; next >= sorted; k--) order[k] = old >= 0 && after(order[old], next) ? order[old--] : next--;
        sorted = count;
    }

    private boolean after(int a, int b) { return low[a] > low[b] || low[a] == low[b] && high[a] > high[b]; }

    /** Spreads the demands over the controls and rounds the outcome. False when that changes no correction. */
    boolean relax(SolveControl poll) {
        for (int v = 0; v < node.length; v++) {
            // A control transmitting an eighth of its displacement to a spill
            // point has twice the energy cost of a control clear of the rim.
            mobility[v] = 1 / (1 + 64 * outlet[v] * outlet[v]);
            dual[v] = amount[v] = 0;
        }
        for (int row = 0; row < count; row++) {
            if ((row & 4095) == 0) poll.check();
            double sum = 0;
            for (int e = from[row]; e < from[row + 1]; e++) sum += share[e] * share[e] * mobility[control[e]];
            norm[row] = sum;
            multiplier[row] = 0;
        }
        // A pass that moves nothing would only be repeated by the later ones.
        boolean moved = true;
        for (int pass = 0, updates = 0; pass < PASSES && moved; pass++) {
            moved = false;
            for (int k = 0; k < count; k++) {
                if ((updates++ & 4095) == 0) poll.check();
                moved |= update(order[k]);
            }
        }
        boolean changed = false;
        for (int v = 0; v < node.length; v++) {
            int next = (int) Math.round(amount[v] / UNIT);
            changed |= next != ticks[v];
            ticks[v] = next;
        }
        return changed;
    }

    // A saturated control is clipped in the primal map alone.
    private boolean update(int row) {
        int first = from[row], last = from[row + 1];
        double gap = right[row];
        for (int e = first; e < last; e++) gap -= share[e] * amount[control[e]];
        double next = Math.max(0, multiplier[row] + gap / norm[row]);
        double step = next - multiplier[row];
        if (step == 0) return false;
        multiplier[row] = next;
        for (int e = first; e < last; e++) {
            int v = control[e];
            dual[v] += step * share[e];
            amount[v] = Math.clamp(dual[v] * mobility[v], 0, limit[v]);
        }
        return true;
    }

    /** What the last sweep gave a control before it was rounded, in blocks. */
    double amount(int v) { return amount[v]; }
}
