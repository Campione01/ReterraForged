package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Surface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** The coordinator reads the compressed graph and commits proposals and failures in their original order. */
final class AdaptiveFlowSurfaceReads {
    @FunctionalInterface interface SampleConsumer { void accept(int node, Sample sample); }

    private static AdaptiveSurfaceBatch batch(Surface surface, RowParallel rows) {
        return rows != null && rows.threads() > 1 && surface instanceof AdaptiveSurfaceBatch b && b.supportsBatches() ? b : null;
    }

    /** The actual native reservation stands until another graph allocation. Drop the logical charge before committing. */
    static final class Scratch {
        long lastBytes = -1, lastPayload, lastScratch;

        boolean fits(AdaptiveSurfaceBatch batch, int size, AdaptiveFlowStorage.Budget budget, SolveControl control) {
            long bytes = batch.batchBytes(size);
            if (lastBytes == budget.bytes() && lastPayload == budget.payload() && bytes <= lastScratch) return true;
            try {
                budget.checkScratch(bytes);
            } catch (RuntimeException failure) {
                if (!batch.scratchShortage(failure)) throw failure;
                control.check();
                return false;
            }
            lastBytes = budget.bytes();
            lastPayload = budget.payload();
            lastScratch = bytes;
            return true;
        }
    }

    // These primitive results alone survive into Changes.append / flood queue growth. The source's
    // existing provider workspace covers this packet even when the optional worker scratch does not fit.
    private static final class Packet {
        final int[] ids, heights, ports;
        final byte[] changed;
        final double[] rain;
        int count;
        RuntimeException failure;

        Packet(int size, boolean edges) {
            ids = new int[size];
            heights = new int[size];
            ports = edges ? new int[size] : null;
            changed = edges ? new byte[size] : null;
            rain = edges ? null : new double[size];
        }
    }

    static void readPasses(AdaptiveLeafFlow.Fields flow, CompactAdaptiveGraph graph, Surface surface, RowParallel rows,
                           AdaptiveFlowStorage.Changes passes, AdaptiveFlowStorage.Changes ports,
                           AdaptiveFlowStorage.Budget budget, SolveControl control) {
        if (surface instanceof AdaptiveSurfaceBatch.Stable stable && stable.supportsBatches()) {
            AdaptiveStableSurfaceReads.readPasses(flow, graph, stable, rows, passes, ports, budget, control);
            return;
        }
        AdaptiveLeaves leaves = flow.leaves;
        AdaptiveSurfaceBatch batch = batch(surface, rows);
        int edge = 0;
        if (batch != null && graph.edgeCount() != 0) {
            int size = Math.min(graph.edgeCount(), AdaptiveSurfaceBatch.SIZE);
            var scratch = new Scratch();
            Packet packet = null;
            while (edge < graph.edgeCount() && scratch.fits(batch, size, budget, control)) {
                if (packet == null) packet = new Packet(size, true);
                edge = preparePasses(edge, leaves, graph, rows, control, batch, packet, size);
                for (int i = 0; i < packet.count; i++) {
                    if ((packet.changed[i] & 1) != 0) passes.append(packet.ids[i], packet.heights[i], budget);
                    if ((packet.changed[i] & 2) != 0) ports.append(packet.ids[i], packet.ports[i], budget);
                }
                if (packet.failure != null) throw packet.failure;
                AdaptiveBootstrapProgress.advance(control, 82, 87, edge, graph.edgeCount());
            }
        }
        for (; edge < graph.edgeCount(); edge++) {
            if ((edge & 1023) == 0) {
                control.check();
                AdaptiveBootstrapProgress.advance(control, 82, 87, edge, graph.edgeCount());
            }
            if (graph.fixed(edge)) continue;
            Leaf a = leaves.get(graph.from(edge)), b = leaves.get(graph.to(edge));
            Crossing base = CompactAdaptiveGraph.unpackCrossing(a, graph.packedCrossing(edge), graph.baseElevation(edge));
            Crossing current = surface.crossing(a, b, base);
            checkPass(a, b, base, current);
            int bits = Float.floatToRawIntBits(current.elevation());
            if (bits != Float.floatToRawIntBits(base.elevation())) passes.append(edge, bits, budget);
            if (graph.port(edge)) {
                int packed = CompactAdaptiveGraph.packCrossing(a, current, true);
                if (packed != graph.packedCrossing(edge)) ports.append(edge, packed, budget);
            }
        }
    }

    private static int preparePasses(int edge, AdaptiveLeaves leaves, CompactAdaptiveGraph graph, RowParallel rows,
                                     SolveControl control, AdaptiveSurfaceBatch batch, Packet out, int size) {
        Leaf[] from = new Leaf[size], to = new Leaf[size];
        Crossing[] base = new Crossing[size], current = new Crossing[size];
        RuntimeException[] errors = new RuntimeException[size];
        int[] ids = new int[size], packed = new int[size];
        boolean[] port = new boolean[size];
        int count = 0;
        out.count = 0;
        out.failure = null;
        try {
            while (edge < graph.edgeCount() && count < size) {
                int i = edge++;
                if ((i & 1023) == 0) control.check();
                if (graph.fixed(i)) continue;
                ids[count] = i;
                from[count] = leaves.get(graph.from(i));
                to[count] = leaves.get(graph.to(i));
                packed[count] = graph.packedCrossing(i);
                base[count] = CompactAdaptiveGraph.unpackCrossing(from[count], packed[count], graph.baseElevation(i));
                port[count] = graph.port(i);
                count++;
            }
        } catch (RuntimeException failure) {
            out.failure = failure;
        }
        batch.crossings(rows, from, to, base, current, errors, count);
        for (int i = 0; i < count; i++) {
            try {
                if (errors[i] != null) throw errors[i];
                checkPass(from[i], to[i], base[i], current[i]);
                int at = out.count;
                int bits = Float.floatToRawIntBits(current[i].elevation());
                boolean height = bits != Float.floatToRawIntBits(base[i].elevation());
                if (height) {
                    // This append preceded port packing in the scalar reader, even when packing fails.
                    out.ids[at] = ids[i];
                    out.heights[at] = bits;
                    out.changed[at] = 1;
                    out.count++;
                }
                if (port[i]) {
                    int next = CompactAdaptiveGraph.packCrossing(from[i], current[i], true);
                    if (next != packed[i]) {
                        out.ids[at] = ids[i];
                        out.ports[at] = next;
                        out.changed[at] = (byte) (height ? 3 : 2);
                        if (!height) out.count++;
                    }
                }
            } catch (RuntimeException failure) {
                out.failure = failure;
                break;
            }
        }
        return edge;
    }

    static void checkPass(Leaf a, Leaf b, Crossing base, Crossing current) {
        if (current == null || !Float.isFinite(current.elevation())) {
            throw new Refusal(Reason.MISSING_SURFACE, "current pass elevation missing at " + base);
        }
        AdaptiveLeafContacts.validateCrossing(a, b, current);
    }

    static void samples(AdaptiveLeaves leaves, AdaptiveFlowIndex index, Surface surface, RowParallel rows, AdaptiveFlowStorage.Budget budget,
                        SolveControl control, SampleConsumer sink) {
        samples(leaves, index, null, surface, rows, budget, control, sink);
    }

    static void samples(AdaptiveLeaves leaves, AdaptiveFlowIndex index, int[] classification, Surface surface, RowParallel rows,
                        AdaptiveFlowStorage.Budget budget, SolveControl control, SampleConsumer sink) {
        if (classification != null && surface instanceof AdaptiveSurfaceBatch.Stable stable && stable.supportsBatches()) {
            AdaptiveStableSurfaceReads.samples(leaves, index, classification, stable, rows, budget, control, sink);
            return;
        }
        AdaptiveSurfaceBatch batch = batch(surface, rows);
        int slot = 0;
        if (batch != null && index.size != 0) {
            int size = Math.min(index.size, AdaptiveSurfaceBatch.SIZE);
            var scratch = new Scratch();
            Packet packet = null;
            while (slot < index.size && scratch.fits(batch, size, budget, control)) {
                if (packet == null) packet = new Packet(size, false);
                slot = prepareSamples(slot, leaves, index, rows, control, batch, packet, size);
                for (int i = 0; i < packet.count; i++) {
                    sink.accept(packet.ids[i], new Sample(Float.intBitsToFloat(packet.heights[i]), packet.rain[i]));
                }
                if (packet.failure != null) throw packet.failure;
            }
        }
        for (int node = slot == index.size ? -1 : index.node(slot); slot < index.size; slot++, node = index.next(node)) {
            if ((slot & 1023) == 0) control.check();
            Leaf leaf = leaves.get(node);
            sink.accept(node, valid(leaf, leaves.terminal(node) != Terminal.NONE ? surface.terminal(leaf) : surface.sample(leaf)));
        }
    }

    private static int prepareSamples(int slot, AdaptiveLeaves leaves, AdaptiveFlowIndex index, RowParallel rows,
                                      SolveControl control, AdaptiveSurfaceBatch batch, Packet out, int size) {
        Leaf[] active = new Leaf[size];
        Sample[] current = new Sample[size];
        RuntimeException[] errors = new RuntimeException[size];
        int count = 0;
        out.count = 0;
        out.failure = null;
        try {
            int node = index.node(slot);
            while (slot < index.size && count < size) {
                if ((slot++ & 1023) == 0) control.check();
                out.ids[count] = node;
                active[count] = leaves.get(node);
                count++;
                node = index.next(node);
            }
        } catch (RuntimeException failure) {
            out.failure = failure;
        }
        batch.samples(rows, active, current, errors, count);
        for (int i = 0; i < count; i++) {
            try {
                if (errors[i] != null) throw errors[i];
                Sample sample = valid(active[i], current[i]);
                out.heights[i] = Float.floatToRawIntBits(sample.elevation());
                out.rain[i] = sample.runoff();
                out.count++;
            } catch (RuntimeException failure) {
                out.failure = failure;
                break;
            }
        }
        return slot;
    }

    static Sample valid(Leaf leaf, Sample sample) {
        if (sample == null || !Float.isFinite(sample.elevation())) throw new Refusal(Reason.MISSING_SURFACE, "nonfinite elevation at " + leaf.bounds());
        return sample;
    }

    private AdaptiveFlowSurfaceReads() {}
}
