package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Stage 4. Large, gentle, graded channel nodes plane their surroundings: breadth-first rings out to the floodplain
 * half-width {@code Wf = factor * w * (1 +- variation)}, only through nodes not higher than the channel plus
 * {@code reachHeight}, then a bluff ramp beyond the floor edge; each reached node is lowered by at most
 * {@code lateralPerStep} toward its target. A channel counts as graded when this step's incision at it stayed below
 * {@code gradedDrop}: lateral planation only wins where vertical incision has nearly stopped, so a passing knickpoint leaves
 * a gorge. The rings are traced in short ranges of the stack; their targets are merged in stack order by minimum before
 * anything is lowered, so the result does not depend on the thread count.
 */
public final class LateralPlanation {
    public static final class Report {
        public int sources;
        public int reached;
        public int lowered;
        public int knobsFilled;
        public double loweredVolume;
    }

    /** Ground that stands higher than this over its target is no floor. */
    public static final float FLOOR_TOLERANCE_BLOCKS = 1.0f;

    private static final int BLOCKED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET;
    private static final int KNOB_PASSES = 2;
    private static final int KNOB_NEIGHBOURS = 5;
    /** Width modulation wavelength in nodes. */
    private static final double WIDTH_CELL = 24.0;

    private final Lattice lattice;
    /** The step columns of the lakes, or a private set. The four columns below are taken from it for one pass. */
    private final EpochColumns columns;
    private float[] target;
    /** 1 where some river reached the node inside its floor radius (not only on the bluff ramp). */
    private byte[] floor;
    private int[] stamp;
    private int stampId;
    private int[] touched;
    private int touchedCount;
    private int[] knobNodes = new int[1024];
    /** Per-touch float differences for the ordered volume sum after parallel sediment booking. */
    private float[] drops = new float[1024];
    private float[] knobTargets = new float[1024];

    /** Whether a target keeps the source that set it. */
    private final boolean recordSources;
    private int[] knobSources;
    /** Hears of the lists of a pass, see {@link ErosionSolver.MaterialLease#kernelScratch}. */
    java.util.function.LongConsumer lists = bytes -> {};
    /** Whether {@link ErosionState#lastDrop} is the cut of the whole solve. */
    private boolean wholeCut;
    /** Knob passes so far in which workers marked the candidates. The result never depends on it. */
    int markedKnobPasses;

    // A pass has at most this many ranges besides one for each chunk, and none much shorter than the second number.
    private static final int RANGES = 192, LEAST_RANGE = 2048;

    /** Rings in the order of their sources, breadth first within a ring. */
    private static final class Rings {
        private static final int ENTRY = Integer.BYTES + Float.BYTES + Byte.BYTES;
        private final java.util.function.LongConsumer lists;
        int[] nodes = new int[256];
        float[] targets = new float[256];
        byte[] onFloor = new byte[256];
        /** The first entry of every ring, whose node is the source itself. */
        int[] starts = new int[16];
        int length, sources;

        Rings(java.util.function.LongConsumer lists) {
            this.lists = lists;
            lists.accept(bytes());
        }

        private long bytes() { return (long) ENTRY * nodes.length + (long) Integer.BYTES * starts.length; }

        void begin(int source, float height) {
            if (sources == starts.length) limit(nodes.length, 2 * sources);
            starts[sources++] = length;
            add(source, height, true);
        }

        void add(int node, float target, boolean floor) {
            if (length == nodes.length) limit(2 * length, starts.length);
            nodes[length] = node;
            targets[length] = target;
            onFloor[length++] = (byte) (floor ? 1 : 0);
        }

        void clear() { length = sources = 0; }

        Rings trim() {
            limit(length, sources);
            return this;
        }

        // Both copies exist for a moment.
        private void limit(int entries, int rings) {
            long old = bytes();
            lists.accept((long) ENTRY * entries + (long) Integer.BYTES * rings);
            if (entries != nodes.length) {
                nodes = java.util.Arrays.copyOf(nodes, entries);
                targets = java.util.Arrays.copyOf(targets, entries);
                onFloor = java.util.Arrays.copyOf(onFloor, entries);
            }
            if (rings != starts.length) starts = java.util.Arrays.copyOf(starts, rings);
            lists.accept(-old);
        }

        /** After the last use. */
        void release() { lists.accept(-bytes()); }
    }

    /** Traces rings for one thread. It reads the state and the routing and writes to neither. */
    private final class Tracer {
        private final ErosionState st;
        private final FlowRouting routing;
        private final ErosionParameters p;
        private final double rampAllowance;
        /** The floors with sides of their own, or null. */
        private final FloorShape shape;
        private final FloorShape.Reach sides;
        // One bit for each node of a square around the source, its rows a power of two long.
        private long[] seen = new long[64];
        private int shift, reach;
        private final int[] step = new int[8];
        /** Where the nodes of the ring lie in the square. */
        private int[] place = new int[1024];
        private int source;
        private float height;
        private double radius, outer2, ceiling;

        Tracer(ErosionState st, FlowRouting routing, ErosionParameters p) {
            this.st = st;
            this.routing = routing;
            this.p = p;
            shape = FloorShape.of(st, routing, p);
            sides = shape == null ? null : shape.new Reach();
            rampAllowance = shape == null ? p.bluffSlope * p.bluffMarginNodes * lattice.spacing : shape.highestRamp();
        }

        /** Whether the node planes a floor of its own. Only then may {@link #trace} be asked for it, as the next. */
        boolean planes(int node) {
            if ((st.flags[node] & BLOCKED) != 0 || routing.area[node] < p.areaFloodplain || !st.epochLandAllowed(node)
                || !wholeCut && st.lastDrop.get(node) >= p.gradedDrop) return false;
            double slope = (st.z[node] - st.z[routing.receiver[node]]) * lattice.inverseDistance[routing.direction[node]];
            return !(slope >= p.alluvialSlope) && (sides == null || sides.aim(node));
        }

        void trace(int node, Rings out) {
            aim(node);
            int first = out.length;
            out.begin(node, height);
            place[0] = reach << shift | reach;
            mark(place[0]);
            for (int head = first; head < out.length; head++) {
                if (out.length - first + 8 > place.length) place = java.util.Arrays.copyOf(place, 2 * place.length);
                spread(out, first, out.nodes[head], place[head - first]);
            }
        }

        private void aim(int node) {
            source = node;
            height = st.z[node];
            ceiling = cutCeiling(height, p, wholeCut && st.lastDrop.get(node) < p.gradedDrop, wholeCut && sides != null);
            double outer;
            if (sides == null) {
                radius = floorRadius(lattice, p, node, routing.area[node]);
                outer = radius + p.bluffMarginNodes;
            } else {
                outer = sides.farthest();
            }
            outer2 = outer * outer;
            // The nodes beside a ring are looked at too.
            reach = (int) Math.min(Math.abs(outer), Math.max(lattice.width, lattice.height)) + 1;
            shift = Integer.SIZE - Integer.numberOfLeadingZeros(2 * reach);
            int words = Math.toIntExact(((2L * reach + 1 << shift) + Long.SIZE - 1) / Long.SIZE);
            if (words > seen.length) seen = new long[words];
            else java.util.Arrays.fill(seen, 0, words, 0L);
            for (int k = 0; k < 8; k++) step[k] = (Lattice.DZ[k] << shift) + Lattice.DX[k];
        }

        private boolean mark(int at) {
            long word = seen[at >>> 6], bit = 1L << at;
            seen[at >>> 6] = word | bit;
            return (word & bit) == 0;
        }

        private void spread(Rings out, int first, int node, int at) {
            for (int k = 0; k < 8; k++) {
                if (mark(at + step[k])) visit(out, first, node + lattice.offset[k], at + step[k]);
            }
        }

        private void visit(Rings out, int first, int node, int at) {
            int dx = (at & (1 << shift) - 1) - reach, dz = (at >>> shift) - reach;
            double r2 = (double) dx * dx + (double) dz * dz;
            if (r2 > outer2 || (st.flags[node] & BLOCKED) != 0) return;
            float z = st.z[node];
            if (z > ceiling + rampAllowance || !st.epochLandAllowed(node) || !st.sameEpochBasin(source, node)) return;
            double r = Math.sqrt(r2);
            if (sides != null) {
                double over = sides.beyond(node, dx, dz);
                if (over == Double.POSITIVE_INFINITY) return;
                double ramp = sides.ramp(node, over);
                if (z > (wholeCut ? ceiling : ceiling + ramp)) return;
                place[out.length - first] = at;
                out.add(node, (float) (height + p.floodplainRise * Math.max(0.0, lattice.spacing * r - over) + ramp), over == 0.0);
                return;
            }
            double beyond = Math.max(0.0, r - radius) * lattice.spacing;
            // Beyond the floor edge the target rises at the bluff gradient and taller nodes may still be reached.
            if (z > ceiling + p.bluffSlope * beyond) return;
            place[out.length - first] = at;
            out.add(node, (float) (height + p.floodplainRise * lattice.spacing * Math.min(r, radius) + p.bluffSlope * beyond),
                beyond == 0.0);
        }
    }

    /** The stack of one pass in ranges, each within one chunk, those of the longest chunk first. */
    private static final class Ranges {
        /** The first range of each chunk and one more. */
        final int[] first;
        final int[] chunk, order;
        private final int[] start;

        Ranges(FlowRouting routing) {
            int chunks = routing.chunkCount, longest = Math.max(LEAST_RANGE, Math.ceilDiv(routing.stackSize, RANGES));
            start = routing.chunkStart;
            first = new int[chunks + 1];
            long[] sorted = new long[chunks];
            for (int c = 0; c < chunks; c++) {
                int nodes = start[c + 1] - start[c];
                first[c + 1] = first[c] + Math.ceilDiv(nodes, longest);
                sorted[c] = (long) -nodes << 32 | c;
            }
            java.util.Arrays.sort(sorted);
            chunk = new int[first[chunks]];
            order = new int[first[chunks]];
            int next = 0;
            for (long entry : sorted) {
                for (int c = (int) entry, r = first[c]; r < first[c + 1]; r++) {
                    chunk[r] = c;
                    order[next++] = r;
                }
            }
        }

        int count() { return order.length; }

        /** Where range {@code r} of chunk {@code c} begins on the stack. One more than the last of its ranges gives its end. */
        int edge(int c, int r) {
            return start[c] + (int) ((long) (start[c + 1] - start[c]) * (r - first[c]) / (first[c + 1] - first[c]));
        }
    }

    /** A shaped one-pass cut stops at the same elevation on its floor and ramp. */
    static double cutCeiling(float height, ErosionParameters p, boolean graded, boolean quickFloor) {
        double ceiling = height + p.reachHeight;
        if (graded) ceiling += p.gradedDrop;
        return quickFloor ? Math.min(ceiling, height + 16.0) : ceiling;
    }

    public LateralPlanation(Lattice lattice) {
        this(lattice, false);
    }

    /**
     * For a solve whose only step makes the whole cut. That step ends at the graded river, so its drop does not say where
     * rivers plane. It says how high they reach: one that stayed graded has met higher ground on its way down, by at most
     * another {@code gradedDrop}.
     *
     * @param lists hears of the heap bytes of a pass's lists before it takes them, and with a minus sign after they go.
     *              Workers call it.
     */
    public static LateralPlanation ofOneStep(Lattice lattice, java.util.function.LongConsumer lists) {
        return ofOneStep(lattice, lists, new EpochColumns(lattice.size, false));
    }

    static LateralPlanation ofOneStep(Lattice lattice, java.util.function.LongConsumer lists, EpochColumns columns) {
        var planation = new LateralPlanation(columns, lattice, false);
        planation.wholeCut = true;
        planation.lists = lists;
        return planation;
    }

    LateralPlanation(Lattice lattice, boolean recordSources) {
        this(lattice, recordSources, null);
    }

    LateralPlanation(Lattice lattice, boolean recordSources, LakeEvolution lakes) {
        this(lakes == null ? new EpochColumns(lattice.size, false) : lakes.columns, lattice, recordSources);
    }

    private LateralPlanation(EpochColumns columns, Lattice lattice, boolean recordSources) {
        this.lattice = lattice;
        this.recordSources = recordSources;
        knobSources = recordSources ? new int[1024] : null;
        this.columns = columns;
    }

    // The heights and ids hold values of other steps. The marks are clear between steps and the node list is written first.
    private void takeColumns(RowParallel parallel) {
        float[] heights = target = columns.heights();
        int[] ids = stamp = columns.ids();
        touched = columns.nodes();
        floor = columns.marks();
        int n = lattice.size, bands = LakeEvolution.bands(n);
        parallel.forTasks(bands, b -> {
            int from = LakeEvolution.edge(n, b, bands), to = LakeEvolution.edge(n, b + 1, bands);
            java.util.Arrays.fill(heights, from, to, Float.POSITIVE_INFINITY);
            java.util.Arrays.fill(ids, from, to, 0);
        });
    }

    /** Heap bytes of the lists that stay between the passes, beside the step columns. The rings of a pass are gone with it. */
    long retainedOutputBytes() {
        return SolverColumns.bytes(knobNodes) + SolverColumns.bytes(drops) + SolverColumns.bytes(knobTargets)
            + SolverColumns.bytes(knobSources);
    }

    public Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel) {
        return apply(st, routing, p, report, parallel, 1);
    }

    Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel, int stepNumber) {
        takeColumns(parallel);
        if (wholeCut && st.floorRule != null && knobSources == null) {
            // Carry the source across both knob passes, including floors promoted from ramps.
            lists.accept(AdaptiveLeaves.arrayBytes((long) Integer.BYTES * knobNodes.length));
            knobSources = new int[knobNodes.length];
        }
        FloorRecord record = recordSources ? st.floorRecord : null;
        byte[] flags = st.flags;
        int[] off = lattice.offset;
        // With the entering drainage bound, every ring stays in its source's outlet
        // tree. Different chunks then have disjoint targets, floor bits and stamps.
        boolean disjoint = routing.chunkCount > 1 && parallel.threads() > 1
            && st.epochWriteMask != null && st.epochWriteMask.hasEntryDrainage();
        var ranges = new Ranges(routing);
        var rings = new Rings[ranges.count()];
        int[] visits = new int[rings.length];
        var left = new java.util.concurrent.atomic.AtomicIntegerArray(routing.chunkCount);
        for (int c = 0; c < routing.chunkCount; c++) left.set(c, ranges.first[c + 1] - ranges.first[c]);
        parallel.forTasks(rings.length, task -> {
            int r = ranges.order[task], c = ranges.chunk[r];
            rings[r] = trace(st, routing, p, ranges.edge(c, r), ranges.edge(c, r + 1));
            // The last range of a chunk merges them all, in stack order.
            if (disjoint && left.decrementAndGet(c) == 0) {
                for (int q = ranges.first[c]; q < ranges.first[c + 1]; q++) visits[q] = merge(rings[q], rings[q].nodes, 0);
            }
        });
        for (int r = 0; r < rings.length; r++) {
            Rings out = rings[r];
            rings[r] = null;
            report.sources += out.sources;
            if (disjoint) {
                System.arraycopy(out.nodes, 0, touched, touchedCount, visits[r]);
                touchedCount += visits[r];
            } else {
                touchedCount = merge(out, touched, touchedCount);
            }
            out.release();
        }
        report.knobsFilled += fillKnobs(st, p, flags, off, parallel);

        double step = p.lateralPerStep;
        double volume = 0.0;
        int lowered = 0;
        int count = touchedCount;
        if (st.supply != null && drops.length < count) {
            long old = SolverColumns.bytes(drops);
            int length = Math.max(count, 2 * drops.length);
            lists.accept((long) Float.BYTES * length);
            drops = new float[length];
            lists.accept(-old);
        }
        int bands = LakeEvolution.bands(count);
        boolean split = st.supply != null && bands > 1 && parallel.threads() > 1;
        if (split) {
            parallel.forTasks(bands, b -> {
                int end = LakeEvolution.edge(count, b + 1, bands);
                for (int t = LakeEvolution.edge(count, b, bands); t < end; t++) {
                    drops[t] = lower(st, touched[t], step, record, stepNumber);
                }
            });
        }
        // floorAt reads neighbouring wall flags. Publish floodplain flags only after
        // the workers join, folding the exact float differences in first-touch order.
        if (split) {
            int[] cut = new int[bands];
            parallel.forTasks(bands, b -> {
                int sum = 0, end = LakeEvolution.edge(count, b + 1, bands);
                for (int t = LakeEvolution.edge(count, b, bands); t < end; t++) sum += publish(flags, touched[t]);
                cut[b] = sum;
            });
            for (int sum : cut) lowered += sum;
            for (int t = 0; t < count; t++) volume += drops[t];
        } else {
            for (int t = 0; t < count; t++) {
                volume += lower(st, touched[t], step, record, stepNumber);
                lowered += publish(flags, touched[t]);
            }
        }
        report.reached += touchedCount;
        report.lowered += lowered;
        report.loweredVolume += volume * lattice.cellArea();
        touchedCount = 0;
        return report;
    }

    // Returns one for a node that this pass set to its target. No other node has a drop.
    private int publish(byte[] flags, int node) {
        byte result = floor[node];
        if ((result & NodeFlags.FLOODPLAIN) != 0) flags[node] |= NodeFlags.FLOODPLAIN;
        floor[node] = 0;
        return result & LOWERED;
    }

    // The first visits can overwrite the consumed prefix of the rings' own
    // nodes: there is at most one new site per input, and the source is cached.
    private int merge(Rings rings, int[] visits, int next) {
        for (int s = 0; s < rings.sources; s++) {
            int from = rings.starts[s], to = s + 1 < rings.sources ? rings.starts[s + 1] : rings.length;
            next = merge(rings, from, to, visits, next);
        }
        return next;
    }

    private int merge(Rings rings, int from, int to, int[] visits, int next) {
        int source = rings.nodes[from];
        for (int q = from; q < to; q++) {
            int node = rings.nodes[q];
            float proposed = rings.targets[q], previous = target[node];
            if (knobSources != null && (proposed < previous || proposed == previous && source < stamp[node])) stamp[node] = source;
            if (previous == Float.POSITIVE_INFINITY) visits[next++] = node;
            if (proposed < previous) target[node] = proposed;
            if (rings.onFloor[q] != 0) floor[node] = 1;
        }
        return next;
    }

    private static final byte LOWERED = 1;

    private float lower(ErosionState st, int node, double step, FloorRecord record, int stepNumber) {
        float goal = target[node], was = st.z[node], now = was;
        byte result = 0;
        if (was > goal) {
            now = st.floorAt(node, (float) Math.max(goal, was - step), was);
            st.z[node] = now;
            result = LOWERED;
            if (st.supply != null && now < was) {
                st.supply.add(node, was - now);
                st.takeAlluvium(node, (double) was - now);
            }
        }
        if (floor[node] != 0 && now <= goal + FLOOR_TOLERANCE_BLOCKS) {
            result |= NodeFlags.FLOODPLAIN;
            if (record != null) record.put(node, now, stamp[node], stepNumber);
        }
        floor[node] = result;
        return was - now;
    }

    /** The rings of every planing source between two places on the stack. */
    private Rings trace(ErosionState st, FlowRouting routing, ErosionParameters p, int from, int to) {
        var tracer = new Tracer(st, routing, p);
        var out = new Rings(lists);
        for (int q = from; q < to; q++) if (tracer.planes(routing.stack[q])) tracer.trace(routing.stack[q], out);
        return out.trim();
    }

    /**
     * Untouched nodes with at least {@code KNOB_NEIGHBOURS} planed neighbours (knobs left inside a floor because they stood
     * above the reach ceiling) get the mean target of those neighbours. Candidates are collected before any is marked.
     * Where floors have sides of their own, the ramp of one floor may lie on another. So a node that only a ramp has reached is a knob
     * too when so many of its neighbours are floor.
     */
    private int fillKnobs(ErosionState st, ErosionParameters p, byte[] flags, int[] off, RowParallel parallel) {
        boolean overRamps = st.floorRule != null;
        int filled = 0;
        for (int pass = 0; pass < KNOB_PASSES; pass++) {
            int id = ++stampId;
            int count = 0;
            int before = touchedCount;
            int bands = LakeEvolution.bands(before);
            // Nothing the search reads changes before the pass ends. Workers mark the directions with a knob in the
            // idle drop column, the coordinator collects those few in first-touch order. It no longer stamps the other
            // nodes, whose old stamps may be sources. Those are interior, so none equals an id below the width.
            boolean marked = bands > 1 && parallel.threads() > 1 && drops.length >= before && id < lattice.width;
            if (marked) {
                markedKnobPasses++;
                parallel.forTasks(bands, b -> {
                    int end = LakeEvolution.edge(before, b + 1, bands);
                    for (int t = LakeEvolution.edge(before, b, bands); t < end; t++) drops[t] = knobs(st, flags, off, touched[t]);
                });
            }
            for (int t = 0; t < before; t++) {
                int m = touched[t], open = marked ? (int) drops[t] : 0xff;
                for (int k = 0; open >>> k != 0; k++) {
                    if ((open >>> k & 1) == 0) continue;
                    int j = m + off[k];
                    boolean ramp = target[j] != Float.POSITIVE_INFINITY;
                    if (stamp[j] == id || stamp[j] < 0 || ramp && !(overRamps && floor[j] == 0) || (flags[j] & BLOCKED) != 0
                        || !st.epochLandAllowed(j)) continue;
                    int rampSource = stamp[j];
                    if (!ramp) stamp[j] = id;
                    int planed = 0;
                    double sum = 0.0;
                    int source = -1;
                    float lowest = Float.POSITIVE_INFINITY;
                    for (int k2 = 0; k2 < 8; k2++) {
                        int neighbour = j + off[k2];
                        float tj = target[neighbour];
                        if (tj != Float.POSITIVE_INFINITY && (!ramp || floor[neighbour] != 0) && st.sameEpochBasin(j, neighbour)) {
                            planed++;
                            sum += tj;
                            // A pending ramp still contributes its own source until this pass is published.
                            int from = stamp[neighbour] < 0 ? ~stamp[neighbour] : stamp[neighbour];
                            if (knobSources != null && (tj < lowest || tj == lowest && from < source)) {
                                lowest = tj;
                                source = from;
                            }
                        }
                    }
                    if (planed < KNOB_NEIGHBOURS) continue;
                    // The lower target keeps its source.
                    if (ramp && !((float) (sum / planed) < target[j])) source = rampSource;
                    if (wholeCut && overRamps && st.z[j] > cutCeiling(st.z[source], p,
                        st.lastDrop.get(source) < p.gradedDrop, true)) continue;
                    stamp[j] = wholeCut && ramp ? ~rampSource : id;
                    if (count == knobNodes.length) {
                        lists.accept(2L * (Integer.BYTES + Float.BYTES + Integer.BYTES) * count);
                        knobNodes = java.util.Arrays.copyOf(knobNodes, count * 2);
                        knobTargets = java.util.Arrays.copyOf(knobTargets, count * 2);
                        if (knobSources != null) knobSources = java.util.Arrays.copyOf(knobSources, count * 2);
                        lists.accept(-(long) (Integer.BYTES + Float.BYTES + Integer.BYTES) * count);
                    }
                    if (knobSources != null) knobSources[count] = source;
                    knobNodes[count] = j;
                    knobTargets[count] = (float) (sum / planed);
                    count++;
                }
            }
            for (int q = 0; q < count; q++) {
                mark(knobNodes[q], knobTargets[q]);
                if (knobSources != null) stamp[knobNodes[q]] = knobSources[q];
                floor[knobNodes[q]] = 1;
            }
            filled += count;
            if (count == 0) break;
        }
        return filled;
    }

    // One bit per direction from a planed node to a knob.
    private int knobs(ErosionState st, byte[] flags, int[] off, int node) {
        boolean overRamps = st.floorRule != null;
        int found = 0;
        for (int k = 0; k < 8; k++) {
            int j = node + off[k];
            boolean ramp = target[j] != Float.POSITIVE_INFINITY;
            if (ramp && !(overRamps && floor[j] == 0) || (flags[j] & BLOCKED) != 0 || !st.epochLandAllowed(j)) continue;
            int planed = 0;
            for (int k2 = 0; k2 < 8 && planed < KNOB_NEIGHBOURS; k2++) {
                int neighbour = j + off[k2];
                if (target[neighbour] != Float.POSITIVE_INFINITY && (!ramp || floor[neighbour] != 0) && st.sameEpochBasin(j, neighbour)) planed++;
            }
            if (planed == KNOB_NEIGHBOURS) found |= 1 << k;
        }
        return found;
    }

    static double floorRadius(Lattice lattice, ErosionParameters p, int source, double area) {
        int width = lattice.width;
        double variation = 2.0 * ValueNoise.at(p.seed + 17, (source % width) / WIDTH_CELL, (source / width) / WIDTH_CELL) - 1.0;
        double halfWidth = p.floodplainWidthFactor * p.channelWidth(area) * (1.0 + p.floodplainWidthVariation * variation);
        return halfWidth / lattice.spacing;
    }

    private void mark(int m, float zt) {
        if (target[m] == Float.POSITIVE_INFINITY) touched[touchedCount++] = m;
        if (zt < target[m]) target[m] = zt;
    }

    record RingTarget(int node, float floorTarget, float clearance) {}
    record RingSource(long allowanceId, int node, double offeredCubicBlocks, RingTarget[] ring) {}
    record RingCredit(int node, long source, float thickness, double cubicBlocks) {}
    record RingRefund(int source, int receiver, double cubicBlocks) {}
    record RingSettlement(double offered, double spent, double carried, java.util.List<RingCredit> credits,
                          java.util.List<RingRefund> refunds) {}

    /** Settle low-energy volume offered by transport against the normal planation ring targets. */
    static RingSettlement settleRings(Round6Contracts.Proposal p, Lattice lattice, RingSource[] sources,
            java.util.BitSet protectedCells, double riseLimit, double epsilon) {
        if (p.stage() != Round6Contracts.Stage.SETTLEMENT || p.entryFlow().nodeCount() != lattice.size ||
            !Double.isFinite(riseLimit) || riseLimit < 0 || !Double.isFinite(epsilon) || epsilon <= 0) {
            throw new IllegalArgumentException("Invalid ring settlement context");
        }
        var flow = p.entryFlow();
        RingSource[] ordered = sources.clone();
        java.util.Arrays.sort(ordered, java.util.Comparator.comparingLong(s -> flow.nodeKey(s.node())));
        var witnesses = new java.util.TreeMap<Integer, Candidate>();
        var credits = new java.util.ArrayList<RingCredit>();
        var refunds = new java.util.ArrayList<RingRefund>();
        var held = new SourceLedger.Allowance[ordered.length];
        double offered = 0, spent = 0, carry = 0;
        int prior = -1;
        for (int si = 0; si < ordered.length; si++) {
            RingSource source = ordered[si];
            int node = source.node();
            if (node == prior || !flow.owned(node) || !p.writeAllowed(node) || protectedCells.get(node)) {
                throw new IllegalArgumentException("Invalid aggrading source");
            }
            prior = node;
            if (source.offeredCubicBlocks() > p.mobileCubicBlocks(node)) {
                throw new IllegalArgumentException("Ring offer exceeds mobile supply");
            }
            var allowance = held[si] = SourceLedger.Allowance.reserve(
                p, source.allowanceId(), node, source.offeredCubicBlocks());
            if (allowance == null) {
                if (source.offeredCubicBlocks() > 0) throw new IllegalStateException("Positive ring offer was refused by the ledger");
                continue;
            }
            offered += source.offeredCubicBlocks();
            double unassigned = source.offeredCubicBlocks();
            RingTarget[] ring = source.ring().clone();
            java.util.Arrays.sort(ring, java.util.Comparator
                .comparingDouble((RingTarget t) -> ringDistanceSquared(flow, node, t.node()))
                .thenComparingLong(t -> flow.nodeKey(t.node())));
            int previous = -1;
            for (RingTarget target : ring) {
                if (!(unassigned > 0)) break;
                int cell = target.node();
                if (cell == previous) throw new IllegalArgumentException("Duplicate ring support");
                previous = cell;
                if (cell == node || !flow.owned(cell) || !p.writeAllowed(cell) || protectedCells.get(cell)
                    || flow.basinKey(cell) != flow.basinKey(node) || flow.terminal(cell) != Round6Contracts.Terminal.NONE) continue;
                double cap = ringCeiling(p, lattice, target, riseLimit, epsilon);
                double area = flow.ownedArea(cell);
                if (!(area > 0.0) || !Double.isFinite(area) || !(cap > p.ground(cell))) continue;
                float was = p.cover(cell);
                float after = SourceLedger.payableCover(was, p.bedrock(cell), area, unassigned, cap);
                double volume = SourceLedger.coverDebit(was, after, area);
                if (!(volume > 0.0)) continue;
                unassigned = Math.max(0.0, unassigned - volume);
                Candidate current = witnesses.get(cell);
                // Traversal is in canonical source order, so a tie keeps the first source.
                if (current == null || after > current.cover()) {
                    witnesses.put(cell, new Candidate(si, after));
                }
            }
        }
        p.checkCancelled();
        for (var winner : witnesses.entrySet()) {
            int cell = winner.getKey();
            Candidate choice = winner.getValue();
            var allowance = held[choice.source()];
            // Commit order can change the rounded remainder relative to the source's proposal order.
            float before = p.cover(cell);
            double area = flow.ownedArea(cell);
            float after = SourceLedger.fitCover(before, choice.cover(), area, allowance.remaining());
            double debit = SourceLedger.coverDebit(before, after, area);
            if (!(debit > 0.0)) continue;
            allowance.spend(Round6Contracts.MaterialTransfer.RING, cell, debit);
            credits.add(new RingCredit(cell, flow.nodeKey(ordered[choice.source()].node()),
                after - before, debit));
            p.putLayers(cell, p.bedrock(cell), after);
            spent += debit;
        }
        for (int i = 0; i < ordered.length; i++) {
            var allowance = held[i];
            if (allowance == null) continue;
            double returned = allowance.settle();
            if (!(returned > 0)) continue;
            int source = ordered[i].node();
            int receiver = flow.receiver(source);
            if (receiver == Round6Contracts.NO_NODE || flow.basinKey(receiver) != flow.basinKey(source)) {
                carry += returned;
            } else {
                p.adjustMobile(source, -returned);
                refunds.add(new RingRefund(source, receiver, returned));
            }
        }
        return new RingSettlement(offered, spent, carry, java.util.List.copyOf(credits), java.util.List.copyOf(refunds));
    }

    private record Candidate(int source, float cover) {}

    private static double ringDistanceSquared(Round6Contracts.Topology flow, int from, int to) {
        double dx = flow.x(from) - flow.x(to);
        double dz = flow.z(from) - flow.z(to);
        return dx * dx + dz * dz;
    }

    private static double ringCeiling(Round6Contracts.Proposal p, Lattice lattice, RingTarget target,
            double riseLimit, double epsilon) {
        var flow = p.entryFlow();
        int cell = target.node();
        int receiver = flow.receiver(cell);
        if (receiver == Round6Contracts.NO_NODE || flow.basinKey(cell) != flow.basinKey(receiver) ||
            !(p.ground(cell) > p.ground(receiver))) return Double.NEGATIVE_INFINITY;
        double cap = Math.min(Math.min(target.floorTarget(), target.clearance()), p.ground(cell) + riseLimit);
        int x = cell % lattice.width, z = cell / lattice.width;
        for (int k = 0; k < 8; k++) {
            int xx = x + Lattice.DX[k], zz = z + Lattice.DZ[k];
            if (xx < 0 || zz < 0 || xx >= lattice.width || zz >= lattice.height) continue;
            int other = cell + lattice.offset[k];
            if (flow.receiver(other) == cell) cap = Math.min(cap, (double) p.ground(other) - epsilon);
        }
        return cap;
    }

    /** The d-13 ring geometry, staged before transport and owned by the individual aggrading sources. */
    static final class RingOffers implements SedimentTransport.RingBudget {
        private final PendingRing[] rings;
        // One more than the number of a ring at the first free slot from its source's hash on, at most a quarter in use.
        private final int[] slots;
        private final java.util.function.LongConsumer lists;
        private final long bytes;
        private boolean delivered;

        /** {@code lists} has heard of {@code bytes} for the offers. */
        RingOffers(java.util.Collection<PendingRing> offers, java.util.function.LongConsumer lists, long bytes) {
            this.lists = lists;
            this.bytes = bytes;
            rings = offers.toArray(PendingRing[]::new);
            slots = new int[Math.max(4, 4 * Integer.highestOneBit(Math.max(1, 2 * rings.length - 1)))];
            for (int i = 0; i < rings.length; i++) {
                int at = slot(rings[i].source);
                while (slots[at] != 0) at = at + 1 & slots.length - 1;
                slots[at] = i + 1;
            }
        }

        private int slot(int source) { return (source * 0x9E3779B1) >>> Integer.numberOfLeadingZeros(slots.length - 1); }

        // Asked for every node on which sediment may settle, of which few have a ring.
        @Override public double hold(int source, double availableCubicBlocks) {
            for (int at = slot(source); slots[at] != 0; at = at + 1 & slots.length - 1) {
                PendingRing ring = rings[slots[at] - 1];
                if (ring.source == source) return ring.held = Math.min(ring.capacity, availableCubicBlocks);
            }
            return 0;
        }

        /** Transfer the withheld flux into the settlement proposal once, before reserving its shares. */
        RingSource[] deliver(Round6Contracts.Proposal p, java.util.function.LongUnaryOperator allowanceId) {
            if (delivered || p.stage() != Round6Contracts.Stage.SETTLEMENT) {
                throw new IllegalStateException("Ring offers must enter settlement exactly once");
            }
            delivered = true;
            var flow = p.entryFlow();
            var sources = new java.util.ArrayList<RingSource>();
            for (PendingRing ring : java.util.Arrays.stream(rings).filter(ring -> ring.held > 0)
                    .sorted(java.util.Comparator.comparingInt(ring -> ring.source)).toList()) {
                int node = ring.source;
                p.adjustMobile(node, ring.held);
                sources.add(new RingSource(allowanceId.applyAsLong(flow.nodeKey(node)), node, ring.held, ring.targets));
            }
            return sources.toArray(RingSource[]::new);
        }

        /** After the settlement. */
        void release() { lists.accept(-bytes); }
    }

    /** Heap for the offers of one range. They are small and many, so it asks for more than the next one needs. */
    private static final class OfferGrant {
        // An offer with its source, allowance and refund, and a target with the witness and the credit that the settlement adds.
        private static final int OFFER = 256, TARGET = 192, STEP = 1 << 18;
        private final java.util.function.LongConsumer lists;
        private long granted, used;

        OfferGrant(java.util.function.LongConsumer lists) { this.lists = lists; }

        void before(int targets) {
            long missing = used + OFFER + (long) TARGET * targets - granted;
            if (missing <= 0) return;
            lists.accept(Math.max(missing, STEP));
            granted += Math.max(missing, STEP);
        }

        void made(PendingRing offer) { used += OFFER + (long) TARGET * offer.targets.length; }

        /** Gives the rest back. Returns what the offers keep. */
        long end() {
            lists.accept(used - granted);
            granted = used;
            return used;
        }
    }

    private static final class PendingRing {
        final int source;
        final RingTarget[] targets;
        final double capacity;
        double held;

        PendingRing(int source, RingTarget[] targets, double capacity) {
            this.source = source;
            this.targets = targets;
            this.capacity = capacity;
        }
    }

    RingOffers ringOffers(ErosionState st, FlowRouting routing, ErosionParameters params,
            Round6Contracts.Proposal proposal, RowParallel parallel, java.util.BitSet protectedCells,
            java.util.function.IntToDoubleFunction bankClearance, double riseLimit) {
        if (!recordSources || proposal.entryFlow().nodeCount() != lattice.size ||
            proposal.stage() != Round6Contracts.Stage.TRANSPORT) throw new IllegalArgumentException("Missing source ring geometry");
        var flow = proposal.entryFlow();
        var ranges = new Ranges(routing);
        var found = new PendingRing[ranges.count()][];
        var bytes = new java.util.concurrent.atomic.LongAdder();
        parallel.forTasks(ranges.count(), task -> {
            int r = ranges.order[task], c = ranges.chunk[r];
            var tracer = new Tracer(st, routing, params);
            var ring = new Rings(lists);
            var grant = new OfferGrant(lists);
            var offers = new java.util.ArrayList<PendingRing>();
            for (int q = ranges.edge(c, r), end = ranges.edge(c, r + 1); q < end; q++) {
                int source = routing.stack[q];
                if (!tracer.planes(source) || !flow.owned(source) || !proposal.writeAllowed(source) || protectedCells.get(source)) continue;
                ring.clear();
                tracer.trace(source, ring);
                grant.before(ring.length);
                var offer = offer(ring, flow, proposal, protectedCells, bankClearance, riseLimit);
                if (offer == null) continue;
                offers.add(offer);
                grant.made(offer);
            }
            found[r] = offers.toArray(PendingRing[]::new);
            ring.release();
            bytes.add(grant.end());
        });
        var result = new java.util.ArrayList<PendingRing>();
        for (var offers : found) java.util.Collections.addAll(result, offers);
        return new RingOffers(result, lists, bytes.sum());
    }

    private static PendingRing offer(Rings ring, Round6Contracts.Topology flow, Round6Contracts.Proposal proposal,
            java.util.BitSet protectedCells, java.util.function.IntToDoubleFunction bankClearance, double riseLimit) {
        int source = ring.nodes[0];
        var targets = new java.util.ArrayList<RingTarget>();
        double capacity = 0;
        for (int at = 1; at < ring.length; at++) {
            int node = ring.nodes[at];
            if (ring.onFloor[at] == 0 || !flow.owned(node) || !proposal.writeAllowed(node) ||
                protectedCells.get(node) || flow.basinKey(source) != flow.basinKey(node)) continue;
            float target = ring.targets[at];
            float clearance = (float) bankClearance.applyAsDouble(node);
            double rise = Math.min(riseLimit, Math.min(target, clearance) - proposal.ground(node));
            if (!(rise > 0)) continue;
            capacity += rise * flow.ownedArea(node);
            targets.add(new RingTarget(node, target, clearance));
        }
        return capacity > 0 ? new PendingRing(source, targets.toArray(RingTarget[]::new), capacity) : null;
    }
}
