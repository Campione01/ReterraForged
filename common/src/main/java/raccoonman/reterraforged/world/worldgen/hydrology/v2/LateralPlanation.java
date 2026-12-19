package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Stage 4. Large, gentle, graded channel nodes plane their surroundings: breadth-first rings out to the floodplain
 * half-width {@code Wf = factor * w * (1 +- variation)}, only through nodes not higher than the channel plus
 * {@code reachHeight}, then a bluff ramp beyond the floor edge; each reached node is lowered by at most
 * {@code lateralPerStep} toward its target. A channel counts as graded when this step's incision at it stayed below
 * {@code gradedDrop}: lateral planation only wins where vertical incision has nearly stopped, so a passing knickpoint leaves
 * a gorge. The rings of each stack chunk are traced as one task with a task-local visited set; their targets are merged in
 * chunk order by minimum before anything is lowered, so the result does not depend on the thread count.
 */
public final class LateralPlanation {
    public static final class Report {
        public int sources;
        public int reached;
        public int lowered;
        public int knobsFilled;
        public double loweredVolume;
    }

    private static final int BLOCKED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET;
    private static final int KNOB_PASSES = 2;
    private static final int KNOB_NEIGHBOURS = 5;
    /** Width modulation wavelength in nodes. */
    private static final double WIDTH_CELL = 24.0;

    private final Lattice lattice;
    private final float[] target;
    /** 1 where some river reached the node inside its floor radius (not only on the bluff ramp). */
    private final byte[] floor;
    private final int[] stamp;
    private int stampId;
    private final int[] touched;
    private int touchedCount;
    private int[] knobNodes = new int[1024];
    /** Per-touch float differences for the ordered volume sum after parallel sediment booking. */
    private float[] drops = new float[1024];
    private float[] knobTargets = new float[1024];

    private final int[][] outNodes = new int[FlowRouting.CHUNKS][];
    private final float[][] outTargets = new float[FlowRouting.CHUNKS][];
    private final byte[][] outFloor = new byte[FlowRouting.CHUNKS][];
    private final int[] outLength = new int[FlowRouting.CHUNKS];
    /** Optional offsets of each source's first entry, whose node is the source itself. */
    private final int[][] outStarts;
    private int[] knobSources;
    private final ThreadLocal<Workspace> workspace = ThreadLocal.withInitial(Workspace::new);

    /** Per-thread ring tracing buffers and a visited set that clears in O(1). */
    private static final class Workspace {
        int[] queue = new int[4096];
        int[] queueDx = new int[4096];
        int[] queueDz = new int[4096];
        int[] keys = new int[1 << 16];
        int[] generation = new int[1 << 16];
        int current = 1;
        int size;

        void clear() {
            current++;
            size = 0;
        }

        /** Adds the node, returns false when it was already present. */
        boolean add(int node) {
            if (2 * (size + 1) > keys.length) grow();
            int mask = keys.length - 1;
            int slot = (node * 0x9E3779B1) >>> (32 - Integer.numberOfTrailingZeros(keys.length));
            while (generation[slot] == current) {
                if (keys[slot] == node) return false;
                slot = (slot + 1) & mask;
            }
            generation[slot] = current;
            keys[slot] = node;
            size++;
            return true;
        }

        private void grow() {
            int[] oldKeys = keys;
            int[] oldGen = generation;
            int old = current;
            keys = new int[oldKeys.length * 2];
            generation = new int[oldKeys.length * 2];
            current = 1;
            size = 0;
            for (int q = 0; q < oldKeys.length; q++) if (oldGen[q] == old) add(oldKeys[q]);
        }

        void growQueue() {
            int n = queue.length * 2;
            queue = java.util.Arrays.copyOf(queue, n);
            queueDx = java.util.Arrays.copyOf(queueDx, n);
            queueDz = java.util.Arrays.copyOf(queueDz, n);
        }
    }

    public LateralPlanation(Lattice lattice) {
        this(lattice, false);
    }

    LateralPlanation(Lattice lattice, boolean recordSources) {
        this(lattice, recordSources, null);
    }

    LateralPlanation(Lattice lattice, boolean recordSources, LakeEvolution lakes) {
        this.lattice = lattice;
        outStarts = recordSources ? new int[FlowRouting.CHUNKS][] : null;
        knobSources = recordSources ? new int[1024] : null;
        this.target = new float[lattice.size];
        this.floor = lakes == null ? new byte[lattice.size] : lakes.scratchMarks();
        this.stamp = new int[lattice.size];
        this.touched = lakes == null ? new int[lattice.size] : lakes.scratchNodes();
        java.util.Arrays.fill(target, Float.POSITIVE_INFINITY);
    }

    int sharedScratchBytesPerNode(LakeEvolution lakes) {
        return (touched == lakes.scratchNodes() ? Integer.BYTES : 0) + (floor == lakes.scratchMarks() ? Byte.BYTES : 0);
    }

    /** Output buffers in addition to the four full lattice columns already charged at loop entry. */
    long retainedOutputBytes() {
        long slots = (long) knobNodes.length + drops.length + knobTargets.length + (knobSources == null ? 0 : knobSources.length);
        long flags = 0;
        for (int c = 0; c < outNodes.length; c++) {
            if (outNodes[c] != null) slots += outNodes[c].length;
            if (outTargets[c] != null) slots += outTargets[c].length;
            if (outFloor[c] != null) flags += outFloor[c].length;
            if (outStarts != null && outStarts[c] != null) slots += outStarts[c].length;
        }
        return Integer.BYTES * slots + flags;
    }

    public Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel) {
        return apply(st, routing, p, report, parallel, 1);
    }

    Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel, int stepNumber) {
        FloorRecord record = outStarts == null ? null : st.floorRecord;
        byte[] flags = st.flags;
        int[] off = lattice.offset;
        int chunks = routing.chunkCount;
        int[] sources = new int[chunks];
        // With the entering drainage bound, every ring stays in its source's outlet
        // tree. Different chunks then have disjoint targets, floor bits and stamps.
        boolean disjoint = chunks > 1 && parallel.threads() > 1
            && st.epochWriteMask != null && st.epochWriteMask.hasEntryDrainage();
        parallel.forTasks(chunks, c -> {
            sources[c] = traceChunk(st, routing, p, c);
            if (disjoint) outLength[c] = mergeChunk(c, sources[c], outNodes[c], 0);
        });
        for (int c = 0; c < chunks; c++) {
            report.sources += sources[c];
            if (disjoint) {
                System.arraycopy(outNodes[c], 0, touched, touchedCount, outLength[c]);
                touchedCount += outLength[c];
            } else {
                touchedCount = mergeChunk(c, sources[c], touched, touchedCount);
            }
        }
        report.knobsFilled += fillKnobs(st, flags, off);

        double step = p.lateralPerStep;
        double volume = 0.0;
        int lowered = 0;
        int count = touchedCount;
        if (st.supply != null && drops.length < count) drops = new float[Math.max(count, 2 * drops.length)];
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
        for (int t = 0; t < count; t++) {
            int m = touched[t];
            float drop = split ? drops[t] : lower(st, m, step, record, stepNumber);
            if ((floor[m] & LOWERED) != 0) {
                volume += drop;
                lowered++;
            }
            if ((floor[m] & NodeFlags.FLOODPLAIN) != 0) flags[m] |= NodeFlags.FLOODPLAIN;
            floor[m] = 0;
        }
        report.reached += touchedCount;
        report.lowered += lowered;
        report.loweredVolume += volume * lattice.cellArea();
        touchedCount = 0;
        return report;
    }

    // The first visits can overwrite the consumed prefix of this chunk's own
    // output: there is at most one new site per input, and the source is cached.
    private int mergeChunk(int c, int sources, int[] visits, int next) {
        int[] nodes = outNodes[c], starts = outStarts == null ? null : outStarts[c];
        float[] targets = outTargets[c];
        byte[] floorBits = outFloor[c];
        int source = -1, nextSource = 0;
        for (int q = 0, e = outLength[c]; q < e; q++) {
            int node = nodes[q];
            float proposed = targets[q], previous = target[node];
            if (starts != null) {
                if (nextSource < sources && q == starts[nextSource]) {
                    source = node;
                    nextSource++;
                }
                if (proposed < previous || proposed == previous && source < stamp[node]) stamp[node] = source;
            }
            if (previous == Float.POSITIVE_INFINITY) visits[next++] = node;
            if (proposed < previous) target[node] = proposed;
            if (floorBits[q] != 0) floor[node] = 1;
        }
        return next;
    }

    private static final byte LOWERED = 1;

    private float lower(ErosionState st, int node, double step, FloorRecord record, int stepNumber) {
        float goal = target[node], was = st.z[node], now = was;
        target[node] = Float.POSITIVE_INFINITY;
        byte result = 0;
        if (was > goal) {
            now = st.floorAt(node, (float) Math.max(goal, was - step), was);
            st.z[node] = now;
            result = LOWERED;
            if (st.supply != null && now < was) {
                st.supply[node] += was - now;
                st.takeAlluvium(node, (double) was - now);
            }
        }
        if (floor[node] != 0 && now <= goal + 1.0f) {
            result |= NodeFlags.FLOODPLAIN;
            if (record != null) record.put(node, now, stamp[node], stepNumber);
        }
        if (outStarts != null) stamp[node] = 0;
        floor[node] = result;
        return was - now;
    }

    /** Traces the rings of every planing source in one stack chunk into the chunk's output lists. Reads z only. */
    private int traceChunk(ErosionState st, FlowRouting routing, ErosionParameters p, int chunk) {
        Workspace ws = workspace.get();
        float[] z = st.z;
        byte[] flags = st.flags;
        float[] area = routing.area;
        float[] lastDrop = st.lastDrop;
        int[] recv = routing.receiver;
        byte[] dir = routing.direction;
        double s = lattice.spacing;
        int[] off = lattice.offset;
        int[] nodes = outNodes[chunk] == null ? new int[256] : outNodes[chunk];
        float[] targets = outTargets[chunk] == null ? new float[256] : outTargets[chunk];
        byte[] floorBits = outFloor[chunk] == null ? new byte[256] : outFloor[chunk];
        int len = 0;
        int sources = 0;
        int[] starts = outStarts == null ? null : outStarts[chunk] == null ? new int[64] : outStarts[chunk];
        double rampAllowance = p.bluffSlope * p.bluffMarginNodes * s;

        for (int q = routing.chunkStart[chunk], e = routing.chunkStart[chunk + 1]; q < e; q++) {
            int c = routing.stack[q];
            if ((flags[c] & BLOCKED) != 0 || area[c] < p.areaFloodplain || lastDrop[c] >= p.gradedDrop
                || !st.epochLandAllowed(c)) continue;
            double slope = (z[c] - z[recv[c]]) * lattice.inverseDistance[dir[c]];
            if (slope >= p.alluvialSlope) continue;
            double radius = floorRadius(lattice, p, c, area[c]);
            double outer = radius + p.bluffMarginNodes;
            double outer2 = outer * outer;
            float zc = z[c];
            double ceiling = zc + p.reachHeight;
            if (starts != null) {
                if (sources == starts.length) starts = java.util.Arrays.copyOf(starts, starts.length * 2);
                starts[sources] = len;
            }
            sources++;
            ws.clear();
            ws.add(c);
            if (len + 1 > nodes.length) {
                nodes = java.util.Arrays.copyOf(nodes, nodes.length * 2);
                targets = java.util.Arrays.copyOf(targets, nodes.length);
                floorBits = java.util.Arrays.copyOf(floorBits, nodes.length);
            }
            nodes[len] = c;
            targets[len] = zc;
            floorBits[len] = 1;
            len++;
            int head = 0;
            int tail = 0;
            ws.queue[tail] = c;
            ws.queueDx[tail] = 0;
            ws.queueDz[tail] = 0;
            tail++;
            while (head < tail) {
                int j = ws.queue[head];
                int jdx = ws.queueDx[head];
                int jdz = ws.queueDz[head];
                head++;
                for (int k = 0; k < 8; k++) {
                    int m = j + off[k];
                    if (!ws.add(m)) continue;
                    if ((flags[m] & BLOCKED) != 0 || z[m] > ceiling + rampAllowance
                        || !st.epochLandAllowed(m) || !st.sameEpochBasin(c, m)) continue;
                    int mdx = jdx + Lattice.DX[k];
                    int mdz = jdz + Lattice.DZ[k];
                    double r2 = (double) mdx * mdx + (double) mdz * mdz;
                    if (r2 > outer2) continue;
                    double r = Math.sqrt(r2);
                    double beyond = Math.max(0.0, r - radius) * s;
                    // Beyond the floor edge the target rises at the bluff gradient and taller nodes may still be reached.
                    if (z[m] > ceiling + p.bluffSlope * beyond) continue;
                    if (len + 1 > nodes.length) {
                        nodes = java.util.Arrays.copyOf(nodes, nodes.length * 2);
                        targets = java.util.Arrays.copyOf(targets, nodes.length);
                        floorBits = java.util.Arrays.copyOf(floorBits, nodes.length);
                    }
                    nodes[len] = m;
                    targets[len] = (float) (zc + p.floodplainRise * s * Math.min(r, radius) + p.bluffSlope * beyond);
                    floorBits[len] = (byte) (beyond == 0.0 ? 1 : 0);
                    len++;
                    if (tail == ws.queue.length) ws.growQueue();
                    ws.queue[tail] = m;
                    ws.queueDx[tail] = mdx;
                    ws.queueDz[tail] = mdz;
                    tail++;
                }
            }
        }
        outNodes[chunk] = nodes;
        outTargets[chunk] = targets;
        outFloor[chunk] = floorBits;
        outLength[chunk] = len;
        if (outStarts != null) outStarts[chunk] = starts;
        return sources;
    }

    /**
     * Untouched nodes with at least {@code KNOB_NEIGHBOURS} planed neighbours (knobs left inside a floor because they stood
     * above the reach ceiling) get the mean target of those neighbours. Candidates are collected before any is marked.
     */
    private int fillKnobs(ErosionState st, byte[] flags, int[] off) {
        int filled = 0;
        for (int pass = 0; pass < KNOB_PASSES; pass++) {
            int id = ++stampId;
            int count = 0;
            int before = touchedCount;
            for (int t = 0; t < before; t++) {
                int m = touched[t];
                for (int k = 0; k < 8; k++) {
                    int j = m + off[k];
                    if (stamp[j] == id || target[j] != Float.POSITIVE_INFINITY || (flags[j] & BLOCKED) != 0
                        || !st.epochLandAllowed(j)) continue;
                    stamp[j] = id;
                    int planed = 0;
                    double sum = 0.0;
                    int source = -1;
                    float lowest = Float.POSITIVE_INFINITY;
                    for (int k2 = 0; k2 < 8; k2++) {
                        int neighbour = j + off[k2];
                        float tj = target[neighbour];
                        if (tj != Float.POSITIVE_INFINITY && st.sameEpochBasin(j, neighbour)) {
                            planed++;
                            sum += tj;
                            if (knobSources != null && (tj < lowest || tj == lowest && stamp[neighbour] < source)) {
                                lowest = tj;
                                source = stamp[neighbour];
                            }
                        }
                    }
                    if (planed < KNOB_NEIGHBOURS) continue;
                    if (count == knobNodes.length) {
                        knobNodes = java.util.Arrays.copyOf(knobNodes, count * 2);
                        knobTargets = java.util.Arrays.copyOf(knobTargets, count * 2);
                        if (knobSources != null) knobSources = java.util.Arrays.copyOf(knobSources, count * 2);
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
        private final java.util.Map<Integer, PendingRing> rings;
        private boolean delivered;

        RingOffers(java.util.Map<Integer, PendingRing> rings) { this.rings = java.util.Map.copyOf(rings); }

        @Override public double hold(int source, double availableCubicBlocks) {
            PendingRing ring = rings.get(source);
            if (ring == null) return 0;
            ring.held = Math.min(ring.capacity, availableCubicBlocks);
            return ring.held;
        }

        /** Transfer the withheld flux into the settlement proposal once, before reserving its shares. */
        RingSource[] deliver(Round6Contracts.Proposal p, java.util.function.LongUnaryOperator allowanceId) {
            if (delivered || p.stage() != Round6Contracts.Stage.SETTLEMENT) {
                throw new IllegalStateException("Ring offers must enter settlement exactly once");
            }
            delivered = true;
            var flow = p.entryFlow();
            var sources = new java.util.ArrayList<RingSource>();
            for (var entry : new java.util.TreeMap<>(rings).entrySet()) {
                int node = entry.getKey();
                PendingRing ring = entry.getValue();
                if (!(ring.held > 0)) continue;
                p.adjustMobile(node, ring.held);
                sources.add(new RingSource(allowanceId.applyAsLong(flow.nodeKey(node)), node, ring.held, ring.targets));
            }
            return sources.toArray(RingSource[]::new);
        }
    }

    private static final class PendingRing {
        final RingTarget[] targets;
        final double capacity;
        double held;

        PendingRing(RingTarget[] targets, double capacity) {
            this.targets = targets;
            this.capacity = capacity;
        }
    }

    RingOffers ringOffers(ErosionState st, FlowRouting routing, ErosionParameters params,
            Round6Contracts.Proposal proposal, RowParallel parallel, java.util.BitSet protectedCells,
            java.util.function.IntToDoubleFunction bankClearance, double riseLimit) {
        if (outStarts == null || proposal.entryFlow().nodeCount() != lattice.size ||
            proposal.stage() != Round6Contracts.Stage.TRANSPORT) throw new IllegalArgumentException("Missing source ring geometry");
        var flow = proposal.entryFlow();
        int chunks = routing.chunkCount;
        int[] sources = new int[chunks];
        parallel.forTasks(chunks, c -> sources[c] = traceChunk(st, routing, params, c));
        var result = new java.util.HashMap<Integer, PendingRing>();
        for (int c = 0; c < chunks; c++) {
            for (int i = 0; i < sources[c]; i++) {
                int first = outStarts[c][i];
                int end = i + 1 == sources[c] ? outLength[c] : outStarts[c][i + 1];
                int source = outNodes[c][first];
                if (!flow.owned(source) || !proposal.writeAllowed(source) || protectedCells.get(source)) continue;
                var targets = new java.util.ArrayList<RingTarget>();
                double capacity = 0;
                for (int at = first + 1; at < end; at++) {
                    int node = outNodes[c][at];
                    if (outFloor[c][at] == 0 || !flow.owned(node) || !proposal.writeAllowed(node) ||
                        protectedCells.get(node) || flow.basinKey(source) != flow.basinKey(node)) continue;
                    float target = outTargets[c][at];
                    float clearance = (float) bankClearance.applyAsDouble(node);
                    double rise = Math.min(riseLimit, Math.min(target, clearance) - proposal.ground(node));
                    if (!(rise > 0)) continue;
                    capacity += rise * flow.ownedArea(node);
                    targets.add(new RingTarget(node, target, clearance));
                }
                if (capacity > 0) result.put(source, new PendingRing(targets.toArray(RingTarget[]::new), capacity));
            }
        }
        return new RingOffers(result);
    }
}
