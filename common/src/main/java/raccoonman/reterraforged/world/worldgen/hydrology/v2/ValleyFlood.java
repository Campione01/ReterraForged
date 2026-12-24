package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

// Reverse D4 minimax flood. At first admission the smallest available predecessor
// has already been extracted, so no decrease-key operation is needed.
final class ValleyFlood {
    final int edge;
    final float[] level, trial;
    final int[] heap, outlet, end;
    private final SolveControl control;
    private int count;

    ValleyFlood(int edge) {
        this(edge, SolveControl.NONE);
    }

    ValleyFlood(int edge, SolveControl control) {
        this(edge, control, true, true);
    }

    /** Without the end array only {@link #levels}, {@link #depths(float[], float[])}, {@link #seedEnds} with
     * {@link #finiteEnd} and {@link #crest} on a whole panel work. */
    static ValleyFlood withoutEnds(int edge, SolveControl control) { return new ValleyFlood(edge, control, true, false); }

    /** Without the trial array only {@link #levels}, {@link #keepDepths}, {@link #discover} and {@link #crest} work. */
    static ValleyFlood withoutTrial(int edge, SolveControl control) { return new ValleyFlood(edge, control, false, true); }

    private ValleyFlood(int edge, SolveControl control, boolean trials, boolean ends) {
        this.edge = edge;
        this.control = control;
        level = new float[edge * edge];
        trial = trials ? new float[level.length] : null;
        heap = new int[level.length];
        outlet = new int[level.length];
        end = ends ? new int[level.length] : null;
        surfacePass = new JointRaster(level, outlet);
        rawPass = trials ? new JointRaster(trial, ends ? end : heap) : null;
    }

    // Only the escape levels are needed for depth tests. The raster passes
    // establish feasible paths from the rim. A FIFO relaxes every edge still
    // able to lower a label, to convergence. Labels are input heights, with
    // no arithmetic or epsilon. Recover tied crests and ends separately.
    private final JointRaster surfacePass;
    private final JointRaster rawPass;

    void levels(float[] ground) {
        surfacePass.run(ground);
    }

    /**
     * The levels of a part of the panel, for {@link #crest} with the same seeds. The cells ascend, and the complement
     * stands for a seed, which keeps its own height. All others have their four neighbours in the part.
     */
    void levels(float[] ground, int[] cells, int count) {
        Arrays.fill(outlet, -2);
        surfacePass.part(ground, cells, count);
    }

    /** Native escape depth of every cell. Shares no array with {@link #levels}, so two lanes may run the two at once. */
    void depths(float[] raw, float[] natural) {
        rawPass.run(raw);
        for (int k = 0; k < raw.length; k++) natural[k] = trial[k] - raw[k];
    }

    /** Native escape depth of every cell, for {@link #keptDepth} until the next {@link #discover}. Overwrites the levels. */
    void keepDepths(float[] raw) {
        levels(raw);
        for (int k = 0; k < raw.length; k++) {
            if ((k & 4095) == 0) control.check();
            end[k] = Float.floatToRawIntBits(level[k] - raw[k]);
        }
    }

    float keptDepth(int k) { return Float.intBitsToFloat(end[k]); }

    private final class JointRaster {
        final float[] level;
        final int[] outlet;
        private int first, last;

        JointRaster(float[] levels, int[] queue) {
            this.level = levels;
            this.outlet = queue;
        }

        void run(float[] ground) {
            int size = level.length;
            first = last = -1;
            Arrays.fill(outlet, -1);
            System.arraycopy(ground, 0, level, 0, size);
            int forward = 0;
            for (int row = edge; row < size - edge; row += edge) {
                for (int k = row + 1; k < row + edge - 1; k++) {
                    if ((forward++ & 4095) == 0) control.check();
                    float g = ground[k];
                    if (Float.isFinite(g)) level[k] = Math.max(g, Math.min(level[k - 1], level[k - edge]));
                }
            }
            int backward = 0;
            for (int row = size - 2 * edge; row > 0; row -= edge) {
                for (int k = row + edge - 2; k > row; k--) {
                    if ((backward++ & 4095) == 0) control.check();
                    open(k, ground);
                }
            }
            relax(ground);
        }

        void part(float[] ground, int[] cells, int count) {
            first = last = -1;
            for (int j = 0; j < count; j++) {
                if ((j & 4095) == 0) control.check();
                int k = cells[j];
                if (k < 0) {
                    k = ~k;
                    level[k] = ground[k];
                } else level[k] = Math.max(ground[k], Math.min(level[k - 1], level[k - edge]));
                outlet[k] = -1;
            }
            for (int j = count - 1; j >= 0; j--) {
                if ((j & 4095) == 0) control.check();
                if (cells[j] >= 0) open(cells[j], ground);
            }
            relax(ground);
        }

        // Lets a cell drain to its later neighbours. It waits in the queue when they in turn may drain through it.
        private void open(int k, float[] ground) {
            float g = ground[k];
            if (!(level[k] > g)) return;
            float back = Math.min(level[k + 1], level[k + edge]);
            if (back >= level[k]) return;
            float value = Math.max(g, back);
            level[k] = value;
            if (canLower(k + 1, value, ground) || canLower(k + edge, value, ground)) enqueue(k);
        }

        private void relax(float[] ground) {
            int relaxations = 0;
            while (first >= 0) {
                if ((relaxations++ & 4095) == 0) control.check();
                int k = first;
                first = outlet[k];
                outlet[k] = -1;
                float value = level[k];
                lower(k - edge, value, ground);
                lower(k - 1, value, ground);
                lower(k + 1, value, ground);
                lower(k + edge, value, ground);
            }
        }

        private boolean canLower(int k, float value, float[] ground) {
            return value < level[k] && ground[k] < level[k];
        }

        private void lower(int k, float value, float[] ground) {
            if (canLower(k, value, ground)) {
                level[k] = Math.max(ground[k], value);
                if (outlet[k] == -1) enqueue(k);
            }
        }

        private void enqueue(int k) {
            if (first < 0) first = k;
            else outlet[last] = k;
            last = k;
            outlet[k] = -2;
        }

    }

    // Discovery needs the canonical end as well as the crest. Removing
    // vertices strictly above the bound leaves the lower heap prefix
    // unchanged, including admissions of ties from earlier neighbours.
    void discover(float[] ground, float limit) {
        count = 0;
        int firstWet = ground.length, lastWet = -1;
        for (int k = 0; k < ground.length; k++) {
            if ((k & 4095) == 0) control.check();
            float g = ground[k];
            if (g == Float.NEGATIVE_INFINITY) {
                // These are all seeds and precede every dry extraction.
                level[k] = g;
                end[k] = outlet[k] = k;
                firstWet = Math.min(firstWet, k);
                lastWet = k;
            } else if (g > limit) outlet[k] = -2;
            else {
                outlet[k] = -1;
                if (k < edge || k >= ground.length - edge || k % edge == 0
                        || k % edge == edge - 1 || !Float.isFinite(g)) offer(k, k, ground);
            }
        }
        for (int k = firstWet; k <= lastWet; k++) {
            if (((k - firstWet) & 4095) == 0) control.check();
            if (ground[k] == Float.NEGATIVE_INFINITY) neighbours(k, ground);
        }
        drain(ground);
    }

    // At the first extraction at L, every seed at L and every L cell
    // with a lower-labelled neighbour is already queued. No other L
    // cell can have entered. Disconnected plateaus at L cannot change
    // each other's order; higher levels cannot feed a path at L.
    // Recreate only this plateau, using the original index tie-break.
    // Without seeds the levels are those of the whole panel, which
    // drains at its rim and at every column without a height.
    int crest(int low, float[] ground, BitSet seeds) {
        if (outlet[low] >= 0) return outlet[low];
        float spill = level[low];
        int n = enlist(low, spill, 0);
        int high = -1;
        for (int p = 0; p < n; p++) {
            if ((p & 4095) == 0) control.check();
            int k = heap[p];
            if (ground[k] == spill) high = high == -1 ? k : -2;
            if (k >= edge) n = enlist(k - edge, spill, n);
            if (k % edge > 0) n = enlist(k - 1, spill, n);
            if (k % edge < edge - 1) n = enlist(k + 1, spill, n);
            if (k + edge < level.length) n = enlist(k + edge, spill, n);
        }
        if (high >= 0) {
            for (int j = 0; j < n; j++) {
                if ((j & 4095) == 0) control.check();
                outlet[heap[j]] = high;
            }
            return high;
        }

        // The ordered seed heap never overwrites an unread member.
        count = 0;
        for (int j = 0; j < n; j++) {
            if ((j & 4095) == 0) control.check();
            int k = heap[j];
            boolean seed = seeds == null ? k < edge || k >= level.length - edge
                || k % edge == 0 || k % edge == edge - 1 || !Float.isFinite(ground[k])
                : seeds.get(k);
            if (seed || (k >= edge && earlierLevel(k - edge, spill))
                    || (k % edge > 0 && earlierLevel(k - 1, spill))
                    || (k % edge < edge - 1 && earlierLevel(k + 1, spill))
                    || (k + edge < level.length && earlierLevel(k + edge, spill))) {
                outlet[k] = k;
                push(k);
            }
        }
        int pops = 0;
        while (count > 0) {
            if ((pops++ & 4095) == 0) control.check();
            int k = pop();
            if (k >= edge) transmit(k - edge, k, ground);
            if (k % edge > 0) transmit(k - 1, k, ground);
            if (k % edge < edge - 1) transmit(k + 1, k, ground);
            if (k + edge < level.length) transmit(k + edge, k, ground);
        }
        return outlet[low];
    }

    private int enlist(int k, float spill, int n) {
        if (outlet[k] == -1 && level[k] == spill) {
            outlet[k] = -3;
            heap[n++] = k;
        }
        return n;
    }

    private boolean earlierLevel(int k, float spill) {
        return outlet[k] != -2 && level[k] < spill;
    }

    private void transmit(int k, int parent, float[] ground) {
        if (outlet[k] == -3) {
            outlet[k] = ground[k] >= level[parent] ? k : outlet[parent];
            push(k);
        }
    }

    void compute(float[] ground) {
        count = 0;
        Arrays.fill(outlet, -1);
        for (int k = 0; k < ground.length; k++) {
            if ((k & 4095) == 0) control.check();
            if (k < edge || k >= ground.length - edge || k % edge == 0
                    || k % edge == edge - 1 || !Float.isFinite(ground[k])) {
                offer(k, k, ground);
            }
        }
        drain(ground);
    }

    /** Starts the search of {@link #finiteEnd} on labelled ground. */
    void seedEnds(float[] ground) {
        count = 0;
        Arrays.fill(outlet, -1);
        for (int k = 0; k < ground.length; k++) {
            if ((k & 4095) == 0) control.check();
            if (k < edge || k >= ground.length - edge || k % edge == 0
                    || k % edge == edge - 1 || !Float.isFinite(ground[k])) {
                outlet[k] = k;
                push(k);
            }
        }
    }

    /**
     * Whether one of the cells drains to a finite end: 1 or 0, or -1 when more than {@code most} cells have to be
     * visited, then call again. With the levels known, the extraction order of {@link #compute} is known too, so these
     * are the ends it assigns. The last call leaves every outlet unresolved for {@link #crest}.
     */
    int finiteEnd(float[] ground, BitSet cells, int most) {
        int open = 0;
        for (int k = cells.nextSetBit(0); k >= 0; k = cells.nextSetBit(k + 1)) if (outlet[k] == -1) open++;
        boolean finite = false;
        for (int pops = 0; count > 0 && open > 0 && !finite; pops++) {
            if ((pops & 4095) == 0) control.check();
            if (pops == most) return -1;
            int k = pop();
            for (int side = 0; side < 4; side++) {
                int n = side == 0 ? k - edge : side == 1 ? k - 1 : side == 2 ? k + 1 : k + edge;
                if (n < 0 || n >= ground.length || side == 1 && k % edge == 0 || side == 2 && n % edge == 0
                        || outlet[n] != -1) continue;
                outlet[n] = outlet[k];
                push(n);
                if (!cells.get(n)) continue;
                open--;
                finite |= Float.isFinite(ground[outlet[k]]);
            }
        }
        Arrays.fill(outlet, -1);
        return finite ? 1 : 0;
    }

    private void drain(float[] ground) {
        int pops = 0;
        while (count > 0) {
            if ((pops++ & 4095) == 0) control.check();
            neighbours(pop(), ground);
        }
    }

    private void neighbours(int k, float[] ground) {
        if (k >= edge) offer(k - edge, k, ground);
        if (k % edge > 0) offer(k - 1, k, ground);
        if (k % edge < edge - 1) offer(k + 1, k, ground);
        if (k + edge < ground.length) offer(k + edge, k, ground);
    }

    boolean truncated(float[] ground, int low) {
        return ground[end[low]] > ground[low];
    }

    private void offer(int k, int parent, float[] ground) {
        if (outlet[k] != -1) return;
        end[k] = k == parent ? k : end[parent];
        if (k == parent || ground[k] >= level[parent]) {
            level[k] = ground[k];
            outlet[k] = k;
        } else {
            level[k] = level[parent];
            outlet[k] = outlet[parent];
        }
        push(k);
    }

    private void push(int k) {
        int at = count++;
        while (at > 0) {
            int up = (at - 1) >>> 1;
            if (!before(k, heap[up])) break;
            heap[at] = heap[up];
            at = up;
        }
        heap[at] = k;
    }

    private boolean before(int a, int b) {
        return level[a] < level[b] || level[a] == level[b] && a < b;
    }

    private int pop() {
        int result = heap[0], last = heap[--count], at = 0;
        while (2 * at + 1 < count) {
            int child = 2 * at + 1;
            if (child + 1 < count && before(heap[child + 1], heap[child])) child++;
            if (!before(heap[child], last)) break;
            heap[at] = heap[child];
            at = child;
        }
        heap[at] = last;
        return result;
    }
}
