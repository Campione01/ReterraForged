package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.TreeMap;

/**
 * One group of windows that share controls, and the rounds that find its corrections. A round tries the present
 * corrections in every window, then the demands of all of them give the next ones. The outcome depends on the windows
 * and on the frozen coefficients alone. Several lanes may try the windows of a round at once, and another one may enter
 * the demands of those that were tried. Everything else is for one lane and only between the trials.
 */
final class ValleyGroup {
    private static final int ROUNDS = 6;
    // How many demands are entered between two questions for room.
    private static final int PART = 128;

    /** A window with a hollow to drain. */
    static final class Window {
        final int anchor, radius, left, top;
        /** Null when the memo has not known the window. */
        final ValleyReceipts.Group receipt;
        final boolean truncated;
        final int expansions;
        BitSet hot;
        int[] cells;
        boolean deep, assigned, retired;
        /** Bytes claimed for what is known about the window. */
        long charge;
        // For the log alone.
        long surveyNs, prepareNs, trialNs, visits;
        int trials, rebuilds;

        /** Takes over the bytes claimed for what was found. */
        Window(int anchor, ValleyDiscovery.Find find, int expansions, int width, int h) {
            this.anchor = anchor;
            this.expansions = expansions;
            radius = find.radius;
            left = anchor % width * h - radius;
            top = anchor / width * h - radius;
            truncated = find.truncated;
            receipt = find.known == null ? null : find.known.group();
            surveyNs = find.cpu();
            take(find);
        }

        // The memo knows only the hollows of a window. To solve it again it has to be searched again.
        void take(ValleyDiscovery.Find find) {
            hot = find.hot;
            cells = find.cells;
            deep = find.deep;
            charge += find.bytes();
        }

        int x(int p) { return left + p % (2 * radius + 1); }
        int z(int p) { return top + p / (2 * radius + 1); }
        private long key(int p) { return ((long) z(p) << 32) | Integer.toUnsignedLong(x(p)); }
    }

    /** Reads the material for one lane, with the frozen coefficients or with the corrections of a trial. */
    static final class Lens {
        final ValleySection section;
        private final ValleyGradeProjection.Inputs in;
        private final int h, width, height, knots;
        private final float[] dz, floor;

        static long bytes(int radius, int h) {
            long knots = knots(radius, h);
            return ValleySection.readerBytes() + 256 + 8 * knots * knots;
        }

        private static int knots(int radius, int h) { return 2 * radius / h + 5; }

        /** For windows up to this radius. The caller has claimed {@link #bytes}. */
        Lens(ValleySection material, ValleyGradeProjection.Inputs in, int radius) {
            section = material.reader();
            this.in = in;
            var lattice = in.state().lattice;
            h = (int) lattice.spacing;
            width = lattice.width;
            height = lattice.height;
            knots = knots(radius, h);
            dz = new float[knots * knots];
            floor = new float[dz.length];
        }

        ValleySection frozen() {
            section.window(in.dz(), in.floor(), 0, 0, width);
            return section;
        }

        /** The section then reads the present corrections under this window. */
        void aim(Window window, ValleyRows rows) {
            int column = Math.floorDiv(window.left, h) - 1, row = Math.floorDiv(window.top, h) - 1;
            int from = Math.max(0, column), to = Math.min(width, column + knots);
            for (int r = Math.max(0, row); r < Math.min(height, row + knots); r++) {
                int q = (r - row) * knots + from - column;
                System.arraycopy(in.dz(), r * width + from, dz, q, to - from);
                System.arraycopy(in.floor(), r * width + from, floor, q, to - from);
            }
            for (int v = 0; v < rows.node.length; v++) {
                int node = rows.node[v], c = node % width - column, r = node / width - row;
                if (rows.ticks[v] == 0 || c < 0 || c >= knots || r < 0 || r >= knots) continue;
                int q = r * knots + c;
                dz[q] = (float) (in.dz()[node] + rows.ticks[v] * ValleyRows.UNIT);
                floor[q] = (float) (in.floor()[node] + rows.ticks[v] * ValleyRows.UNIT);
            }
            section.window(dz, floor, column, row, knots);
        }
    }

    private static final class Score {
        int broken, fresh, excess, qualified;
        long cost;
        double worst;

        boolean better(Score other, boolean sections) {
            if (broken != other.broken) return broken < other.broken;
            if (excess != other.excess) return excess < other.excess;
            if (sections && excess == 0 && qualified != other.qualified) return qualified < other.qualified;
            if (excess == 0 && fresh != other.fresh) return fresh < other.fresh;
            if (worst != other.worst) return worst < other.worst;
            if (fresh != other.fresh) return fresh < other.fresh;
            return cost < other.cost;
        }
    }

    final Window[] windows;
    /** Null when the group is closed. */
    ValleyRows rows;
    private final boolean sections;
    private final int h, width;
    // The last trial of every window, and whether the corrections under it have changed since.
    private final ValleyPanel.Trial[] trials;
    private final boolean[] wanted;
    private boolean safety;
    private int round, entering, demand;
    private long before;
    private Score best;
    /** Rows and rounds of all projections, and how often a demand became stricter. */
    long demands, rounds, tighter;
    /** For the log alone. */
    long iterateNs;
    /** Pairs of a node and the steps of its correction by ascending node, or what the group has thrown instead. */
    int[] moves;
    RuntimeException failure;

    ValleyGroup(ValleyGradeProjection.Counts stats, Window[] windows) {
        this.windows = windows;
        trials = new ValleyPanel.Trial[windows.length];
        wanted = new boolean[windows.length];
        Arrays.fill(wanted, true);
        sections = stats.sections;
        var in = stats.inputs;
        width = in.state().lattice.width;
        h = (int) in.state().lattice.spacing;
        var most = new TreeMap<Integer, Double>();
        for (Window window : windows) {
            for (int code : window.cells) authorize(in, window.anchor, code >>> 1, (code & 1) != 0, most);
            safety |= sections && window.deep;
        }
        int[] nodes = new int[most.size()];
        double[] limits = new double[nodes.length];
        int n = 0;
        for (var e : most.entrySet()) {
            nodes[n] = e.getKey();
            limits[n++] = e.getValue();
        }
        rows = new ValleyRows(nodes, limits);
    }

    private void authorize(ValleyGradeProjection.Inputs in, int anchor, int cell, boolean deep, TreeMap<Integer, Double> most) {
        var state = in.state();
        for (int r = -1; r <= 2; r++) {
            for (int c = -1; c <= 2; c++) {
                int i = cell + r * width + c;
                if (in.dz()[i] >= -1 || most.containsKey(i) || !state.sameEpochBasin(anchor, i)
                        || (in.blocked().get(i) && !deep)
                        || !ValleyGradeProjection.eligible(state, in.flags(), in.extra(), in.blocked(), i, sections)) continue;
                double cut = (double) state.z0[i] - state.z[i];
                double limit = -in.dz()[i] - Math.max(1, cut * 0.5);
                if (limit >= ValleyRows.UNIT) most.put(i, limit);
            }
        }
    }

    ValleyPanel.Trial attempt(int j, ValleyPanel panel, ValleyWindow scratch, Lens lens) {
        return panel.attempt(scratch, lens.section, rows, windows[j].hot, sections, safety);
    }

    /** Enters the demands of an attempt while the scratch still holds it. */
    void demand(int j, ValleyPanel panel, ValleyWindow scratch, ValleyPanel.Trial trial) {
        panel.demand(scratch, windows[j].hot, sections, safety, trial);
    }

    /** Whether a window has to be tried in this round. */
    boolean wanted(int j) { return wanted[j]; }

    void tried(int j, ValleyPanel.Trial trial, int columns) {
        trials[j] = trial;
        windows[j].trials++;
        windows[j].visits += columns;
    }

    /**
     * Enters the demands of this round in the order of the windows, of those before {@code end}. All of them that are
     * wanted must have been tried. False when the rows need {@link #room} to go on.
     */
    boolean enter(Lens lens, int end) {
        for (; entering < end; entering++) {
            if (!wanted[entering]) continue;
            Window window = windows[entering];
            var trial = trials[entering];
            lens.aim(window, rows);
            for (; demand < trial.count; demand++) {
                if (demand % PART == 0 && rows.growth(PART) > 0) return false;
                int low = trial.low[demand], high = trial.high[demand];
                long lowKey = window.key(low), highKey = window.key(high);
                if (!sections && rows.holds(lowKey, highKey)) continue;
                rows.open();
                share(lens.section, window.x(low), window.z(low), trial.lowBase[demand], false);
                share(lens.section, window.x(high), window.z(high), trial.highBase[demand], true);
                if (rows.close(lowKey, highKey, trial.rise[demand])) tighter++;
            }
            rows.merge();
            trial.drop();
            demand = 0;
        }
        return true;
    }

    /** The first window of this round whose demands are not all entered. */
    int entered() { return entering; }

    /** Bytes the rows need to go on. While they {@link #grow}, the {@link #outgrown} ones are in use as well. */
    long room() { return rows.growth(PART); }

    long outgrown() { return rows.outgrown(PART); }

    void grow() { rows.grow(PART); }

    private void share(ValleySection section, int x, int z, float base, boolean saddle) {
        if (Float.isNaN(base)) return;
        section.compose(x, z, base);
        int cell = z / h * width + x / h;
        for (int r = -1; r <= 2; r++) {
            int first = cell + r * width - 1, v = Arrays.binarySearch(rows.node, first);
            for (v = v < 0 ? ~v : v; v < rows.node.length && rows.node[v] <= first + 3; v++) {
                rows.add(v, section.tap(x, z, rows.node[v]), saddle);
            }
        }
    }

    /**
     * Judges a round when all its demands are entered. True when the corrections have changed since, then the windows
     * under them have to be tried again. At the end the best corrections are known.
     */
    boolean next(SolveControl poll) {
        entering = 0;
        // A window that was not tried again would have given the same and demanded nothing new.
        var score = new Score();
        for (var trial : trials) {
            score.broken += trial.broken;
            score.fresh += trial.fresh;
            score.excess += trial.excess;
            score.qualified += trial.qualified;
            score.worst = Math.max(score.worst, trial.worst);
        }
        for (int ticks : rows.ticks) score.cost += ticks;
        if (best == null || score.better(best, sections)) {
            best = score;
            System.arraycopy(rows.ticks, 0, rows.best, 0, rows.best.length);
        }
        boolean again = false;
        if (round < ROUNDS && rows.count() + tighter != before) {
            rounds++;
            round++;
            int[] old = rows.ticks.clone();
            again = rows.relax(poll);
            for (int j = 0; j < windows.length; j++) wanted[j] = changed(windows[j], old);
        }
        if (!again) {
            Arrays.fill(rows.ticks, 0);
            demands += rows.count();
            if (!safety) return false;
            // The deepest hollows alone come first. What drains them is the baseline of the full demands.
            safety = false;
            rows.clear();
            round = 0;
            Arrays.fill(wanted, true);
        }
        before = rows.count() + tighter;
        return true;
    }

    private boolean changed(Window window, int[] old) {
        int edge = 2 * window.radius + 1;
        for (int v = 0; v < old.length; v++) {
            if (rows.ticks[v] == old[v]) continue;
            int x = rows.node[v] % width * h - window.left, z = rows.node[v] / width * h - window.top;
            if (x > -2 * h && x < edge - 1 + 2 * h && z > -2 * h && z < edge - 1 + 2 * h) return true;
        }
        return false;
    }

    /** Keeps the best corrections and drops everything that led to them. */
    void close() {
        int count = 0;
        for (int steps : rows.best) if (steps > 0) count += 2;
        moves = new int[count];
        int at = 0;
        for (int v = 0; v < rows.best.length; v++) {
            if (rows.best[v] == 0) continue;
            moves[at++] = rows.node[v];
            moves[at++] = rows.best[v];
        }
        rows = null;
        Arrays.fill(trials, null);
    }
}
