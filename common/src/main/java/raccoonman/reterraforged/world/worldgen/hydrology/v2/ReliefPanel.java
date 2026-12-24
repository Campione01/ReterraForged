package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * The dense decision of one site: closes the residual dry sills of the quantized material projection inside one square
 * panel. Works on physical coefficients only. A failed inequality in one storage window must not cancel a viable
 * solution on another, independent spline footprint.
 *
 * <p>All changes stay in a private copy of the coefficients the panel can read. The owner opens the panel, lanes sample
 * its rows, label its two layers and decide it turn by turn, each step after the one before, and the owner commits the
 * outcome.
 */
final class ReliefPanel {
    static final double TARGET = 7.0;
    private static final double UNIT = StoredForm.Z_QUANTUM;
    private static final int ROUNDS = 16;
    // Cells one turn may visit in search of an exit.
    private static final int EXIT_CELLS = 1 << 19;
    // An event is a knot and one of these, and a first visit is followed by the two old coefficients.
    static final int DENIED = 0, GRANTED = 1, VISITED = 2;

    final int radius, edge;
    private final ValleyGradeProjection.Inputs in;
    private final ErosionState state;
    private final SolveControl control;
    private final ValleySection section;
    private final boolean log;
    private final int h, width, span, reach, knots;
    private final float[] raw, ground, natural;
    private final ValleyFlood flood;
    private final BitSet protectedHigh, selected, stalled, touched;
    private final float[] cut, bed;
    private final int[] events;
    private int eventCount;
    private int anchor, left, top, column, row;
    private boolean dry;
    private final int[] nodes = new int[16];
    private final double[] gain = new double[16], room = new double[16];
    private final float[] saved = new float[16], beds = new float[16];
    private final int[] undoNode = new int[16 * ROUNDS];
    private final float[] undoDz = new float[undoNode.length], undoBed = new float[undoNode.length];

    // A decision is cut where the panel has to be labelled again, so one turn takes about as long as one flood.
    private enum Step { SELECT, EXIT, TRIAL, COUPLE, COUPLED, STALL, DONE }
    private Step step;
    // The row in hand: its low, the nodes that help it, and its depth before any of them gave.
    private int low, helpers, attempt, given;
    private float before;
    // The chain of coupled rows after a failed row: its present low with its depth, and what the rows gave together.
    private int link, links, undos, givenTogether;
    private float linkBefore;
    private Outcome outcome;
    private int changes, attempted, floods;
    private long units;
    // Offline receipts only (RTF_A9_CPU). They never feed a decision.
    private int spanDeep, spanNative, spanImmaterial, first, high;
    private float rise;
    private String residual;

    /** Knots a panel of this radius reads or writes on each side of its anchor. {@link ReliefWindow} relies on it. */
    static int reach(int radius, int spacing) { return Math.ceilDiv(radius, spacing) + 2; }

    /** Room for one panel. Without a journal there are no events. */
    static long bytes(int radius, int spacing, int events) {
        long side = 2L * radius + 1, knots = 2L * reach(radius, spacing) + 1;
        return 8192 + 28 * side * side + 3 * Math.ceilDiv(side * side, 8L) + 9 * knots * knots + 4L * events;
    }

    /** The section must read the live coefficients. The control must be fit for the lane that decides. */
    ReliefPanel(ValleyGradeProjection.Inputs in, ValleySection section, int radius, int events, boolean log,
                SolveControl control) {
        this.in = in;
        this.radius = radius;
        this.control = control;
        this.log = log;
        state = in.state();
        h = (int) state.lattice.spacing;
        width = state.lattice.width;
        edge = 2 * radius + 1;
        span = Math.min(radius - 1, h);
        reach = reach(radius, h);
        knots = 2 * reach + 1;
        flood = ValleyFlood.withoutEnds(edge, control);
        raw = new float[edge * edge];
        ground = new float[raw.length];
        natural = new float[raw.length];
        protectedHigh = new BitSet(raw.length);
        selected = new BitSet(raw.length);
        stalled = new BitSet(raw.length);
        cut = new float[knots * knots];
        bed = new float[cut.length];
        touched = new BitSet(cut.length);
        this.events = events == 0 ? null : new int[events];
        this.section = section.reader();
    }

    /** What a decided site does to the coefficients, and what its journal has to repeat in this order. */
    static final class Outcome {
        /** 0: no deep composed low, 1: nothing selected, 2: corrected. */
        final int result;
        final boolean dry;
        final int[] nodes, events;
        final float[] dz, floor;
        final int changes, attempted, floods;
        final long units;
        final String residual, spans;

        private Outcome(ReliefPanel panel, int result) {
            this.result = result;
            dry = panel.dry;
            events = panel.events == null ? new int[0] : Arrays.copyOf(panel.events, Math.min(panel.eventCount, panel.events.length));
            int count = 0;
            for (int q = panel.touched.nextSetBit(0); q >= 0; q = panel.touched.nextSetBit(q + 1)) if (panel.changed(q)) count++;
            nodes = new int[count];
            dz = new float[count];
            floor = new float[count];
            int n = 0;
            for (int q = panel.touched.nextSetBit(0); q >= 0; q = panel.touched.nextSetBit(q + 1)) {
                if (!panel.changed(q)) continue;
                nodes[n] = panel.node(q);
                dz[n] = panel.cut[q];
                floor[n++] = panel.bed[q];
            }
            changes = panel.changes;
            attempted = panel.attempted;
            floods = panel.floods;
            units = panel.units;
            residual = panel.residual;
            spans = panel.log ? " deep=" + panel.spanDeep + " nativeDeep=" + panel.spanNative + " immaterial=" + panel.spanImmaterial : null;
        }

        long bytes() { return 256L + 12L * nodes.length + 4L * events.length; }
    }

    /** Takes the live coefficients around a site. A scan has already found this exit flag for it. */
    void open(int anchor, boolean dry) {
        this.anchor = anchor;
        this.dry = dry;
        left = anchor % width * h - radius;
        top = anchor / width * h - radius;
        column = anchor % width - reach;
        row = anchor / width - reach;
        int from = Math.max(0, column), to = Math.min(width, column + knots);
        for (int r = Math.max(0, row); r < Math.min(state.lattice.height, row + knots); r++) {
            int q = (r - row) * knots + from - column;
            System.arraycopy(in.dz(), r * width + from, cut, q, to - from);
            System.arraycopy(in.floor(), r * width + from, bed, q, to - from);
        }
        section.window(cut, bed, column, row, knots);
        touched.clear();
        selected.clear();
        stalled.clear();
        eventCount = changes = attempted = floods = 0;
        units = 0;
        spanDeep = spanNative = spanImmaterial = 0;
        residual = null;
        outcome = null;
        step = Step.SELECT;
    }

    /** Strips of this panel that can be sampled at once. */
    int rows() { return section.pageRows(top, edge); }

    /** Samples one strip with the section and the terrain of the calling lane. */
    void sample(int strip, ValleySection reader, TerraceDrainage.HeightSource terrain) {
        reader.loadPageRow(left, top, edge, strip, terrain, raw, ground);
    }

    /** Labels the composed layer (0) or the native layer (1). The two may run at once. */
    void label(int layer) {
        if (layer == 0) flood.levels(ground);
        else flood.depths(raw, natural);
    }

    /** One turn of the decision. True when {@link #outcome} is there. */
    boolean advance() {
        switch (step) {
            case SELECT -> select();
            case EXIT -> exit();
            case TRIAL -> {
                relabel(flood.trial);
                judge();
            }
            case COUPLE -> {
                relabel(ground);
                couple();
            }
            case COUPLED -> {
                relabel(flood.trial);
                judgeCoupled();
            }
            case STALL -> {
                relabel(ground);
                stall();
            }
            case DONE -> { }
        }
        return step == Step.DONE;
    }

    Outcome outcome() { return outcome; }

    private void finish(int result) {
        outcome = new Outcome(this, result);
        step = Step.DONE;
    }

    /** The events did not fit. The site has to be decided again with room for more. */
    boolean truncated() { return events != null && eventCount > events.length; }

    /** The most knots this site can visit. */
    int knots() { return cut.length; }

    private int x(int p) { return left + p % edge; }
    private int z(int p) { return top + p / edge; }
    private int node(int q) { return (row + q / knots) * width + column + q % knots; }
    private int knot(int node) { return (node / width - row) * knots + node % width - column; }

    private boolean changed(int q) {
        int node = node(q);
        return Float.floatToRawIntBits(cut[q]) != Float.floatToRawIntBits(in.dz()[node])
            || Float.floatToRawIntBits(bed[q]) != Float.floatToRawIntBits(in.floor()[node]);
    }

    private float sample(int p) { return (float) section.compose(x(p), z(p), raw[p]); }

    private void select() {
        if (witness(false) < 0) {
            finish(0);
            return;
        }
        for (int j = radius - span; j <= radius + span; j++) {
            for (int p = j * edge + radius - span; p <= j * edge + radius + span; p++) {
                boolean severe = severe(p, ground[p]);
                if (severe) selected.set(p);
                if (log && flood.level[p] - ground[p] > 8 && ground[p] < raw[p]) {
                    spanDeep++;
                    if (!severe) spanNative++;
                }
            }
        }
        if (selected.isEmpty()) finish(1);
        else if (dry) weigh();
        else {
            flood.seedEnds(ground);
            step = Step.EXIT;
        }
    }

    private void exit() {
        int found = flood.finiteEnd(ground, selected, EXIT_CELLS);
        if (found < 0) return;
        dry = found > 0;
        weigh();
    }

    private void weigh() {
        for (int p = selected.nextSetBit(0); p >= 0; p = selected.nextSetBit(p + 1)) {
            if (material(p)) continue;
            selected.clear(p);
            spanImmaterial++;
        }
        low = witness(true);
        if (low < 0) {
            finish(1);
            return;
        }
        protectedHigh.clear();
        for (int p = 0; p < raw.length; p++) {
            if (severe(p, ground[p])) protectedHigh.set(p);
        }
        if (log) {
            first = low;
            high = flood.crest(low, ground, null);
            rise = flood.level[low] - ground[low];
        }
        correct();
    }

    private boolean severe(int p, float value) {
        float depth = flood.level[p] - value;
        return depth > 8 && value < raw[p] && depth > natural[p] + SpillClosure.CLOSED_DEPTH;
    }

    private boolean material(int p) {
        int high = flood.crest(p, ground, null);
        double nativePart = raw[high] - raw[p];
        sample(p);
        double spline = section.spline(), fade = section.fade();
        sample(high);
        spline = section.spline() - spline;
        fade = section.fade() - fade;
        return caused(nativePart, spline, fade, flood.level[p] - ground[p]);
    }

    static boolean caused(double nativePart, double spline, double fade, float depth) {
        return nativePart < Math.max(Math.max(spline, fade), depth - nativePart - spline - fade);
    }

    private int witness(boolean exact) {
        int result = -1;
        float worst = 8;
        for (int j = radius - span; j <= radius + span; j++) {
            for (int p = j * edge + radius - span; p <= j * edge + radius + span; p++) {
                float depth = flood.level[p] - ground[p];
                if (depth <= worst || !(ground[p] < raw[p])) continue;
                if (exact && (!selected.get(p) || stalled.get(p) || !severe(p, ground[p]))) continue;
                result = p;
                worst = depth;
            }
        }
        return result;
    }

    // Recompute the shared outlet after every accepted row. The old
    // classification only selects work, it cannot make a failed row pass.
    private void correct() {
        while (low >= 0 && changes < ROUNDS) {
            control.check();
            attempted++;
            before = flood.level[low] - ground[low];
            helpers = basis(low, flood.crest(low, ground, null));
            attempt = 0;
            if (helpers > 0 && tryRow()) return;
            // This row stalled for the current coefficients only. Do not
            // spend an iteration or suppress another low in this window.
            stalled.set(low);
            low = witness(true);
        }
        if (log) {
            residual = "RTF_PITS_RESIDUAL origin=" + section.origin() + " anchor=" + anchor
                + " radius=" + radius + " land=" + state.epochWriteMask.containsCommittedLand(anchor)
                + " low=" + section.worldX(x(first)) + "," + section.worldZ(z(first))
                + " crest=" + section.worldX(x(high)) + "," + section.worldZ(z(high))
                + " rise=" + rise + " native=" + natural[first] + " remaining=" + (flood.level[first] - ground[first])
                + " ticks=" + units / 2 + " unresolved=" + (low >= 0 || !stalled.isEmpty());
        }
        finish(2);
    }

    private void accept(int ticks) {
        System.arraycopy(flood.trial, 0, ground, 0, ground.length);
        units += 2L * ticks;
        changes++;
        // Shared controls and the minimax crest may both have changed.
        stalled.clear();
        low = witness(true);
        correct();
    }

    private void stall() {
        stalled.set(low);
        low = witness(true);
        correct();
    }

    // The acceptance tests use only depths, so every trial is labelled by the raster passes. They give the levels of a
    // full flood. The canonical crest of the few lows that need one is recovered from the levels.
    private boolean tryRow() {
        given = project(helpers, before - Math.max(TARGET, natural[low]));
        if (given == 0) return false;
        System.arraycopy(ground, 0, flood.trial, 0, ground.length);
        refresh(low);
        step = Step.TRIAL;
        return true;
    }

    private void judge() {
        int conflict = -1;
        for (int k = 0; k < ground.length; k++) {
            if (!protectedHigh.get(k) && severe(k, flood.trial[k])) {
                conflict = flood.crest(k, flood.trial, null);
                break;
            }
        }
        if (conflict < 0 && flood.level[low] - flood.trial[low] < before) {
            accept(given);
            return;
        }
        // A neighbouring basin has a conflicting spill surface. Pin
        // just its transmitting controls, not every row in the group.
        if (conflict >= 0) sample(conflict);
        boolean pinned = false;
        for (int j = 0; j < helpers; j++) {
            int q = knot(nodes[j]);
            if (conflict >= 0 && cut[q] != saved[j] && section.tap(x(conflict), z(conflict), nodes[j]) > 0) {
                gain[j] = 0;
                pinned = true;
            }
            cut[q] = saved[j];
            bed[q] = beds[j];
        }
        if (!pinned || ++attempt > helpers || !tryRow()) step = Step.COUPLE;
    }

    // When the old outlet of an adjoining low is also the only usable
    // support here, solve the newly active inequality in the same transaction.
    // No trial may leave a previously safe site in violation.
    private void couple() {
        System.arraycopy(ground, 0, flood.trial, 0, ground.length);
        link = low;
        links = undos = givenTogether = 0;
        if (!tryLink()) step = Step.STALL;
    }

    private boolean tryLink() {
        if (links++ == ROUNDS) return false;
        control.check();
        int n = basis(link, flood.crest(link, flood.trial, null));
        if (n == 0) return false;
        linkBefore = flood.level[link] - flood.trial[link];
        int ticks = project(n, linkBefore - Math.max(TARGET, natural[link]));
        if (ticks == 0) return false;
        for (int j = 0; j < n; j++) {
            undoNode[undos] = nodes[j];
            undoDz[undos] = saved[j];
            undoBed[undos++] = beds[j];
        }
        givenTogether += ticks;
        refresh(link);
        step = Step.COUPLED;
        return true;
    }

    private void judgeCoupled() {
        if (!(flood.level[link] - flood.trial[link] >= linkBefore)) {
            link = -1;
            for (int k = 0; k < ground.length; k++) {
                if (!protectedHigh.get(k) && severe(k, flood.trial[k])
                        && (link < 0 || flood.level[k] - flood.trial[k] > flood.level[link] - flood.trial[link])) link = k;
            }
            if (link >= 0) {
                if (tryLink()) return;
            } else if (!(flood.level[low] - flood.trial[low] >= before)) {
                accept(givenTogether);
                return;
            }
        }
        while (undos > 0) {
            int q = knot(undoNode[--undos]);
            cut[q] = undoDz[undos];
            bed[q] = undoBed[undos];
        }
        step = Step.STALL;
    }

    private void relabel(float[] surface) {
        flood.levels(surface);
        floods++;
    }

    private int basis(int low, int rim) {
        int cell = z(low) / h * width + x(low) / h;
        int n = 0;
        sample(low);
        for (int r = -1; r <= 2; r++) {
            for (int c = -1; c <= 2; c++) {
                int node = cell + r * width + c, q = knot(node);
                if (cut[q] >= -1 || !ValleyGradeProjection.dryBasis(in, node) || !sameBasin(node)) continue;
                double response = section.tap(x(low), z(low), node);
                if (response <= 0) continue;
                remember(node, q);
                nodes[n] = node;
                saved[n] = cut[q];
                beds[n] = bed[q];
                room[n] = Math.floor((-saved[n] - 1) / UNIT);
                gain[n++] = response;
            }
        }
        sample(rim);
        for (int j = 0; j < n; j++) gain[j] = Math.max(0, gain[j] - section.tap(x(rim), z(rim), nodes[j]));
        return n;
    }

    private boolean sameBasin(int node) {
        boolean answer = state.sameEpochBasin(anchor, node);
        event(node << 2 | (answer ? GRANTED : DENIED));
        return answer;
    }

    private void remember(int node, int q) {
        if (touched.get(q)) return;
        touched.set(q);
        event(node << 2 | VISITED);
        event(Float.floatToRawIntBits(cut[q]));
        event(Float.floatToRawIntBits(bed[q]));
    }

    private void event(int value) {
        if (events == null) return;
        if (eventCount < events.length) events[eventCount++] = value;
        else eventCount = events.length + 1;
    }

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
                int q = knot(nodes[j]);
                cut[q] = (float) (saved[j] + ticks * UNIT);
                bed[q] = (float) (beds[j] + ticks * UNIT);
                total += ticks;
                need -= ticks * gain[j];
            }
            active &= ~take;
        }
        return total;
    }

    private void refresh(int low) {
        int col = low % edge, line = low / edge;
        // A low and a second affected sample can be almost four knots apart.
        for (int j = Math.max(0, line - 4 * h); j <= Math.min(edge - 1, line + 4 * h); j++) {
            for (int i = Math.max(0, col - 4 * h); i <= Math.min(edge - 1, col + 4 * h); i++) {
                int p = j * edge + i;
                if (Float.isFinite(raw[p])) flood.trial[p] = sample(p);
            }
        }
    }
}
