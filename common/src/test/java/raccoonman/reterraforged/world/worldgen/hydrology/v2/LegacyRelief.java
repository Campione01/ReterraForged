package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/**
 * Certify residual dry sills in the quantized material projection. Work on
 * physical coefficients only. A failed inequality in one storage window must
 * not cancel a viable solution on another, independent spline footprint.
 */
final class LegacyRelief {
    private static final int RADIUS = 384;
    private static final double TARGET = 7.0;
    private static final double UNIT = StoredForm.Z_QUANTUM;
    private final ValleyGradeProjection.Inputs in;
    private final ValleyGradeProjection.Counts stats;
    private final ErosionState state;
    private final ReadParameters read;
    private ValleySection section;
    private final TerraceDrainage.HeightSource source;
    private final int h, width, ox, oz;
    private final int[] nodes = new int[16];
    private final double[] gain = new double[16], room = new double[16];
    private final float[] saved = new float[16], beds = new float[16];
    private final BitSet candidates, extended, downstream;
    private boolean dryExit;
    private int mandatory, additional, unresolvedExits;
    private LegacyPaths routes;
    private static final int ROUNDS = 16;
    // Cells one panel may visit to prove native depth before the dense
    // panel decides instead.
    private static final int NATIVE_BUDGET = 1 << 18;
    static final long JOURNAL_MARGIN = 1024;
    private Native proof;
    private final int[] undoNode = new int[16 * ROUNDS];
    private final float[] undoDz = new float[undoNode.length], undoBed = new float[undoNode.length];
    private int left, top, cursor;
    private float[] raw, ground, natural;
    private final TerraceDrainage.HeightSource local = (x, z) -> raw[cursor];
    private LegacyFlood flood;
    private BitSet protectedHigh, selected, stalled;
    private int examined, expanded, dense, changes, attempted;
    private long units;
    // Offline receipts only (RTF_A9_CPU). They never feed a decision.
    private int probeReason, spanDeep, spanNative, spanImmaterial, panelFloods;
    private long floods;
    private int trials;
    // The capture journal is optional. Its arrays and the receipt built
    // from them live in the handoff room the memo already reserved, never
    // in the workspace, and the journal is dropped when they would not fit.
    private boolean journal;
    private long journalRoom, journalBytes, journalPeak;
    private int[] queries = new int[0], firstNodes = new int[0], slots = new int[0];
    private long[] firstBits = new long[0];
    private int asked, remembered;

    // The two packs of one solve share the projection handoff. Equal digests
    // and equal recorded basin answers reproduce every decision of the first
    // pass, so its exact coefficients are applied instead of solving again.
    static void settle(ValleyGradeProjection.Inputs in, ReadParameters read, TerraceDrainage.HeightSource base,
                       int ox, int oz, ValleyGradeProjection.Counts stats) {
        var water = ValleyWater.prepare(stats.network, in, read, base, ox, oz, stats.workspace);
        var previous = stats.previous == null ? null : stats.previous.book.relief();
        var capture = stats.capture == null ? null : stats.capture.book;
        byte[] key = null;
        if (previous != null || capture != null) {
            long start = stats.log ? ValleyGradeProjection.cpu() : 0;
            stats.workspace.claim(ValleyReceipts.KEY_BYTES);
            try {
                key = ValleyReceipts.reliefKey(in, water);
            } finally {
                stats.workspace.release(ValleyReceipts.KEY_BYTES);
            }
            if (stats.log) stats.keyNs += ValleyGradeProjection.cpu() - start;
            if (previous != null && previous.replay(in, key)) {
                stats.reliefReplayed = true;
                if (stats.log) {
                    System.err.println("RTF_PITS_RELIEF origin=" + ox + "," + oz + " replay=true nodes="
                        + previous.nodes().length + " queries=" + previous.queries().length / 2
                        + " cpuNs=" + (ValleyGradeProjection.cpu() - start));
                }
                return;
            }
        }
        var relief = new LegacyRelief(in, read, water == null ? base : water, ox, oz, stats);
        if (capture != null) {
            // The margin covers the digest and the array headers the
            // journal does not count one by one.
            relief.journal = true;
            relief.journalRoom = capture.spare() - JOURNAL_MARGIN;
        }
        relief.run();
        if (capture != null) {
            var receipt = relief.receipt(key);
            stats.reliefCaptured = receipt != null;
            stats.journalPeak = relief.journalPeak;
            capture.saveRelief(receipt);
            if (stats.log) {
                System.err.println("RTF_PITS_CAPTURE origin=" + ox + "," + oz + " journal=" + (receipt != null)
                    + " kept=" + (receipt != null && capture.relief() == receipt)
                    + " nodes=" + (receipt == null ? -1 : receipt.nodes().length)
                    + " queries=" + (receipt == null ? -1 : receipt.queries().length / 2)
                    + " bytes=" + (receipt == null ? -1 : receipt.bytes()) + " peak=" + relief.journalPeak
                    + " room=" + relief.journalRoom);
            }
        }
    }

    private boolean borrow(long bytes) {
        if (bytes > journalRoom - journalBytes) return false;
        journalBytes += bytes;
        journalPeak = Math.max(journalPeak, journalBytes);
        return true;
    }

    private void giveBack(long bytes) { journalBytes -= bytes; }

    private void drop() {
        journalBytes = 0;
        journal = false;
        queries = firstNodes = slots = new int[0];
        firstBits = new long[0];
        asked = remembered = 0;
    }

    // The answer is stored in the sign of the second index.
    private boolean sameBasin(int anchor, int node) {
        boolean answer = state.sameEpochBasin(anchor, node);
        if (!journal) return answer;
        if (2 * asked + 2 > queries.length) {
            int old = queries.length, grown = Math.max(64, 2 * old);
            if (!borrow(4L * grown + 16)) {
                drop();
                return answer;
            }
            queries = java.util.Arrays.copyOf(queries, grown);
            if (old > 0) giveBack(4L * old + 16);
        }
        queries[2 * asked] = anchor;
        queries[2 * asked + 1] = answer ? node : ~node;
        asked++;
        return answer;
    }

    private void remember(int node) {
        if (!journal || seen(node)) return;
        if (remembered == firstNodes.length) {
            int old = firstNodes.length, grown = Math.max(64, 2 * old);
            if (!borrow(20L * grown + 48)) {
                drop();
                return;
            }
            firstNodes = java.util.Arrays.copyOf(firstNodes, grown);
            firstBits = java.util.Arrays.copyOf(firstBits, grown);
            slots = new int[2 * grown];
            java.util.Arrays.fill(slots, -1);
            for (int j = 0; j < remembered; j++) slots[slot(firstNodes[j])] = firstNodes[j];
            if (old > 0) giveBack(20L * old + 48);
        }
        slots[slot(node)] = node;
        firstNodes[remembered] = node;
        firstBits[remembered++] = (long) Float.floatToRawIntBits(in.dz()[node]) << 32
            | Integer.toUnsignedLong(Float.floatToRawIntBits(in.floor()[node]));
    }

    // Open addressing at most half full. Node indices are never negative.
    private int slot(int node) {
        int mask = slots.length - 1, s = (node * 0x9E3779B1 >>> 7) & mask;
        while (slots[s] >= 0 && slots[s] != node) s = (s + 1) & mask;
        return s;
    }

    private boolean seen(int node) { return slots.length > 0 && slots[slot(node)] == node; }

    // Only nodes whose final bits differ are replayed, in first-seen order.
    private ValleyReceipts.Relief receipt(byte[] key) {
        if (!journal) return null;
        int count = 0;
        for (int j = 0; j < remembered; j++) if (changed(firstNodes[j], firstBits[j])) count++;
        if (!borrow(ValleyReceipts.Relief.bound(count, asked))) {
            drop();
            return null;
        }
        int[] list = new int[count], before = new int[2 * count], after = new int[2 * count];
        int c = 0;
        for (int j = 0; j < remembered; j++) {
            int node = firstNodes[j];
            long old = firstBits[j];
            if (!changed(node, old)) continue;
            list[c] = node;
            before[2 * c] = (int) (old >>> 32);
            before[2 * c + 1] = (int) old;
            after[2 * c] = Float.floatToRawIntBits(in.dz()[node]);
            after[2 * c + 1] = Float.floatToRawIntBits(in.floor()[node]);
            c++;
        }
        var receipt = new ValleyReceipts.Relief(key, list, before, after, java.util.Arrays.copyOf(queries, 2 * asked));
        drop();
        return receipt;
    }

    private boolean changed(int node, long old) {
        return Float.floatToRawIntBits(in.dz()[node]) != (int) (old >>> 32)
            || Float.floatToRawIntBits(in.floor()[node]) != (int) old;
    }

    LegacyRelief(ValleyGradeProjection.Inputs in, ReadParameters read, TerraceDrainage.HeightSource base,
                 int ox, int oz, ValleyGradeProjection.Counts stats) {
        this.in = in;
        this.stats = stats;
        state = in.state();
        source = base;
        this.ox = ox;
        this.oz = oz;
        h = (int) state.lattice.spacing;
        width = state.lattice.width;
        this.read = read;
        // The section and the coarse search are charged when a site needs
        // them. A pass without an eligible deep site allocates neither.
        stats.workspace.claim(16384L + 24L * Math.ceilDiv(state.lattice.size, 64));
        candidates = new BitSet(state.lattice.size);
        extended = new BitSet(state.lattice.size);
        downstream = new BitSet(state.lattice.size);
    }

    private void open() {
        int side = Math.max(16 * h, Math.min(48 * h, RADIUS * 2)) + 1;
        stats.workspace.claim(16L * side * side);
        byte[] material = source instanceof ValleyWater water
            ? water.materialFlags(in.flags(), stats.workspace, in.control()) : in.flags();
        section = new ValleySection(state, ox, oz, in.dz(), in.floor(), material, in.extra(), read);
        section.begin(stats);
    }

    private String origin() { return ox + "," + oz; }

    /** The sites the survey finds, on the present coefficients. */
    BitSet survey() {
        discover();
        return candidates;
    }

    // The survey is frozen until every candidate has been discovered.
    private void discover() {
        for (int i = 0; i < state.lattice.size; i++) {
            if ((i & 4095) == 0) in.control().check();
            if (in.dz()[i] > -4 || !eligible(i)) continue;
            if (!state.epochWriteMask.containsCommittedLand(i)) mandatory++;
            examined++;
            if (section == null) open();
            double near = section.measure(i, false, source);
            if (near < TARGET) {
                // A finite exit on a local rim is only a lower bound.
                // A survey interrupted by wet contact need not have set lowKey.
                long low = near == 0 ? surveyLow(i) : section.lowKey();
                if (low == -1) continue;
                if (routes == null) routes = new LegacyPaths(section, source, in, stats.workspace);
                if (routes.drains(low, TARGET)) continue;
            }
            boolean wide = exposed(i);
            candidates.set(i);
            if (wide) extended.set(i);
        }
    }

    void run() {
        long start = time();
        long worker = stats.workerNs;
        discover();
        long survey = time();
        if (routes != null) {
            routes = null;
            stats.workspace.release(LegacyPaths.bytes(LegacyPaths.capacity(state.lattice.size)));
        }
        solve(Math.min(RADIUS, 8 * h), candidates);
        solve(RADIUS, extended);
        // A finite end on an artificial boundary is not a discharge
        // certificate. Follow the low across the adjoining panel, after
        // the projection at every nearer outlet is known.
        solve(2 * RADIUS, downstream);
        if (stats.log) {
            System.err.println("RTF_PITS_RELIEF origin=" + origin() + " examined=" + examined
                + " committedGrade=" + mandatory + " downstream=" + downstream.cardinality()
                + " unresolvedExits=" + unresolvedExits + " extraDense=" + additional + " dense=" + dense + " panels=" + candidates.cardinality() + " wide=" + expanded + " attempts=" + attempted
                + " changes=" + changes + " returnedUnits=" + units + " surveyNs=" + (survey - start)
                + " workerNs=" + (stats.workerNs - worker) + " cpuNs=" + (time() - start));
        }
    }

    private long time() { return stats.log ? ValleyGradeProjection.cpu() + stats.workerNs : 0; }

    // A dry basis has zero response at both end knots. Keep the original
    // halo around lakes, the domain boundary and restored terrain. Exclude
    // every control with nonzero response at a channel control.
    private boolean eligible(int i) {
        return ValleyGradeProjection.dryBasis(in, i);
    }

    private boolean exposed(int i) {
        for (int z = -2; z <= 2; z++) {
            for (int x = -2; x <= 2; x++) {
                if ((in.extra()[i + z * width + x] & StoredForm.WRITE_SUPPORT) == 0) return true;
            }
        }
        return false;
    }

    private long surveyLow(int node) {
        int cx = node % width * h, cz = node / width * h;
        int pitch = Math.max(1, h / 4);
        int half = h / (2 * pitch) * pitch;
        long low = -1;
        double best = Double.POSITIVE_INFINITY;
        for (int z = cz - half; z <= cz + half; z += pitch) {
            for (int x = cx - half; x <= cx + half; x += pitch) {
                double value = section.survey(x, z, source);
                if (Double.isFinite(value) && value < best) {
                    low = ((long) z << 32) | Integer.toUnsignedLong(x);
                    best = value;
                }
            }
        }
        return low;
    }

    private void solve(int radius, BitSet sites) {
        int edge = 2 * radius + 1;
        long bytes = 4096L + 33L * edge * edge;
        long stageStart = time(), stageWorker = stats.workerNs;
        int stageSites = 0, stageDense = dense, stageChanges = changes;
        long stageFloods = floods;
        for (int i = sites.nextSetBit(0); i >= 0; i = sites.nextSetBit(i + 1)) {
            if (sites == candidates && extended.get(i)) continue;
            in.control().check();
            if (flood == null) {
                stats.workspace.claim(bytes);
                flood = new LegacyFlood(edge, in.control());
                raw = new float[edge * edge];
                ground = new float[raw.length];
                natural = new float[raw.length];
                stalled = new BitSet(raw.length);
                selected = new BitSet(raw.length);
                protectedHigh = new BitSet(raw.length);
                // A 384 panel also decides the downstream set through its
                // dry exits, so only the other stages skip a panel that
                // cannot select a low. The probe borrows panel scratch
                // that the dense panel overwrites before reading.
                if (sites != extended && raw.length <= Native.MAX_SIZE) {
                    proof = new Native(edge, raw, flood.trial, flood.outlet, natural, flood.level, NATIVE_BUDGET,
                        this::touch, in.control());
                }
            }
            if (sites == extended) expanded++;
            stageSites++;
            dryExit = false;
            panel(i, radius);
            if (dryExit) {
                if (sites == candidates) extended.set(i);
                else if (sites == extended) downstream.set(i);
                else unresolvedExits++;
            }
        }
        if (stats.log) {
            System.err.println("RTF_PITS_STAGE origin=" + origin() + " radius=" + radius + " sites=" + stageSites
                + " dense=" + (dense - stageDense) + " changes=" + (changes - stageChanges)
                + " floods=" + (floods - stageFloods) + " cpuNs=" + (time() - stageStart)
                + " workerNs=" + (stats.workerNs - stageWorker));
        }
        if (flood != null) {
            flood = null;
            raw = ground = natural = null;
            stalled = selected = protectedHigh = null;
            stats.workspace.release(bytes);
        }
        proof = null;
    }

    private int x(int p) { return left + p % flood.edge; }
    private int z(int p) { return top + p / flood.edge; }

    private float sample(int p) {
        cursor = p;
        return (float) section.sample(x(p), z(p), local);
    }

    // Demand-driven exact exclusion. A low with a path at most eight
    // above it cannot be severe. If its escape L is higher, every point
    // connected to it strictly below L has exactly the same minimax label.
    // The exit of that strict component is a neighbouring L vertex. Test
    // all such crests, including ties, before ruling out a material cause.
    private int search, heapSize;
    private float ceiling;

    private boolean needsPanel(int radius) {
        java.util.Arrays.fill(flood.end, 0);
        protectedHigh.clear();
        if (proof != null) proof.reset();
        int side = flood.edge;
        int span = Math.min(radius - 1, h);
        int centre = ground.length / 2;
        search = 0;
        for (;;) {
            int low = -1;
            for (int j = -span; j <= span; j++) {
                int start = centre + j * side;
                for (int k = start - span; k <= start + span; k++) {
                    if (protectedHigh.get(k)) continue;
                    touch(k);
                    if (ground[k] < raw[k] && (low < 0 || ground[k] < ground[low])) low = k;
                }
            }
            if (low < 0) return false;
            if (probe(low)) return true;
        }
    }

    /** The scan alone, on the present coefficients: 0 when the site needs no panel, else the reason, and 4 for a dry exit. */
    int scan(int anchor, int radius, boolean proven) {
        int edge = 2 * radius + 1;
        if (section == null) open();
        if (flood == null || flood.edge != edge) {
            flood = new LegacyFlood(edge, in.control());
            raw = new float[edge * edge];
            ground = new float[raw.length];
            natural = new float[raw.length];
            protectedHigh = new BitSet(raw.length);
        }
        proof = proven ? new Native(edge, raw, flood.trial, flood.outlet, natural, flood.level, NATIVE_BUDGET, this::touch, in.control()) : null;
        left = anchor % width * h - radius;
        top = anchor / width * h - radius;
        dryExit = false;
        return (needsPanel(radius) ? probeReason : 0) + (dryExit ? 4 : 0);
    }

    private void touch(int k) {
        if (flood.end[k] != 0) return;
        // Never consume the cached composed value after a coefficient
        // changes. Availability and native ground remain invariant.
        double val = section.survey(x(k), z(k), source);
        raw[k] = Double.isFinite(val) ? (float) section.raw() : Float.NEGATIVE_INFINITY;
        ground[k] = Float.isFinite(raw[k]) ? sample(k) : Float.NEGATIVE_INFINITY;
        flood.end[k] = 1;
    }

    private boolean probe(int low) {
        search++;
        int side = flood.edge, size = ground.length;
        ceiling = ground[low] + 8;
        if (ceiling - ground[low] > 8) ceiling = Math.nextDown(ceiling);
        float spill = ceiling;
        int popped = 0, prefix = 0;
        heapSize = 0;
        offer(low);
        while (heapSize > 0) {
            if ((popped & 8191) == 0) in.control().check();
            int k = pop();
            if (ground[k] > spill) {
                spill = ground[k];
                prefix = popped;
            }
            flood.heap[size - 1 - popped++] = k;
            if (!Float.isFinite(ground[k]) || k < side || k >= size - side
                    || k % side == 0 || k % side == side - 1) break;
            offer(k - side);
            offer(k - 1);
            offer(k + 1);
            offer(k + side);
        }
        if (Float.isFinite(ground[flood.heap[size - popped]])) dryExit = true;
        if (spill <= ceiling) {
            for (int j = size - popped; j < size; j++) protectedHigh.set(flood.heap[j]);
            return false;
        }
        // The popped suffix contains all strict members before the first
        // extraction at L. Its complement can hold the boundary without
        // allocating another array. A visited stamp deduplicates crests.
        int crests = 0;
        for (int j = size - prefix; j < size; j++) {
            int k = flood.heap[j];
            protectedHigh.set(k);
            crests = ring(k - side, spill, crests);
            crests = ring(k - 1, spill, crests);
            crests = ring(k + 1, spill, crests);
            crests = ring(k + side, spill, crests);
        }
        int radius = side / 2;
        int comparisons = 0;
        for (int j = size - prefix; j < size; j++) {
            int k = flood.heap[j];
            if (!(ground[k] < raw[k]) || spill - ground[k] <= 8
                    || Math.abs(k % side - radius) > h || Math.abs(k / side - radius) > h) continue;
            flood.level[k] = spill;
            for (int i = 0; i < crests; i++) {
                if ((comparisons++ & 4095) == 0) in.control().check();
                flood.outlet[k] = flood.heap[i];
                if (material(k)) {
                    if (proof != null && !proof.excess(k, spill - ground[k])) break;
                    probeReason = 1;
                    return true;
                }
            }
        }
        probeReason = 2;
        return crests == 0;
    }

    private int ring(int k, float spill, int n) {
        if (ground[k] == spill && flood.end[k] == -search) {
            flood.end[k] = 1;
            flood.heap[n++] = k;
        }
        return n;
    }

    private void offer(int k) {
        if (flood.end[k] == -search) return;
        touch(k);
        flood.end[k] = -search;
        int pos = heapSize++;
        while (pos > 0) {
            int parent = (pos - 1) >>> 1;
            if (!earlier(k, flood.heap[parent])) break;
            flood.heap[pos] = flood.heap[parent];
            pos = parent;
        }
        flood.heap[pos] = k;
    }

    private boolean earlier(int a, int b) {
        float x = Math.max(ceiling, ground[a]), y = Math.max(ceiling, ground[b]);
        return x < y || x == y && a < b;
    }

    private int pop() {
        int result = flood.heap[0], last = flood.heap[--heapSize], pos = 0;
        while (2 * pos + 1 < heapSize) {
            int child = 2 * pos + 1;
            if (child + 1 < heapSize && earlier(flood.heap[child + 1], flood.heap[child])) child++;
            if (!earlier(flood.heap[child], last)) break;
            flood.heap[pos] = flood.heap[child];
            pos = child;
        }
        flood.heap[pos] = last;
        return result;
    }

    private void panel(int anchor, int radius) {
        left = anchor % width * h - radius;
        top = anchor / width * h - radius;
        if (!needsPanel(radius)) return;
        long start = time(), worker = stats.workerNs;
        boolean exitBefore = dryExit;
        spanDeep = spanNative = spanImmaterial = panelFloods = 0;
        int outcome = dense(anchor, radius);
        if (stats.log) {
            System.err.println("RTF_PITS_PANEL origin=" + origin() + " anchor=" + anchor
                + " x=" + (ox + x(flood.edge * radius + radius)) + " z=" + (oz + z(flood.edge * radius + radius))
                + " radius=" + radius + " reason=" + probeReason + " outcome=" + outcome
                + " deep=" + spanDeep + " nativeDeep=" + spanNative + " immaterial=" + spanImmaterial
                + " probeExit=" + exitBefore + " exit=" + dryExit + " floods=" + panelFloods
                + " cpuNs=" + (time() - start) + " workerNs=" + (stats.workerNs - worker));
        }
    }

    // Outcome 0: no deep composed low, 1: nothing selected, 2: corrected.
    private int dense(int anchor, int radius) {
        int side = flood.edge;
        dense++;
        if (radius > RADIUS) additional++;
        // After discovery only the raw layer of the survey is immutable.
        // Bound the terrain cache working set per prefetch. Read each
        // strip before the next one can evict its slots.
        int block = 2 * RADIUS + 1;
        for (int row = 0; row < side; row += block) {
            for (int col = 0; col < side; col += block) {
                int endX = Math.min(side, col + block), endZ = Math.min(side, row + block);
                section.prepare(left + col, top + row, Math.min(endX - col, endZ - row), source);
                for (int z = row; z < endZ; z++) {
                    if ((z & 15) == 0) in.control().check();
                    for (int p = z * side + col; p < z * side + endX; p++) touch(p);
                }
            }
        }
        flood.levels(ground);
        int low = witness(radius, false);
        if (low < 0) return 0;
        flood.levels(raw);
        for (int p = 0; p < raw.length; p++) natural[p] = flood.level[p] - raw[p];
        flood.compute(ground);
        stalled.clear();
        selected.clear();
        int span = Math.min(radius - 1, h);
        for (int j = radius - span; j <= radius + span; j++) {
            for (int p = j * side + radius - span; p <= j * side + radius + span; p++) {
                if (stats.log && flood.level[p] - ground[p] > 8 && ground[p] < raw[p]) {
                    spanDeep++;
                    if (!severe(p, ground[p])) spanNative++;
                }
                if (!severe(p, ground[p])) continue;
                if (Float.isFinite(ground[flood.end[p]])) dryExit = true;
                if (material(p)) selected.set(p);
                else if (stats.log) spanImmaterial++;
            }
        }
        low = witness(radius, true);
        if (low < 0) return 1;
        protectedHigh.clear();
        for (int p = 0; p < raw.length; p++) {
            if (severe(p, ground[p])) protectedHigh.set(p);
        }
        correct(anchor, radius, low);
        return 2;
    }

    private boolean severe(int p, float value) {
        float depth = flood.level[p] - value;
        return depth > 8 && value < raw[p] && depth > natural[p] + SpillClosure.CLOSED_DEPTH;
    }

    private boolean material(int p) {
        int high = flood.outlet[p];
        double nativePart = raw[high] - raw[p];
        sample(p);
        double spline = section.spline(), fade = section.fade();
        sample(high);
        spline = section.spline() - spline;
        fade = section.fade() - fade;
        return nativePart < Math.max(Math.max(spline, fade),
            flood.level[p] - ground[p] - nativePart - spline - fade);
    }

    private int witness(int radius, boolean exact) {
        int result = -1;
        float worst = 8;
        int span = Math.min(radius - 1, h);
        for (int j = radius - span; j <= radius + span; j++) {
            for (int p = j * flood.edge + radius - span; p <= j * flood.edge + radius + span; p++) {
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
    private void correct(int anchor, int radius, int low) {
        int count = 0;
        float start = flood.level[low] - ground[low];
        int first = low, high = flood.outlet[low];
        int accepted = 0;
        trials = 0;
        while (low >= 0 && accepted < ROUNDS && trials < stats.panelTrials) {
            in.control().check();
            attempted++;
            int ticks = resolve(anchor, low);
            if (ticks == 0) {
                // This row stalled for the current coefficients only. Do not
                // spend an iteration or suppress another low in this window.
                stalled.set(low);
            } else {
                units += 2L * ticks;
                count += ticks;
                changes++;
                accepted++;
                trials = 0;
                // Shared controls and the minimax crest may both have changed.
                stalled.clear();
            }
            low = witness(radius, true);
        }
        boolean unresolved = low >= 0 || !stalled.isEmpty();
        if (stats.log) {
            System.err.println("RTF_PITS_RESIDUAL origin=" + origin() + " anchor=" + anchor
                + " radius=" + radius + " land=" + state.epochWriteMask.containsCommittedLand(anchor)
                + " low=" + (ox + x(first)) + "," + (oz + z(first)) + " crest=" + (ox + x(high)) + "," + (oz + z(high))
                + " rise=" + start + " native=" + natural[first] + " remaining=" + (flood.level[first] - ground[first])
                + " ticks=" + count + " unresolved=" + unresolved);
        }
    }

    private int resolve(int anchor, int low) {
        int rim = flood.outlet[low];
        float old = flood.level[low] - ground[low];
        int n = basis(anchor, low, rim);
        if (n == 0) return 0;
        double excess = old - Math.max(TARGET, natural[low]);
        for (int attempt = 0; attempt <= n; attempt++) {
            int ticks = project(n, excess);
            if (ticks == 0) {
                if (attempt == 0) return 0;
                break;
            }
            trial(low);
            flood.compute(flood.trial);
            count(1);
            trials++;
            int conflict = -1;
            for (int k = 0; k < ground.length; k++) {
                if (!protectedHigh.get(k) && severe(k, flood.trial[k])) {
                    conflict = flood.outlet[k];
                    break;
                }
            }
            if (conflict < 0 && flood.level[low] - flood.trial[low] < old) {
                System.arraycopy(flood.trial, 0, ground, 0, ground.length);
                return ticks;
            }
            // A neighbouring basin has a conflicting spill surface. Pin
            // just its transmitting controls, not every row in the group.
            if (conflict >= 0) sample(conflict);
            boolean pinned = false;
            for (int j = 0; j < n; j++) {
                int node = nodes[j];
                if (conflict >= 0 && in.dz()[node] != saved[j] && section.tap(x(conflict), z(conflict), node) > 0) {
                    gain[j] = 0;
                    pinned = true;
                }
                in.dz()[node] = saved[j];
                in.floor()[node] = beds[j];
            }
            if (!pinned) break;
        }
        flood.compute(ground);
        count(1);
        return coupled(anchor, low, old);
    }

    // When the old outlet of an adjoining low is also the only usable
    // support here, solve the newly active inequality in the same transaction.
    // No trial may leave a previously safe site in violation.
    private int coupled(int anchor, int first, float before) {
        int used = 0, total = 0, low = first;
        System.arraycopy(ground, 0, flood.trial, 0, ground.length);
        for (int r = 0; r < ROUNDS; r++) {
            in.control().check();
            int n = basis(anchor, low, flood.outlet[low]);
            if (n == 0) break;
            float old = flood.level[low] - flood.trial[low];
            int ticks = project(n, old - Math.max(TARGET, natural[low]));
            if (ticks == 0) break;
            for (int j = 0; j < n; j++) {
                undoNode[used] = nodes[j];
                undoDz[used] = saved[j];
                undoBed[used++] = beds[j];
            }
            total += ticks;
            refresh(low);
            flood.compute(flood.trial);
            count(1);
            trials++;
            if (flood.level[low] - flood.trial[low] >= old) break;
            low = -1;
            for (int k = 0; k < ground.length; k++) {
                if (!protectedHigh.get(k) && severe(k, flood.trial[k])
                        && (low < 0 || flood.level[k] - flood.trial[k] > flood.level[low] - flood.trial[low])) low = k;
            }
            if (low < 0) {
                if (flood.level[first] - flood.trial[first] >= before) break;
                System.arraycopy(flood.trial, 0, ground, 0, ground.length);
                return total;
            }
        }
        while (used > 0) {
            int i = undoNode[--used];
            in.dz()[i] = undoDz[used];
            in.floor()[i] = undoBed[used];
        }
        flood.compute(ground);
        count(1);
        return 0;
    }

    private void count(int n) {
        floods += n;
        panelFloods += n;
    }

    private int basis(int anchor, int low, int rim) {
        int cell = z(low) / h * width + x(low) / h;
        int n = 0;
        sample(low);
        for (int r = -1; r <= 2; r++) {
            for (int c = -1; c <= 2; c++) {
                int node = cell + r * width + c;
                if (in.dz()[node] >= -1 || !eligible(node) || !sameBasin(anchor, node)) continue;
                double response = section.tap(x(low), z(low), node);
                if (response <= 0) continue;
                remember(node);
                nodes[n] = node;
                saved[n] = in.dz()[node];
                beds[n] = in.floor()[node];
                room[n] = Math.floor((-saved[n] - 1) / UNIT);
                gain[n++] = response;
            }
        }
        sample(rim);
        for (int j = 0; j < n; j++) gain[j] = Math.max(0, gain[j] - section.tap(x(rim), z(rim), nodes[j]));
        return n;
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
                int i = nodes[j];
                in.dz()[i] = (float) (saved[j] + ticks * UNIT);
                in.floor()[i] = (float) (beds[j] + ticks * UNIT);
                total += ticks;
                need -= ticks * gain[j];
            }
            active &= ~take;
        }
        return total;
    }

    private void trial(int low) {
        System.arraycopy(ground, 0, flood.trial, 0, ground.length);
        refresh(low);
    }

    private void refresh(int low) {
        int edge = flood.edge;
        int col = low % edge, row = low / edge;
        // A low and a second affected sample can be almost four knots apart.
        for (int j = Math.max(0, row - 4 * h); j <= Math.min(edge - 1, row + 4 * h); j++) {
            for (int i = Math.max(0, col - 4 * h); i <= Math.min(edge - 1, col + 4 * h); i++) {
                int p = j * edge + i;
                if (Float.isFinite(raw[p])) flood.trial[p] = sample(p);
            }
        }
    }
    /**
     * Decides the dense panel's native test for one low without the dense
     * panel: depth > natural + CLOSED_DEPTH, natural being the minimax rise
     * of the native surface to the panel rim or to an unavailable column,
     * as Flood.levels(raw) labels it. The test is monotone in the native
     * height, so it holds exactly when cells passing it connect the low to
     * an exit. The search grows that component from its lowest frontier
     * cell. When the lowest frontier height K fails, every cell found has
     * no exit below K, which bounds later lows among them. Past the budget
     * the answer is true and the dense panel decides.
     *
     * All four arrays are panel scratch that the dense panel overwrites
     * before reading, so the proof needs no memory of its own. One search
     * holds each cell at most once, so a panel-sized heap and list suffice.
     * Cell indices stay below 2^24, which a float holds exactly.
     */
    static final class Native {
        static final int MAX_SIZE = 1 << 24;
        private final int side, size, budget;
        private final float[] raw, bound, heap, seen;
        private final int[] visit;
        private final java.util.function.IntConsumer touch;
        private final SolveControl control;
        private int stamp, left;

        Native(int side, float[] raw, float[] bound, int[] visit, float[] heap, float[] seen, int budget,
               java.util.function.IntConsumer touch, SolveControl control) {
            this.side = side;
            size = side * side;
            if (size > MAX_SIZE || heap.length < size || seen.length < size) throw new IllegalArgumentException("Native panel " + side);
            this.raw = raw;
            this.bound = bound;
            this.visit = visit;
            this.heap = heap;
            this.seen = seen;
            this.budget = budget;
            this.touch = touch;
            this.control = control;
        }

        // The visit stamps are negative so they never equal a flood label.
        void reset() {
            java.util.Arrays.fill(bound, Float.NEGATIVE_INFINITY);
            java.util.Arrays.fill(visit, -1);
            stamp = 0;
            left = budget;
        }

        boolean excess(int k, float depth) {
            float base = raw[k];
            if (!(depth > bound[k] - base + SpillClosure.CLOSED_DEPTH)) return false;
            int mark = -3 - stamp++;
            int count = 1, found = 0;
            visit[k] = mark;
            heap[0] = k;
            while (count > 0) {
                if (left == 0) return true;
                if ((--left & 8191) == 0) control.check();
                int c = (int) heap[0];
                int last = (int) heap[--count], pos = 0;
                while (2 * pos + 1 < count) {
                    int child = 2 * pos + 1;
                    if (child + 1 < count && lower((int) heap[child + 1], (int) heap[child])) child++;
                    if (!lower((int) heap[child], last)) break;
                    heap[pos] = heap[child];
                    pos = child;
                }
                heap[pos] = last;
                float level = raw[c];
                if (!(depth > level - base + SpillClosure.CLOSED_DEPTH)) {
                    for (int j = 0; j < found; j++) {
                        int s = (int) seen[j];
                        bound[s] = Math.max(bound[s], level);
                    }
                    return false;
                }
                seen[found++] = c;
                if (!Float.isFinite(raw[c]) || c < side || c >= size - side
                        || c % side == 0 || c % side == side - 1) return true;
                count = admit(c - side, mark, count);
                count = admit(c - 1, mark, count);
                count = admit(c + 1, mark, count);
                count = admit(c + side, mark, count);
            }
            return true;
        }

        private int admit(int n, int mark, int count) {
            if (visit[n] == mark) return count;
            touch.accept(n);
            visit[n] = mark;
            int pos = count++;
            while (pos > 0) {
                int parent = (pos - 1) >>> 1;
                if (!lower(n, (int) heap[parent])) break;
                heap[pos] = heap[parent];
                pos = parent;
            }
            heap[pos] = n;
            return count;
        }

        private boolean lower(int a, int b) {
            return raw[a] < raw[b] || raw[a] == raw[b] && a < b;
        }
    }
}
