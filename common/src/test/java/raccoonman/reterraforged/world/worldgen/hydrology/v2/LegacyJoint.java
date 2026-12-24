package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/** The joint solve as it was with its section sweep and one window after the other on the coordinator. */
final class LegacyJoint {
    private static final double UNIT = StoredForm.Z_QUANTUM;
    private static final double AIM = 7.25;
    private static final int PASSES = 6;
    private final ErosionState state;
    private final ValleySection sampler;
    private final TerraceDrainage.HeightSource source;
    private final float[] dz, floor;
    private final byte[] flags, extra;
    private final BitSet blocked;
    private final SolveControl control;
    private final ValleyGradeProjection.Counts stats;
    private static final int MAX_RADIUS = 384;
    private static final long RESIDENT_LIMIT = 40L << 20;
    private final int h, width;
    private boolean safety;
    private final TreeMap<Integer, LegacyFlood> work = new TreeMap<>();
    private final List<Window> windows = new ArrayList<>();
    private final TreeMap<Integer, Variable> variables = new TreeMap<>();
    private final TreeMap<Pair, Constraint> constraints = new TreeMap<>();

    LegacyJoint(ErosionState state, ValleySection sampler, TerraceDrainage.HeightSource source,
                    float[] dz, float[] floor, byte[] flags, byte[] extra, BitSet blocked,
                    SolveControl control, ValleyGradeProjection.Counts stats) {
        this.state = state;
        this.sampler = sampler;
        this.source = source;
        this.dz = dz;
        this.floor = floor;
        this.flags = flags;
        this.extra = extra;
        this.blocked = blocked;
        this.control = control;
        this.stats = stats;
        width = state.lattice.width;
        h = (int) state.lattice.spacing;
    }

    private final TreeMap<Integer, Integer> result = new TreeMap<>();
    private final List<Window> group = new ArrayList<>();
    private long resident;
    private final TreeSet<Integer> accepted = new TreeSet<>();
    private LegacyRim rim;
    private int nextFinish = Integer.MAX_VALUE;

    void solve(TreeSet<Integer> seeds) {
        Window pilot = null;
        int narrow = Math.min(12 * h, MAX_RADIUS);
        for (int i : seeds) {
            control.check();
            // Sorted seeds advance monotonically in z. No future window can
            // touch a retired group, including both spline halos. Do not
            // publish any coefficient until all receipt comparisons finish.
            int top = i / width * h - MAX_RADIUS;
            if (stats.sections && top > nextFinish) finish(top);
            if (covered(i)) {
                stats.covered++;
                continue;
            }
            long start = stats.log ? ValleyGradeProjection.cpu() + stats.workerNs : 0;
            boolean wide = stats.wide.contains(i);
            var saved = stats.previous == null ? null : stats.previous.book.panel(stats.inputs, i, wide);
            if (saved != null) {
                stats.panelHits++;
                stats.expansions += saved.expansions();
                if (saved.truncated()) stats.unresolved++;
                if (!saved.hot().isEmpty()) accept(new Window(saved), i, start);
                else stats.nativeKept++;
                continue;
            }
            int first = wide ? Math.min(MAX_RADIUS, narrow * 2) : narrow;
            if (rim == null) rim = new LegacyRim(h, stats.workspace, control);
            if (rim.empty(i % width * h, i / width * h, first, sampler, source, h, stats.sections, control)) {
                stats.proven++;
                stats.nativeKept++;
                if (wide && first > narrow) stats.expansions++;
                reject(i, first, wide && first > narrow ? 1 : 0);
                continue;
            }
            if (pilot == null && first == narrow) pilot = new Window(narrow);
            Window window = first == narrow ? pilot : new Window(first);
            int expanded = first > narrow ? 1 : 0;
            window.open(i, null);
            while (window.extend && window.radius < MAX_RADIUS) {
                control.check();
                var outer = new Window(Math.min(MAX_RADIUS, window.radius * 2));
                outer.open(i, window);
                if (window != pilot) window.free();
                window = outer;
                expanded++;
            }
            stats.expansions += expanded;
            window.expanded = expanded;
            if (window.extend) stats.unresolved++;
            if (!window.hot.isEmpty()) {
                accept(window, i, start);
                if (window == pilot) pilot = null;
            } else {
                reject(i, window.radius, expanded);
                if (window != pilot) window.free();
                stats.nativeKept++;
            }
        }
        if (pilot != null) pilot.free();
        finish(Integer.MAX_VALUE);
        ValleyGradeProjection.saveProfiles(stats);
        control.check();
        for (var e : result.entrySet()) {
            int node = e.getKey(), ticks = e.getValue();
            dz[node] = (float) (dz[node] + ticks * UNIT);
            floor[node] = (float) (floor[node] + ticks * UNIT);
            if (blocked.get(node)) stats.guardedMoves++;
            stats.moved(state, sampler.origin(), node, ticks);
        }
    }

    private void reject(int i, int radius, int expanded) {
        if (stats.capture == null) return;
        stats.capture.book.deferCold(i, radius, stats.wide.contains(i), expanded);
    }

    private void accept(Window window, int i, long start) {
        stats.windows++;
        window.anchor = i;
        windows.add(window);
        if (!stats.sections) accepted.add(i);
        if (window.initial != null) {
            window.markEligible();
            window.retainOrDrop();
        }
        if (stats.log) window.surveyCpu = ValleyGradeProjection.cpu() + stats.workerNs - start;
        nextFinish = Math.min(nextFinish, window.end());
    }

    private boolean covered(int i) {
        if (stats.sections) {
            long key = stats.lows.get(i);
            for (Window panel : windows) {
                if (panel.containsLow(key) && state.sameEpochBasin(i, panel.anchor)) return true;
            }
            return false;
        }
        for (int row = -3; row <= 3; row++) {
            Integer first = accepted.ceiling(i + row * width - 3);
            if (first != null && first <= i + row * width + 3 && state.sameEpochBasin(i, first)) return true;
        }
        return false;
    }

    private void finish(int frontier) {
        nextFinish = Integer.MAX_VALUE;
        int comparisons = 0;
        for (Window root : windows) {
            if (root.assigned) continue;
            root.assigned = true;
            group.add(root);
            int last = root.end();
            for (int k = 0; k < group.size(); k++) {
                Window a = group.get(k);
                for (Window b : windows) {
                    if ((comparisons++ & 4095) == 0) control.check();
                    if (!b.assigned && (!stats.sections || a.touches(b))) {
                        b.assigned = true;
                        group.add(b);
                        last = Math.max(last, b.end());
                    }
                }
            }
            if (last < frontier || frontier == Integer.MAX_VALUE) {
                solveGroup();
                for (Window panel : group) {
                    panel.free();
                    panel.retired = true;
                }
            } else nextFinish = Math.min(nextFinish, last);
            group.clear();
        }
        windows.removeIf(panel -> panel.retired);
        for (Window panel : windows) panel.assigned = false;
    }

    private void solveGroup() {
        int[] members = new int[group.size()];
        var receipt = group.getFirst().receipt;
        for (int j = 0; j < members.length; j++) {
            Window panel = group.get(j);
            members[j] = panel.anchor;
            if (panel.receipt != receipt) receipt = null;
        }
        if (ValleyReceipts.sameGroup(receipt, members)) {
            stats.groupHits++;
            stats.rows += receipt.rows();
            stats.rounds += receipt.rounds();
            if (stats.log) report(members[0], receipt.moves(), true, 0);
            collect(receipt.moves());
            return;
        }
        stats.groupMiss++;
        long startIterations = stats.iterateNs;
        for (Window panel : group) {
            panel.begin();
            if (panel.receipt != null) {
                panel.allocate();
                panel.open(panel.anchor, null);
                panel.markEligible();
                panel.retainOrDrop();
            }
            panel.authorizeAll(panel.anchor);
            panel.prepareCpu += panel.elapsed();
        }
        long before = stats.rows, rounds = stats.rounds;
        if (!variables.isEmpty()) {
            // Release retained dense layers first so that even a large joint
            // group can fit its sparse working sets in the same reservation.
            for (Window panel : group) if (panel.kept != 0) panel.reduce();
            for (Window panel : group) if (panel.kept == 0) panel.reduce();
            Score baseline = null;
            if (stats.sections && group.stream().anyMatch(panel -> !panel.deep.isEmpty())) {
                safety = true;
                baseline = project(group, null);
                stats.workspace.release(1024L * constraints.size());
                constraints.clear();
                for (Variable v : variables.values()) v.outlet = 0;
                safety = false;
            }
            project(group, baseline);
        }
        int count = 0;
        for (Variable v : variables.values()) if (v.best > 0) count += 2;
        int[] moves = new int[count];
        int at = 0;
        for (Variable v : variables.values()) {
            if (v.best == 0) continue;
            moves[at++] = v.node;
            moves[at++] = v.best;
        }
        if (stats.log) report(members[0], moves, false, stats.iterateNs - startIterations);
        collect(moves);
        if (stats.capture != null) {
            var book = stats.capture.book;
            var saved = book.saveGroup(members, moves, stats.rows - before, stats.rounds - rounds);
            if (saved != null) {
                for (Window panel : group) {
                    book.savePanel(stats.inputs, panel.snapshot(), saved);
                }
            }
        }
        stats.workspace.release(1024L * constraints.size() + 256L * variables.size());
        variables.clear();
        constraints.clear();
    }

    private void report(int root, int[] moves, boolean hit, long iterate) {
        long units = 0;
        for (int j = 1; j < moves.length; j += 2) units += 2L * moves[j];
        System.err.println("RTF_PITS_GROUP origin=" + sampler.origin() + " root=" + root + " hit=" + hit
            + " windows=" + group.size() + " moves=" + moves.length / 2 + " returnedUnits=" + units
            + " iterateNs=" + iterate);
        for (Window panel : group) panel.report(root, moves, hit);
    }

    private void collect(int[] moves) {
        for (int i = 0; i < moves.length; i += 2) {
            stats.workspace.claim(128);
            if (result.put(moves[i], moves[i + 1]) != null) throw new IllegalStateException("Overlapping projection groups");
        }
    }

    private Score project(List<Window> group, Score best) {
        try {
            for (int round = 0; round <= PASSES; round++) {
                control.check();
                long count = constraints.size() + stats.tighter;
                var score = new Score();
                for (Window panel : group) {
                    panel.begin();
                    panel.ensureBaseline();
                    panel.inspect(score, round == 0);
                    panel.discardScratch();
                    panel.trialCpu += panel.elapsed();
                }
                for (Variable v : variables.values()) score.cost += v.ticks;
                if (best == null || score.better(best, stats.sections)) {
                    best = score;
                    for (Variable v : variables.values()) v.best = v.ticks;
                }
                if (round == PASSES || constraints.size() + stats.tighter == count) break;
                stats.rounds++;
                long start = stats.log ? ValleyGradeProjection.cpu() + stats.workerNs : 0;
                for (Variable v : variables.values()) v.dual = 0;
                // The per-row reservation includes this reference. Preserve the
                // sorted Gauss-Seidel order throughout all 96 sweeps.
                Constraint[] ordered = constraints.values().toArray(Constraint[]::new);
                sweep(ordered, control);
                boolean changed = false;
                for (Variable v : variables.values()) {
                    int ticks = (int) Math.round(v.amount() / UNIT);
                    changed |= ticks != v.ticks;
                    write(v, ticks);
                }
                if (stats.log) stats.iterateNs += ValleyGradeProjection.cpu() + stats.workerNs - start;
                if (!changed) break;
            }
        } finally {
            // Both packing arrays may be read by the next outlet iteration.
            for (Variable v : variables.values()) write(v, 0);
        }
        stats.rows += constraints.size();
        return best;
    }

    static void sweep(Constraint[] ordered, SolveControl control) {
        for (int j = 0; j < ordered.length; j++) {
            if ((j & 4095) == 0) control.check();
            ordered[j].reset();
        }
        int updates = 0;
        for (int pass = 0; pass < 96; pass++) {
            for (Constraint row : ordered) {
                if ((updates++ & 4095) == 0) control.check();
                row.update();
            }
        }
    }

    private void write(Variable v, int ticks) {
        v.ticks = ticks;
        dz[v.node] = (float) (v.dz + ticks * UNIT);
        floor[v.node] = (float) (v.floor + ticks * UNIT);
    }

    static final class Variable {
        final int node;
        final float dz, floor;
        final double limit;
        double dual, outlet;
        int ticks, best;

        Variable(int node, float dz, float floor, double limit) {
            this.node = node;
            this.dz = dz;
            this.floor = floor;
            this.limit = Math.floor(limit / UNIT) * UNIT;
        }

        // A control transmitting an eighth of its displacement to a spill
        // point has twice the energy cost of a control clear of the rim.
        double mobility() { return 1 / (1 + 64 * outlet * outlet); }

        double amount() { return Math.clamp(dual * mobility(), 0, limit); }
    }

    // Signed response of low minus saddle. A saturated coefficient is clipped
    // in the primal map; its unsatisfied share stays in the common dual problem.
    static final class Constraint {
        private final Variable[] vars = new Variable[32];
        private final double[] gains = new double[32];
        private int count;
        private double right, norm, multiplier;

        void add(Variable v, double gain) {
            for (int j = 0; j < count; j++) {
                if (vars[j] == v) {
                    gains[j] += gain;
                    return;
                }
            }
            vars[count] = v;
            gains[count++] = gain;
        }

        boolean finish(double excess) {
            double max = 0;
            for (int j = 0; j < count; j++) {
                double a = gains[j];
                norm += a * a;
                excess += a * vars[j].ticks * UNIT;
                max += Math.max(a, 0) * vars[j].limit;
            }
            right = Math.min(excess, max);
            return norm > 0;
        }

        // The same (low, spill) has the same support in both overlapping panels.
        boolean tighten(Constraint other) {
            if (other.right <= right) return false;
            right = other.right;
            return true;
        }

        void reset() {
            multiplier = norm = 0;
            for (int j = 0; j < count; j++) norm += gains[j] * gains[j] * vars[j].mobility();
        }

        void update() {
            double gap = right;
            for (int j = 0; j < count; j++) gap -= gains[j] * vars[j].amount();
            double next = Math.max(0, multiplier + gap / norm);
            double step = next - multiplier;
            multiplier = next;
            if (step != 0) {
                for (int j = 0; j < count; j++) vars[j].dual += step * gains[j];
            }
        }
    }

    private record Pair(long low, long crest) implements Comparable<Pair> {
        @Override public int compareTo(Pair p) {
            int order = Long.compare(low, p.low);
            return order != 0 ? order : Long.compare(crest, p.crest);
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

    static BitSet columns(ValleyReceipts.Panel panel) {
        var columns = new BitSet();
        for (int k = 0, edge = 2 * panel.radius() + 1; k < edge * edge; k++) if (panel.hot().get(k)) columns.set(k);
        return columns;
    }

    static boolean within(BitSet hot, int edge, int x, int z) {
        return x >= 0 && z >= 0 && x < edge && z < edge && hot.get(z * edge + x);
    }

    private final class Window {
        private final int radius, edge, size;
        private LegacyFlood flood;
        private ValleyReceipts.Group receipt;
        private boolean retired;
        private int expanded;
        private long charge;
        private float[] raw, initial, natural, original;
        private BitSet hot, visited, deep;
        private boolean extend, assigned;
        private int anchor;

        private int[] domain;
        private long surveyCpu, prepareCpu, trialCpu, visits, localTrials;
        private int localRebuilds;
        private long started;

        void begin() { if (stats.log) started = ValleyGradeProjection.cpu() + stats.workerNs; }
        long elapsed() { return stats.log ? ValleyGradeProjection.cpu() + stats.workerNs - started : 0; }

        // Record the exact authorization mask before releasing the discovery
        // layers. Group membership and receiver checks are still made in order.
        void markEligible() {
            visited.clear();
            for (int k = hot.nextSetBit(0); k >= 0; k = hot.nextSetBit(k + 1)) {
                if (original[k] - initial[k] > (stats.sections ? 2 : 6)) visited.set(k);
            }
        }

        private void markSupports(boolean all) {
            visited.clear();
            for (Variable v : variables.values()) {
                if (!all && v.ticks == 0) continue;
                int dx = v.node % width * h - left, dz = v.node / width * h - top;
                int x0 = Math.max(0, dx - 2 * h + 1), x1 = Math.min(edge, dx + 2 * h);
                if (x1 <= x0) continue;
                int y0 = Math.max(0, dz - 2 * h + 1), y1 = Math.min(edge, dz + 2 * h);
                for (int j = y0; j < y1; j++) visited.set(j * edge + x0, j * edge + x1);
            }
        }

        void reduce() {
            begin();
            ensureBaseline();
            markSupports(true);
            int n = ValleyTrial.select(edge, initial, original, visited, hot, flood.end, flood.heap);
            long bytes = 128L + 20L * n;
            if (bytes < denseBytes() && resident - kept + bytes <= RESIDENT_LIMIT) {
                stats.workspace.claim(bytes);
                domain = Arrays.copyOf(flood.heap, n);
                raw = gather(raw);
                initial = gather(initial);
                natural = gather(natural);
                original = gather(original);
                stats.workspace.release(denseBytes());
                charge += bytes - denseBytes();
                keep(bytes);
                stats.compact++;
            } else if (resident - kept + denseBytes() <= RESIDENT_LIMIT) {
                keep(denseBytes());
            } else if (kept == 0 && source != null && resident + 4L * size <= RESIDENT_LIMIT) {
                keep(4L * size);
            }
            discardScratch();
            prepareCpu += elapsed();
        }

        private float[] gather(float[] layer) {
            float[] saved = new float[domain.length];
            for (int j = 0; j < domain.length; j++) saved[j] = layer[ValleyTrial.index(domain[j])];
            return saved;
        }

        void report(int root, int[] moves, boolean hit) {
            if (!stats.log) return;
            int moved = 0;
            long units = 0;
            for (int j = 0; j < moves.length; j += 2) {
                int x = moves[j] % width * h - left, z = moves[j] / width * h - top;
                if (x <= -2 * h || x >= edge - 1 + 2 * h || z <= -2 * h || z >= edge - 1 + 2 * h) continue;
                moved++;
                units += 2L * moves[j + 1];
            }
            System.err.println("RTF_PITS_WINDOW origin=" + sampler.origin() + " anchor=" + anchor + " root=" + root
                + " radius=" + radius + " hit=" + hit + " surveyNs=" + surveyCpu + " prepareNs=" + prepareCpu
                + " trialNs=" + trialCpu + " trials=" + localTrials + " visits=" + visits + " rebuilds=" + localRebuilds
                + " supportMoves=" + moved + " supportUnits=" + units);
        }

        boolean touches(Window other) {
            int separation = radius + other.radius + 4 * h;
            return Math.abs(left + radius - other.left - other.radius) <= separation
                && Math.abs(top + radius - other.top - other.radius) <= separation;
        }

        boolean containsLow(long key) {
            return within(hot, edge, (int) key - left, (int) (key >> 32) - top);
        }

        Window(int radius) {
            this.radius = radius;
            edge = radius * 2 + 1;
            size = edge * edge;
            allocate();
        }

        Window(ValleyReceipts.Panel saved) {
            charge = 512;
            stats.workspace.claim(charge);
            anchor = saved.anchor();
            radius = saved.radius();
            edge = radius * 2 + 1;
            size = edge * edge;
            left = anchor % width * h - radius;
            top = anchor / width * h - radius;
            hot = columns(saved);
            receipt = saved.group();
        }

        int end() { return top + 2 * radius + 4 * h; }

        ValleyReceipts.Panel snapshot() {
            return new ValleyReceipts.Panel(anchor, radius, stats.wide.contains(anchor),
                expanded, extend, ValleyHollows.of(hot), null, null);
        }

        void allocate() {
            if (charge > 0) stats.workspace.release(charge);
            // The masks outlive dense scratch. Reserve all three backing arrays
            // by whole words, including the last partial word of each mask.
            charge = 1024L + denseBytes() + 3L * Long.BYTES * Math.ceilDiv(size, Long.SIZE);
            stats.workspace.claim(charge);
            if (!work.containsKey(edge)) stats.workspace.claim(1024L + 20L * size);
            flood = work.computeIfAbsent(edge, side -> new LegacyFlood(side, control));
            raw = new float[size];
            cached = (x, z) -> raw[cursor];
            initial = new float[size];
            natural = new float[size];
            original = new float[size];
            hot = new BitSet(size);
            visited = new BitSet(size);
            deep = new BitSet(size);
        }

        private int left, top, cursor;
        private TerraceDrainage.HeightSource cached;

        private int x(int p) { return left + p % edge; }
        private int z(int p) { return top + p / edge; }
        private long key(int p) { return ((long) z(p) << 32) | Integer.toUnsignedLong(x(p)); }
        private int cell(int p) { return z(p) / h * width + x(p) / h; }

        private double sample(int p) {
            cursor = domain == null ? p : flood.end[p];
            return sampler.sample(x(p), z(p), cached);
        }

        // Prefer one raw survey for every pending panel over four layers for
        // the earliest panels. HeightSource supplies floats. With a synthetic
        // bilinear base (source == null) the unrounded value is a double and
        // must be sampled again instead.
        private long kept;
        long denseBytes() { return 16L * size; }

        void retainOrDrop() {
            if (source != null && resident + denseBytes() > RESIDENT_LIMIT) {
                for (Window pending : windows) {
                    if (resident + 4L * size <= RESIDENT_LIMIT) break;
                    if (pending.kept != pending.denseBytes() || pending.retired) continue;
                    pending.keep(4L * pending.size);
                    pending.discardScratch();
                }
            }
            if (resident + denseBytes() <= RESIDENT_LIMIT) keep(denseBytes());
            else if (source != null && resident + 4L * size <= RESIDENT_LIMIT) keep(4L * size);
            discardScratch();
        }

        void keep(long bytes) {
            resident += bytes - kept;
            kept = bytes;
            stats.residentPeak = Math.max(stats.residentPeak, resident);
        }

        void discardScratch() {
            if (domain != null || initial == null || kept == denseBytes()) return;
            if (kept == 0) raw = null;
            initial = natural = original = null;
            stats.workspace.release(denseBytes() - kept);
            charge -= denseBytes() - kept;
        }

        void free() {
            resident -= kept;
            raw = initial = natural = original = null;
            domain = null;
            hot = visited = deep = null;
            stats.workspace.release(charge);
        }

        void ensureBaseline() {
            if (initial != null) return;
            stats.workspace.claim(denseBytes() - kept);
            charge += denseBytes() - kept;
            if (kept == 0) raw = new float[size];
            initial = new float[size];
            natural = new float[size];
            original = new float[size];
            // Coverage was settled before the first trial. Rebuilding its two
            // escape fields must never read that trial into the survey cache.
            for (Variable v : variables.values()) {
                dz[v.node] = v.dz;
                floor[v.node] = v.floor;
            }
            try {
                if (kept == 0) {
                    baseline(null);
                    stats.rebuilds++;
                    localRebuilds++;
                } else {
                    if (!sampler.replayPanel(left, top, edge, raw, initial, control)) {
                        for (int k = 0; k < size; k++) {
                            if ((k & 8191) == 0) control.check();
                            initial[k] = Float.isFinite(raw[k]) ? (float) sample(k) : Float.NEGATIVE_INFINITY;
                        }
                    }
                    depths();
                    stats.rawReplays++;
                }
            } finally {
                for (Variable v : variables.values()) write(v, v.ticks);
            }
        }

        void open(int anchor, Window inner) {
            extend = false;
            left = anchor % width * h - radius;
            top = anchor / width * h - radius;
            hot.clear();
            deep.clear();
            visited.clear();
            baseline(inner);
            // Each component reached by include lies strictly below one spill
            // level: adjacent submerged cells can escape through each other.
            // No vertex above the highest requested level can supply a crest
            // or end to those components. Keep all ties at the cutoff.
            int span = Math.min(radius - 1, 3 * h);
            float limit = Float.NEGATIVE_INFINITY;
            for (int row = -span; row <= span; row++) {
                if (((row + span) & 3) == 0) control.check();
                int mid = (radius + row) * edge + radius;
                for (int p = mid - span; p <= mid + span; p++) {
                    float depth = original[p] - initial[p];
                    if (depth > (stats.sections ? 5 : 7) && qualified(p, initial[p], depth))
                        limit = Math.max(limit, original[p]);
                }
            }
            if (limit == Float.NEGATIVE_INFINITY) return;
            flood.discover(initial, limit);
            for (int row = -span; row <= span; row++) {
                int mid = (radius + row) * edge + radius;
                for (int p = mid - span; p <= mid + span; p++) {
                    float depth = original[p] - initial[p];
                    if (visited.get(p) || !(depth > (stats.sections ? 5 : 7)) || !qualified(p, initial[p], depth)) continue;
                    include(p);
                }
            }
        }

        private void baseline(Window inner) {
            if (sampler.preparePanel(left, top, edge, source, initial, raw, inner == null ? 0 : inner.size, control)) {
                // Preserve exactly the inner window's observations during expansion.
                if (inner != null) {
                    int offset = (inner.top - top) * edge + inner.left - left;
                    for (int row = 0; row < inner.edge; row++) {
                        if ((row & 7) == 0) control.check();
                        System.arraycopy(inner.initial, row * inner.edge, initial, offset + row * edge, inner.edge);
                        System.arraycopy(inner.raw, row * inner.edge, raw, offset + row * edge, inner.edge);
                    }
                }
                depths();
                return;
            }
            for (int p = 0; p < size; p++) {
                if ((p & 8191) == 0) control.check();
                if (inner != null) {
                    int dx = x(p) - inner.left, dy = z(p) - inner.top;
                    if (dx >= 0 && dx < inner.edge && dy >= 0 && dy < inner.edge) {
                        int k = dy * inner.edge + dx;
                        initial[p] = inner.initial[k];
                        raw[p] = inner.raw[k];
                        continue;
                    }
                }
                initial[p] = (float) (source == null ? sampler.sample(x(p), z(p), null)
                    : sampler.survey(x(p), z(p), source));
                raw[p] = Float.isFinite(initial[p]) ? (float) sampler.raw() : Float.NEGATIVE_INFINITY;
            }
            depths();
        }

        private void depths() {
            flood.depths(raw, initial, natural, original);
        }

        private void authorizeAll(int anchor) {
            for (int k = visited.nextSetBit(0); k >= 0; k = visited.nextSetBit(k + 1)) authorize(anchor, k);
        }

        private boolean qualified(int p, float ground, float rise) {
            return ground < raw[p] && rise >= 1 && rise > natural[p] + SpillClosure.CLOSED_DEPTH;
        }

        // Separate native relief from spline and fade. Bank/exact rows are absent
        // from the packing input, so the final product score remains authoritative.
        private boolean material(int p, int high, double rise) {
            double relief = raw[high] - raw[p];
            sample(p);
            double correction = sampler.spline(), fade = sampler.fade();
            sample(high);
            correction = sampler.spline() - correction;
            fade = sampler.fade() - fade;
            return relief < Math.max(Math.max(correction, fade), rise - relief - correction - fade);
        }

        private void include(int p) {
            int[] pending = flood.heap;
            int count = 1;
            visited.set(p);
            int witness = p;
            pending[0] = p;
            for (int j = 0; j < count; j++) {
                int k = pending[j];
                float rise = original[k] - initial[k];
                if (qualified(k, initial[k], rise) && (initial[k] < initial[witness]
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
            boolean selected = material(witness, high, original[witness] - initial[witness]);
            // A native pocket can have an artificially deepened tributary.
            // Admission applies to the material-excess cells, not to the native hollow.
            boolean mixed = false;
            if (!selected && stats.sections) {
                for (int j = 0; j < count; j++) {
                    int k = pending[j];
                    float depth = original[k] - initial[k];
                    if (depth <= 8 || !qualified(k, initial[k], depth)
                            || !material(k, flood.outlet[k], depth)) continue;
                    mixed = true;
                    hot.set(k);
                    deep.set(k);
                    if (!selected || depth > original[witness] - initial[witness]) {
                        witness = k;
                        high = flood.outlet[k];
                        selected = true;
                    }
                }
                if (mixed) cut = flood.truncated(initial, witness);
            }
            if (stats.log && (cut || selected)) {
                System.err.println("RTF_PITS_RIM origin=" + sampler.origin() + " radius=" + radius
                    + " low=" + x(witness) + "," + z(witness) + " saddle=" + x(high) + "," + z(high)
                    + " ground=" + initial[witness] + " spill=" + original[witness]
                    + " end=" + initial[flood.end[witness]] + " cut=" + cut + " active=" + selected);
            }
            if (!selected) return;
            extend |= cut;
            if (mixed) return;
            boolean severe = stats.sections && original[witness] - initial[witness] > 8;
            for (int j = 0; j < count; j++) {
                hot.set(pending[j]);
                if (severe) deep.set(pending[j]);
            }
        }

        // Boundary vertices and unavailable cells never lie strictly below their escape.
        private int enlist(int k, int count) {
            if (initial[k] < original[k] && !visited.get(k)) {
                visited.set(k);
                flood.heap[count++] = k;
            }
            return count;
        }

        private void authorize(int anchor, int k) {
            int cell = cell(k);
            for (int r = -1; r <= 2; r++) {
                for (int c = -1; c <= 2; c++) {
                    int i = cell + r * width + c;
                    if (dz[i] >= -1 || variables.containsKey(i) || !state.sameEpochBasin(anchor, i)
                            || (blocked.get(i) && !deep.get(k))
                            || !ValleyGradeProjection.eligible(state, flags, extra, blocked, i, stats.sections)) continue;
                    double cut = (double) state.z0[i] - state.z[i];
                    double limit = -dz[i] - Math.max(1, cut * 0.5);
                    if (limit >= UNIT) {
                        stats.workspace.claim(256);
                        variables.put(i, new Variable(i, dz[i], floor[i], limit));
                    }
                }
            }
        }

        void inspect(Score score, boolean first) {
            float[] current = flood.trial;
            if (domain == null) {
                System.arraycopy(initial, 0, current, 0, size);
            } else {
                for (int j = 0; j < domain.length; j++) {
                    int k = ValleyTrial.index(domain[j]);
                    flood.end[k] = j;
                    current[k] = initial[j];
                }
            }
            if (!first) {
                // A cubic spline has open support. Re-evaluate each affected
                // column once even when several coefficients move together.
                markSupports(false);
                if (domain == null) {
                    for (int k = visited.nextSetBit(0); k >= 0; k = visited.nextSetBit(k + 1)) {
                        if (Float.isFinite(current[k])) current[k] = (float) sample(k);
                    }
                } else {
                    for (int code : domain) {
                        int k = ValleyTrial.index(code);
                        if (visited.get(k) && Float.isFinite(current[k])) current[k] = (float) sample(k);
                    }
                }
            }
            stats.trialFloods++;
            localTrials++;
            visits += initial.length;
            stats.visits += initial.length;
            stats.fullVisits += size;
            // Only violated inequalities need a crest. Start from the exact
            // baseline on round zero. Later compact trials keep their sparse
            // heap; their omitted columns are not valid raster inputs.
            boolean deferred = first || domain == null;
            if (first) flood.restoreLevels(original, domain);
            else if (domain == null) flood.levels(current);
            else flood.project(current, domain);
            for (int j = 0; j < initial.length; j++) {
                if ((j & 4095) == 0) control.check();
                int k = domain == null ? j : ValleyTrial.index(domain[j]);
                float rise = flood.level[k] - current[k];
                if (!qualified(j, current[k], rise)) continue;
                float old = original[j] - initial[j];
                boolean fresh = !qualified(j, initial[j], old);
                boolean broken = rise > 8 && (fresh || old <= 8);
                if (broken) score.broken++;
                if (fresh) score.fresh++;
                if (hot.get(k)) {
                    score.qualified++;
                    score.worst = Math.max(score.worst, rise);
                    if (rise > 8) score.excess++;
                }
                double goal;
                if (fresh) goal = Math.max(old, Math.max(0.9375, natural[j] + 0.4375));
                else if (hot.get(k)) goal = Math.max(stats.sections ? (safety ? 7.0 : 2.0) : AIM, natural[j] + 0.375);
                else if (broken) goal = Math.max(7.875, old);
                else continue;
                if (rise > goal) {
                    int high = deferred ? flood.crest(k, current, domain) : flood.outlet[k];
                    separate(k, high, rise - goal);
                }
            }
        }

        private void separate(int low, int high, double excess) {
            Pair key = new Pair(key(low), key(high));
            Constraint previous = constraints.get(key);
            if (previous != null && !stats.sections) return;
            stats.workspace.claim(1024);
            Constraint row = new Constraint();
            append(row, low, 1);
            append(row, high, -1);
            if (!row.finish(excess)) {
                stats.workspace.release(1024);
            } else if (previous == null) {
                constraints.put(key, row);
            } else {
                if (previous.tighten(row)) stats.tighter++;
                stats.workspace.release(1024);
            }
        }

        private void append(Constraint row, int p, int sign) {
            int cell = cell(p);
            sample(p);
            for (int r = -1; r <= 2; r++) {
                for (int c = -1; c <= 2; c++) {
                    int node = cell + r * width + c;
                    Variable v = variables.get(node);
                    if (v == null) continue;
                    double gain = sampler.tap(x(p), z(p), node);
                    if (sign < 0) v.outlet = Math.max(v.outlet, gain);
                    if (gain > 0) row.add(v, sign * gain);
                }
            }
        }
    }

    static void apply(ErosionState state, FlowRouting flow, ReadParameters read, float[] dz, float[] floor,
                      byte[] flags, byte[] extra, SolveControl control, BitSet blocked,
                      TerraceDrainage.HeightSource base, double ox, double oz, ValleyGradeProjection.Counts stats) {
        double spacing = state.lattice.spacing;
        if (spacing != (int) spacing || ox != (int) ox || oz != (int) oz) return;
        if (spacing < 1) throw new IllegalArgumentException("Non-positive valley spacing");
        long mark = stats.workspace.used();
        stats.inputs = new ValleyGradeProjection.Inputs(state, flow, dz, floor, flags, extra, control, blocked);
        try {
            joint(read, base, (int) ox, (int) oz, stats);
        } finally {
            // Only the caller's inputs and the separately reserved memo survive into relief.
            stats.wideCount = stats.wide.size();
            stats.wide.clear();
            stats.lows.clear();
            stats.workspace.restore(mark);
        }
    }

    private static void joint(ReadParameters read, TerraceDrainage.HeightSource base, int ox, int oz, ValleyGradeProjection.Counts stats) {
        long start = stats.log ? ValleyGradeProjection.cpu() : 0;
        ValleyGradeProjection.Inputs in = stats.inputs;
        var section = new ValleySection(in.state(), ox, oz, in.dz(), in.floor(), in.flags(), in.extra(), read);
        var seeds = sweep(section, base, stats);
        if (stats.log) stats.profilesNs = ValleyGradeProjection.cpu() - start;
        if (!seeds.isEmpty()) {
            var joint = new LegacyJoint(in.state(), section, base, in.dz(), in.floor(), in.flags(), in.extra(), in.blocked(), in.control(), stats);
            joint.solve(seeds);
            stats.replayed = stats.previous != null && stats.groupMiss == 0;
        } else ValleyGradeProjection.saveProfiles(stats);
    }

    static TreeSet<Integer> sweep(ValleySection section, TerraceDrainage.HeightSource base, ValleyGradeProjection.Counts stats) {
        ValleyGradeProjection.Inputs in = stats.inputs;
        ErosionState state = in.state();
        FlowRouting flow = in.flow();
        float[] dz = in.dz();
        byte[] flags = in.flags(), extra = in.extra();
        BitSet blocked = in.blocked();
        SolveControl control = in.control();
        long spacing = (long) state.lattice.spacing;
        long side = Math.max(16L * spacing, Math.min(48L * spacing, 768L)) + 1;
        long sectionBytes = Math.addExact(1024, Math.multiplyExact(16 * side, side));
        stats.workspace.claim(sectionBytes);
        if (stats.previous != null || stats.capture != null) stats.workspace.claim(1L << 20);
        section.begin(stats);
        var seeds = new TreeSet<Integer>();
        // Freeze the entire input during discovery. No upstream decision observes
        // another seed's trial solution, even when the receiver stack is reversed.
        for (int k = 0; k < flow.stackSize; k++) {
            if ((k & 4095) == 0) control.check();
            int i = flow.stack[k];
            boolean breach = (state.flags[i] & NodeFlags.BREACHED) != 0;
            if (dz[i] > (breach || stats.sections ? -4 : -6)
                    || !ValleyGradeProjection.eligible(state, flags, extra, blocked, i, stats.sections)) continue;
            int receiver = flow.receiver[i];
            if (receiver < 0 || (!stats.sections && blocked.get(receiver)) || !state.sameEpochBasin(i, receiver)) continue;
            stats.profiles++;
            boolean floorSite = stats.sections && (flags[i] & StoredForm.FLOODPLAIN) != 0;
            if (!(breach || stats.sections) || fullySupported(state, extra, i)) {
                double coarse = section.measure(i, false, null);
                if (floorSite && coarse < 4 && section.shelf()) coarse = section.measure(i, false, null, true);
                if (coarse < (breach ? 1 : stats.sections ? 2 : 3)) continue;
            }
            if (!hasOutlet(in, i)) continue;
            stats.actual++;
            var saved = stats.previous == null ? null : stats.previous.book.profile(stats.inputs, i);
            if (saved != null) {
                stats.hits++;
                if (saved.seed()) {
                    stats.workspace.claim(512);
                    seeds.add(i);
                    stats.lows.put(i, saved.low());
                    if (saved.wide()) stats.wide.add(i);
                }
            } else {
                double rise = section.measure(i, true, base);
                int reach = section.reach();
                boolean wide = floorSite && rise < 5 && section.shelf();
                if (wide) rise = section.measure(i, true, base, true);
                boolean seed = rise >= (stats.sections ? 4 : 5);
                long low = seed ? section.lowKey() : 0;
                reach = Math.max(reach, section.reach());
                if (stats.capture != null) stats.capture.book.deferProfile(i, reach, low, seed, wide);
                if (seed) {
                    stats.workspace.claim(512);
                    seeds.add(i);
                    stats.lows.put(i, low);
                    if (wide) stats.wide.add(i);
                }
            }
        }
        return seeds;
    }

    private static boolean fullySupported(ErosionState state, byte[] extra, int i) {
        for (int offset : state.lattice.offset) {
            if ((extra[i + offset] & StoredForm.WRITE_SUPPORT) == 0) return false;
        }
        return true;
    }

    // The packed input has a certified acyclic receiver forest. Also bound malformed fixture walks.
    private static boolean hasOutlet(ValleyGradeProjection.Inputs in, int node) {
        ErosionState state = in.state();
        for (int steps = 0; steps < state.lattice.size; steps++) {
            if ((steps & 4095) == 0) in.control().check();
            if ((in.flags()[node] & StoredForm.OCEAN) != 0) return true;
            if (!state.active(node)) return state.terminal(node) != Round6Contracts.Terminal.NONE;
            int r = in.flow().receiver[node];
            if (r < 0 || r == node) return false;
            if (state.lakeId.get(r) >= 0) return state.lakeLevel[state.lakeId.get(r)] <= state.z[node];
            if (state.z[r] > state.z[node]) return false;
            node = r;
        }
        return false;
    }
}
