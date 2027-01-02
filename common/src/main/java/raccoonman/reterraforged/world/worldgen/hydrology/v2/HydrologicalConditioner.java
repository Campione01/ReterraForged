package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.function.IntConsumer;

import it.unimi.dsi.fastutil.ints.IntArrayList;

/**
 * Stage 0. Priority-Flood with epsilon (Barnes, Lehman, Mulla 2014; plain FIFO inside depressions) from the base-level nodes.
 * Depressions of the pure fill surface become lakes (deep and large) or filled basins (all others). Afterwards every active
 * node has a strictly lower neighbour on {@code z}: its flood parent. The same pass re-conditions a running solve when lakes
 * have drained: the input surface is then the working elevation with lake beds restored.
 */
public final class HydrologicalConditioner {
    public static final class Report {
        public int depressions;
        public int lakes;
        public int lakeNodes;
        public int filledBasins;
        public int filledNodes;
        public double maxFillDepth;
        public int breaches;
        public int breachedNodes;
        public int reshapedLakes;
        public int drainedLakes;
    }

    /**
     * A breach longer than breachMaxLength (up to this factor) is allowed when it cuts no deeper than lakeMinDepth: such a
     * basin could never hold a lake, and draining it beats filling it into a flat plug.
     */
    static final int SHALLOW_LENGTH_FACTOR = 8;

    public static Report condition(ErosionState st, ErosionParameters p) {
        return condition(st, p, SolveControl.NONE);
    }

    /** Conditioning on the calling thread, with a cancellation check about every 130,000 flooded nodes. */
    public static Report condition(ErosionState st, ErosionParameters p, SolveControl control) {
        return condition(st, p, control, null);
    }

    /** Quick can share the two independent lattice scans without borrowing the full solver's spill graph. */
    public static Report quick(ErosionState st, ErosionParameters p, SolveControl control, RowParallel workers) {
        st.initSlopeLimits(p, workers);
        var report = condition(st, p, control);
        LakeEvolution.initFloors(st, p, workers);
        return report;
    }

    /**
     * Conditions a fresh state: no lake, no fill and no breach is recorded yet. {@code workers} may be null, then the calling thread
     * does all the work. The result does not depend on them.
     */
    public static Report condition(ErosionState st, ErosionParameters p, SolveControl control, RowParallel workers) {
        if (st.glaciers != null) return st.glaciers.condition(st, p, control, workers);
        return condition(st, p, control, workers, SpillLevels.BLOCK_SIDE, FloodParts.PARTS);
    }

    static Report condition(ErosionState st, ErosionParameters p, SolveControl control, RowParallel workers, int blockSide, int parts) {
        return condition(st, p, control, workers, blockSide, parts, true);
    }

    // Only the pre-epoch erosion engine uses the frozen wet-cut rule. Quick also runs
    // without epochs, but enters through quick() and needs the dry sills as well.
    static Report legacy(ErosionState st, ErosionParameters p, SolveControl control, RowParallel workers) {
        return condition(st, p, control, workers, SpillLevels.BLOCK_SIDE, FloodParts.PARTS, false);
    }

    private static Report condition(ErosionState st, ErosionParameters p, SolveControl control, RowParallel workers,
                                    int blockSide, int parts, boolean drySills) {
        float[] surface = st.initialSurface != null ? st.initialSurface : st.z0;
        boolean breach = p.breachMaxDepth > 0.0;
        var flood = new HydrologicalConditioner(st, p, surface, breach, control, workers, blockSide, parts, drySills);
        flood.flood(null);
        Report report = flood.classify();
        if (!breach || p.lakeMaxArms <= 0 || st.lakeCount == 0) return report;
        LakeShaping.Result shaping = LakeShaping.allowances(st, p, surface, flood.lakeNodes.elements(), flood.lakeStarts.elements(),
            flood.workers, flood.poll);
        if (shaping.reshaped + shaping.drained == 0) return report;
        control.check();
        // Second flood: breaches that start inside a star-shaped lake may cut down to its compact level.
        flood.flood(shaping.allowance);
        Report second = flood.classify();
        second.reshapedLakes = shaping.reshaped;
        second.drainedLakes = shaping.drained;
        return second;
    }

    /** Exclusion flood for the erosion engine, with its same choice of sills. */
    static Report condition(ErosionState st, ErosionParameters p, float[] surface, boolean breach, SolveControl control, RowParallel workers) {
        var flood = new HydrologicalConditioner(st, p, surface, breach, control, workers, SpillLevels.BLOCK_SIDE, FloodParts.PARTS, p.epochFlow);
        flood.flood(null);
        return flood.classify();
    }

    // A pause or a lower worker allowance takes effect between two slices of a part.
    private static final int SLICE_NODES = 1 << 17;

    private final ErosionState st;
    private final ErosionParameters p;
    private final float[] surface;
    private final boolean breach;
    private final boolean drySills;
    private final SolveControl control;
    private final RegularPoll poll;
    /** Null when the calling thread does all the work. */
    private final RowParallel workers;
    /** Level of the pure fill, lowered along a breach. 0 on a node the flood never reaches. */
    private final float[] fill;
    /** The node that has opened each active node, or -1 if none has. */
    private final int[] parent;
    private final FloodParts parts;
    private final Part[] floods;
    // A second cut must start from the unmodified flood in every part reached by a changed spill.
    private final boolean[] resettle;
    private float lowest = Float.POSITIVE_INFINITY, highest = Float.NEGATIVE_INFINITY;
    /** Extra breach depth per lake of the first flood in blocks, or null in the first flood. */
    private float[] allowance;
    /** Nodes of the depressions that the last classification has marked. */
    private int[] depressed = new int[0];
    /** Nodes of all lakes, one lake after the other, and the first index of each lake with one entry more for the end. */
    private final IntArrayList lakeNodes = new IntArrayList(), lakeStarts = new IntArrayList();

    private HydrologicalConditioner(ErosionState st, ErosionParameters p, float[] surface, boolean breach, SolveControl control,
                                    RowParallel workers, int blockSide, int most, boolean drySills) {
        this.st = st;
        this.p = p;
        this.surface = surface;
        this.breach = breach;
        this.drySills = drySills;
        this.control = control;
        this.workers = workers == null || workers.threads() == 1 ? null : workers;
        poll = new RegularPoll(control);
        int n = st.lattice.size;
        fill = new float[n];
        parent = new int[n];
        boolean divide = range() && this.workers != null && most > 1;
        if (divide) {
            float[] level = SpillLevels.of(st, surface, p.epochFlow, lowest, highest, parent, blockSide, workers, poll);
            parts = FloodParts.of(st, level, parent, most, workers, poll);
        } else {
            Arrays.fill(parent, -1);
            parts = FloodParts.whole(st, p.epochFlow);
        }
        floods = new Part[parts.sizes.length];
        resettle = new boolean[floods.length + 1];
        for (int k = 0; k < floods.length; k++) floods[k] = new Part(k);
    }

    /** Finds the range of the finite heights. False if active land has another one, which only the undivided flood can place. */
    private boolean range() {
        int bands = Math.ceilDiv(st.lattice.size, SLICE_NODES);
        float[] low = new float[bands], high = new float[bands];
        var finite = new boolean[bands];
        IntConsumer task = b -> {
            float least = Float.POSITIVE_INFINITY, most = Float.NEGATIVE_INFINITY;
            boolean all = true;
            for (int i = b * SLICE_NODES, end = i + Math.min(SLICE_NODES, st.lattice.size - i); i < end; i++) {
                if (!st.active(i)) continue;
                float ground = surface[i];
                if (!Float.isFinite(ground)) {
                    all = false;
                    continue;
                }
                least = Math.min(least, ground);
                most = Math.max(most, ground);
            }
            low[b] = least;
            high[b] = most;
            finite[b] = all;
        };
        if (workers == null) for (int b = 0; b < bands; b++) task.accept(b);
        else workers.forTasks(bands, task);
        boolean all = true;
        for (int b = 0; b < bands; b++) {
            lowest = Math.min(lowest, low[b]);
            highest = Math.max(highest, high[b]);
            all &= finite[b];
        }
        return all;
    }

    /**
     * Floods every part, or with the allowances of the lakes of the first flood only the parts that hold such a lake. A part never
     * reads or writes a node of another one, so the others would come out as they are.
     */
    private void flood(float[] allowance) {
        this.allowance = allowance;
        var waiting = new ArrayList<Part>();
        if (allowance == null) {
            for (var part : floods) if (part.outlets.length > 0) waiting.add(part);
        } else {
            var again = resettle;
            for (int lake = 0; lake < allowance.length; lake++) {
                if (!(allowance[lake] > 0f)) continue;
                for (int k = lakeStarts.getInt(lake); k < lakeStarts.getInt(lake + 1); k++) {
                    int opened = parts.part[lakeNodes.getInt(k) + parts.margin];
                    if (opened < 0) again[-opened] = true;
                }
            }
            reopen(again);
            for (int k = 0; k < floods.length; k++) {
                if (!again[k + 1]) continue;
                floods[k] = new Part(k);
                waiting.add(floods[k]);
            }
        }
        // The largest part takes the longest, so it starts first.
        waiting.sort(Comparator.comparingInt((Part part) -> -part.size));
        while (!waiting.isEmpty()) {
            if (workers == null) {
                control.check();
                for (var part : waiting) part.flood();
            } else {
                var batch = waiting.toArray(new Part[0]);
                workers.forTasks(batch.length, k -> batch[k].flood());
            }
            waiting.removeIf(Part::done);
        }
        if (st.epochWriteMask != null) {
            for (var part : floods) {
                for (int k = 0; k < part.raised.size(); k++) st.admitDrainageWrite(part.raised.getInt(k));
                part.raised.clear();
            }
        }
        if (allowance == null) return;
        this.allowance = null;
        for (int node : depressed) {
            st.flags[node] &= ~(NodeFlags.LAKE | NodeFlags.FILLED);
            st.lakeId.set(node, -1);
        }
        for (int outlet : st.lakeOutlet) if (outlet >= 0) st.flags[outlet] &= ~NodeFlags.LAKE_OUTLET;
    }

    private void reopen(boolean[] again) {
        IntConsumer task = b -> {
            for (int i = b * SLICE_NODES, end = i + Math.min(SLICE_NODES, st.lattice.size - i); i < end; i++) {
                int part = -parts.part[i + parts.margin];
                if (part <= 0 || !again[part]) continue;
                parts.part[i + parts.margin] = (byte) part;
                st.flags[i] &= ~NodeFlags.BREACHED;
            }
        };
        int bands = Math.ceilDiv(st.lattice.size, SLICE_NODES);
        if (workers == null) for (int b = 0; b < bands; b++) task.accept(b);
        else workers.forTasks(bands, task);
    }

    /** The flood of one part. One thread at a time runs it, in slices. */
    private final class Part {
        final byte id;
        final int[] outlets;
        final int size;
        int breaches, breachedNodes;
        /** Nodes whose surface the drainage has changed, in no order and possibly more than once. Empty without a write mask. */
        final IntArrayList raised = new IntArrayList();
        // A cut through the bowl or its dry sill can strand higher fill. Test the neighbours
        // only once all lanes have finished assigning their levels.
        final IntArrayList crossed = new IntArrayList();
        private FloodQueue queue;
        private final IntArrayList pits = new IntArrayList();
        private int pitHead;
        private boolean done;

        Part(int index) {
            id = (byte) (index + 1);
            outlets = parts.outlets[index];
            size = parts.sizes[index];
        }

        boolean done() { return done; }

        /** Floods at most {@code SLICE_NODES} further nodes. */
        void flood() {
            poll.check();
            float[] z = st.z;
            if (queue == null) {
                queue = new FloodQueue(size, lowest, highest);
                for (int outlet : outlets) {
                    fill[outlet] = z[outlet];
                    queue.push(z[outlet], outlet);
                }
            }
            int[] offset = st.lattice.offset;
            byte[] part = parts.part;
            int margin = parts.margin;
            // The processing order and the pit test use the pure fill level; the epsilon surface is derived from the parent only.
            // Keying on the raised surface would let the FIFO run ahead of the priority order and swallow nodes up to
            // (chain length * epsilon) above the true spill level.
            for (int visited = 0; visited < SLICE_NODES; visited++) {
                int c;
                if (pitHead < pits.size()) {
                    c = pits.getInt(pitHead++);
                    if (pitHead == pits.size()) {
                        pits.clear();
                        pitHead = 0;
                    }
                } else if (queue.isEmpty()) {
                    done = true;
                    queue = null;
                    return;
                } else {
                    c = queue.pop();
                }
                for (int k = 0; k < 8; k++) {
                    int j = c + offset[k];
                    if (part[j + margin] != id) continue;
                    part[j + margin] = (byte) -id;
                    open(c, j);
                }
            }
        }

        private void open(int c, int j) {
            float[] z = st.z;
            parent[j] = c;
            float sj = surface[j];
            // A breach through c lowers both, so they are read again for each neighbour.
            float level = fill[c];
            if (!(sj <= level)) {
                gradeToParent(j, sj, z[c]);
                fill[j] = sj;
                queue.push(sj, j);
                return;
            }
            double maxDepth = p.breachMaxDepth;
            int maxLength = p.breachMaxLength;
            // The lakes of the first flood stay on the nodes until the second one is through.
            float extra = allowance == null || st.lakeId.get(j) < 0 ? 0f : allowance[st.lakeId.get(j)];
            boolean shaping = extra > 0f;
            if (shaping) {
                maxDepth = Math.max(maxDepth, extra);
                maxLength = 4 * maxLength;
            }
            // A sink of a star-shaped lake may breach even from a filled cell: such basins are often entered through a
            // small filled depression on their rim, which would otherwise pass its fill on to the whole basin.
            int cut = breach && (level <= surface[c] || shaping) ? breach(c, sj, maxDepth, maxLength, !shaping, p.lakeMinDepth) : -1;
            if (cut >= 0) {
                breaches++;
                breachedNodes += cut;
                z[j] = sj;
                fill[j] = sj;
                queue.push(sj, j);
            } else {
                gradeToParent(j, sj, z[c]);
                fill[j] = level;
                pits.add(j);
            }
        }

        private void gradeToParent(int node, float ground, float lower) {
            float grade = Math.max(ground, lower + p.epsilon);
            if (st.epochWriteMask != null && Float.floatToRawIntBits(grade) != Float.floatToRawIntBits(ground)) raised.add(node);
            st.z[node] = grade;
        }

        /**
         * Breach-before-fill (after Lindsay 2016): node j at {@code sj} is not above node c, so instead of filling j, cut the flood
         * path from c toward the outlet: it ends at the first node already below the minimal (epsilon-step) cut, and the cut
         * grades linearly from sj down to that node, so a breach is a sloping channel and not a flat canal. Linear lies below
         * the epsilon chain, so the path stays strictly descending. Accepted only if no node is cut deeper than breachMaxDepth
         * and at most breachMaxLength nodes are cut; base nodes are never lowered. Returns the number of cut nodes, or -1 when
         * the depression must be filled instead.
         */
        private int breach(int c, float sj, double maxDepth, int maxLength, boolean linear, double shallowCut) {
            float[] z = st.z;
            byte[] flags = st.flags;
            float eps = p.epsilon;
            float t = sj - eps;
            int u = c;
            int len = 0;
            double deepest = 0.0;
            while (u >= 0 && z[u] >= t) {
                if ((flags[u] & NodeFlags.BASE) != 0) return -1;
                deepest = Math.max(deepest, surface[u] - t);
                // A long breach is accepted while its cut stays shallow: a river crossing a flat plain to lower ground, not a gorge.
                if (++len > maxLength && (len > SHALLOW_LENGTH_FACTOR * maxLength || deepest > shallowCut)) return -1;
                t -= eps;
                u = parent[u];
            }
            if (u < 0) return -1;
            if (!linear || len > maxLength) return cutMinimal(c, sj, maxDepth, len);
            double end = z[u];
            double step = (sj - end) / (len + 1);
            u = c;
            for (int k = 0; k < len; k++) {
                if (surface[u] - (sj - (k + 1) * step) > maxDepth) return -1;
                u = parent[u];
            }
            u = c;
            for (int k = 0; k < len; k++) {
                float cut = (float) (sj - (k + 1) * step);
                if (cut < z[u]) {
                    if (drySills || fill[u] > surface[u]) crossed.add(u);
                    if (st.epochWriteMask != null) raised.add(u);
                    z[u] = cut;
                }
                fill[u] = z[u];
                flags[u] |= NodeFlags.BREACHED;
                u = parent[u];
            }
            return len;
        }

        /**
         * The shallowest valid breach: each node on the path just below the previous one (epsilon steps), kept where the terrain
         * is already lower. Used when a star-shaped lake is lowered: the path from its core to beyond the sill can be long, and a
         * straight grade would cut far below the valley floor in its upper part.
         */
        private int cutMinimal(int c, float sj, double maxDepth, int len) {
            float[] z = st.z;
            float eps = p.epsilon;
            float t = sj - eps;
            int u = c;
            for (int k = 0; k < len; k++) {
                if (surface[u] - t > maxDepth) return -1;
                t -= eps;
                u = parent[u];
            }
            t = sj - eps;
            u = c;
            for (int k = 0; k < len; k++) {
                if (t < z[u]) {
                    if (drySills || fill[u] > surface[u]) crossed.add(u);
                    if (st.epochWriteMask != null) raised.add(u);
                    z[u] = t;
                }
                fill[u] = z[u];
                st.flags[u] |= NodeFlags.BREACHED;
                t -= eps;
                u = parent[u];
            }
            return len;
        }
    }

    /**
     * 5e: the linear grade of a breach on an explicit path: path[0 .. len) graded from {@code start} toward
     * {@code end} in len + 1 equal steps, each node only lowered (the same arithmetic as the breach).
     */
    static void gradeLinear(float[] z, int[] path, int len, float start, double end) {
        double step = (start - end) / (len + 1);
        for (int k = 0; k < len; k++) {
            float cut = (float) (start - (k + 1) * step);
            int u = path[k];
            if (cut < z[u]) z[u] = cut;
        }
    }

    /** 5e: the deepest cut {@link #gradeLinear} would make. */
    static double gradeDepth(float[] z, int[] path, int len, float start, double end) {
        double step = (start - end) / (len + 1);
        double deepest = 0.0;
        for (int k = 0; k < len; k++) {
            float cut = (float) (start - (k + 1) * step);
            deepest = Math.max(deepest, (double) z[path[k]] - cut);
        }
        return deepest;
    }

    private boolean depression(int i) {
        return st.active(i) && fill[i] > surface[i];
    }

    /** Marks the depressions as lakes or filled basins, in the order of their first nodes. No node may belong to a lake yet. */
    private Report classify() {
        Lattice lat = st.lattice;
        Report report = new Report();
        for (var part : floods) {
            report.breaches += part.breaches;
            report.breachedNodes += part.breachedNodes;
        }
        if (workers != null) {
            depressed = LatticePasses.matching(lat.size, workers, this::depression);
        } else {
            var found = new IntArrayList();
            for (int i = 0; i < lat.size; i++) if (depression(i)) found.add(i);
            depressed = found.toIntArray();
        }
        lakeNodes.clear();
        lakeStarts.clear();
        lakeStarts.add(0);
        var seen = new BitSet(lat.size);
        var queue = new IntArrayList();
        if (report.breaches > 0) {
            for (var part : floods) BreachRims.seed(st, surface, fill, part.crossed, seen, queue, poll);
            if (!queue.isEmpty()) {
                BreachRims.settle(st, surface, fill, parent, seen, queue, p.epochFlow, control,
                    node -> resettle[-parts.part[node + parts.margin]] = true);
            }
        }
        double cellArea = lat.cellArea();
        float[] levels = new float[64];
        int[] outlets = new int[64];
        int lakeCount = 0;

        for (int start : depressed) {
            if (seen.get(start) || !depression(start)) continue;
            report.depressions++;
            float level = fill[start];
            queue.clear();
            queue.add(start);
            seen.set(start);
            st.lakeId.set(start, lakeCount);
            double maxDepth = 0.0;
            for (int head = 0; head < queue.size(); head++) {
                int c = queue.getInt(head);
                maxDepth = Math.max(maxDepth, level - surface[c]);
                for (int k = 0; k < 8; k++) {
                    int j = c + lat.offset[k];
                    if (seen.get(j) || !depression(j) || fill[j] != level) continue;
                    seen.set(j);
                    st.lakeId.set(j, lakeCount);
                    queue.add(j);
                }
            }
            int size = queue.size();
            report.maxFillDepth = Math.max(report.maxFillDepth, maxDepth);
            boolean lake = p.isLake(maxDepth, size, cellArea);
            if (lake) {
                int outlet = start;
                while (outlet >= 0 && (p.epochFlow ? st.lakeId.get(outlet) == lakeCount : depression(outlet))) outlet = parent[outlet];
                if (lakeCount == levels.length) {
                    levels = Arrays.copyOf(levels, lakeCount * 2);
                    outlets = Arrays.copyOf(outlets, lakeCount * 2);
                }
                levels[lakeCount] = level;
                outlets[lakeCount] = outlet;
                for (int q = 0; q < size; q++) st.flags[queue.getInt(q)] |= NodeFlags.LAKE;
                if (outlet >= 0 && st.active(outlet)) st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
                lakeNodes.addAll(queue);
                lakeStarts.add(lakeNodes.size());
                lakeCount++;
                report.lakes++;
                report.lakeNodes += size;
            } else {
                for (int q = 0; q < size; q++) {
                    int c = queue.getInt(q);
                    st.lakeId.set(c, -1);
                    st.flags[c] |= NodeFlags.FILLED;
                }
                report.filledBasins++;
                report.filledNodes += size;
            }
        }
        st.lakeCount = lakeCount;
        st.lakeLevel = Arrays.copyOf(levels, lakeCount);
        st.lakeOutlet = Arrays.copyOf(outlets, lakeCount);
        return report;
    }
}
