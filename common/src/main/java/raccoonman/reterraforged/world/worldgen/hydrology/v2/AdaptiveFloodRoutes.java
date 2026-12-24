package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Reprice a previous receiver forest, then seed only strict violations of the new minimax bounds. */
final class AdaptiveFloodRoutes {
    private AdaptiveFloodRoutes() {}

    static void seed(AdaptivePackedArcWindow routes, CompactAdaptiveGraph graph, AdaptiveLeafFlow.Fields flow,
                     AdaptiveFlowStorage.Changes passes, AdaptiveFlowBands bands, AdaptiveFloodQueue queue,
                     SolveControl control) {
        // The previous receiver relation descends strictly in (spill, rank). The topology is immutable.
        // No old elevations are used. Each selected edge is the sole writer for its source.
        int[] parent = flow.smallArea;
        bands.ranges(0, Math.ceilDiv(graph.edgeCount(), Byte.SIZE), (band, from, to) -> {
            for (int group = from; group < to; group++) {
                for (int bits = routes.routeBits(group); bits != 0; bits &= bits - 1) {
                    int edge = (group << 3) + Integer.numberOfTrailingZeros(bits);
                    long ends = graph.endpoints(edge);
                    int node = (int) (ends >>> 32), slot = flow.active.slot(node);
                    parent[slot] = 1 + flow.active.slot((int) ends);
                    float pass = Float.intBitsToFloat(passes.get(edge, Float.floatToRawIntBits(graph.baseElevation(edge))));
                    flow.spill[slot] = Math.max(flow.height(slot, node), pass);
                }
            }
        });

        // Before finishSamples the queue has not borrowed downstream. A zero link means either a
        // terminal or a completed path. Every link is followed and cleared exactly once.
        int[] path = flow.downstream;
        float[] level = flow.spill;
        for (int slot = 0; slot < parent.length; slot++) {
            if ((slot & 1023) == 0) control.check();
            if (parent[slot] == 0) continue;
            int at = slot, size = 0;
            while (parent[at] != 0) {
                path[size++] = at;
                if ((size & 1023) == 0) control.check();
                at = parent[at] - 1;
            }
            float bound = level[at];
            while (size > 0) {
                at = path[--size];
                if ((size & 1023) == 1023) control.check();
                parent[at] = 0;
                level[at] = bound = Math.max(level[at], bound);
            }
        }

        // Keep nonpositive paths on the original queue: a tie at zero must keep the first raw sign.
        // Positive upper bounds cannot suppress a relaxation to zero or influence those pop ties.
        bands.ranges(0, level.length, (band, from, to) -> {
            for (int i = from; i < to; i++) {
                if (flow.rank[i] < 0 && level[i] <= 0) level[i] = Float.POSITIVE_INFINITY;
            }
        });

        // An unchanged path label need not be queued. Inspect every possible strict improvement
        // against one immutable set of bounds. Any later improvement arrives via an incoming arc
        // of a queued vertex, exactly as in terminal-only flooding.
        bands.nodes((slot, node) -> {
            float upper = level[slot];
            if (flow.rank[slot] >= 0 || upper == Float.POSITIVE_INFINITY) return;
            float height = flow.height(slot, node);
            if (height >= upper) return;
            float best = upper;
            for (int at = graph.firstOut(node); at != CompactAdaptiveGraph.END; at = graph.nextOut(node, at)) {
                int edge = graph.outEdge(at);
                long adjacent = graph.adjacentPass(edge, at);
                float next = level[flow.active.slot((int) (adjacent >>> 32))];
                if (next >= best) continue;
                float pass = Float.intBitsToFloat(passes.get(edge, (int) adjacent));
                float candidate = Math.max(height, Math.max(pass, next));
                if (candidate < best) {
                    best = candidate;
                    if (best == height) break;
                }
            }
            if (best < upper && best > 0) {
                parent[slot] = Float.floatToRawIntBits(best);
                flow.rank[slot] = node;
            }
        });
        for (int slot = 0; slot < parent.length; slot++) {
            if ((slot & 1023) == 0) control.check();
            int bits = parent[slot];
            if (bits == 0) continue;
            parent[slot] = 0;
            level[slot] = Float.intBitsToFloat(bits);
            queue.push(slot, Float.POSITIVE_INFINITY, level[slot]);
        }
    }
}
