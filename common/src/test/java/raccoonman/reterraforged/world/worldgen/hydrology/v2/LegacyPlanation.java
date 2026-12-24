package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Map;
import java.util.TreeMap;

/** The planation before its rings were traced in ranges of the stack: whole chunks on one thread, merged in chunk order. */
final class LegacyPlanation {
    private static final int BLOCKED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET;
    private static final int KNOB_PASSES = 2, KNOB_NEIGHBOURS = 5;

    private final Lattice lattice;
    private final float[] target;
    private final byte[] floor;
    private final int[] stamp, touched;
    private int stampId, touchedCount;
    private int[] knobNodes = new int[1024], knobSources = new int[1024];
    private float[] knobTargets = new float[1024];
    private final int[][] outNodes = new int[FlowRouting.CHUNKS][], outStarts = new int[FlowRouting.CHUNKS][];
    private final float[][] outTargets = new float[FlowRouting.CHUNKS][];
    private final byte[][] outFloor = new byte[FlowRouting.CHUNKS][];
    private final int[] outLength = new int[FlowRouting.CHUNKS];
    private final ThreadLocal<Workspace> workspace = ThreadLocal.withInitial(Workspace::new);

    LegacyPlanation(Lattice lattice) {
        this.lattice = lattice;
        target = new float[lattice.size];
        floor = new byte[lattice.size];
        stamp = new int[lattice.size];
        touched = new int[lattice.size];
    }

    LateralPlanation.Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, int stepNumber) {
        var report = new LateralPlanation.Report();
        java.util.Arrays.fill(target, Float.POSITIVE_INFINITY);
        java.util.Arrays.fill(stamp, 0);
        for (int c = 0; c < routing.chunkCount; c++) {
            int sources = traceChunk(st, routing, p, c);
            report.sources += sources;
            touchedCount = mergeChunk(c, sources, touched, touchedCount);
        }
        report.knobsFilled = fillKnobs(st, st.flags, lattice.offset);
        double volume = 0.0;
        for (int t = 0; t < touchedCount; t++) {
            int m = touched[t];
            float drop = lower(st, m, p.lateralPerStep, st.floorRecord, stepNumber);
            if ((floor[m] & LOWERED) != 0) {
                volume += drop;
                report.lowered++;
            }
            if ((floor[m] & NodeFlags.FLOODPLAIN) != 0) st.flags[m] |= NodeFlags.FLOODPLAIN;
            floor[m] = 0;
        }
        report.reached = touchedCount;
        report.loweredVolume = volume * lattice.cellArea();
        touchedCount = 0;
        return report;
    }

    /** What the ring of every source could take, cubic blocks. */
    Map<Integer, Double> capacities(ErosionState st, FlowRouting routing, ErosionParameters params,
            Round6Contracts.Proposal proposal, java.util.BitSet protectedCells,
            java.util.function.IntToDoubleFunction bankClearance, double riseLimit) {
        var flow = proposal.entryFlow();
        int chunks = routing.chunkCount;
        int[] sources = new int[chunks];
        for (int c = 0; c < chunks; c++) sources[c] = traceChunk(st, routing, params, c);
        var result = new TreeMap<Integer, Double>();
        for (int c = 0; c < chunks; c++) {
            for (int i = 0; i < sources[c]; i++) {
                int first = outStarts[c][i];
                int end = i + 1 == sources[c] ? outLength[c] : outStarts[c][i + 1];
                int source = outNodes[c][first];
                if (!flow.owned(source) || !proposal.writeAllowed(source) || protectedCells.get(source)) continue;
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
                }
                if (capacity > 0) result.put(source, capacity);
            }
        }
        return result;
    }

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
        if (floor[node] != 0 && now <= goal + 1.0f) {
            result |= NodeFlags.FLOODPLAIN;
            if (record != null) record.put(node, now, stamp[node], stepNumber);
        }
        floor[node] = result;
        return was - now;
    }

    /** Traces the rings of every planing source in one stack chunk into the chunk's output lists. Reads z only. */
    private int traceChunk(ErosionState st, FlowRouting routing, ErosionParameters p, int chunk) {
        Workspace ws = workspace.get();
        float[] z = st.z;
        byte[] flags = st.flags;
        float[] area = routing.area;
        SparseColumn lastDrop = st.lastDrop;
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
            if ((flags[c] & BLOCKED) != 0 || area[c] < p.areaFloodplain || lastDrop.get(c) >= p.gradedDrop
                || !st.epochLandAllowed(c)) continue;
            double slope = (z[c] - z[recv[c]]) * lattice.inverseDistance[dir[c]];
            if (slope >= p.alluvialSlope) continue;
            double radius = LateralPlanation.floorRadius(lattice, p, c, area[c]);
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

    private void mark(int m, float zt) {
        if (target[m] == Float.POSITIVE_INFINITY) touched[touchedCount++] = m;
        if (zt < target[m]) target[m] = zt;
    }
}
