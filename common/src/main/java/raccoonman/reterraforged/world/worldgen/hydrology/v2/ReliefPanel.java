package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/**
 * The dense decision of one site: closes the residual dry sills of the quantized material projection inside one square
 * panel. Works on physical coefficients only. A failed inequality in one storage window must not cancel a viable
 * solution on another, independent spline footprint.
 *
 * <p>All changes stay in a private copy of the coefficients the panel can read. The owner opens the panel, lanes sample
 * its strips, {@link ReliefLevels} labels its two layers, and a lane {@link #select}s its lows, each step after the one
 * before. {@link ReliefRows} tries the lows, and the owner commits the outcome.
 */
final class ReliefPanel {
    static final double TARGET = 7.0;
    private static final int ROUNDS = 16;
    /**
     * Trials in a row without a change after which a panel begins no further row. This is a rule and not only speed:
     * the world is the same as without it wherever no panel makes so many. Up to 1,427 have come before a change so
     * far, at a spacing of eight blocks. A wider spacing gives a panel more lows to try.
     */
    static final int TRIALS = 1 << 13;
    // An event is a knot and one of these, and a first visit is followed by the two old coefficients.
    static final int DENIED = 0, GRANTED = 1, VISITED = 2;

    final int radius, edge;
    /** The lows this many blocks around the anchor are its own. */
    final int span;
    final ValleyGradeProjection.Inputs in;
    private final ErosionState state;
    private final SolveControl control;
    private final ValleySection section;
    private final boolean log;
    private final int h, width, reach, trials;
    /** Native and composed heights, and the levels of the composed ones. */
    final float[] raw, ground;
    final float[] level;
    /** Native depths. Infinite where a cell was severe before the first row, for it may stay so. */
    final float[] natural;
    // Labels the composed layer and knows its crests. The rows do not need it.
    private ValleyFlood flood;
    // The cells around the anchor: their native depths, their crests on the present ground, as codes of ReliefPatch or -1
    // as long as they are not known, and those that are to be lifted.
    private final float[] near;
    final int[] crests;
    private final BitSet selected;
    // The codes of the lows left on the present ground, the deepest first.
    private final int[] lows;
    private int count;
    /** Knots on a side of the coefficients, and the lattice column and row of the first one. */
    final int knots;
    int column, row;
    final float[] cut, bed;
    private final BitSet touched;
    private final int[] events;
    private int eventCount;
    /** The site, and the first column and row of the panel in blocks of the lattice. */
    int anchor, left, top;
    private boolean dry;
    boolean outside;
    private Outcome outcome;
    // The rows that ended without a change on the present ground, all trials so far, and those up to the last change.
    private int stalled, floods, useful;
    private int changes, attempted;
    private long units;
    // Offline receipts only (RTF_A9_CPU). They never feed a decision.
    private int spanDeep, spanNative, spanImmaterial, first, high;
    private float rise;
    private String residual;

    /** Knots a panel of this radius reads or writes on each side of its anchor. {@link ReliefWindow} relies on it. */
    static int reach(int radius, int spacing) { return Math.ceilDiv(radius, spacing) + 2; }

    private static int span(int radius, int spacing) { return Math.min(radius - 1, spacing); }

    /** Room for one panel. Without a journal there are no events. */
    static long bytes(int radius, int spacing, int events) {
        long side = 2L * radius + 1, knots = 2L * reach(radius, spacing) + 1, middle = 2L * span(radius, spacing) + 1;
        return 8192 + 16 * side * side + rowBytes(radius) + Math.ceilDiv(side * side, 8L) + 9 * knots * knots + 4L * events
            + 20 * middle * middle + ReliefRows.bytes(middle * middle);
    }

    /** The part of the room that is for the rows once the lows are selected. Until then the labels need two thirds of it. */
    static long rowBytes(int radius) { return 12 * (2L * radius + 1) * (2L * radius + 1); }

    /** The section must read the live coefficients. The control must be fit for the lanes. */
    ReliefPanel(ValleyGradeProjection.Inputs in, ValleySection section, int radius, int events, boolean log,
                int trials, SolveControl control) {
        this.in = in;
        this.radius = radius;
        this.trials = trials;
        this.control = control;
        this.log = log;
        state = in.state();
        h = (int) state.lattice.spacing;
        width = state.lattice.width;
        edge = 2 * radius + 1;
        span = span(radius, h);
        reach = reach(radius, h);
        knots = 2 * reach + 1;
        raw = new float[edge * edge];
        ground = new float[raw.length];
        natural = new float[raw.length];
        level = new float[raw.length];
        cut = new float[knots * knots];
        bed = new float[cut.length];
        touched = new BitSet(cut.length);
        crests = new int[(2 * span + 1) * (2 * span + 1)];
        near = new float[crests.length];
        lows = new int[crests.length];
        selected = new BitSet(raw.length);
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
        /** Whether {@link #TRIALS} has kept it from lows that were still to be tried. */
        final boolean stopped;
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
            stopped = panel.hasMore();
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
        outside = false;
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
        if (flood == null) flood = ValleyFlood.overLevels(edge, control, level);
        touched.clear();
        selected.clear();
        count = stalled = eventCount = changes = attempted = floods = useful = 0;
        units = 0;
        spanDeep = spanNative = spanImmaterial = 0;
        residual = null;
        outcome = null;
    }

    void local(ValleySection reader, TerraceDrainage.HeightSource terrain, boolean exits) {
        new ReliefBasin(this, reader, terrain, flood, control).run(selected);
        try {
            select(exits);
        } catch (ReliefBasin.Outside beyond) {
            outside = true;
            finish(0);
        }
    }

    /** Strips of this panel that can be sampled at once. */
    int rows() { return section.pageRows(top, edge); }

    /** Samples one strip with the section and the terrain of the calling lane. */
    void sample(int strip, ValleySection reader, TerraceDrainage.HeightSource terrain) {
        reader.loadPageRow(left, top, edge, strip, terrain, raw, ground);
    }

    /** Labels some rows of the composed layer (0) or of the native layer (1). The two share no array. */
    LevelRaster raster(int layer, int top, int bottom) {
        return layer == 0 ? flood.rows(ground, top, bottom)
            : new LevelRaster(edge, top, bottom, raw, natural, flood.heap, control);
    }

    /** Once both layers have their levels: the native depths of some rows, and which of their cells are severe. */
    void depths(int top, int bottom) {
        for (int j = Math.max(top, radius - span); j < Math.min(bottom, radius + span + 1); j++) {
            for (int p = j * edge + radius - span; p <= j * edge + radius + span; p++) {
                near[middle(p)] = natural[p] - raw[p];
            }
        }
        for (int p = top * edge; p < bottom * edge; p++) {
            float depth = natural[p] - raw[p];
            natural[p] = severe(p, depth) ? Float.POSITIVE_INFINITY : depth;
        }
    }

    /** Selects the lows. Afterwards there are some to try, or the {@link #outcome} is there. */
    void select() { select(true); }

    private void select(boolean exits) {
        int result = selected(exits);
        if (result < 2) finish(result);
    }

    /** The row phase can reclaim the two integer planes after selection. */
    void lendFlood() { flood = null; }

    Outcome outcome() { return outcome; }

    /** Lows left to try on the present ground. */
    int lows() { return count; }

    /** The place of the next low that counts. The rows of those before it have stalled. */
    int next() { return stalled; }

    /** Whether the panel goes on with its next low. */
    boolean goesOn() { return hasMore() && floods - useful < trials; }

    private boolean hasMore() { return stalled < count && changes < ROUNDS; }

    int low(int place) { return lows[place]; }

    /** The native depth of a cell that may not be severe, or of a low. */
    float natural(int k) {
        int p = index(k);
        return natural[p] < Float.POSITIVE_INFINITY ? natural[p] : near[middle(p)];
    }

    /** The crest of a low on the present ground, or -1 when nobody has searched it yet. */
    int crest(int k) { return crests[middle(index(k))]; }

    /** The row of the next low has changed nothing. */
    void stall(int trials, int[] events) {
        count(trials, events);
        stalled++;
    }

    /** Takes over the row of the next low. No other row may be open. The old lows were chosen for the old ground. */
    void accept(ReliefRow row) {
        count(row.trials, row.events());
        row.keep();
        units += 2L * row.given;
        changes++;
        useful = floods;
        stalled = 0;
        Arrays.fill(crests, -1);
        list();
    }

    private void count(int trials, int[] events) {
        attempted++;
        floods += trials;
        for (int event : events) {
            int q = knot(event >> 2);
            if ((event & 3) != VISITED) event(event);
            else if (!touched.get(q)) {
                touched.set(q);
                event(event);
                event(Float.floatToRawIntBits(cut[q]));
                event(Float.floatToRawIntBits(bed[q]));
            }
        }
    }

    private void event(int value) {
        if (events == null) return;
        if (eventCount < events.length) events[eventCount++] = value;
        else eventCount = events.length + 1;
    }

    /** Ends the panel with what the accepted rows have made of it. */
    void finish() {
        if (log) {
            residual = "RTF_PITS_RESIDUAL origin=" + section.origin() + " anchor=" + anchor
                + " radius=" + radius + " land=" + state.epochWriteMask.containsCommittedLand(anchor)
                + " low=" + section.worldX(x(code(first))) + "," + section.worldZ(z(code(first)))
                + " crest=" + section.worldX(x(code(high))) + "," + section.worldZ(z(code(high)))
                + " rise=" + rise + " native=" + near[middle(first)] + " remaining=" + (level[first] - ground[first])
                + " ticks=" + units / 2 + " unresolved=" + (count > 0);
        }
        finish(2);
    }

    private void finish(int result) { outcome = new Outcome(this, result); }

    /** The events did not fit. The site has to be decided again with room for more. */
    boolean truncated() { return events != null && eventCount > events.length; }

    /** The most knots this site can visit. */
    int knots() { return cut.length; }

    /** The lattice column of a cell in blocks. Cells have the codes of {@link ReliefPatch}. */
    int x(int k) { return left + k % ReliefPatch.ROW; }
    int z(int k) { return top + k / ReliefPatch.ROW; }

    /** The place of a node among the coefficients. */
    int knot(int node) { return (node / width - row) * knots + node % width - column; }

    private int node(int q) { return (row + q / knots) * width + column + q % knots; }
    private int code(int p) { return p / edge * ReliefPatch.ROW + p % edge; }
    private int index(int k) { return k / ReliefPatch.ROW * edge + k % ReliefPatch.ROW; }
    private int middle(int p) { return (p / edge - radius + span) * (2 * span + 1) + p % edge - radius + span; }

    private boolean changed(int q) {
        int node = node(q);
        return Float.floatToRawIntBits(cut[q]) != Float.floatToRawIntBits(in.dz()[node])
            || Float.floatToRawIntBits(bed[q]) != Float.floatToRawIntBits(in.floor()[node]);
    }

    private boolean deep() {
        for (int j = radius - span; j <= radius + span; j++) {
            for (int p = j * edge + radius - span; p <= j * edge + radius + span; p++) {
                if (level[p] - ground[p] > 8 && ground[p] < raw[p]) return true;
            }
        }
        return false;
    }

    private int selected(boolean exits) {
        if (!deep()) return 0;
        for (int j = radius - span; j <= radius + span; j++) {
            for (int p = j * edge + radius - span; p <= j * edge + radius + span; p++) {
                boolean severe = natural[p] == Float.POSITIVE_INFINITY;
                if (severe) selected.set(p);
                if (log && level[p] - ground[p] > 8 && ground[p] < raw[p]) {
                    spanDeep++;
                    if (!severe) spanNative++;
                }
            }
        }
        if (selected.isEmpty()) return 1;
        if (exits && !dry) dry = flood.finiteEnd(ground, selected);
        for (int p = selected.nextSetBit(0); p >= 0; p = selected.nextSetBit(p + 1)) {
            if (material(p)) continue;
            selected.clear(p);
            spanImmaterial++;
        }
        list();
        if (count == 0) return 1;
        first = index(lows[0]);
        if (log) {
            high = flood.crest(first, ground, null);
            rise = level[first] - ground[first];
        }
        Arrays.fill(crests, -1);
        for (int p = selected.nextSetBit(0); p >= 0; p = selected.nextSetBit(p + 1)) {
            if (flood.outlet[p] >= 0) crests[middle(p)] = code(flood.outlet[p]);
        }
        return 2;
    }

    // Recompute the shared outlet after every accepted row. The old
    // classification only selects work, it cannot make a failed row pass.
    private void list() {
        long[] order = new long[selected.cardinality()];
        int n = 0;
        for (int p = selected.nextSetBit(0); p >= 0; p = selected.nextSetBit(p + 1)) {
            if (severe(p, near[middle(p)])) order[n++] = (long) -ValleyFlood.order(level[p] - ground[p]) << 32 | code(p);
        }
        Arrays.sort(order, 0, n);
        for (int j = 0; j < n; j++) lows[j] = (int) order[j];
        count = n;
    }

    private boolean severe(int p, float natural) {
        float depth = level[p] - ground[p];
        return depth > 8 && ground[p] < raw[p] && depth > natural + SpillClosure.CLOSED_DEPTH;
    }

    private boolean material(int p) {
        int high = flood.crest(p, ground, null);
        double nativePart = raw[high] - raw[p];
        sample(p);
        double spline = section.spline(), fade = section.fade();
        sample(high);
        spline = section.spline() - spline;
        fade = section.fade() - fade;
        return caused(nativePart, spline, fade, level[p] - ground[p]);
    }

    private void sample(int p) { section.compose(left + p % edge, top + p / edge, raw[p]); }

    static boolean caused(double nativePart, double spline, double fade, float depth) {
        return nativePart < Math.max(Math.max(spline, fade), depth - nativePart - spline - fade);
    }
}
