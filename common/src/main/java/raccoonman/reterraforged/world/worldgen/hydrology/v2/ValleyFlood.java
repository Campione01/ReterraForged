package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

// Reverse D4 minimax flood. At first admission the smallest available predecessor
// has already been extracted, so no decrease-key operation is needed.
final class ValleyFlood {
    final int edge;
    final float[] level;
    final int[] heap, outlet, end;
    private final SolveControl control;
    private int count;

    ValleyFlood(int edge) {
        this(edge, SolveControl.NONE);
    }

    ValleyFlood(int edge, SolveControl control) {
        this(edge, control, true);
    }

    /**
     * Without the end array only {@link #levels}, {@link #finiteEnd} and {@link #crest} on a whole panel work. The levels
     * leave the heap alone.
     */
    static ValleyFlood withoutEnds(int edge, SolveControl control) { return new ValleyFlood(edge, control, false); }

    static ValleyFlood overLevels(int edge, SolveControl control, float[] levels) {
        return new ValleyFlood(edge, control, false, levels);
    }

    private ValleyFlood(int edge, SolveControl control, boolean ends) {
        this(edge, control, ends, new float[edge * edge]);
    }

    private ValleyFlood(int edge, SolveControl control, boolean ends, float[] levels) {
        this.edge = edge;
        this.control = control;
        level = levels;
        heap = new int[level.length];
        outlet = new int[level.length];
        end = ends ? new int[level.length] : null;
    }

    /** Integers that compare like the heights. The negative zero comes before the other one. */
    static int order(float height) {
        int bits = Float.floatToRawIntBits(height);
        return bits ^ bits >> 31 & Integer.MAX_VALUE;
    }

    static float height(int order) { return Float.intBitsToFloat(order ^ order >> 31 & Integer.MAX_VALUE); }

    // Only the escape levels are needed for depth tests. Recover tied crests and ends separately.
    void levels(float[] ground) { rows(ground, 0, edge).run(); }

    /** Some rows of the {@link #levels(float[])}, to label them beside the others. */
    LevelRaster rows(float[] ground, int top, int bottom) {
        return new LevelRaster(edge, top, bottom, ground, level, outlet, control);
    }

    /**
     * The levels of a part of the panel, for {@link #crest} with the same seeds. The cells ascend, and the complement
     * stands for a seed, which keeps its own height. All others have their four neighbours in the part.
     */
    void levels(float[] ground, int[] cells, int count) {
        Arrays.fill(outlet, -2);
        rows(ground, 0, edge).part(cells, count);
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
        if (outlet[k] != -2 && Float.isNaN(level[k])) throw new ReliefBasin.Outside();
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

    // While ends are searched, an outlet is the entry of its cell: the one by which the way of compute() came onto the
    // plateau. A wet entry is known to have no finite end.
    private static final int JOINED = -3, ENTRY = -4, WET = -5;

    /**
     * Whether {@link #compute} gives one of the cells a finite end. The ground is labelled and no outlet resolved, and so
     * it is afterwards. A cell comes from its first extracted neighbour. That is the lowest, and only where several are
     * equal does the order inside their plateaus matter. So the ways out can be followed without a flood.
     */
    boolean finiteEnd(float[] ground, BitSet cells) {
        boolean finite = false;
        for (int low = cells.nextSetBit(0); low >= 0 && !finite; low = cells.nextSetBit(low + 1)) {
            int k = entry(low, ground);
            for (int steps = 0; outlet[k] != WET; steps++) {
                if ((steps & 4095) == 0) control.check();
                outlet[k] = WET;
                if (seed(k, ground)) finite = Float.isFinite(ground[k]);
                else k = entry(source(k, ground), ground);
            }
        }
        Arrays.fill(outlet, -1);
        return finite;
    }

    private boolean seed(int k, float[] ground) {
        // enter() and source() use all four neighbouring labels of a dry non-seed.
        if (Float.isNaN(level[k]) || k >= edge && k + edge < level.length && k % edge != 0 && k % edge != edge - 1
                && (Float.isNaN(level[k - 1]) || Float.isNaN(level[k + 1])
                    || Float.isNaN(level[k - edge]) || Float.isNaN(level[k + edge]))) throw new ReliefBasin.Outside();
        return k < edge || k + edge >= ground.length || k % edge == 0 || k % edge == edge - 1 || !Float.isFinite(ground[k]);
    }

    private int entry(int k, float[] ground) {
        if (outlet[k] == -1) enter(ground, k);
        return outlet[k] == WET ? k : outlet[k];
    }

    // The neighbour from which an entry has come. It is no seed, so all four exist and one is lower.
    private int source(int k, float[] ground) {
        int[] sides = {k - edge, k - 1, k + 1, k + edge};
        int lowest = sides[0], equal = 0;
        for (int side : sides) if (level[side] < level[lowest]) lowest = side;
        boolean same = true;
        for (int j = 0; j < 4; j++) {
            if (level[sides[j]] != level[lowest]) continue;
            sides[equal++] = sides[j];
            same &= entry(sides[equal - 1], ground) == entry(lowest, ground);
        }
        return same ? lowest : enter(ground, Arrays.copyOf(sides, equal));
    }

    // Finds the entries of all cells around these, which are on one level, and returns the one of these that is extracted
    // first. Seeds and cells with a lower neighbour wait in the heap before any cell of their level leaves it. So the
    // order among the others does not depend on what lies behind an entry.
    private int enter(float[] ground, int... cells) {
        int n = 0, entries = 0, entry = -1;
        for (int k : cells) n = join(k, level[k], n);
        for (int j = 0; j < n; j++) {
            if ((j & 4095) == 0) control.check();
            int k = heap[j];
            float at = level[k];
            if (seed(k, ground) || level[k - edge] < at || level[k - 1] < at || level[k + 1] < at || level[k + edge] < at) {
                outlet[entry = k] = ENTRY;
                entries++;
                continue;
            }
            n = join(k - edge, at, n);
            n = join(k - 1, at, n);
            n = join(k + 1, at, n);
            n = join(k + edge, at, n);
        }
        // The heap never overwrites an unread member.
        count = 0;
        for (int j = 0; j < n; j++) {
            int k = heap[j];
            if (entries == 1) outlet[k] = entry;
            else if (outlet[k] == ENTRY) {
                outlet[k] = k;
                push(k);
            }
        }
        int first = -1;
        for (int pops = 0; count > 0; pops++) {
            if ((pops & 4095) == 0) control.check();
            int k = pop();
            for (int j = 0; j < cells.length && first < 0; j++) if (cells[j] == k) first = k;
            if (k >= edge) lead(k - edge, k);
            if (k % edge > 0) lead(k - 1, k);
            if (k % edge < edge - 1) lead(k + 1, k);
            if (k + edge < level.length) lead(k + edge, k);
        }
        return first;
    }

    private int join(int k, float at, int n) {
        if (level[k] == at && outlet[k] != JOINED && outlet[k] != ENTRY) {
            outlet[k] = JOINED;
            heap[n++] = k;
        }
        return n;
    }

    private void lead(int k, int from) {
        if (outlet[k] != JOINED) return;
        outlet[k] = outlet[from];
        push(k);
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
