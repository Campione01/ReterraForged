package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Port;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Surface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Saddle;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Exact minimax flood and deterministic flow over the joined adaptive leaf graph. */
final class AdaptiveLeafFlow {
    record Result(Fields fields, int orderedCount, List<Saddle> saddles, List<Port> ports,
                  long retainedBytes, long retainedPayloadBytes) {
        float height(int node) { return fields.height(node); }
        long basin(int node) { return fields.basin(node); }
        long area(int node) { return fields.area(node); }
        int[] downstream() { return fields.downstream; }
    }

    static Result solve(AdaptiveSurfaceSampling.Hierarchy tree, CompactAdaptiveGraph graph, AdaptiveFlowIndex active,
                        Surface surface, RowParallel rows, SolveControl control, LongConsumer admission) {
        var budget = new AdaptiveFlowStorage.Budget(admission);
        return new Solve(tree, graph, active, surface, rows, control, budget).run();
    }

    /** Every per-leaf column uses active slots. Published references and graph iteration use original logical nodes. */
    static final class Fields {
        final AdaptiveLeaves leaves;
        final AdaptiveFlowIndex active;
        final float[] proposedHeight, spill;
        final int[] rank, receiver, outlet, smallArea, downstream;
        final long[] largeArea;
        final double[] weighted;

        static long bytes(int count, boolean narrow, boolean base) {
            return (base ? 5L : 6L) * AdaptiveFlowStorage.arrayBytes(4L * count)
                + AdaptiveFlowStorage.arrayBytes(8L * count) + AdaptiveFlowStorage.arrayBytes((narrow ? 4L : 8L) * count);
        }

        Fields(AdaptiveSurfaceSampling.Hierarchy tree, AdaptiveFlowIndex active, boolean base, AdaptiveFlowStorage.Budget budget) {
            leaves = tree.leaves();
            this.active = active;
            int count = active.size;
            boolean narrow = tree.coverage().owned() <= 0xffff_ffffL;
            long payload = (28L + (narrow ? 4 : 8) + (base ? 0 : 4)) * count;
            budget.add(bytes(count, narrow, base), payload);
            proposedHeight = base ? null : new float[count];
            spill = new float[count];
            rank = new int[count];
            receiver = new int[count];
            outlet = new int[count];
            smallArea = narrow ? new int[count] : null;
            largeArea = narrow ? null : new long[count];
            weighted = new double[count];
            downstream = new int[count];
        }

        float height(int node) {
            int slot = proposedHeight == null ? -1 : active.slot(node);
            return height(slot, node);
        }
        float height(int slot, int node) { return slot < 0 || proposedHeight == null ? leaves.baseElevation(node) : proposedHeight[slot]; }
        float spill(int node) { int slot = active.slot(node); return slot < 0 ? Float.POSITIVE_INFINITY : spill[slot]; }
        int rank(int node) { int slot = active.slot(node); return slot < 0 ? -1 : rank[slot]; }
        int receiver(int node) { int slot = active.slot(node); return slot < 0 ? -1 : receiver[slot]; }
        long basin(int node) { int slot = active.slot(node); return slot < 0 ? Round6Contracts.NO_KEY : leaves.outletId(outlet[slot]); }
        long area(int node) { int slot = active.slot(node); return slot < 0 ? 0L : areaAt(slot); }
        double weighted(int node) { int slot = active.slot(node); return slot < 0 ? 0.0 : weighted[slot]; }
        int orderedSlot(int position) { return active.slot(downstream[position]); }
        long areaAt(int slot) { return smallArea == null ? largeArea[slot] : Integer.toUnsignedLong(smallArea[slot]); }
        void areaAt(int slot, long value) {
            if (smallArea == null) largeArea[slot] = value;
            else smallArea[slot] = (int) value;
        }
        boolean terminal(int node) { return leaves.terminal(node) != Terminal.NONE; }
    }

    private static final class Solve {
        private final AdaptiveSurfaceSampling.Hierarchy tree;
        private final CompactAdaptiveGraph graph;
        private final Surface surface;
        private final RowParallel rows;
        private final SolveControl control;
        private final AdaptiveFlowStorage.Budget budget;
        private final boolean base;
        private final Fields flow;
        private final AdaptiveFlowStorage.Changes passes, portCrossings;
        private AdaptivePackedArcWindow routes;
        private double runoffTotal;

        Solve(AdaptiveSurfaceSampling.Hierarchy tree, CompactAdaptiveGraph graph, AdaptiveFlowIndex active,
              Surface surface, RowParallel rows, SolveControl control, AdaptiveFlowStorage.Budget budget) {
            this.tree = tree;
            this.graph = graph;
            this.surface = surface;
            this.rows = rows;
            this.control = control;
            this.budget = budget;
            base = AdaptiveDrainage.isBaseSurface(surface);
            flow = new Fields(tree, active, base, budget);
            passes = new AdaptiveFlowStorage.Changes(graph.edgeCount(), surface instanceof AdaptiveSurfaceBatch.Stable);
            portCrossings = new AdaptiveFlowStorage.Changes(graph.edgeCount());
        }

        Result run() {
            if (!base) AdaptiveFlowSurfaceReads.readPasses(flow, graph, surface, rows, passes, portCrossings, budget, control);
            var bands = new AdaptiveFlowBands(flow.active, rows, control);
            routes = flow.smallArea != null && flow.active.size >= 1024 ? graph.routeWindow() : null;
            long stamp = routes == null ? 0 : routes.borrowRoutes();
            if (stamp == 0) routes = null;
            try {
                EvolutionMetrics.mark(rows, "engineFlood");
                flood(bands);
                AdaptiveBootstrapProgress.complete(control, base ? 72 : 92);
                EvolutionMetrics.mark(rows, "engineReceivers");
                var flats = new AdaptiveFlatRanks(graph, flow, passes, bands, control);
                flats.rank();
                AdaptiveBootstrapProgress.complete(control, base ? 74 : 93);
                flats.receivers();
                if (routes != null) routes.rememberRoutes(flow.receiver, graph.edgeCount(), control);
            } finally {
                if (routes != null) routes.returnRoutes(stamp);
            }
            AdaptiveBootstrapProgress.complete(control, base ? 75 : 94);
            EvolutionMetrics.mark(rows, "engineArea");
            var order = new AdaptiveDonorOrder(graph, flow, bands, control);
            int portCount = order.build();
            order.accumulate(tree.coverage().owned(), runoffTotal);
            AdaptiveBootstrapProgress.complete(control, base ? 76 : 95);
            EvolutionMetrics.mark(rows, "enginePorts");
            List<Port> ports = AdaptiveFlowPorts.compile(graph, flow, portCount, portCrossings, passes, budget, control);
            portCrossings.release(budget);
            AdaptiveBootstrapProgress.complete(control, base ? 77 : 96);
            EvolutionMetrics.mark(rows, "engineSaddles");
            List<Saddle> saddles = AdaptiveFlowSaddles.compile(graph, flow, passes, budget, control, bands);
            passes.release(budget);
            AdaptiveBootstrapProgress.complete(control, base ? 79 : 97);
            return new Result(flow, flow.active.size, saddles, ports, budget.bytes(), budget.payload());
        }

        private void flood(AdaptiveFlowBands bands) {
            var queue = AdaptiveFloodQueue.create(flow, budget, control);
            if (flow.active.size == 0) control.check();
            if (base) {
                bands.nodes((slot, node) -> {
                    boolean fixed = flow.terminal(node);
                    flow.rank[slot] = -1;
                    flow.spill[slot] = fixed ? flow.leaves.baseElevation(node) : Float.POSITIVE_INFINITY;
                    if (!fixed) flow.weighted[slot] = flow.leaves.owned(node) * flow.leaves.baseRunoff(node);
                });
                int node = flow.active.size == 0 ? 0 : flow.active.node(0);
                for (int slot = 0; slot < flow.active.size; slot++, node = flow.active.next(node)) {
                    check(slot);
                    seed(slot, node, queue);
                }
            } else {
                bands.ranges(0, flow.active.size, (band, from, to) -> {
                    Arrays.fill(flow.spill, from, to, Float.POSITIVE_INFINITY);
                    Arrays.fill(flow.rank, from, to, -1);
                });
                AdaptiveFlowSurfaceReads.samples(flow.leaves, flow.active, flow.downstream, surface, rows, budget, control, (node, sample) -> {
                    int slot = flow.active.slot(node);
                    flow.proposedHeight[slot] = sample.elevation();
                    if (flow.terminal(node)) flow.spill[slot] = sample.elevation();
                    else flow.weighted[slot] = flow.leaves.owned(node) * sample.runoff();
                    seed(slot, node, queue);
                });
            }

            if (routes != null && routes.routesReady()) {
                AdaptiveFloodRoutes.seed(routes, graph, flow, passes, bands, queue, control);
            }
            queue.finishSamples();
            var incoming = graph.new Incoming();
            // The flat and donor stages initialise area entries before reading them. Borrow the
            // zeroed prefix as one bit per logical leaf when it fits, without a second slot index.
            int[] finalLevel = flow.smallArea;
            if (finalLevel != null && Math.ceilDiv(flow.active.nodes, Integer.SIZE) > finalLevel.length) finalLevel = null;
            int iterations = 0;
            while (!queue.isEmpty()) {
                if ((iterations & 1023) == 0) {
                    control.check();
                    // Only the radix queue (one pending entry per slot) can reach a full checkpoint.
                    if (iterations < flow.active.size) {
                        AdaptiveBootstrapProgress.advance(control, base ? 65 : 87, base ? 72 : 92, iterations, flow.active.size);
                    }
                }
                iterations++;
                int settled = queue.pop();
                if (settled < 0) continue;
                int node = flow.rank[settled];
                flow.rank[settled] = -1;
                if (finalLevel != null) finalLevel[node >>> 5] |= 1 << node;
                float queued = flow.spill[settled];
                incoming.reset(node);
                for (int at; (at = incoming.next()) != CompactAdaptiveGraph.END;) {
                    int edge = graph.inEdge(at);
                    int predecessor = incoming.predecessor(edge, at);
                    if (finalLevel != null && (finalLevel[predecessor >>> 5] & (1 << predecessor)) != 0) continue;
                    int slot = flow.active.slot(predecessor);
                    float previous = flow.spill[slot];
                    // Every relaxation is at least the settled level, including both signs of zero.
                    if (queued >= previous) continue;
                    // Once a slot has its own elevation, no incoming crossing can improve it either.
                    float height = flow.height(slot, predecessor);
                    if (height >= previous) continue;
                    float pass = Float.intBitsToFloat(passes.get(edge, incoming.passBits(edge)));
                    float candidate = Math.max(height, Math.max(pass, queued));
                    if (candidate < previous) {
                        // A feasible path bound can be finite without being a pending queue entry.
                        float pending = flow.rank[slot] < 0 ? Float.POSITIVE_INFINITY : previous;
                        flow.spill[slot] = candidate;
                        flow.rank[slot] = predecessor;
                        // Every later candidate is at least both this height and the last pop.
                        // Equal values, including opposite zero signs, never replace a queued key.
                        if (finalLevel != null && (candidate == height || candidate == queued)) {
                            finalLevel[predecessor >>> 5] |= 1 << predecessor;
                        }
                        queue.push(slot, pending, candidate);
                    }
                }
            }
            queue.release();
        }

        private void seed(int slot, int node, AdaptiveFloodQueue queue) {
            if (flow.terminal(node)) {
                // Active slots have exactly the same tie order as logical nodes. Borrow rank for the
                // inverse while this node is pending; a successful pop restores its unranked sentinel.
                flow.rank[slot] = node;
                queue.push(slot, Float.POSITIVE_INFINITY, flow.spill[slot]);
            } else {
                double value = flow.weighted[slot];
                runoffTotal += value;
                if (!(value > 0.0) || !Double.isFinite(runoffTotal)) {
                    throw new Refusal(Reason.INVALID_ACCOUNTING, "invalid runoff at " + flow.leaves.get(node).bounds());
                }
            }
        }

        private void check(int iteration) {
            if ((iteration & 1023) == 0) control.check();
        }
    }

}
