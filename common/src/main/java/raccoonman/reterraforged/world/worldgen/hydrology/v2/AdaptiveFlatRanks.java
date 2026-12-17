package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

/** Level-synchronous flat ranks and independently selected receiver edges. */
final class AdaptiveFlatRanks {
    private static final VarHandle INT = MethodHandles.arrayElementVarHandle(int[].class);
    private final CompactAdaptiveGraph graph;
    private final AdaptiveLeafFlow.Fields flow;
    private final AdaptiveFlowStorage.Changes passes;
    private final AdaptiveFlowBands bands;
    private final SolveControl control;

    AdaptiveFlatRanks(CompactAdaptiveGraph graph, AdaptiveLeafFlow.Fields flow, AdaptiveFlowStorage.Changes passes,
                      AdaptiveFlowBands bands, SolveControl control) {
        this.graph = graph;
        this.flow = flow;
        this.passes = passes;
        this.bands = bands;
        this.control = control;
    }

    private float pass(int edge, long adjacent) {
        return Float.intBitsToFloat(passes.get(edge, (int) adjacent));
    }

    void rank() {
        bands.nodes((slot, node) -> {
            if (!Float.isFinite(flow.spill[slot])) {
                throw new Refusal(Reason.NO_LEGAL_ROUTE, "no legal outlet for " + flow.leaves.get(node).bounds());
            }
            if (flow.terminal(node) || hasLower(node, flow.spill[slot])) flow.rank[slot] = 0;
        });
        int end = 0, size = flow.active.size, node = size == 0 ? 0 : flow.active.node(0);
        for (int slot = 0; slot < size; slot++, node = flow.active.next(node)) {
            check(slot);
            if (flow.rank[slot] == 0) flow.downstream[end++] = node;
        }
        int start = 0, depth = 1;
        while (start < end && end < size) {
            int next = bands.parallel(end - start) ? parallelWave(start, end, depth) : serialWave(start, end, depth);
            start = end;
            end = next;
            depth++;
        }
        if (end != size) throw new Refusal(Reason.NO_LEGAL_ROUTE, "adaptive flat has no legal exit");
    }

    private boolean hasLower(int node, float level) {
        for (int at = graph.firstOut(node); at != CompactAdaptiveGraph.END; at = graph.nextOut(node, at)) {
            int edge = graph.outEdge(at);
            long adjacent = graph.adjacentPass(edge, at);
            if (pass(edge, adjacent) <= level && flow.spill((int) (adjacent >>> 32)) < level) return true;
        }
        return false;
    }

    private int serialWave(int start, int end, int depth) {
        int tail = end;
        for (int at = start; at < end; at++) {
            check(at);
            int node = flow.downstream[at];
            float level = flow.spill(node);
            for (int link = graph.firstIn(node); link != CompactAdaptiveGraph.END; link = graph.nextIn(node, link)) {
                int edge = graph.inEdge(link);
                long adjacent = graph.adjacentPass(edge, link);
                int donor = (int) (adjacent >>> 32), slot = flow.active.slot(donor);
                if (flow.rank[slot] < 0 && flow.spill[slot] == level && pass(edge, adjacent) <= level) {
                    flow.rank[slot] = depth;
                    flow.downstream[tail++] = donor;
                }
            }
        }
        return tail;
    }

    private int parallelWave(int start, int end, int depth) {
        // The first claim links the vertex once. Its winning parent is the earliest eligible BFS position,
        // independent of which worker won that first claim. The graph's incoming arcs are read only once.
        bands.ranges(start, end, (band, from, to) -> {
            int head = 0;
            for (int at = from; at < to; at++) {
                int node = flow.downstream[at];
                float level = flow.spill(node);
                for (int link = graph.firstIn(node); link != CompactAdaptiveGraph.END; link = graph.nextIn(node, link)) {
                    int edge = graph.inEdge(link);
                    long adjacent = graph.adjacentPass(edge, link);
                    int donor = (int) (adjacent >>> 32), slot = flow.active.slot(donor);
                    if (flow.rank[slot] < 0 && flow.spill[slot] == level && pass(edge, adjacent) <= level && claim(slot, at + 1)) {
                        flow.areaAt(slot, head);
                        head = donor + 1;
                    }
                }
            }
            // The current frontier is already ranked and cannot occur in a newly discovered vertex list.
            flow.areaAt(flow.orderedSlot(from), head);
        });
        boolean discovered = false;
        for (int band = 0, count = AdaptiveFlowBands.count(end - start); band < count; band++) {
            check(band);
            if (flow.areaAt(flow.orderedSlot(start + band * AdaptiveFlowBands.SIZE)) != 0) {
                discovered = true;
                break;
            }
        }
        if (!discovered) return end;
        visitClaims(start, end, depth, false);
        int tail = end;
        for (int at = start; at < end; at++) {
            check(at);
            int count = flow.outlet[at];
            flow.outlet[at] = tail;
            tail += count;
        }
        visitClaims(start, end, depth, true);
        // CompactAdaptiveGraph visits each parent's incoming donors in ascending logical-node order.
        bands.ranges(start, end, (band, from, to) -> {
            for (int at = from; at < to; at++) {
                int first = at == start ? end : flow.outlet[at - 1];
                Arrays.sort(flow.downstream, first, flow.outlet[at]);
            }
        });
        return tail;
    }

    private boolean claim(int slot, int parent) {
        int current = (int) INT.getVolatile(flow.receiver, slot);
        while (current == 0 || parent < current) {
            int observed = (int) INT.compareAndExchange(flow.receiver, slot, current, parent);
            if (observed == current) return current == 0;
            current = observed;
        }
        return false;
    }

    private void visitClaims(int start, int end, int depth, boolean publish) {
        bands.ranges(start, end, (band, from, to) -> {
            int link = (int) flow.areaAt(flow.orderedSlot(from));
            while (link != 0) {
                int donor = link - 1, slot = flow.active.slot(donor), parent = flow.receiver[slot] - 1;
                link = (int) flow.areaAt(slot);
                int position = (int) INT.getAndAdd(flow.outlet, parent, 1);
                if (publish) {
                    flow.rank[slot] = depth;
                    flow.downstream[position] = donor;
                }
            }
        });
    }

    void receivers() {
        bands.nodes((slot, node) -> {
            flow.receiver[slot] = flow.terminal(node) ? -1 : chooseReceiver(slot, node);
            flow.outlet[slot] = 0; // No selected donors linked yet.
        });
    }

    private int chooseReceiver(int slot, int node) {
        int bestEdge = -1, bestReceiver = -1, bestRank = Integer.MAX_VALUE;
        double bestGrade = Double.NEGATIVE_INFINITY;
        float level = flow.spill[slot];
        for (int at = graph.firstOut(node); at != CompactAdaptiveGraph.END; at = graph.nextOut(node, at)) {
            int edge = graph.outEdge(at);
            long adjacent = graph.adjacentPass(edge, at);
            int target = (int) (adjacent >>> 32), targetSlot = flow.active.slot(target);
            if (pass(edge, adjacent) > level || flow.rank[targetSlot] < 0) continue;
            boolean descending = flow.spill[targetSlot] < level;
            if (!descending && (flow.spill[targetSlot] != level || flow.rank[targetSlot] >= flow.rank[slot])) continue;
            int tier = descending ? -1 : flow.rank[targetSlot];
            double drop = descending ? (double) level - flow.spill[targetSlot]
                : (double) flow.height(slot, node) - flow.height(targetSlot, target);
            double grade = drop / graph.distance(node, target);
            if (tier < bestRank || (tier == bestRank && (grade > bestGrade || (grade == bestGrade && target < bestReceiver)))) {
                bestEdge = edge;
                bestReceiver = target;
                bestRank = tier;
                bestGrade = grade;
            }
        }
        if (bestEdge < 0) throw new Refusal(Reason.NO_LEGAL_ROUTE, "missing adaptive receiver for " + flow.leaves.get(node).bounds());
        return bestEdge;
    }

    private void check(int position) {
        if ((position & 511) == 0) control.check();
    }
}
