package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * One low of a panel and the trials that are to make it shallow. First its own knots give, less where that makes another
 * basin deep. When this does not help, the knots of the deepened basin give as well, then those of the next one. A row
 * works on a {@link ReliefPatch} and keeps its changed knots to itself, so nothing of it is left when it stalls.
 */
final class ReliefRow {
    /** Lows that a row may lift one after the other in one transaction. */
    static final int LINKS = 16;
    private static final double UNIT = StoredForm.Z_QUANTUM;
    // The knots that bear on a column, and a side of the window with all that bear on a changed square.
    private static final int HELPERS = 16, WINDOW = 10;

    /** The low of this number, on the ground that all accepted rows have left. */
    int index;
    /** The trials so far. */
    int trials;
    /** What the knots gave together, in ticks, if {@link #accepted}. */
    int given;
    boolean accepted;

    private final ReliefPatch patch;
    private final ValleySection section;
    private final SolveControl control;
    private final int h;
    private ReliefPanel panel;
    private int low;
    private float before;
    private enum Step { BEGIN, TRIAL, COUPLED, DONE }
    private Step step;

    // The knots that help the low in question, as they were before the trial.
    private final int[] nodes = new int[HELPERS];
    private final double[] gain = new double[HELPERS], room = new double[HELPERS];
    private final float[] saved = new float[HELPERS], beds = new float[HELPERS];
    private int helpers, attempt;
    // The low in question after a failed trial.
    private int link, links;
    private float linkBefore;

    // The changed knots by their place in the panel.
    private final int[] knots = new int[HELPERS * (LINKS + 1)];
    private final float[] cuts = new float[knots.length], floors = new float[knots.length];
    private int changed;
    private final float[] windowCut = new float[WINDOW * WINDOW], windowBed = new float[WINDOW * WINDOW];
    // The square of the next trial.
    private int left, top, right, bottom;
    private final float[] raw, surface;
    // Knots with their kind. The panel adds the coefficients of a first visit.
    private static final int EVENTS = 2 * HELPERS * (LINKS + 1);
    private final int[] events = new int[EVENTS];
    private int eventCount;

    // Most cells on a side of a square: what four knots in a row bear on.
    private static int side(int spacing) { return 7 * spacing - 1; }

    /** Most bytes of its {@link #events}. */
    static final long EVENT_BYTES = 16 + 4 * EVENTS;

    static long bytes(int edge, int parts, int spacing) {
        return 16384 + 8L * side(spacing) * side(spacing) + ReliefPatch.bytes(edge, parts) + ValleySection.Block.BYTES;
    }

    /** @param section any reader of the material. The coefficients are those of the panel */
    ReliefRow(int edge, int parts, ValleySection section, int spacing, SolveControl control) {
        this.section = section.reader();
        this.control = control;
        h = spacing;
        patch = new ReliefPatch(edge, parts, control);
        raw = new float[side(spacing) * side(spacing)];
        surface = new float[raw.length];
    }

    /** Takes up a low. Until the row has ended nobody may change the panel. */
    void open(ReliefPanel panel, int index) {
        this.panel = panel;
        this.index = index;
        trials = given = eventCount = changed = 0;
        accepted = false;
        step = Step.BEGIN;
    }

    /**
     * At most one trial. True when the row has ended.
     *
     * @throws ReliefPatch.Full when it has to begin again with a larger patch
     */
    boolean advance() {
        switch (step) {
            case BEGIN -> begin();
            case TRIAL -> {
                relabel();
                judge();
            }
            case COUPLED -> {
                relabel();
                judgeCoupled();
            }
            case DONE -> { }
        }
        return step == Step.DONE;
    }

    /** Knots with their kind, in the order of the visits. */
    int[] events() { return Arrays.copyOf(events, eventCount); }

    /** Hands an accepted row to its panel. */
    void keep() {
        for (int i = 0; i < changed; i++) {
            panel.cut[knots[i]] = cuts[i];
            panel.bed[knots[i]] = floors[i];
        }
        patch.keep();
    }

    private void begin() {
        step = Step.DONE;
        low = panel.low(index);
        patch.over(panel.ground, panel.level, panel.raw, panel.natural);
        before = patch.depth(low);
        helpers = basis(low, crest());
        attempt = 0;
        if (helpers > 0) tryRow();
    }

    // Most lows of a panel lie on one plateau, and that can fill the panel. Lanes that search it at once write the same.
    private int crest() {
        int known = panel.crest(low);
        return known >= 0 ? known : patch.crest(low, panel.crests, panel.span);
    }

    // The acceptance tests use only depths, so a trial needs no more than the levels. The canonical crest of the few lows
    // that need one is recovered from them.
    private boolean tryRow() {
        given = project(helpers, before - Math.max(ReliefPanel.TARGET, panel.natural(low)));
        if (given == 0) return false;
        refresh(helpers);
        step = Step.TRIAL;
        return true;
    }

    private void relabel() {
        patch.update(left, top, right, bottom, surface);
        trials++;
    }

    private void judge() {
        step = Step.DONE;
        // Without a trial no cell is severe that must not be, so a new one is always among those the trial has changed.
        int conflict = patch.first();
        if (conflict < 0 && patch.depth(low) < before) {
            accepted = true;
            return;
        }
        // A neighbouring basin has a conflicting spill surface. Pin
        // just its transmitting controls, not every row in the group.
        if (conflict >= 0) sample(conflict = patch.crest(conflict, null, 0));
        boolean pinned = false;
        for (int j = 0; j < helpers && conflict >= 0; j++) {
            if (cut(panel.knot(nodes[j])) == saved[j]) continue;
            if (section.tap(panel.x(conflict), panel.z(conflict), nodes[j]) <= 0) continue;
            gain[j] = 0;
            pinned = true;
        }
        undo();
        if (pinned && ++attempt <= helpers && tryRow()) return;
        // When the old outlet of an adjoining low is also the only usable
        // support here, solve the newly active inequality in the same transaction.
        // No trial may leave a previously safe site in violation.
        link = low;
        links = given = 0;
        tryLink();
    }

    private void undo() {
        changed = 0;
        patch.reset();
    }

    private void tryLink() {
        if (links++ == LINKS) return;
        control.check();
        int n = basis(link, links == 1 ? crest() : patch.crest(link, null, 0));
        if (n == 0) return;
        linkBefore = patch.depth(link);
        int ticks = project(n, linkBefore - Math.max(ReliefPanel.TARGET, panel.natural(link)));
        if (ticks == 0) return;
        given += ticks;
        refresh(n);
        step = Step.COUPLED;
    }

    private void judgeCoupled() {
        step = Step.DONE;
        if (patch.depth(link) >= linkBefore) return;
        link = patch.deepest();
        if (link >= 0) tryLink();
        else accepted = !(patch.depth(low) >= before);
    }

    private int find(int q) {
        int i = changed - 1;
        while (i >= 0 && knots[i] != q) i--;
        return i;
    }

    private float cut(int q) {
        int i = find(q);
        return i < 0 ? panel.cut[q] : cuts[i];
    }

    private float bed(int q) {
        int i = find(q);
        return i < 0 ? panel.bed[q] : floors[i];
    }

    private void set(int q, float cut, float bed) {
        int i = find(q);
        if (i < 0) knots[i = changed++] = q;
        cuts[i] = cut;
        floors[i] = bed;
    }

    // Shows the section the present knots from this one on.
    private void window(int column, int row) {
        int from = Math.max(0, column - panel.column), to = Math.min(panel.knots, column - panel.column + WINDOW);
        int first = Math.max(0, row - panel.row), end = Math.min(panel.knots, row - panel.row + WINDOW);
        for (int r = first; r < end; r++) {
            int at = (r + panel.row - row) * WINDOW + from + panel.column - column;
            System.arraycopy(panel.cut, r * panel.knots + from, windowCut, at, to - from);
            System.arraycopy(panel.bed, r * panel.knots + from, windowBed, at, to - from);
        }
        for (int i = 0; i < changed; i++) {
            int r = knots[i] / panel.knots, c = knots[i] % panel.knots;
            if (r < first || r >= end || c < from || c >= to) continue;
            int at = (r + panel.row - row) * WINDOW + c + panel.column - column;
            windowCut[at] = cuts[i];
            windowBed[at] = floors[i];
        }
        section.window(windowCut, windowBed, column, row, WINDOW);
    }

    private void sample(int k) {
        int x = panel.x(k), z = panel.z(k);
        window(x / h - 1, z / h - 1);
        section.compose(x, z, panel.raw[patch.index(k)]);
    }

    private int basis(int low, int rim) {
        var in = panel.in;
        int width = in.state().lattice.width, cell = panel.z(low) / h * width + panel.x(low) / h;
        int n = 0;
        sample(low);
        for (int r = -1; r <= 2; r++) {
            for (int c = -1; c <= 2; c++) {
                int node = cell + r * width + c, q = panel.knot(node);
                float cut = cut(q);
                if (cut >= -1 || !ValleyGradeProjection.dryBasis(in, node)) continue;
                boolean same = in.state().sameEpochBasin(panel.anchor, node);
                event(node << 2 | (same ? ReliefPanel.GRANTED : ReliefPanel.DENIED));
                double response = same ? section.tap(panel.x(low), panel.z(low), node) : 0;
                if (response <= 0) continue;
                event(node << 2 | ReliefPanel.VISITED);
                nodes[n] = node;
                saved[n] = cut;
                beds[n] = bed(q);
                room[n] = Math.floor((-cut - 1) / UNIT);
                gain[n++] = response;
            }
        }
        sample(rim);
        for (int j = 0; j < n; j++) gain[j] = Math.max(0, gain[j] - section.tap(panel.x(rim), panel.z(rim), nodes[j]));
        return n;
    }

    private void event(int value) { events[eventCount++] = value; }

    // Minimum squared recovery for one signed row, with saturated entries
    // removed and their remaining demand redistributed before quantization.
    private int project(int n, double excess) {
        double need = excess / UNIT;
        int total = 0, active = 0;
        for (int j = 0; j < n; j++) if (gain[j] > 0 && room[j] > 0) active |= 1 << j;
        while (active != 0) {
            double norm = 0;
            for (int j = 0; j < n; j++) if ((active & (1 << j)) != 0) norm += gain[j] * gain[j];
            double scale = need / norm;
            int saturated = 0;
            for (int j = 0; j < n; j++) {
                if ((active & (1 << j)) != 0 && scale * gain[j] >= room[j]) saturated |= 1 << j;
            }
            int take = saturated == 0 ? active : saturated;
            for (int j = 0; j < n; j++) {
                if ((take & (1 << j)) == 0) continue;
                int ticks = (int) Math.min(room[j], Math.round(scale * gain[j]));
                set(panel.knot(nodes[j]), (float) (saved[j] + ticks * UNIT), (float) (beds[j] + ticks * UNIT));
                total += ticks;
                need -= ticks * gain[j];
            }
            active &= ~take;
        }
        return total;
    }

    // Composes the square of the next trial. A knot bears on all columns less than two spacings away. Some of the first
    // nodes have just given.
    private void refresh(int n) {
        int width = panel.in.state().lattice.width, last = panel.edge - 1;
        int west = Integer.MAX_VALUE, north = west, east = 0, south = 0;
        for (int j = 0; j < n; j++) {
            int q = panel.knot(nodes[j]);
            if (cut(q) == saved[j] && bed(q) == beds[j]) continue;
            west = Math.min(west, nodes[j] % width);
            east = Math.max(east, nodes[j] % width);
            north = Math.min(north, nodes[j] / width);
            south = Math.max(south, nodes[j] / width);
        }
        left = Math.max(0, (west - 2) * h + 1 - panel.left);
        right = Math.min(last, (east + 2) * h - 1 - panel.left);
        top = Math.max(0, (north - 2) * h + 1 - panel.top);
        bottom = Math.min(last, (south + 2) * h - 1 - panel.top);
        int across = right - left + 1, down = bottom - top + 1;
        for (int z = 0; z < down; z++) {
            System.arraycopy(panel.raw, (top + z) * panel.edge + left, raw, z * across, across);
        }
        window(west - 3, north - 3);
        section.recompose(panel.left + left, panel.top + top, across, down, raw, surface, 0, across);
    }
}
