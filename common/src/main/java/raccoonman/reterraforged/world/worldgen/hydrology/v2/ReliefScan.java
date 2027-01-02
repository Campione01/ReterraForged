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
    private static final int ROW = 1 << 11, CODE = ROW * ROW - 1;
    private static final int DIRECTORY = across(MAX_RADIUS) << 7;
    private static final int PRICED = 4096;

    /** The surface one lane reads. Its coordinates are blocks from an origin whose tiles lie inside the world's pages. */
    interface Ground {
        /** Fills one tile, row by row from the offset: the native and the composed height, or negative infinity in both. */
        void load(int x, int z, float[] base, float[] surface, int offset);

        /** The change of a finite column in blocks: the spline without its fade, and the part the fade takes. */
        void change(int x, int z, float base, double[] splineAndFade);
    }

    interface SplitGround extends Ground {
        /** May a path take this tile in smaller rectangles? */
        boolean divides(int x, int z);

        /** Fills a rectangle with the same row stride as a full tile. */
        void part(int x, int z, int width, int height, float[] base, float[] surface, int offset);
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
    // For each line of a tile sixteen bits for the columns the flood has seen, above them as many for those that wait.
    // Between searches the upper ones stand for columns with a known way out instead.
    private final int[] marks;
    private boolean ways;
    private static final int WAITS = 1 << 16;
    // For each row of the panel the tiles with a waiting column. No row above the top has one.
    private final long[] waiting = new long[4 * (MAX_RADIUS + EDGE)];
    private int top;
    // The rows the flood has seen.
    private int above = ROW, below;
    // The columns above the ceiling, lowest first, each with its code. The crests lie at the far end. A search keeps the
    // columns it has seen here, each above it with the place after the next one of the same distance.
    private final long[] heap;
    private int size, crests;
    // For each distance from the anchor the place after the last column that waits there. None is farther than the outmost.
    private final int[] rings = new int[MAX_RADIUS + 1];
    private int outmost, open;
    // Tiles by absolute position. The table is open addressing with tile + 1, at most half full.
    private final long[] keys;
    // A tile carries its subdivision across sites. NaN in its native plane means unread; an outlet is -infinity.
    private static final int PENDING = 15;
    private final int[] owner, table;
    private final int[] directory = new int[DIRECTORY];
    private int used, held, hand, site;
    private int tileX, tileZ, firstX, firstZ, lastX, lastZ, middleX, middleZ, around;
    // Around the anchor only: covered columns, native bounds, and lists of codes.
    private final boolean[] covered;
    private final float[] bound;
    private final int[] list, found;
    private int left;
    private Test test;
    private boolean exits, exit;
    // The search or the flood of the present low, which a pause interrupts: its columns around the anchor so far, how many
    // of them lie below the last crest, and the exits it has seen.
    private boolean seeking, flooding;
    private int start, popped, inner, strict;
    private float ceiling, spill;
    private final double[] change = new double[2], spline = new double[PRICED], fade = new double[PRICED];

    /** Tiles that hold any panel of this radius. */
    static int tiles(int radius) { return across(radius) * across(radius); }

    private static int across(int radius) { return (EDGE - 1 + 2 * radius) / EDGE + 1; }

    static long bytes(int tiles, int radius, int spacing) {
        long cells = (long) tiles * CELLS, around = 2L * spacing + 1;
        return 4096 + 4L * DIRECTORY + 16L * PRICED + 36L * (MAX_RADIUS + EDGE) + 16 * cells + 92L * tiles
            + 13 * around * around + 8L * reserve(tiles, radius, NATIVE_BUDGET);
    }

    // Of n columns at most two thirds are crests of ground among them, and these and the heap hold at most four thirds.
    // With room for the whole panel both must fit, and then a native proof beside the crests.
    private static int reserve(int tiles, int radius, int budget) {
        int cells = tiles * CELLS;
        return tiles < tiles(radius) ? 0 : Math.max(cells / 3, Math.min(cells, 2 * budget + 4) - cells / 3) + 4;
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
        marks = new int[tiles * EDGE];
        heap = new long[cells + reserve(tiles, radius, budget)];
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
     * surface is as deep below every such column: the dense panel would change nothing. Without {@code exits}
     * {@link #dry} may miss an exit. Then one flood settles most sites.
     */
    int decide(int x, int z, int radius, boolean proven, boolean exits) {
        open(x, z, radius);
        dry = seeking = flooding = false;
        this.exits = exits;
        reason = 0;
        test = proven ? Test.BOTH : Test.MATERIAL;
        return resume();
    }

    boolean paused() { return seeking || flooding; }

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
        forget();
        tileX = x >> 4;
        tileZ = z >> 4;
        firstX = x & EDGE - 1;
        firstZ = z & EDGE - 1;
        lastX = firstX + 2 * radius;
        lastZ = firstZ + 2 * radius;
        middleX = firstX + radius;
        middleZ = firstZ + radius;
        around = Math.min(radius - 1, span);
        site += PENDING + 1;
        held = crests = 0;
        for (int row = 0; row <= lastZ >> 4; row++) Arrays.fill(directory, row << 7, (row << 7) + (lastX >> 4) + 1, -1);
        Arrays.fill(covered, false);
        Arrays.fill(bound, Float.NEGATIVE_INFINITY);
        left = budget;
    }

    private int search() {
        for (;;) {
            if (!paused()) {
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
                start = low;
                ceiling = lowest + 8;
                if (ceiling - lowest > 8) ceiling = Math.nextDown(ceiling);
                // Which way out comes first counts only while the exit flag is open.
                if (dry || !exits || test == Test.NATIVE) aim();
                else begin();
            }
            if (seeking) {
                int answer = seek();
                if (answer == PAUSED) return PAUSED;
                seeking = false;
                if (answer == FULL) return FULL;
                if (answer == SETTLED) {
                    settle();
                    continue;
                }
                begin();
            }
            int answer = flood();
            if (answer == PAUSED) return PAUSED;
            flooding = false;
            if (answer == SETTLED) answer = judge();
            if (answer != SETTLED) return answer;
        }
    }

    private void aim() {
        seeking = true;
        if (!ways) forget();
        ways = true;
        popped = inner = size = open = outmost = 0;
        Arrays.fill(rings, 0);
    }

    // Looks for any way out at or below the ceiling, always from the column farthest from the anchor. It is SETTLED with
    // the first one, and DENSE without any.
    private int seek() {
        int first = popped == 0 ? reach(start) : DENSE;
        if (first != DENSE) return first;
        for (int from = popped; open > 0; popped++) {
            if ((popped & 8191) == 0) {
                control.check();
                if (popped > from && late.getAsBoolean()) return PAUSED;
            }
            while (rings[outmost] == 0) outmost--;
            long next = heap[rings[outmost] - 1];
            int k = (int) next;
            // Only seek() can take any witness. Follow the outward link first, leaving the
            // other three on the stack for a dead end. The ordered flood still decides ties.
            int dx = k % ROW - middleX, dz = k / ROW - middleZ;
            int direction = Math.abs(dx) > Math.abs(dz) ? (dx < 0 ? -1 : 1) : (dz < 0 ? -ROW : ROW);
            int previous = outmost;
            int ahead = reach(k + direction);
            if (ahead != DENSE) return ahead;
            if (outmost > previous) continue;
            rings[outmost] = (int) (next >> 32);
            open--;
            for (int side = 0; side < 4; side++) {
                int step = side == 0 ? -ROW : side == 1 ? -1 : side == 2 ? 1 : ROW;
                if (step == direction) continue;
                int answer = reach(k + step);
                if (answer != DENSE) return answer;
            }
        }
        return DENSE;
    }

    // SETTLED for a way out, or a column that is known to have one below an earlier and so no higher ceiling.
    private int reach(int k) {
        int p = fetch(k);
        if (p < 0) return FULL;
        int bit = 1 << (p & 15), known = marks[p >> 4];
        if ((known & bit * WAITS) != 0) return SETTLED;
        if ((known & bit) != 0 || elevation[p] > ceiling) return DENSE;
        saw(k, p, bit);
        if (inside(k)) list[inner++] = k;
        int away = Math.max(Math.abs(k % ROW - middleX), Math.abs(k / ROW - middleZ));
        heap[size++] = (long) rings[away] << 32 | k;
        rings[away] = size;
        outmost = Math.max(outmost, away);
        open++;
        return rim(k) || !Float.isFinite(elevation[p]) ? SETTLED : DENSE;
    }

    // No column a search has seen is lower than its low, so none lies more than eight below the way out.
    private void settle() {
        for (int j = 0; j < size; j++) {
            int p = slot((int) heap[j]);
            marks[p >> 4] |= (1 << (p & 15)) * WAITS;
        }
        size = 0;
        if (inner == 0) list[inner++] = start;
        for (int j = 0; j < inner; j++) cover(list[j]);
        spread(inner);
    }

    private void begin() {
        flooding = true;
        spill = ceiling;
        forget();
        ways = false;
        top = start / ROW;
        popped = inner = strict = size = crests = 0;
        offer(start);
    }

    // All that the last flood or proof of this site has left behind.
    private void forget() {
        if (above > below) return;
        Arrays.fill(waiting, 2 * above, 2 * below + 2, 0);
        for (int row = above >> 4; row <= below >> 4; row++) {
            for (int entry = row << 7; entry <= (row << 7) + (lastX >> 4); entry++) {
                int line = directory[entry] >> 4;
                if (line >= 0) Arrays.fill(marks, line, line + EDGE, 0);
            }
        }
        above = ROW;
        below = 0;
    }

    // Columns at the ceiling or below leave in the order of the panel and before all others. Those leave by height, and
    // in the order of the panel at one height.
    private int flood() {
        for (int from = popped; ; ) {
            if ((popped & 8191) == 0) {
                control.check();
                if (popped > from && late.getAsBoolean()) return PAUSED;
            }
            while (top <= below && (waiting[2 * top] | waiting[2 * top + 1]) == 0) top++;
            int k;
            if (top <= below) {
                k = first();
                // Only the first column below the ceiling can advance. Defer the heights beside
                // a narrow escape until their turn. Before the heap can rise every waiting
                // column has been priced, so it still contains every tied crest.
                float level = elevation[fetch(k)];
                if (level > ceiling) {
                    if (!push(k, level)) return FULL;
                    continue;
                }
            } else {
                long next = pop();
                k = (int) next & CODE;
                float value = height(next);
                if (value > spill) {
                    spill = value;
                    strict = inner;
                    if (!rise(next)) return FULL;
                }
            }
            popped++;
            if (inside(k)) list[inner++] = k;
            if (rim(k) || !Float.isFinite(value(k))) {
                if (Float.isFinite(value(k))) dry = true;
                return SETTLED;
            }
            if (!offer(k - ROW) || !offer(k - 1) || !offer(k + 1) || !offer(k + ROW)) return FULL;
        }
    }

    // Takes the first waiting column of the top row.
    private int first() {
        int word = waiting[2 * top] != 0 ? 2 * top : 2 * top + 1;
        int tile = (word & 1) << 6 | Long.numberOfTrailingZeros(waiting[word]);
        int line = (directory[top >> 4 << 7 | tile] >> 4) + (top & 15), columns = marks[line] >>> 16;
        marks[line] ^= Integer.lowestOneBit(columns) << 16;
        if ((columns & columns - 1) == 0) waiting[word] &= waiting[word] - 1;
        return top * ROW + (tile << 4) + Integer.numberOfTrailingZeros(columns);
    }

    // Before the flood goes on from a higher column, all others of that height it has seen lie beside the ground below,
    // like this one. So they are the crests, unless it rises again.
    private boolean rise(long crest) {
        long height = crest >> 32;
        int end = heap.length - 1;
        // Places in the heap at first. This one stands above its root.
        heap[end] = -1;
        for (int j = end; j >= end; j--) {
            int at = (int) heap[j];
            for (int child = Math.max(0, 2 * at + 1); child < Math.min(size, 2 * at + 3); child++) {
                if (heap[child] >> 32 != height) continue;
                if (end == size) return false;
                heap[--end] = child;
            }
            heap[j] = at < 0 ? crest : heap[at];
        }
        crests = heap.length - end;
        return true;
    }

    private int crest(int i) { return (int) heap[heap.length - 1 - i] & CODE; }

    // A low with a path at most eight above it cannot be severe. If its escape L is higher, every column connected to
    // it strictly below L has exactly the same minimax label. The exit of that strict component is a neighbouring L
    // vertex. Test all such crests, including ties, before ruling out a material cause.
    private int judge() {
        if (spill <= ceiling) {
            for (int j = 0; j < inner; j++) cover(list[j]);
            // The search above has to run until the exit flag is set for good. After that its certificate also holds
            // for the lows around the anchor that connect to it below the ceiling, as none of them is lower.
            if (dry) spread(inner);
            return SETTLED;
        }
        int lows = 0;
        for (int j = 0; j < strict; j++) {
            int k = list[j];
            cover(k);
            int p = slot(k);
            if (elevation[p] < base[p] && spill - elevation[p] > 8) list[lows++] = k;
        }
        int priced = 0, comparisons = 0;
        for (int j = 0; j < lows; j++) {
            int k = list[j];
            float value = value(k);
            if (test == Test.NATIVE) {
                int answer = excess(k, spill - value);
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
                    split(crest(i));
                    if (i < PRICED) {
                        spline[i] = change[0];
                        fade[i] = change[1];
                        priced++;
                    }
                }
                double nativePart = base[slot(crest(i))] - base[slot(k)];
                if (!ReliefPanel.caused(nativePart, change[0] - lowSpline, change[1] - lowFade, spill - value)) continue;
                if (test == Test.BOTH) {
                    int answer = excess(k, spill - value);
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

    private void spread(int n) {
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

    private void split(int k) {
        ground.change((tileX << 4) + k % ROW, (tileZ << 4) + k / ROW, base[slot(k)], change);
    }

    /**
     * Whether a column this deep is deeper than the native surface by more than the closed depth, as the labels of the
     * whole native panel would say. The test is monotone in the native height, so it holds exactly when columns that
     * pass it connect the low to an exit. The search grows that component from its lowest open column. When that one
     * fails at height K, no column found has an exit below K, which bounds later lows among them. Past the budget the
     * answer is {@link #DENSE} and the dense panel decides. What the flood has seen is lost, its crests are not.
     */
    int excess(int low, float depth) {
        int first = fetch(low);
        if (first < 0) return FULL;
        float bottom = base[first];
        if (!(depth > bound[near(low)] - bottom + SpillClosure.CLOSED_DEPTH)) return SETTLED;
        forget();
        ways = false;
        size = 0;
        int n = 0;
        if (!admit(low)) return FULL;
        while (size > 0) {
            if (left == 0) return DENSE;
            if ((--left & 8191) == 0) control.check();
            int k = (int) pop() & CODE;
            float level = base[slot(k)];
            if (!(depth > level - bottom + SpillClosure.CLOSED_DEPTH)) {
                for (int j = 0; j < n; j++) bound[found[j]] = Math.max(bound[found[j]], level);
                return SETTLED;
            }
            if (inside(k)) found[n++] = near(k);
            if (!Float.isFinite(level) || rim(k)) return DENSE;
            if (!admit(k - ROW) || !admit(k - 1) || !admit(k + 1) || !admit(k + ROW)) return FULL;
        }
        return DENSE;
    }

    /** The code of a column of the open panel, counted from its first row and column. */
    int code(int x, int z) { return (firstZ + z) * ROW + firstX + x; }

    private boolean admit(int k) {
        int p = fetch(k);
        if (p < 0) return false;
        int bit = 1 << (p & 15);
        if ((marks[p >> 4] & bit) != 0) return true;
        saw(k, p, bit);
        return push(k, base[p]);
    }

    private boolean offer(int k) {
        int entry = k >> 15 << 7 | k >> 4 & 127;
        if (directory[entry] < 0 && hold(entry) < 0) return false;
        int p = slot(k);
        int bit = 1 << (p & 15);
        if ((marks[p >> 4] & bit) != 0) return true;
        saw(k, p, bit | bit * WAITS);
        int row = k / ROW;
        waiting[2 * row + (k >> 10 & 1)] |= 1L << (k >> 4);
        if (row < top) top = row;
        return true;
    }

    private void saw(int k, int p, int bits) {
        marks[p >> 4] |= bits;
        above = Math.min(above, k / ROW);
        below = Math.max(below, k / ROW);
    }

    // Compares like the height and then the code. The two zeros are one height.
    private boolean push(int k, float height) {
        if (size == heap.length - crests) return false;
        long value = (long) ValleyFlood.order(height + 0f) << 32 | k;
        int at = size++;
        while (at > 0) {
            int up = (at - 1) >>> 1;
            if (heap[up] <= value) break;
            heap[at] = heap[up];
            at = up;
        }
        heap[at] = value;
        return true;
    }

    private static float height(long entry) { return ValleyFlood.height((int) (entry >> 32)); }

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
    private int slot(int k) { return (directory[k >> 15 << 7 | k >> 4 & 127] & ~PENDING) + (k >> 7 & 0xF0 | k & 15); }

    private static final int ROWS = 1, COLUMNS = 2, QUARTER = 4;

    private int fetch(int k) {
        int entry = k >> 15 << 7 | k >> 4 & 127, start = directory[entry];
        if (start < 0 && (start = hold(entry)) < 0) return -1;
        int p = (start & ~PENDING) + (k >> 7 & 0xF0 | k & 15);
        int shape = start & PENDING;
        if (shape != 0 && Float.isNaN(base[p])) {
            int width = shape == COLUMNS ? 1 : 8, height = shape == ROWS ? 1 : 8;
            int x = k & (EDGE - width), z = k / ROW & (EDGE - height);
            ((SplitGround) ground).part(((tileX + (entry & 127)) << 4) + x, ((tileZ + (entry >> 7)) << 4) + z,
                width, height, base, elevation, (start & ~PENDING) + z * EDGE + x);
        }
        return p;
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
                while ((owner[hand] & ~PENDING) == site) hand = hand + 1 == capacity ? 0 : hand + 1;
                tile = hand;
                hand = hand + 1 == capacity ? 0 : hand + 1;
                remove(find(keys[tile]));
                at = find(key);
            }
            keys[tile] = key;
            table[at] = tile + 1;
            owner[tile] = site;
            // A straight escape needs one strip. Once several columns have been visited
            // per step outwards, take the wider batches of a flood.
            if ((seeking || flooding) && ground instanceof SplitGround split && split.divides(x << 4, z << 4)) {
                int dx = Math.abs((entry & 127) * EDGE + EDGE / 2 - middleX);
                int dz = Math.abs((entry >> 7) * EDGE + EDGE / 2 - middleZ);
                int reach = Math.max(dx, dz);
                if (seeking && popped <= 4 * reach) owner[tile] |= dx > dz ? ROWS : COLUMNS;
                else owner[tile] |= flooding && dz >= dx && popped <= 2 * dz ? COLUMNS : QUARTER;
                Arrays.fill(base, tile * CELLS, (tile + 1) * CELLS, Float.NaN);
            } else ground.load(x << 4, z << 4, base, elevation, tile * CELLS);
            held++;
        } else if ((owner[tile] & ~PENDING) != site) {
            owner[tile] = site | (owner[tile] & PENDING);
            held++;
        }
        return directory[entry] = tile * CELLS | (owner[tile] & PENDING);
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
