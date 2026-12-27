package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_NODE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Settings;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Topology;

/** A downstream-closed visible tree over the full, unchanged drainage graph. */
final class ActiveChannelSelection {
    private ActiveChannelSelection() {}

    interface Domain {
        boolean canDraw(int node);
        boolean crossesExistingWater(int node);
        boolean legalMouth(int terminal);
    }

    private interface Drainage extends Domain {
        int nodeCount();
        int orderedCount();
        int downstreamFirst(int at);
        int receiver(int node);
        double weightedArea(int node);
        long nodeKey(int node);
        double x(int node);
        double z(int node);
    }

    private record TopologyDrainage(Topology flow, Domain domain) implements Drainage {
        @Override public int nodeCount() { return flow.nodeCount(); }
        @Override public int orderedCount() { return flow.orderedCount(); }
        @Override public int downstreamFirst(int at) { return flow.downstreamFirst(at); }
        @Override public int receiver(int node) { return flow.receiver(node); }
        @Override public double weightedArea(int node) { return flow.weightedArea(node); }
        @Override public long nodeKey(int node) { return flow.nodeKey(node); }
        @Override public double x(int node) { return flow.x(node); }
        @Override public double z(int node) { return flow.z(node); }
        @Override public boolean canDraw(int node) { return flow.owned(node) && domain.canDraw(node); }
        @Override public boolean crossesExistingWater(int node) { return domain.crossesExistingWater(node); }
        @Override public boolean legalMouth(int terminal) { return domain.legalMouth(terminal); }
    }

    private record LatticeDrainage(ErosionState state, FlowRouting flow, double originX, double originZ) implements Drainage {
        @Override public int nodeCount() { return state.lattice.size; }
        @Override public int orderedCount() { return flow.stackSize; }
        @Override public int downstreamFirst(int at) { return flow.stack[at]; }
        @Override public int receiver(int node) { return flow.receiver[node]; }
        @Override public double weightedArea(int node) { return flow.area[node]; }
        @Override public long nodeKey(int node) { return node; }
        @Override public double x(int node) { return originX + (node % state.lattice.width) * state.lattice.spacing; }
        @Override public double z(int node) { return originZ + (node / state.lattice.width) * state.lattice.spacing; }
        @Override public boolean canDraw(int node) { return (state.flags[node] & NodeFlags.FIXED) == 0; }
        @Override public boolean crossesExistingWater(int node) { return (state.flags[node] & NodeFlags.LAKE) != 0; }
        @Override public boolean legalMouth(int terminal) { return ActiveChannelSelection.legalMouth(state, terminal); }
    }

    record Head(int node, int mouth, double area, double mouthArea, long key, long mouthKey, double x, double z) {}

    static final class Selection {
        private final BitSet drawn, connected;
        private final List<Head> heads;
        private final List<Integer> mouths;
        private final int candidates, rejectedSpacing;
        private final double spacing;

        private Selection(BitSet drawn, BitSet connected, List<Head> heads, List<Integer> mouths,
                          int candidates, int rejectedSpacing, double spacing) {
            this.drawn = drawn;
            this.connected = connected;
            this.heads = List.copyOf(heads);
            this.mouths = List.copyOf(mouths);
            this.candidates = candidates;
            this.rejectedSpacing = rejectedSpacing;
            this.spacing = spacing;
        }

        boolean drawn(int node) { return drawn.get(node); }
        boolean connected(int node) { return connected.get(node); }
        int count() { return drawn.cardinality(); }
        List<Head> heads() { return heads; }
        List<Integer> mouths() { return mouths; }
        int candidates() { return candidates; }
        int rejectedSpacing() { return rejectedSpacing; }
        double spacing() { return spacing; }
    }

    private static final Comparator<Head> ORDER = Comparator.comparingDouble(Head::mouthArea).reversed()
        .thenComparingLong(Head::mouthKey)
        .thenComparing(Comparator.comparingDouble(Head::area).reversed())
        .thenComparingLong(Head::key);

    static Selection select(Topology flow, Domain domain, Settings settings, SolveControl control) {
        return select(new TopologyDrainage(flow, domain), settings.channelAreaThreshold(), control);
    }

    /** Borrow the physical working forest, including any exact adaptive ports already applied to its D8 receivers. */
    static Selection select(ErosionState state, FlowRouting flow, double originX, double originZ,
                            double threshold, SolveControl control) {
        return select(new LatticeDrainage(state, flow, originX, originZ), threshold, control);
    }

    static boolean legalMouth(ErosionState state, int node) {
        var terminal = state.terminal(node);
        return terminal == Round6Contracts.Terminal.SEA || terminal == Round6Contracts.Terminal.AUTHORIZED_PARTITION;
    }

    private static Selection select(Drainage flow, double threshold, SolveControl control) {
        // Compare source distances to half the linear scale of the active drainage threshold.
        LatticeDrainage lattice = flow instanceof LatticeDrainage d ? d : null;
        ChannelStarts starts = lattice == null ? null : lattice.state.starts;
        double spacing = Math.sqrt(starts == null ? threshold : starts.trunk()) * .5;
        BitSet drawable = new BitSet(flow.nodeCount());
        BitSet lawful = new BitSet(flow.nodeCount());
        BitSet notHead = new BitSet(flow.nodeCount());
        for (int index = 0; index < flow.orderedCount(); index++) {
            if ((index & 8191) == 0) control.check();
            int q = flow.downstreamFirst(index);
            int receiver = flow.receiver(q);
            if (receiver == NO_NODE) {
                if (flow.legalMouth(q)) lawful.set(q);
                continue;
            }
            if (!lawful.get(receiver)) continue;
            if ((starts == null ? flow.weightedArea(q) >= threshold : starts.drawn(q)) && flow.canDraw(q)) {
                drawable.set(q);
                lawful.set(q);
                if (drawable.get(receiver)) notHead.set(receiver);
            } else if (flow.crossesExistingWater(q)) {
                lawful.set(q);
            }
        }

        var heads = new ArrayList<Head>();
        var knownMouth = new HashMap<Integer, Integer>();
        for (int q = drawable.nextSetBit(0); q >= 0; q = drawable.nextSetBit(q + 1)) {
            if ((q & 8191) == 0) control.check();
            if (notHead.get(q)) continue;
            int root = mouth(flow, q, knownMouth);
            heads.add(new Head(q, root, flow.weightedArea(q), flow.weightedArea(root),
                flow.nodeKey(q), flow.nodeKey(root), flow.x(q), flow.z(q)));
        }
        heads.sort(ORDER);

        var selected = new ArrayList<Head>();
        var mouths = new LinkedHashSet<Integer>();
        var byCell = new HashMap<Cell, List<Head>>();
        var connected = new BitSet(flow.nodeCount());
        var drawn = new BitSet(flow.nodeCount());
        int rejected = 0;
        for (Head head : heads) {
            control.check();
            Cell cell = new Cell((long) Math.floor(head.x / spacing), (long) Math.floor(head.z / spacing));
            double separation = starts == null ? spacing * spacing : 0.25 * starts.threshold(lattice.state, head.node);
            if (tooClose(head, cell, byCell, separation)) {
                rejected++;
                continue;
            }
            selected.add(head);
            mouths.add(head.mouth);
            byCell.computeIfAbsent(cell, ignored -> new ArrayList<>()).add(head);
            for (int q = head.node; q != NO_NODE && !connected.get(q); q = flow.receiver(q)) {
                connected.set(q);
                if (drawable.get(q)) drawn.set(q);
            }
        }
        return new Selection(drawn, connected, selected, new ArrayList<>(mouths), heads.size(), rejected, spacing);
    }

    private static int mouth(Drainage flow, int head, HashMap<Integer, Integer> known) {
        int root;
        int q = head;
        while (true) {
            Integer cached = known.get(q);
            if (cached != null) {
                root = cached;
                break;
            }
            int r = flow.receiver(q);
            if (r == NO_NODE) {
                root = q;
                break;
            }
            q = r;
        }
        for (q = head; q != NO_NODE && known.putIfAbsent(q, root) == null; q = flow.receiver(q)) {
            // Cache only the active/water paths visited by eligible heads.
        }
        return root;
    }

    private record Cell(long x, long z) {}

    private static boolean tooClose(Head head, Cell cell, HashMap<Cell, List<Head>> placed, double squared) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                List<Head> neighbors = placed.get(new Cell(cell.x + dx, cell.z + dz));
                if (neighbors == null) continue;
                for (Head other : neighbors) {
                    double x = head.x - other.x, z = head.z - other.z;
                    if (x * x + z * z < squared) return true;
                }
            }
        }
        return false;
    }
}

