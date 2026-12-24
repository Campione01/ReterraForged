package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * What the joint solve keeps of one window between the trials of its group: the columns that a correction can change or
 * that can answer to one, by ascending position. Under a control that is the native height, elsewhere the surface. Every
 * other layer is kept only for the columns that read it. The trials themselves run in borrowed scratch.
 */
final class ValleyPanel {
    private static final double AIM = 7.25;
    private final int anchor, count;
    // By position in the window: the columns kept, and those that keep their height as escape.
    private final BitSet domain, fixed;
    // By number: columns under a control, columns that can violate a demand, and those with a depth of their own on the
    // native surface or on the composed one.
    private final BitSet open, candidate, pit, pool;
    private final float[] raw, surface, natural, former;
    // Whether the surface is kept under the controls too. The former depth is negative where it had not cut the ground.
    private final boolean whole;

    /** The outcome of one trial. The demands are in the order of their lows, as positions in the window. */
    static final class Trial {
        int broken, fresh, excess, qualified, count;
        double worst;
        int[] low, high;
        /** Native heights, NaN where no control bears on the column. */
        float[] lowBase, highBase;
        double[] rise;

        static long bytes(long count) { return 128 + 24 * count; }

        long bytes() { return bytes(count); }

        private void open() {
            low = new int[count];
            high = new int[count];
            lowBase = new float[count];
            highBase = new float[count];
            rise = new double[count];
        }

        /** Keeps the numbers without the demands. */
        void drop() {
            low = high = null;
            lowBase = highBase = null;
            rise = null;
        }
    }

    /** The most a panel of a window with so many columns can take with the outcome of a trial. */
    static long most(long size) { return 1024 + 17 * size + Trial.bytes(size); }

    /** Room of a panel for so many columns of a window, with the number of heights and of both kinds of depths. */
    static long bytes(int size, int count, int heights, int pits, int pools) {
        return 512 + 2L * Math.ceilDiv(size, 8) + 4L * Math.ceilDiv(count, 8) + 4L * heights + 4L * pits + 4L * pools;
    }

    /** Keeps what {@link ValleyWindow#reduce} has selected. The caller has claimed the bytes it has returned. */
    ValleyPanel(ValleyWindow window, int anchor) {
        this.anchor = anchor;
        count = window.columns;
        int size = window.raw.length;
        domain = new BitSet(size);
        fixed = new BitSet(size);
        open = new BitSet(count);
        candidate = new BitSet(count);
        pit = new BitSet(count);
        pool = new BitSet(count);
        whole = !window.exact;
        raw = new float[window.open];
        surface = new float[whole ? count : count - raw.length];
        natural = new float[window.pits];
        former = new float[window.pools];
        int a = 0, b = 0, c = 0, d = 0;
        for (int j = 0; j < count; j++) {
            int code = window.flood.heap[j], k = ValleyTrial.index(code);
            domain.set(k);
            if (code < 0) fixed.set(k);
            boolean free = window.mutable(k);
            if (free) {
                open.set(j);
                raw[a++] = window.raw[k];
            }
            if (!free || whole) surface[d++] = window.initial[k];
            if (!window.candidate(code)) continue;
            candidate.set(j);
            float depth = window.flood.keptDepth(k), spill = window.flood.level[k];
            if (depth > 0) {
                pit.set(j);
                natural[b++] = depth;
            }
            if (spill > window.initial[k]) {
                pool.set(j);
                former[c++] = window.initial[k] < window.raw[k] ? spill - window.initial[k] : window.initial[k] - spill;
            }
        }
    }

    int count() { return count; }

    /**
     * Tries the present corrections and counts the demands. The section must read the corrected coefficients. With
     * {@code safety} only the deepest hollows make a demand.
     */
    Trial attempt(ValleyWindow window, ValleySection section, ValleyRows rows, BitSet hot, boolean sections, boolean safety) {
        window.open(anchor);
        float[] ground = window.initial, base = window.raw;
        ValleyFlood flood = window.flood;
        int[] cells = flood.end;
        Arrays.fill(base, Float.NaN);
        int j = 0, a = 0, d = 0;
        for (int k = domain.nextSetBit(0); k >= 0; k = domain.nextSetBit(k + 1), j++) {
            boolean free = open.get(j);
            if (free) base[k] = raw[a++];
            if (!free || whole) ground[k] = surface[d++];
            cells[j] = fixed.get(k) ? ~k : k;
        }
        window.compose(section, rows.node, whole ? rows.ticks : null);
        flood.levels(ground, cells, count);
        var trial = new Trial();
        judge(window, hot, sections, safety, trial);
        return trial;
    }

    /**
     * Enters the demands that {@link #attempt} has just counted in the same window. The caller has claimed the bytes of
     * the trial.
     */
    void demand(ValleyWindow window, BitSet hot, boolean sections, boolean safety, Trial trial) {
        if (trial.count == 0) return;
        trial.open();
        judge(window, hot, sections, safety, trial);
    }

    // First scores the trial and counts its demands, then enters them.
    private void judge(ValleyWindow window, BitSet hot, boolean sections, boolean safety, Trial trial) {
        float[] ground = window.initial, base = window.raw;
        ValleyFlood flood = window.flood;
        boolean score = trial.low == null;
        int b = 0, c = 0, d = 0;
        for (int j = candidate.nextSetBit(0); j >= 0; j = candidate.nextSetBit(j + 1)) {
            float natural = pit.get(j) ? this.natural[b++] : 0;
            float was = pool.get(j) ? former[c++] : 0, before = Math.abs(was);
            int k = flood.end[j];
            float rise = flood.level[k] - ground[k];
            // Without a control the surface lies below the native one here, else it would be no candidate.
            boolean free = open.get(j);
            if (!(rise >= 1 && rise > natural + SpillClosure.CLOSED_DEPTH && (!free || ground[k] < base[k]))) continue;
            boolean fresh = !(was >= 1 && was > natural + SpillClosure.CLOSED_DEPTH);
            boolean broken = rise > 8 && (fresh || before <= 8);
            if (score) {
                if (broken) trial.broken++;
                if (fresh) trial.fresh++;
                if (hot.get(k)) {
                    trial.qualified++;
                    trial.worst = Math.max(trial.worst, rise);
                    if (rise > 8) trial.excess++;
                }
            }
            double goal;
            if (fresh) goal = Math.max(before, Math.max(0.9375, natural + 0.4375));
            else if (hot.get(k)) goal = Math.max(sections ? (safety ? 7.0 : 2.0) : AIM, natural + 0.375);
            else if (broken) goal = Math.max(7.875, before);
            else continue;
            if (!(rise > goal)) continue;
            if (score) {
                trial.count++;
                continue;
            }
            int saddle = flood.crest(k, ground, fixed);
            trial.low[d] = k;
            trial.high[d] = saddle;
            trial.lowBase[d] = base[k];
            trial.highBase[d] = base[saddle];
            trial.rise[d++] = rise - goal;
        }
    }
}
