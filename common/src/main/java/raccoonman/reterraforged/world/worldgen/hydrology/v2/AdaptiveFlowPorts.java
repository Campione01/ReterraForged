package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.AbstractList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Port;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;

/** Conserved geometric and weighted flux when a receiver crosses an adaptive interface. */
final class AdaptiveFlowPorts {
    // Leaf ordinals never reach Integer.MAX_VALUE, so this cannot be a complemented receiver.
    static final int TERMINAL = Integer.MIN_VALUE;

    static long bytes(int count) { return 3 * AdaptiveFlowStorage.arrayBytes(4L * count); }

    static boolean crossesInterface(Profile profile, Leaf from, Leaf to) {
        if (from.spacing() != to.spacing()) return true;
        int parent = from.spacing() == 1 ? profile.thalweg()
            : from.spacing() == profile.thalweg() ? profile.middle() : profile.coarse();
        return Math.floorDiv(from.bounds().x0(), parent) != Math.floorDiv(to.bounds().x0(), parent)
            || Math.floorDiv(from.bounds().z0(), parent) != Math.floorDiv(to.bounds().z0(), parent);
    }

    static List<Port> compile(CompactAdaptiveGraph graph, AdaptiveLeafFlow.Fields flow, int count,
                              AdaptiveFlowStorage.Changes crossings, AdaptiveFlowStorage.Changes passes,
                              AdaptiveFlowStorage.Budget budget, SolveControl control) {
        // Only selected port edges still need their crossing. Other slots already encode the known target.
        long payload = 12L * count;
        budget.add(bytes(count), payload);
        var ports = new PortList(flow, count);
        int index = 0;
        int node = flow.active.size == 0 ? 0 : flow.active.node(0);
        for (int slot = 0; slot < flow.active.size; slot++, node = flow.active.next(node)) {
            if ((slot & 1023) == 0) control.check();
            int edge = flow.receiver[slot];
            if (edge < 0) {
                flow.receiver[slot] = edge == TERMINAL ? -1 : ~edge;
                continue;
            }
            flow.receiver[slot] = graph.to(edge);
            ports.from[index] = node;
            ports.packed[index] = crossings.get(edge, graph.packedCrossing(edge));
            ports.elevation[index] = Float.intBitsToFloat(passes.get(edge, Float.floatToRawIntBits(graph.baseElevation(edge))));
            index++;
        }
        return Collections.unmodifiableList(ports);
    }

    private static final class PortList extends AbstractList<Port> implements RandomAccess {
        private final AdaptiveLeafFlow.Fields flow;
        private final int[] from;
        private final int[] packed;
        private final float[] elevation;

        PortList(AdaptiveLeafFlow.Fields flow, int size) {
            this.flow = flow;
            from = new int[size];
            packed = new int[size];
            elevation = new float[size];
        }

        @Override public int size() { return from.length; }

        @Override public Port get(int at) {
            int node = from[Objects.checkIndex(at, size())];
            int to = flow.receiver(node);
            var crossing = CompactAdaptiveGraph.unpackCrossing(flow.leaves.x0(node), flow.leaves.z0(node), packed[at], elevation[at]);
            return new Port(node, to, crossing, elevation[at], flow.basin(to), flow.area(node), flow.weighted(node));
        }
    }
}
