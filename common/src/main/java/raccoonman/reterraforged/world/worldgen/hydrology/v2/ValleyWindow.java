package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/**
 * Scratch for square windows of one size. It samples a window on the frozen coefficients, labels its native and its
 * composed surface and marks the hollows under the middle which the cut has made. One lane at a time uses it, only the
 * strips of a window can be sampled by several. The outcome depends on the anchor and the radius alone. The same scratch
 * serves the panels of the joint solve and their trials.
 */
final class ValleyWindow {
    private static final int BLOCK = HeightColumns.PAGE;
    final int radius;
    final int edge;
    private final int h, width;
    private final boolean sections, log;
    private final SolveControl control;
    /** The native surface and the composed one. In a trial the native one is known only under the controls. */
    final float[] raw, initial;
    final ValleyFlood flood;
    private final BitSet qualified, visited, hot, deep;
    private final float[] blockRaw = new float[BLOCK * BLOCK], block = new float[BLOCK * BLOCK];
    /** What {@link #reduce} has selected, by ascending position in the heap, and how many columns keep a further layer. */
    int columns, open, candidates, pits, pools;
    /** Whether the composed surface follows from the native heights alone, bit by bit. */
    boolean exact;
    private int left, top;
    private boolean extend;
    private StringBuilder notes;

    static long bytes(int radius) {
        long size = (2L * radius + 1) * (2L * radius + 1);
        return 2048 + 8L * BLOCK * BLOCK + 24 * size + 32 * Math.ceilDiv(size, 64);
    }

    /** The caller has claimed {@link #bytes}. The control must be fit for a lane. */
    ValleyWindow(int radius, ValleyGradeProjection.Counts stats, SolveControl control) {
        this.radius = radius;
        this.control = control;
        sections = stats.sections;
        log = stats.log;
        var lattice = stats.inputs.state().lattice;
        h = (int) lattice.spacing;
        width = lattice.width;
        edge = 2 * radius + 1;
        flood = ValleyFlood.withoutTrial(edge, control);
        raw = new float[edge * edge];
        initial = new float[raw.length];
        qualified = new BitSet(raw.length);
        visited = new BitSet(raw.length);
        hot = new BitSet(raw.length);
        deep = new BitSet(raw.length);
    }

    void open(int anchor) {
        left = anchor % width * h - radius;
        top = anchor / width * h - radius;
        extend = false;
        notes = null;
        visited.clear();
        hot.clear();
        deep.clear();
    }

    /** Pieces of the window that are sampled one after another. */
    int strips(ValleySection section) { return section.pageRows(top, edge); }

    void sample(int strip, ValleySection section, TerraceDrainage.HeightSource terrain) {
        if (terrain != null) {
            section.loadPageRow(left, top, edge, strip, terrain, raw, initial);
            return;
        }
        // The unrounded surface of the lattice itself is a double, a block load would round it first.
        int rows = section.pageRows(top, edge);
        for (int p = edge * (int) ((long) edge * strip / rows); p < edge * (int) ((long) edge * (strip + 1) / rows); p++) {
            initial[p] = (float) section.sample(x(p), z(p), null);
            raw[p] = Float.isFinite(initial[p]) ? (float) section.raw() : Float.NEGATIVE_INFINITY;
        }
    }

    /** First the native surface, then the composed one. */
    void label(boolean composed) {
        if (!composed) {
            flood.keepDepths(raw);
            return;
        }
        flood.levels(initial);
        qualified.clear();
        for (int p = 0; p < raw.length; p++) {
            float rise = flood.level[p] - initial[p];
            if (initial[p] < raw[p] && rise >= 1 && rise > flood.keptDepth(p) + SpillClosure.CLOSED_DEPTH) qualified.set(p);
        }
    }

    /** Marks the hollows of a labelled window. The section must read the frozen coefficients. */
    void search(ValleySection section) {
        // Each component reached by include lies strictly below one spill
        // level: adjacent submerged cells can escape through each other.
        // No vertex above the highest requested level can supply a crest
        // or end to those components. Keep all ties at the cutoff.
        int span = Math.min(radius - 1, 3 * h);
        float limit = Float.NEGATIVE_INFINITY;
        for (int row = -span; row <= span; row++) {
            int mid = (radius + row) * edge + radius;
            for (int p = mid - span; p <= mid + span; p++) if (wanted(p)) limit = Math.max(limit, flood.level[p]);
        }
        if (limit == Float.NEGATIVE_INFINITY) return;
        flood.discover(initial, limit);
        for (int row = -span; row <= span; row++) {
            int mid = (radius + row) * edge + radius;
            for (int p = mid - span; p <= mid + span; p++) if (!visited.get(p) && wanted(p)) include(p, section);
        }
    }

    private int blocks() { return Math.ceilDiv(edge, BLOCK); }

    // Marks the columns whose height reads one of the controls, in a trial only of those that are corrected, and as
    // qualified the blocks with such columns.
    private void supports(int[] controls, int[] ticks) {
        visited.clear();
        qualified.clear();
        for (int v = 0; v < controls.length; v++) {
            if (ticks != null && ticks[v] == 0) continue;
            int x = controls[v] % width * h - left, z = controls[v] / width * h - top;
            int from = Math.max(0, x - 2 * h + 1), to = Math.min(edge, x + 2 * h);
            if (to <= from) continue;
            int first = Math.max(0, z - 2 * h + 1), end = Math.min(edge, z + 2 * h);
            for (int j = first; j < end; j++) visited.set(j * edge + from, j * edge + to);
            for (int j = first / BLOCK; j <= Math.floorDiv(end - 1, BLOCK); j++) {
                qualified.set(j * blocks() + from / BLOCK, j * blocks() + (to - 1) / BLOCK + 1);
            }
        }
    }

    /** Whether a control bears on a column with ground. Both this and {@link #candidate} belong to {@link #reduce}. */
    boolean mutable(int k) { return visited.get(k) && Float.isFinite(initial[k]); }

    /** Whether a selected column can ever violate a demand. */
    boolean candidate(int code) { return code >= 0 && (mutable(code) || initial[code] < raw[code]); }

    /**
     * Selects the columns of a labelled window that a trial can change or that can answer to one, when these controls
     * may be corrected. Returns the bytes a {@link ValleyPanel} needs for them.
     */
    long reduce(BitSet hollows, int[] controls, boolean terrain) {
        // Without terrain the native surface is a double, and the window has only its float.
        exact = terrain;
        supports(controls, null);
        columns = ValleyTrial.select(edge, initial, flood.level, visited, hollows, flood.outlet, flood.heap);
        open = candidates = pits = pools = 0;
        for (int j = 0; j < columns; j++) {
            if ((j & 4095) == 0) control.check();
            int code = flood.heap[j], k = ValleyTrial.index(code);
            if (mutable(k)) open++;
            if (!candidate(code)) continue;
            candidates++;
            if (flood.keptDepth(k) > 0) pits++;
            if (flood.level[k] > initial[k]) pools++;
        }
        return ValleyPanel.bytes(raw.length, columns, exact ? columns : columns + open, pits, pools);
    }

    /**
     * Composes the columns under the controls from their native heights and the coefficients of the section. With steps
     * only the controls that are corrected count.
     */
    void compose(ValleySection section, int[] controls, int[] ticks) {
        supports(controls, ticks);
        int worldLeft = section.worldX(left), worldTop = section.worldZ(top);
        TerraceDrainage.HeightSource known = (x, z) -> raw[(z - worldTop) * edge + x - worldLeft];
        for (int b = qualified.nextSetBit(0); b >= 0; b = qualified.nextSetBit(b + 1)) {
            control.check();
            int x = b % blocks() * BLOCK, z = b / blocks() * BLOCK;
            int across = Math.min(BLOCK, edge - x), down = Math.min(BLOCK, edge - z);
            section.load(left + x, top + z, across, down, known, blockRaw, block, 0, BLOCK);
            for (int j = 0; j < down; j++) {
                for (int i = 0, k = (z + j) * edge + x; i < across; i++, k++) {
                    if (visited.get(k) && Float.isFinite(raw[k])) initial[k] = block[j * BLOCK + i];
                }
            }
        }
    }

    /** Whether a hollow leaves the window, so that a wider one has to be searched. */
    boolean cut() { return extend; }

    /** Columns of the hollows, row by row in a window of this radius. The set has no spare room. */
    BitSet hot() { return hot.isEmpty() ? new BitSet() : BitSet.valueOf(hot.toLongArray()); }

    boolean deep() { return !deep.isEmpty(); }

    String notes() { return notes == null ? null : notes.toString(); }

    /**
     * Lattice cells with a hollow column deep enough to authorize a correction. Each is doubled, plus one where such a
     * column lies in a hollow of more than eight blocks. This is the last question to a window.
     */
    int[] cells() {
        int side = edge / h + 2, column = Math.floorDiv(left, h), row = Math.floorDiv(top, h), count = 0;
        BitSet marked = visited, severe = qualified;
        marked.clear();
        severe.clear();
        for (int k = hot.nextSetBit(0); k >= 0; k = hot.nextSetBit(k + 1)) {
            if (!(flood.level[k] - initial[k] > (sections ? 2 : 6))) continue;
            int cell = (z(k) / h - row) * side + x(k) / h - column;
            marked.set(cell);
            if (deep.get(k)) severe.set(cell);
        }
        int[] cells = new int[marked.cardinality()];
        for (int cell = marked.nextSetBit(0); cell >= 0; cell = marked.nextSetBit(cell + 1)) {
            cells[count++] = ((row + cell / side) * width + column + cell % side) * 2 + (severe.get(cell) ? 1 : 0);
        }
        return cells;
    }

    private int x(int p) { return left + p % edge; }
    private int z(int p) { return top + p / edge; }

    private boolean wanted(int p) { return flood.level[p] - initial[p] > (sections ? 5 : 7) && qualified.get(p); }

    // Separate native relief from spline and fade. Bank/exact rows are absent
    // from the packing input, so the final product score remains authoritative.
    private boolean material(int p, int high, double rise, ValleySection section) {
        double relief = raw[high] - raw[p];
        section.compose(x(p), z(p), raw[p]);
        double correction = section.spline(), fade = section.fade();
        section.compose(x(high), z(high), raw[high]);
        correction = section.spline() - correction;
        fade = section.fade() - fade;
        return relief < Math.max(Math.max(correction, fade), rise - relief - correction - fade);
    }

    private void include(int p, ValleySection section) {
        int[] pending = flood.heap;
        int count = 1;
        visited.set(p);
        int witness = p;
        pending[0] = p;
        for (int j = 0; j < count; j++) {
            if ((j & 4095) == 0) control.check();
            int k = pending[j];
            if (qualified.get(k) && (initial[k] < initial[witness]
                    || initial[k] == initial[witness] && k < witness)) witness = k;
            count = enlist(k - 1, count);
            count = enlist(k + 1, count);
            count = enlist(k - edge, count);
            count = enlist(k + edge, count);
        }
        // The minimax crest can be inside the panel even when the
        // downstream path merely ends on a higher, artificially open rim.
        boolean cut = flood.truncated(initial, witness);
        int high = flood.outlet[witness];
        boolean selected = material(witness, high, flood.level[witness] - initial[witness], section);
        // A native pocket can have an artificially deepened tributary.
        // Admission applies to the material-excess cells, not to the native hollow.
        boolean mixed = false;
        if (!selected && sections) {
            for (int j = 0; j < count; j++) {
                if ((j & 4095) == 0) control.check();
                int k = pending[j];
                float depth = flood.level[k] - initial[k];
                if (depth <= 8 || !qualified.get(k) || !material(k, flood.outlet[k], depth, section)) continue;
                mixed = true;
                hot.set(k);
                deep.set(k);
                if (!selected || depth > flood.level[witness] - initial[witness]) {
                    witness = k;
                    high = flood.outlet[k];
                    selected = true;
                }
            }
            if (mixed) cut = flood.truncated(initial, witness);
        }
        if (log && (cut || selected)) {
            if (notes == null) notes = new StringBuilder();
            notes.append("RTF_PITS_RIM origin=").append(section.origin()).append(" radius=").append(radius)
                .append(" low=").append(x(witness)).append(',').append(z(witness))
                .append(" saddle=").append(x(high)).append(',').append(z(high))
                .append(" ground=").append(initial[witness]).append(" spill=").append(flood.level[witness])
                .append(" end=").append(initial[flood.end[witness]]).append(" cut=").append(cut)
                .append(" active=").append(selected).append(System.lineSeparator());
        }
        if (!selected) return;
        extend |= cut;
        if (mixed) return;
        boolean severe = sections && flood.level[witness] - initial[witness] > 8;
        for (int j = 0; j < count; j++) {
            hot.set(pending[j]);
            if (severe) deep.set(pending[j]);
        }
    }

    // Boundary vertices and unavailable cells never lie strictly below their escape.
    private int enlist(int k, int count) {
        if (initial[k] < flood.level[k] && !visited.get(k)) {
            visited.set(k);
            flood.heap[count++] = k;
        }
        return count;
    }
}
