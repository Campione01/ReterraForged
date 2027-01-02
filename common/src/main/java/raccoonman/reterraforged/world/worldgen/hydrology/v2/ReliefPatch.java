package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * What one lane changes on an open panel while it tries a row: copies of the parts, sixteen cells square, that it has
 * looked at. The panel stays as it is until it takes them over, so several lanes can try rows of it at once.
 *
 * <p>The levels are those of a flood of the whole changed surface, with the bits of {@link ValleyFlood#levels(float[])}.
 * The work follows the cells whose level changes, not the size of the panel. A cell whose surface rises above its level
 * may have drained others. Such cells are given up from the lowest on, and each cell beside them is asked, once its own
 * level is due, whether it still drains. If it does, the lost cells drain through it. If not, its plateau is lost as
 * well. So the lost ground grows as a lake does up to its next outlet, and nothing above that level is touched. Cells
 * whose surface falls then lower their neighbours.
 *
 * <p>A cell has the code {@code row * ROW + column}. Codes compare like the row-major index of the panel.
 */
final class ReliefPatch {
    /** The parts do not suffice. The patch is empty again, and the panel has not changed. */
    static final class Full extends RuntimeException {
        private Full() { super("Relief patch", null, false, false); }
    }

    static final int ROW = 1 << 11;
    private static final int COLUMN = ROW - 1, EDGE = 16, CELLS = EDGE * EDGE;
    // Entries of the lists for each part. A plateau may fill half of the parts, the heap holds little more than its edge.
    private static final int HEAP = CELLS / 4, LIST = CELLS / 2, DEEP = CELLS / 8;
    // What is known of a cell during an update. Its surface rose above its level, and it waits in the heap at that level.
    private static final int FREE = 0, RISEN = 1;
    // Beside a lost cell. It waits at its level to be asked.
    private static final int SHORE = 2;
    // Without a drain so far. A listed one still waits at its old level.
    private static final int LOST = 3, LISTED = 4;
    // Its drain and so its new level are known. It waits there to lead the lost cells beside it.
    private static final int FOUND = 5;
    private static final int FIRM = 6;
    // On the plateau in question. The second kind still waits in the heap.
    private static final int ASKED = 7, CALLED = 8;
    // While a crest is searched: on the plateau, and reached from an outlet.
    private static final int JOINED = 9, REACHED = 10;
    private static final int STATE = 15;
    // Besides: on the list of the severe cells.
    private static final int NOTED = 16;

    private final SolveControl control;
    private final int edge, last, lastRow;
    // The first cell of each part, or -1, and the entries of the parts in use.
    private final int[] directory, held;
    // Both as ValleyFlood.order. The two zeros are one height.
    private final int[] level, ground;
    private final byte[] mark;
    // Heights with their cells, lowest first. The far end is a stack of cells for the level that is due.
    private final long[] heap;
    // The cells of the plateaus that an update has asked or a search has walked, each once, and those that were severe
    // after one of the updates.
    private final int[] list, severe;
    private int used, size, open, listed, noted;
    private int due;
    private float[] surface, levels, raw, natural;

    // More than the whole panel has would never be used, but the lists may still grow.
    private static int held(int edge, int parts) {
        int side = (edge - 1) / EDGE + 1;
        return Math.min(parts, side * side);
    }

    // A list for all cells of the panel is long enough. Only the heap can hold a cell twice, while a square falls. But
    // a square covers less than a quarter of its panel, and one cell has to leave the heap for four others to enter.
    private static int entries(int edge, int parts, int each) {
        return (int) Math.min((long) edge * edge, (long) parts * each);
    }

    static long bytes(int edge, int parts) {
        return 1024 + 4L * directory(edge) + held(edge, parts) * (4L + 9 * CELLS)
            + 8L * entries(edge, parts, HEAP) + 4L * entries(edge, parts, LIST) + 4L * entries(edge, parts, DEEP);
    }

    private static int directory(int edge) { return ((edge - 1) / EDGE + 1) << 7; }

    /**
     * @param edge  cells on a side of the panels, at most 2048
     * @param parts that the patch can hold. Its lists grow with them until they suffice for the whole panel
     */
    ReliefPatch(int edge, int parts, SolveControl control) {
        this.edge = edge;
        this.control = control;
        last = edge - 1;
        lastRow = last * ROW;
        directory = new int[directory(edge)];
        held = new int[held(edge, parts)];
        level = new int[held.length * CELLS];
        ground = new int[level.length];
        mark = new byte[level.length];
        heap = new long[entries(edge, parts, HEAP)];
        list = new int[entries(edge, parts, LIST)];
        severe = new int[entries(edge, parts, DEEP)];
        Arrays.fill(directory, -1);
    }

    /**
     * Starts on a panel. Nobody may write to its arrays before the last use of the patch.
     *
     * @param surface composed heights
     * @param levels  the levels of a flood of this surface
     * @param raw     native heights
     * @param natural native depths. A cell is severe when it is deeper than that, so it never is where this is infinite
     */
    void over(float[] surface, float[] levels, float[] raw, float[] natural) {
        reset();
        this.surface = surface;
        this.levels = levels;
        this.raw = raw;
        this.natural = natural;
    }

    /** Back to the panel. */
    void reset() {
        for (int j = 0; j < used; j++) directory[held[j]] = -1;
        used = noted = 0;
    }

    /** Hands all cells of the patch to the panel, which nobody else may read by now. */
    void keep() {
        for (int j = 0; j < used; j++) {
            int left = (held[j] & 127) * EDGE, top = (held[j] >> 7) * EDGE;
            int width = Math.min(EDGE, edge - left);
            for (int z = top; z < Math.min(edge, top + EDGE); z++) {
                for (int i = z * edge + left, p = j * CELLS + (z - top) * EDGE, end = i + width; i < end; i++, p++) {
                    surface[i] = ValleyFlood.height(ground[p]);
                    levels[i] = ValleyFlood.height(level[p]);
                }
            }
        }
        reset();
    }

    float ground(int k) { return ValleyFlood.height(ground[fetch(k)]); }

    /** Height of the level over the surface. */
    float depth(int k) { return depthAt(fetch(k)); }

    private float depthAt(int p) { return ValleyFlood.height(level[p]) - ValleyFlood.height(ground[p]); }

    /**
     * Changes the surface of a square and brings the levels up to date.
     *
     * @param heights the new surface, row by row. Bounds are inclusive and inside the panel
     */
    void update(int left, int top, int right, int bottom, float[] heights) {
        size = open = listed = 0;
        int lost = 0;
        boolean fell = false;
        for (int z = top, j = 0; z <= bottom; z++) {
            for (int x = left; x <= right; x++, j++) {
                int k = z * ROW + x, p = fetch(k), value = order(heights[j]);
                if (value == ground[p]) continue;
                fell |= value < ground[p];
                ground[p] = value;
                if (value <= level[p]) continue;
                set(p, RISEN);
                push(k, level[p]);
                lost++;
            }
        }
        rise(lost);
        if (fell) fall(left, top, right, bottom);
        // No other cell can be deeper than before.
        for (int j = 0; j < listed; j++) note(list[j]);
        for (int z = top; z <= bottom; z++) for (int x = left; x <= right; x++) note(z * ROW + x);
    }

    // Ends an update for a cell.
    private void note(int k) {
        int p = slot(k);
        mark[p] &= NOTED;
        if (mark[p] != 0 || !offends(k, p)) return;
        if (noted == severe.length) throw full();
        mark[p] = NOTED;
        severe[noted++] = k;
    }

    /** The first severe cell, or -1. The panel had none before the first update. */
    int first() {
        int first = -1;
        for (int j = drop(); j >= 0; j--) if (first < 0 || severe[j] < first) first = severe[j];
        return first;
    }

    /** The deepest severe cell, or -1. The first one of the same depth. */
    int deepest() {
        int deepest = -1;
        float most = 0;
        for (int j = drop(); j >= 0; j--) {
            float depth = depthAt(slot(severe[j]));
            if (deepest >= 0 && (depth < most || depth == most && severe[j] > deepest)) continue;
            deepest = severe[j];
            most = depth;
        }
        return deepest;
    }

    // Takes the cells that are no longer severe from their list and returns its last place.
    private int drop() {
        int n = 0;
        for (int j = 0; j < noted; j++) {
            int k = severe[j], p = slot(k);
            if (offends(k, p)) severe[n++] = k;
            else mark[p] = 0;
        }
        noted = n;
        return n - 1;
    }

    private boolean offends(int k, int p) {
        float depth = depthAt(p);
        if (!(depth > 8)) return false;
        int i = index(k);
        return ValleyFlood.height(ground[p]) < raw[i] && depth > natural[i] + SpillClosure.CLOSED_DEPTH;
    }

    /** The row-major index of a cell in the panel. */
    int index(int k) { return (k >> 11) * edge + (k & COLUMN); }

    /**
     * {@link ValleyFlood#crest} of a cell on the present surface.
     *
     * @param known takes the crests of all cells on the plateau that lie within {@code span} of the middle, row by row,
     *              or null
     */
    int crest(int low, int[] known, int span) {
        listed = size = open = 0;
        int start = fetch(low), spill = level[start], high = -1;
        join(low, start);
        for (int j = 0; j < listed; j++) {
            if ((j & 4095) == 0) control.check();
            int k = list[j], p = slot(k);
            if (ground[p] == spill) high = high == -1 ? k : -2;
            if (k >= ROW) plateau(k - ROW, north(k, p), spill);
            if ((k & COLUMN) > 0) plateau(k - 1, west(k, p), spill);
            if ((k & COLUMN) < last) plateau(k + 1, east(k, p), spill);
            if (k < lastRow) plateau(k + ROW, south(k, p), spill);
        }
        if (high < 0) {
            // All of one level, so they leave in the order of the panel. Until then a level holds the outlet of its cell.
            for (int j = 0; j < listed; j++) {
                int k = list[j], p = slot(k);
                if (rim(k) || level[north(k, p)] < spill || level[west(k, p)] < spill || level[east(k, p)] < spill
                        || level[south(k, p)] < spill) push(k, 0);
            }
            for (int j = 0; j < size; j++) {
                int p = slot((int) heap[j]);
                set(p, REACHED);
                level[p] = (int) heap[j];
            }
            for (int pops = 0; size > 0; pops++) {
                if ((pops & 4095) == 0) control.check();
                int k = (int) pop(), p = slot(k), outlet = level[p];
                if (k >= ROW) transmit(k - ROW, north(k, p), spill, outlet);
                if ((k & COLUMN) > 0) transmit(k - 1, west(k, p), spill, outlet);
                if ((k & COLUMN) < last) transmit(k + 1, east(k, p), spill, outlet);
                if (k < lastRow) transmit(k + ROW, south(k, p), spill, outlet);
            }
        }
        int crest = high < 0 ? level[start] : high, middle = last / 2;
        for (int j = 0; j < listed; j++) {
            int k = list[j], p = slot(k), x = (k & COLUMN) - middle + span, z = (k >> 11) - middle + span;
            if (known != null && Math.min(x, z) >= 0 && Math.max(x, z) <= 2 * span) {
                known[z * (2 * span + 1) + x] = high < 0 ? level[p] : high;
            }
            mark[p] &= NOTED;
            level[p] = spill;
        }
        return crest;
    }

    private void plateau(int k, int p, int spill) { if (level[p] == spill && (mark[p] & STATE) != JOINED) join(k, p); }

    private void join(int k, int p) {
        list(k);
        set(p, JOINED);
    }

    private void transmit(int k, int p, int spill, int outlet) {
        if ((mark[p] & STATE) != JOINED) return;
        set(p, REACHED);
        level[p] = ground[p] >= spill ? k : outlet;
        push(k, 0);
    }

    // Cells leave the heap with ascending levels, those of one level in any order. Whatever is not lost and lies below the
    // level that is due still drains: if a lost cell stood on its old way out, the cell before that one was shore and has
    // been asked by now. So the first drain a lost cell finds is its lowest, and no cell waits twice.
    private void rise(int lost) {
        for (int steps = 1; lost > 0; steps++) {
            if ((steps & 4095) == 0) control.check();
            long next = open > 0 ? heap[heap.length - open--] : pop();
            due = (int) (next >> 32);
            int k = (int) next, p = slot(k);
            switch (mark[p] & STATE) {
                case RISEN -> giveUp(k, p);
                case SHORE -> lost += ask(k, p);
                case LISTED -> set(p, LOST);
                case FOUND -> {
                    set(p, FIRM);
                    lost--;
                    lead(k, p);
                }
                case FIRM -> lead(k, p);
                default -> throw new IllegalStateException("Mark " + mark[p] + " in the heap");
            }
        }
        // The shore that nobody had to ask.
        for (int j = 0; j < size; j++) mark[slot((int) heap[j])] &= NOTED;
    }

    private void giveUp(int k, int p) {
        boolean drains = rim(k);
        set(p, LOST);
        if (k >= ROW) drains |= beside(k - ROW, north(k, p));
        if ((k & COLUMN) > 0) drains |= beside(k - 1, west(k, p));
        if ((k & COLUMN) < last) drains |= beside(k + 1, east(k, p));
        if (k < lastRow) drains |= beside(k + ROW, south(k, p));
        if (drains) found(k, p, ground[p]);
    }

    // Whether this neighbour of a cell just lost is a drain. If that is open, it becomes shore.
    private boolean beside(int k, int p) {
        int state = mark[p] & STATE;
        if (state != FREE) return state == FIRM;
        if (level[p] < due) return true;
        set(p, SHORE);
        push(k, level[p]);
        return false;
    }

    // Follows the plateau of a shore cell until one of its cells drains, which makes all of them seen so far firm.
    // Without a drain the plateau is lost, and what lies beside it becomes shore. Returns the number of cells lost.
    private int ask(int start, int at) {
        int from = listed;
        boolean drains = false;
        set(at, ASKED);
        list(start);
        for (int j = from; j < listed && !drains; j++) {
            int k = list[j], p = slot(k);
            drains = rim(k) || joins(k - ROW, north(k, p)) || joins(k - 1, west(k, p)) || joins(k + 1, east(k, p))
                || joins(k + ROW, south(k, p));
        }
        int to = listed;
        for (int j = from; j < to; j++) {
            int k = list[j], p = slot(k);
            if (drains) {
                set(p, FIRM);
                continue;
            }
            set(p, (mark[p] & STATE) == ASKED ? LOST : LISTED);
            beside(k - ROW, north(k, p));
            beside(k - 1, west(k, p));
            beside(k + 1, east(k, p));
            beside(k + ROW, south(k, p));
        }
        if (!drains) return to - from;
        lead(start, at);
        return 0;
    }

    // Whether the plateau drains through this neighbour. One on the same level is asked next.
    private boolean joins(int k, int p) {
        int state = mark[p] & STATE;
        if (state == FIRM || state == FOUND && level[p] == due) return true;
        if (state != FREE && state != SHORE || level[p] > due) return false;
        if (level[p] < due) return true;
        list(k);
        set(p, state == SHORE ? CALLED : ASKED);
        return false;
    }

    private void lead(int k, int p) {
        if (k >= ROW) drain(k - ROW, north(k, p));
        if ((k & COLUMN) > 0) drain(k - 1, west(k, p));
        if ((k & COLUMN) < last) drain(k + 1, east(k, p));
        if (k < lastRow) drain(k + ROW, south(k, p));
    }

    private void drain(int k, int p) {
        int state = mark[p] & STATE;
        if (state == LOST) found(k, p, Math.max(ground[p], due));
        // It lies at the level that is due and waits there already.
        else if (state == LISTED) set(p, FOUND);
    }

    private void found(int k, int p, int value) {
        level[p] = value;
        set(p, FOUND);
        if (value != due) push(k, value);
        else if (size + ++open > heap.length) throw full();
        else heap[heap.length - open] = (long) value << 32 | k;
    }

    // The levels are right, except that the surface may have fallen in the square. The lowest leave the heap first, so
    // that lowers a cell once.
    private void fall(int left, int top, int right, int bottom) {
        size = open = 0;
        for (int z = top; z <= bottom; z++) {
            for (int x = left; x <= right; x++) {
                int k = z * ROW + x, p = slot(k), value = ground[p];
                if (value >= level[p]) continue;
                if (!rim(k)) {
                    value = Math.max(value, Math.min(Math.min(level[north(k, p)], level[west(k, p)]),
                        Math.min(level[east(k, p)], level[south(k, p)])));
                }
                if (value < level[p]) lower(k, p, value);
            }
        }
        for (int steps = 1; size > 0; steps++) {
            if ((steps & 4095) == 0) control.check();
            long next = pop();
            int k = (int) next, p = slot(k);
            due = (int) (next >> 32);
            if (level[p] != due) continue;
            if (k >= ROW) fall(k - ROW, north(k, p));
            if ((k & COLUMN) > 0) fall(k - 1, west(k, p));
            if ((k & COLUMN) < last) fall(k + 1, east(k, p));
            if (k < lastRow) fall(k + ROW, south(k, p));
        }
    }

    private void fall(int k, int p) {
        int value = Math.max(ground[p], due);
        if (value < level[p]) lower(k, p, value);
    }

    private void lower(int k, int p, int value) {
        level[p] = value;
        push(k, value);
    }

    private boolean rim(int k) { return k < ROW || k >= lastRow || (k & COLUMN) == 0 || (k & COLUMN) == last; }

    private void set(int p, int state) { mark[p] = (byte) (mark[p] & NOTED | state); }

    private void list(int k) {
        if (listed == list.length) throw full();
        list[listed++] = k;
    }

    // The place of a neighbour, for cells that have one on that side.
    private int north(int k, int p) { return (p & 0xF0) != 0 ? p - EDGE : fetch(k - ROW); }
    private int west(int k, int p) { return (p & 15) != 0 ? p - 1 : fetch(k - 1); }
    private int east(int k, int p) { return (p & 15) != 15 ? p + 1 : fetch(k + 1); }
    private int south(int k, int p) { return (p & 0xF0) != 0xF0 ? p + EDGE : fetch(k + ROW); }

    // Only for cells whose part the patch already holds.
    private int slot(int k) { return directory[k >> 15 << 7 | k >> 4 & 127] + (k >> 7 & 0xF0 | k & 15); }

    private int fetch(int k) {
        int entry = k >> 15 << 7 | k >> 4 & 127, start = directory[entry];
        return (start < 0 ? hold(entry) : start) + (k >> 7 & 0xF0 | k & 15);
    }

    private int hold(int entry) {
        if (used == held.length) throw full();
        int start = used * CELLS, left = (entry & 127) * EDGE, top = (entry >> 7) * EDGE;
        int width = Math.min(EDGE, edge - left);
        // Local labels cover entire parts. Test before any direct neighbour reads.
        if (Float.isNaN(levels[top * edge + left])
                || Float.isNaN(levels[(Math.min(edge, top + EDGE) - 1) * edge + left + width - 1])) {
            throw new ReliefBasin.Outside();
        }
        for (int z = top; z < Math.min(edge, top + EDGE); z++) {
            for (int i = z * edge + left, p = start + (z - top) * EDGE, end = i + width; i < end; i++, p++) {
                ground[p] = order(surface[i]);
                level[p] = order(levels[i]);
            }
        }
        Arrays.fill(mark, start, start + CELLS, (byte) FREE);
        held[used++] = entry;
        return directory[entry] = start;
    }

    private Full full() {
        reset();
        return new Full();
    }

    private static int order(float height) { return ValleyFlood.order(height + 0f); }

    private void push(int k, int height) {
        if (size + open == heap.length) throw full();
        long value = (long) height << 32 | k;
        int at = size++;
        while (at > 0) {
            int up = (at - 1) >>> 1;
            if (heap[up] <= value) break;
            heap[at] = heap[up];
            at = up;
        }
        heap[at] = value;
    }

    private long pop() {
        long result = heap[0], last = heap[--size];
        int at = 0;
        while (2 * at + 1 < size) {
            int child = 2 * at + 1;
            if (child + 1 < size && heap[child + 1] < heap[child]) child++;
            if (last <= heap[child]) break;
            heap[at] = heap[child];
            at = child;
        }
        heap[at] = last;
        return result;
    }
}
