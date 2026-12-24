package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

/**
 * Decides whether the square panel around one site needs the dense solve. Columns are read on demand, in tiles that
 * stay in place from site to site, and no coefficient is written. One instance belongs to one lane and to one frozen
 * state of the coefficients.
 *
 * <p>The number of tiles never changes an answer. A site that does not fit is {@link #FULL} and has to be decided again
 * with more of them. {@link #tiles} of them always suffice.
 */
final class ReliefScan {
    static final int SETTLED = 0, DENSE = 1, FULL = 2;
    /** The lane has worked long enough. {@link #resume} goes on, with the same answers as without the stop. */
    static final int PAUSED = 3;
    static final int EDGE = 16;
    /** Cells one site may visit to prove native depth before the dense panel decides instead. */
    static final int NATIVE_BUDGET = 1 << 18;
    private static final int CELLS = EDGE * EDGE, MAX_RADIUS = 768;
    // A code is a row and a column inside the panel's tiles. Codes compare like the row-major index of the panel, and
    // that index breaks every tie.
    private static final int ROW = 1 << 11;
    private static final int DIRECTORY = across(MAX_RADIUS) << 7;
    private static final int PRICED = 4096;

    /** The surface one lane reads. Its coordinates are blocks from an origin whose tiles lie inside the world's pages. */
    interface Ground {
        /** Fills one tile, row by row from the offset: the native and the composed height, or negative infinity in both. */
        void load(int x, int z, float[] base, float[] surface, int offset);

        /** The change of a finite column in blocks: the spline without its fade, and the part the fade takes. */
        void change(int x, int z, float base, double[] splineAndFade);
    }

    // What makes a deep column count: a crest of the material, that and native excess, or native excess alone.
    private enum Test { MATERIAL, BOTH, NATIVE }

    /** After a decision: a path of this site ends on a dry column of the rim. */
    boolean dry;
    /** After {@link #DENSE}: 1 for a deep column below a crest of the cut material, 2 for a low without a crest. */
    int reason;

    private final Ground ground;
    private final SolveControl control;
    private final BooleanSupplier late;
    private final int span, capacity, budget;
    private final float[] elevation, base;
    private final int[] marks, frontier;
    // Tiles by absolute position. The table is open addressing with tile + 1, at most half full.
    private final long[] keys;
    private final int[] owner, table;
    private final int[] directory = new int[DIRECTORY];
    private int used, held, hand, site;
    private int tileX, tileZ, firstX, firstZ, lastX, lastZ, middleX, middleZ, around;
    // Around the anchor only: covered columns, native bounds, and lists of codes.
    private final boolean[] covered;
    private final float[] bound;
    private final int[] list, found;
    private int stamp, size, left;
    private Test test;
    private boolean exit;
    // The flood of the present low, which a pause interrupts.
    private boolean flooding;
    private int mark, popped, prefix;
    private float ceiling, spill;
    private final double[] change = new double[2], spline = new double[PRICED], fade = new double[PRICED];

    /** Tiles that hold any panel of this radius. */
    static int tiles(int radius) { return across(radius) * across(radius); }

    private static int across(int radius) { return (EDGE - 1 + 2 * radius) / EDGE + 1; }

    static long bytes(int tiles, int radius, int spacing) {
        long cells = (long) tiles * CELLS, around = 2L * spacing + 1;
        return 4096 + 4L * DIRECTORY + 16L * PRICED + 16 * cells + 28L * tiles + 13 * around * around
            + 4L * reserve(tiles, radius, NATIVE_BUDGET);
    }

    // With room for the whole panel the native proof must fit beside a flood of all its columns.
    private static int reserve(int tiles, int radius, int budget) {
        return tiles < tiles(radius) ? 0 : Math.min(tiles * CELLS, 2 * budget + 4);
    }

    ReliefScan(Ground ground, int spacing, int radius, int tiles, int budget, SolveControl control, BooleanSupplier late) {
        if (radius > MAX_RADIUS) throw new IllegalArgumentException("Relief panel radius " + radius);
        this.ground = ground;
        this.control = control;
        this.late = late;
        this.budget = budget;
        span = spacing;
        capacity = tiles;
        int cells = tiles * CELLS, around = 2 * spacing + 1;
        elevation = new float[cells];
        base = new float[cells];
        marks = new int[cells];
        frontier = new int[cells + reserve(tiles, radius, budget)];
        keys = new long[tiles];
        owner = new int[tiles];
        table = new int[Integer.highestOneBit(2 * tiles - 1) << 1];
        covered = new boolean[around * around];
        bound = new float[covered.length];
        list = new int[covered.length];
        found = new int[covered.length];
    }

    /**
     * Decides the panel whose first column is given. Without {@code proven} the first deep column below a material crest
     * asks for the dense panel, and its reason and exit are the answer. The site still settles with them when the native
     * surface is as deep below every such column: the dense panel would change nothing.
     */
    int decide(int x, int z, int radius, boolean proven) {
        open(x, z, radius);
        dry = flooding = false;
        reason = 0;
        test = proven ? Test.BOTH : Test.MATERIAL;
        return resume();
    }

    boolean paused() { return flooding; }

    int resume() {
        int answer = search();
        if (test == Test.MATERIAL && answer == DENSE && reason == 1) {
            exit = dry;
            Arrays.fill(covered, false);
            test = Test.NATIVE;
            answer = search();
        }
        if (test != Test.NATIVE || answer == PAUSED || answer == FULL) return answer;
        dry = exit;
        reason = 1;
        return answer == SETTLED ? SETTLED : DENSE;
    }

    void open(int x, int z, int radius) {
        tileX = x >> 4;
        tileZ = z >> 4;
        firstX = x & EDGE - 1;
        firstZ = z & EDGE - 1;
        lastX = firstX + 2 * radius;
        lastZ = firstZ + 2 * radius;
        middleX = firstX + radius;
        middleZ = firstZ + radius;
        around = Math.min(radius - 1, span);
        site++;
        held = 0;
        for (int row = 0; row <= lastZ >> 4; row++) Arrays.fill(directory, row << 7, (row << 7) + (lastX >> 4) + 1, -1);
        Arrays.fill(covered, false);
        Arrays.fill(bound, Float.NEGATIVE_INFINITY);
        left = budget;
    }

    private int search() {
        for (;;) {
            if (!flooding) {
                int low = -1;
                float lowest = 0;
                for (int z = middleZ - around; z <= middleZ + around; z++) {
                    for (int x = middleX - around; x <= middleX + around; x++) {
                        int k = z * ROW + x, p = fetch(k);
                        if (p < 0) return FULL;
                        if (elevation[p] < base[p] && !covered[near(k)] && (low < 0 || elevation[p] < lowest)) {
                            low = k;
                            lowest = elevation[p];
                        }
                    }
                }
                if (low < 0) return SETTLED;
                begin(low, lowest);
            }
            int answer = flood();
            if (answer == PAUSED) return PAUSED;
            flooding = false;
            if (answer == SETTLED) answer = judge();
            if (answer != SETTLED) return answer;
        }
    }

    private void begin(int low, float lowest) {
        flooding = true;
        mark = ++stamp;
        ceiling = lowest + 8;
        if (ceiling - lowest > 8) ceiling = Math.nextDown(ceiling);
        spill = ceiling;
        popped = prefix = size = 0;
        offer(low, mark);
    }

    // The extracted columns lie in reverse order at the end of the frontier.
    private int flood() {
        int mark = this.mark, popped = this.popped, from = popped, end = frontier.length;
        float spill = this.spill;
        boolean finite = true;
        while (size > 0) {
            if ((popped & 8191) == 0) {
                control.check();
                if (popped > from && late.getAsBoolean()) {
                    this.popped = popped;
                    this.spill = spill;
                    return PAUSED;
                }
            }
            int k = pop();
            float value = value(k);
            if (value > spill) {
                spill = value;
                prefix = popped;
            }
            frontier[end - ++popped] = k;
            finite = Float.isFinite(value);
            if (!finite || rim(k)) break;
            if (!offer(k - ROW, mark) || !offer(k - 1, mark) || !offer(k + 1, mark) || !offer(k + ROW, mark)) return FULL;
        }
        this.popped = popped;
        this.spill = spill;
        if (finite) dry = true;
        return SETTLED;
    }

    // A low with a path at most eight above it cannot be severe. If its escape L is higher, every column connected to
    // it strictly below L has exactly the same minimax label. The exit of that strict component is a neighbouring L
    // vertex. Test all such crests, including ties, before ruling out a material cause.
    private int judge() {
        int end = frontier.length;
        if (spill <= ceiling) {
            for (int j = end - popped; j < end; j++) if (inside(frontier[j])) cover(frontier[j]);
            // The search above has to run until the exit flag is set for good. After that its certificate also holds
            // for the lows around the anchor that connect to it below the ceiling, as none of them is lower.
            if (dry) spread(popped);
            return SETTLED;
        }
        // The popped suffix starts with all strict members, so the crests fit in front of it.
        int crests = 0, lows = 0;
        for (int j = end - prefix; j < end; j++) {
            int k = frontier[j];
            crests = crest(k - ROW, spill, mark, crests);
            crests = crest(k - 1, spill, mark, crests);
            crests = crest(k + 1, spill, mark, crests);
            crests = crest(k + ROW, spill, mark, crests);
            if (!inside(k)) continue;
            cover(k);
            int p = slot(k);
            if (elevation[p] < base[p] && spill - elevation[p] > 8) list[lows++] = k;
        }
        int priced = 0, comparisons = 0;
        for (int j = 0; j < lows; j++) {
            int k = list[j];
            float value = value(k);
            if (test == Test.NATIVE) {
                int answer = excess(k, spill - value, crests, end - prefix);
                if (answer != SETTLED) return answer;
                continue;
            }
            split(k);
            double lowSpline = change[0], lowFade = change[1];
            for (int i = 0; i < crests; i++) {
                if ((comparisons++ & 4095) == 0) control.check();
                if (i < priced) {
                    change[0] = spline[i];
                    change[1] = fade[i];
                } else {
                    split(frontier[i]);
                    if (i < PRICED) {
                        spline[i] = change[0];
                        fade[i] = change[1];
                        priced++;
                    }
                }
                double nativePart = base[slot(frontier[i])] - base[slot(k)];
                if (!ReliefPanel.caused(nativePart, change[0] - lowSpline, change[1] - lowFade, spill - value)) continue;
                if (test == Test.BOTH) {
                    int answer = excess(k, spill - value, crests, end - prefix);
                    if (answer == SETTLED) break;
                    if (answer == FULL) return FULL;
                }
                reason = 1;
                return DENSE;
            }
        }
        if (crests > 0) return SETTLED;
        reason = 2;
        return DENSE;
    }

    private void spread(int popped) {
        int n = 0;
        for (int j = frontier.length - popped; j < frontier.length; j++) if (inside(frontier[j])) list[n++] = frontier[j];
        for (int j = 0; j < n; j++) {
            int k = list[j];
            n = spread(k - ROW, n);
            n = spread(k - 1, n);
            n = spread(k + 1, n);
            n = spread(k + ROW, n);
        }
    }

    private int spread(int k, int n) {
        if (inside(k) && !covered[near(k)] && value(k) <= ceiling) {
            cover(k);
            list[n++] = k;
        }
        return n;
    }

    private int crest(int k, float spill, int mark, int n) {
        int p = slot(k);
        if (elevation[p] == spill && marks[p] == mark) {
            marks[p] = 0;
            frontier[n++] = k;
        }
        return n;
    }

    private void split(int k) {
        ground.change((tileX << 4) + k % ROW, (tileZ << 4) + k / ROW, base[slot(k)], change);
    }

    /**
     * Whether a column this deep is deeper than the native surface by more than the closed depth, as the labels of the
     * whole native panel would say. The test is monotone in the native height, so it holds exactly when columns that
     * pass it connect the low to an exit. The search grows that component from its lowest open column. When that one
     * fails at height K, no column found has an exit below K, which bounds later lows among them. Past the budget the
     * answer is {@link #DENSE} and the dense panel decides.
     */
    int excess(int k, float depth) {
        int p = fetch(k);
        return p < 0 ? FULL : excess(k, depth, 0, frontier.length);
    }

    /** The code of a column of the open panel, counted from its first row and column. */
    int code(int x, int z) { return (firstZ + z) * ROW + firstX + x; }

    // The heap lies in the frontier between the two bounds.
    private int excess(int low, float depth, int from, int end) {
        float bottom = base[slot(low)];
        if (!(depth > bound[near(low)] - bottom + SpillClosure.CLOSED_DEPTH)) return SETTLED;
        int mark = ++stamp, n = 0;
        size = from;
        if (!admit(low, mark, from, end)) return FULL;
        while (size > from) {
            if (left == 0) return DENSE;
            if ((--left & 8191) == 0) control.check();
            int k = lowest(from);
            float level = base[slot(k)];
            if (!(depth > level - bottom + SpillClosure.CLOSED_DEPTH)) {
                for (int j = 0; j < n; j++) bound[found[j]] = Math.max(bound[found[j]], level);
                return SETTLED;
            }
            if (inside(k)) found[n++] = near(k);
            if (!Float.isFinite(level) || rim(k)) return DENSE;
            if (!admit(k - ROW, mark, from, end) || !admit(k - 1, mark, from, end)
                    || !admit(k + 1, mark, from, end) || !admit(k + ROW, mark, from, end)) return FULL;
        }
        return DENSE;
    }

    private boolean admit(int k, int mark, int from, int end) {
        int p = fetch(k);
        if (p < 0) return false;
        if (marks[p] == mark) return true;
        if (size == end) return false;
        marks[p] = mark;
        int at = size++ - from;
        float value = base[p];
        while (at > 0) {
            int up = (at - 1) >>> 1, other = frontier[from + up];
            float level = base[slot(other)];
            if (!(value < level || value == level && k < other)) break;
            frontier[from + at] = other;
            at = up;
        }
        frontier[from + at] = k;
        return true;
    }

    private int lowest(int from) {
        int result = frontier[from], last = frontier[--size], count = size - from, at = 0;
        float value = base[slot(last)];
        while (2 * at + 1 < count) {
            int child = 2 * at + 1, next = frontier[from + child];
            float level = base[slot(next)];
            if (child + 1 < count) {
                int other = frontier[from + child + 1];
                float second = base[slot(other)];
                if (second < level || second == level && other < next) {
                    child++;
                    next = other;
                    level = second;
                }
            }
            if (!(level < value || level == value && next < last)) break;
            frontier[from + at] = next;
            at = child;
        }
        frontier[from + at] = last;
        return result;
    }

    private boolean offer(int k, int mark) {
        int p = fetch(k);
        if (p < 0) return false;
        if (marks[p] == mark) return true;
        marks[p] = mark;
        int at = size++;
        float value = Math.max(ceiling, elevation[p]);
        while (at > 0) {
            int up = (at - 1) >>> 1, other = frontier[up];
            float level = Math.max(ceiling, value(other));
            if (!(value < level || value == level && k < other)) break;
            frontier[at] = other;
            at = up;
        }
        frontier[at] = k;
        return true;
    }

    private int pop() {
        int result = frontier[0], last = frontier[--size], at = 0;
        float value = Math.max(ceiling, value(last));
        while (2 * at + 1 < size) {
            int child = 2 * at + 1, next = frontier[child];
            float level = Math.max(ceiling, value(next));
            if (child + 1 < size) {
                int other = frontier[child + 1];
                float second = Math.max(ceiling, value(other));
                if (second < level || second == level && other < next) {
                    child++;
                    next = other;
                    level = second;
                }
            }
            if (!(level < value || level == value && next < last)) break;
            frontier[at] = next;
            at = child;
        }
        frontier[at] = last;
        return result;
    }

    private boolean rim(int k) {
        int x = k % ROW, z = k / ROW;
        return x == firstX || x == lastX || z == firstZ || z == lastZ;
    }

    private boolean inside(int k) {
        return Math.abs(k % ROW - middleX) <= span && Math.abs(k / ROW - middleZ) <= span;
    }

    private int near(int k) { return (k / ROW - middleZ + span) * (2 * span + 1) + k % ROW - middleX + span; }

    private void cover(int k) { covered[near(k)] = true; }

    private float value(int k) { return elevation[slot(k)]; }

    // Only for columns whose tile the site already holds.
    private int slot(int k) { return directory[k >> 15 << 7 | k >> 4 & 127] + (k >> 7 & 0xF0 | k & 15); }

    private int fetch(int k) {
        int entry = k >> 15 << 7 | k >> 4 & 127, start = directory[entry];
        if (start < 0 && (start = hold(entry)) < 0) return -1;
        return start + (k >> 7 & 0xF0 | k & 15);
    }

    private int hold(int entry) {
        int x = tileX + (entry & 127), z = tileZ + (entry >> 7);
        long key = (long) z << 32 | Integer.toUnsignedLong(x);
        int at = find(key), tile = table[at] - 1;
        if (tile < 0) {
            if (held == capacity) return -1;
            if (used < capacity) tile = used++;
            else {
                // Round and round, over the tiles this site does not hold.
                while (owner[hand] == site) hand = hand + 1 == capacity ? 0 : hand + 1;
                tile = hand;
                hand = hand + 1 == capacity ? 0 : hand + 1;
                remove(find(keys[tile]));
                at = find(key);
            }
            keys[tile] = key;
            table[at] = tile + 1;
            owner[tile] = site;
            Arrays.fill(marks, tile * CELLS, tile * CELLS + CELLS, 0);
            ground.load(x << 4, z << 4, base, elevation, tile * CELLS);
            held++;
        } else if (owner[tile] != site) {
            owner[tile] = site;
            held++;
        }
        return directory[entry] = tile * CELLS;
    }

    private int home(long key) {
        long mixed = key * 0x9e3779b97f4a7c15L;
        return (int) (mixed >>> 40) & table.length - 1;
    }

    private int find(long key) {
        int at = home(key);
        while (table[at] != 0 && keys[table[at] - 1] != key) at = at + 1 & table.length - 1;
        return at;
    }

    // Close the gap, so that every remaining entry stays reachable from its home.
    private void remove(int gap) {
        for (int at = gap + 1 & table.length - 1; table[at] != 0; at = at + 1 & table.length - 1) {
            int home = home(keys[table[at] - 1]);
            if ((at - home & table.length - 1) < (at - gap & table.length - 1)) continue;
            table[gap] = table[at];
            gap = at;
        }
        table[gap] = 0;
    }
}
