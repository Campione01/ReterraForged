package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

/** Selected donors share the not-yet-published outlet and area columns. No second adjacency is retained. */
final class AdaptiveDonorOrder {
    private final CompactAdaptiveGraph graph;
    private final AdaptiveLeafFlow.Fields flow;
    private final AdaptiveFlowBands bands;
    private final SolveControl control;
    private int roots;

    AdaptiveDonorOrder(CompactAdaptiveGraph graph, AdaptiveLeafFlow.Fields flow, AdaptiveFlowBands bands, SolveControl control) {
        this.graph = graph;
        this.flow = flow;
        this.bands = bands;
        this.control = control;
    }

    int build() {
        int size = flow.active.size, firstRoot = size, ports = 0;
        int node = size == 0 ? -1 : flow.active.node(size - 1);
        // Prepending in descending leaf order gives exactly the increasing order of firstIn/nextIn.
        for (int slot = size - 1; slot >= 0; slot--, node = flow.active.previous(node)) {
            check(slot);
            int edge = flow.receiver[slot];
            if (edge < 0) {
                flow.downstream[--firstRoot] = node;
                flow.receiver[slot] = AdaptiveFlowPorts.TERMINAL;
            } else {
                int targetNode = graph.to(edge), target = flow.active.slot(targetNode);
                flow.areaAt(slot, flow.outlet[target]);
                flow.outlet[target] = node + 1;
                if (graph.port(edge)) ports++;
                else flow.receiver[slot] = ~targetNode;
            }
        }
        roots = size - firstRoot;
        System.arraycopy(flow.downstream, firstRoot, flow.downstream, 0, roots);
        int start = 0, end = roots;
        while (start < end) {
            int next = bands.parallel(end - start) ? parallelLevel(start, end) : expand(start, end, end, start == 0, true);
            // Mark the start of the level in the existing queue. Accumulation restores each logical key.
            flow.downstream[start] = ~flow.downstream[start];
            start = end;
            end = next;
        }
        if (end != size) throw new Refusal(Reason.NO_LEGAL_ROUTE, "adaptive receiver order is incomplete");
        return ports;
    }

    private int parallelLevel(int start, int end) {
        bands.ranges(start, end, (band, from, to) -> {
            int count = 0;
            for (int at = from; at < to; at++) {
                int head = flow.outlet[flow.active.slot(flow.downstream[at])];
                while (head != 0) {
                    count++;
                    head = (int) flow.areaAt(flow.active.slot(head - 1));
                }
            }
            // This parent's inherited outlet is recoverable from the completed parent level.
            // Its area slot can hold the count and then the prefix without allocating a band table.
            flow.areaAt(flow.orderedSlot(from), count);
        });
        int tail = end;
        for (int band = 0, count = AdaptiveFlowBands.count(end - start); band < count; band++) {
            check(band);
            int slot = flow.orderedSlot(start + band * AdaptiveFlowBands.SIZE);
            int length = (int) flow.areaAt(slot);
            flow.areaAt(slot, tail);
            tail += length;
        }
        bands.ranges(start, end, (band, from, to) ->
            expand(from, to, (int) flow.areaAt(flow.orderedSlot(from)), start == 0, false));
        return tail;
    }

    private int expand(int from, int to, int tail, boolean terminalLevel, boolean coordinator) {
        for (int at = from; at < to; at++) {
            if (coordinator) check(at);
            int node = flow.downstream[at], slot = flow.active.slot(node);
            int basin;
            if (terminalLevel) basin = node;
            else if (!coordinator && at == from) basin = inheritedBasin(slot, node);
            else basin = (int) flow.areaAt(slot);
            int head = flow.outlet[slot];
            flow.outlet[slot] = basin;
            while (head != 0) {
                int donor = head - 1, donorSlot = flow.active.slot(donor);
                head = (int) flow.areaAt(donorSlot);
                flow.areaAt(donorSlot, basin);
                flow.downstream[tail++] = donor;
            }
            // Direct children occupy [previous parent's end, this end) in the canonical BFS.
            flow.areaAt(slot, tail);
        }
        return tail;
    }

    private int inheritedBasin(int slot, int node) {
        int code = flow.receiver[slot];
        if (code == AdaptiveFlowPorts.TERMINAL) return node;
        int target = code < 0 ? ~code : graph.to(code);
        return flow.outlet[flow.active.slot(target)];
    }

    void accumulate(long expectedArea, double runoffTotal) {
        int end = flow.active.size;
        while (end > 0) {
            int start = end - 1;
            while (flow.downstream[start] >= 0) {
                check(start);
                start--;
            }
            flow.downstream[start] = ~flow.downstream[start];
            if (bands.parallel(end - start)) parallelSums(start, end);
            else sumRange(start, end, childStart(start), true);
            end = start;
        }
        long geometricExport = 0;
        double runoffExport = 0.0;
        for (int at = roots - 1; at >= 0; at--) {
            check(at);
            int slot = flow.active.slot(flow.downstream[at]);
            geometricExport += flow.areaAt(slot);
            runoffExport += flow.weighted[slot];
        }
        double rounding = (flow.active.size + 1.0) * Math.ulp(runoffTotal);
        if (geometricExport != expectedArea || !Double.isFinite(runoffExport)
                || Math.abs(runoffExport - runoffTotal) > rounding) {
            throw new Refusal(Reason.INVALID_ACCOUNTING, "adaptive outlets failed to account for owned area or runoff");
        }
    }

    private void parallelSums(int start, int end) {
        // A band's left neighbour will replace its last child-end with a geometric sum.
        // Borrow the first parent's outlet for the boundary. Its own parent is in a different level.
        for (int band = 0, count = AdaptiveFlowBands.count(end - start); band < count; band++) {
            check(band);
            int from = start + band * AdaptiveFlowBands.SIZE;
            flow.outlet[flow.orderedSlot(from)] = childStart(from);
        }
        bands.ranges(start, end, (band, from, to) -> {
            int slot = flow.orderedSlot(from);
            sumRange(from, to, flow.outlet[slot], false);
            flow.outlet[slot] = inheritedBasin(slot, flow.downstream[from]);
        });
    }

    private int childStart(int at) {
        if (at == 0) return roots;
        int previous = flow.downstream[at - 1];
        if (previous < 0) previous = ~previous;
        return (int) flow.areaAt(flow.active.slot(previous));
    }

    private void sumRange(int from, int to, int firstChild, boolean coordinator) {
        for (int at = to - 1; at >= from; at--) {
            if (coordinator) check(at);
            int node = flow.downstream[at], slot = flow.active.slot(node);
            int end = (int) flow.areaAt(slot), begin = at == from ? firstChild : childStart(at);
            long area = flow.terminal(node) ? 0 : flow.leaves.owned(node);
            double weighted = flow.weighted[slot];
            // Exactly the per-target additions of the original reverse-BFS scatter, including their order.
            for (int child = end - 1; child >= begin; child--) {
                int donor = flow.active.slot(flow.downstream[child]);
                area += flow.areaAt(donor);
                weighted += flow.weighted[donor];
            }
            flow.areaAt(slot, area);
            flow.weighted[slot] = weighted;
        }
    }

    private void check(int position) {
        if ((position & 511) == 0) control.check();
    }
}
