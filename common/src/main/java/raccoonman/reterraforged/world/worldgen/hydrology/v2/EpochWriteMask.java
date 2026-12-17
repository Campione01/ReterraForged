package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.TreeMap;

/** Optional earthworks take their support from the entering drainage and the pre-incision surface. */
final class EpochWriteMask {
    private final BitSet land = new BitSet();
    private final BitSet lakeHeads = new BitSet();
    private final BitSet capture = new BitSet();
    private final BitSet committed = new BitSet();
    private final BitSet drainage = new BitSet();

    // Retreat exposes the existing spline. Neither kind is a material write,
    // including for valley history, capture or mandatory grade corrections.
    enum Retreat { PASSAGE, TRANSITION }
    private final BitSet passage;
    private final BitSet transition;
    private final BitSet pendingPassage;

    EpochWriteMask() { this(0); }

    EpochWriteMask(int nodes) {
        passage = new BitSet(nodes);
        transition = new BitSet(nodes);
        pendingPassage = new BitSet(nodes);
    }

    static long retreatBytes(int nodes) {
        return 3L * AdaptiveLeaves.arrayBytes(Long.BYTES * Math.ceilDiv((long) nodes, 64));
    }

    boolean passage(int node) { return passage.get(node); }
    boolean transition(int node) { return transition.get(node); }

    boolean supportsRead(int node) {
        return containsCommitted(node) || passage(node) || transition(node);
    }

    void admitRetreat(int node, Retreat kind) {
        if (kind == Retreat.TRANSITION) transition.set(node);
        else pendingPassage.set(node);
    }

    // After the last transaction this empty proposal buffer is available
    // for simultaneous transition additions. Never read it as committed.
    BitSet transitionScratch() { return pendingPassage; }

    // A few new repairs at high node IDs should not allocate a grid-wide bitmap.
    private static final int PAGE_NODES = 1024;
    private BitSet[] pendingDrainage;
    private boolean epochOpen;
    private final TreeMap<Integer, Double> inletDepths = new TreeMap<>();
    private EpochDrainage entry;
    private int[] finalBasins;

    void prepare(ErosionState state, EpochDrainage topology, FlowRouting flow, ErosionParameters p, SolveControl control) {
        land.clear();
        lakeHeads.clear();
        capture.clear();
        inletDepths.clear();
        entry = topology;
        double minArea = Math.min(Math.min(p.channelHeadArea, p.areaChannel), Math.min(p.areaHillslopeMax, p.areaFloodplain));
        for (int at = 0; at < flow.stackSize; at++) {
            if ((at & 0xffff) == 0) control.check();
            int node = flow.stack[at];
            if (!state.active(node)) continue;
            if (state.lakeId[node] >= 0) {
                // Certified lake beds keep their existing fill, spill and exposed-bed rules.
                admitDrainage(node);
                continue;
            }
            int receiver = flow.receiver[node];
            double area = flow.area[node];
            if (receiver < 0 || area < minArea) continue;
            land.set(node);
            double radius = area >= p.areaHillslopeMax ? p.hillslopeZoneMargin : 0.0;
            double slope = ((double) state.z[node] - state.z[receiver]) * state.lattice.inverseDistance[flow.direction[node]];
            if (area >= p.areaFloodplain && slope < p.alluvialSlope) {
                radius = Math.max(radius, LateralPlanation.floorRadius(state.lattice, p, node, area) + p.bluffMarginNodes);
            }
            if (radius >= 1.0) markBanks(state, p, node, radius);
            if (state.lakeId[receiver] >= 0) {
                markLakeHead(state, receiver, Math.max(1, p.hillslopeZoneMargin));
                if (state.placedChannelParameters != null && area >= state.placedChannelParameters.areaChannel
                        && sameBasin(node, receiver)) {
                    reserveLakeInlet(state, p, node, receiver, area);
                }
            }
        }
    }

    private void markBanks(ErosionState state, ErosionParameters p, int source, double radius) {
        Lattice grid = state.lattice;
        int x = source % grid.width, z = source / grid.width;
        int span = (int) Math.min(radius, Math.max(grid.width, grid.height));
        double relief = p.bluffSlope * grid.spacing;
        double limit = radius * radius;
        for (int row = Math.max(1, z - span); row <= Math.min(grid.height - 2, z + span); row++) {
            for (int col = Math.max(1, x - span); col <= Math.min(grid.width - 2, x + span); col++) {
                int node = row * grid.width + col;
                if (land.get(node) || !state.active(node) || state.lakeId[node] >= 0 || !sameBasin(source, node)) continue;
                double dx = (double) col - x, dz = (double) row - z;
                double squared = dx * dx + dz * dz;
                if (squared <= limit && Math.abs((double) state.z[node] - state.z[source]) <= p.reachHeight + relief * Math.sqrt(squared)) {
                    land.set(node);
                }
            }
        }
    }

    private void markLakeHead(ErosionState state, int inlet, int radius) {
        Lattice grid = state.lattice;
        int x = inlet % grid.width, z = inlet / grid.width;
        int span = Math.min(radius, Math.max(grid.width, grid.height));
        int lake = state.lakeId[inlet];
        for (int row = Math.max(1, z - span); row <= Math.min(grid.height - 2, z + span); row++) {
            for (int col = Math.max(1, x - span); col <= Math.min(grid.width - 2, x + span); col++) {
                int node = row * grid.width + col;
                if (state.lakeId[node] == lake && sameBasin(inlet, node)) lakeHeads.set(node);
            }
        }
    }

    private void reserveLakeInlet(ErosionState state, ErosionParameters p, int source, int inlet, double area) {
        var channels = state.placedChannelParameters;
        double width = channels.baseWidth(area);
        double length = Math.min(48.0, 3.0 * width);
        double depth = channels.baseDepth(area, width);
        if (!(depth > p.lakeFillDepth)) return;
        Lattice lattice = state.lattice;
        int x = inlet % lattice.width, z = inlet / lattice.width;
        int dx = x - source % lattice.width, dz = z - source / lattice.width;
        double step = lattice.spacing * Math.hypot(dx, dz);
        if (!(step > 0.0)) return;
        int lake = state.lakeId[inlet];
        for (double along = 0; along < length; along += step, x += dx, z += dz) {
            if (x < 1 || z < 1 || x >= lattice.width - 1 || z >= lattice.height - 1) break;
            int node = z * lattice.width + x;
            if (!state.active(node) || state.lakeId[node] != lake || !sameBasin(inlet, node)) break;
            double t = along / length;
            double blend = 1.0 - t * t * (3.0 - 2.0 * t);
            inletDepths.merge(node, p.lakeFillDepth + blend * (depth - p.lakeFillDepth), Math::max);
        }
    }

    boolean reservedInlet(int node) { return !inletDepths.isEmpty() && inletDepths.containsKey(node); }

    double lakeFillDepthAt(int node, double minimumDepth) {
        return inletDepths.isEmpty() ? minimumDepth : inletDepths.getOrDefault(node, minimumDepth);
    }

    /** Route the previously laid fan material that no longer fits, without cutting the original lake bed. */
    void releaseInletFill(ErosionState state) {
        if (state.lakeBedFill == null || state.supply == null) return;
        float[] bed = state.bed();
        for (var entry : inletDepths.entrySet()) {
            int node = entry.getKey();
            float before = state.lakeBedFill[node];
            double capacity = Math.max(0.0, (double) state.lakeLevel[state.lakeId[node]] - entry.getValue() - bed[node]);
            float kept = (float) Math.min(before, capacity);
            if (kept < before) {
                state.supply[SedimentTransport.passOn(state, node)] += before - kept;
                state.lakeBedFill[node] = kept;
            }
        }
    }

    BitSet land() { return land; }
    boolean inValley(int node) { return land.get(node) || lakeHeads.get(node); }
    private boolean sameBasin(int first, int second) { return entry.basinKey(first) == entry.basinKey(second); }

    boolean sameBasin(ErosionState state, int first, int second) {
        if (first < 0 || second < 0) return false;
        if (entry != null) return sameBasin(first, second);
        if (finalBasins == null) return false;
        int firstBasin = finalBasinKey(state, first);
        return firstBasin >= 0 && firstBasin == finalBasinKey(state, second);
    }

    private int finalBasinKey(ErosionState state, int node) {
        return state.active(node) ? finalBasins[node] : state.terminal(node) == Round6Contracts.Terminal.NONE ? -1 : node;
    }
    boolean historyAllowed(int node) { return land.get(node) || capture.get(node) || committed.get(node); }
    boolean containsCommittedLand(int node) { return committed.get(node); }

    /** Includes mandatory conditioning, lake beds and grade repairs, which do not authorize optional cuts. */
    boolean containsCommitted(int node) { return containsCommittedLand(node) || drainage.get(node); }

    boolean containsProposed(int node) {
        if (supportsRead(node)) return true;
        if (!epochOpen) return false;
        if (pendingPassage.get(node)) return true;
        BitSet page = pendingDrainage[node / PAGE_NODES];
        return page != null && page.get(node % PAGE_NODES);
    }

    long pendingDrainageBytes() {
        long bytes = 0;
        if (pendingDrainage != null) {
            for (BitSet page : pendingDrainage) if (page != null) bytes += page.size() / Byte.SIZE;
        }
        return bytes;
    }

    void begin(int nodes) {
        if (pendingDrainage == null) pendingDrainage = new BitSet[Math.ceilDiv(nodes, PAGE_NODES)];
        epochOpen = true;
    }

    void admitDrainage(int node) {
        // Initial conditioning and post-belt grade repairs run outside epoch proposals.
        if (!epochOpen) {
            drainage.set(node);
        } else if (!containsCommitted(node)) {
            int index = node / PAGE_NODES;
            BitSet page = pendingDrainage[index];
            if (page == null) pendingDrainage[index] = page = new BitSet(PAGE_NODES);
            page.set(node % PAGE_NODES);
        }
    }

    void admitCapture(int[] corridor) {
        for (int node : corridor) capture.set(node);
    }

    void commit() {
        committed.or(land);
        committed.or(lakeHeads);
        committed.or(capture);
        passage.or(pendingPassage);
        for (int i = 0; i < pendingDrainage.length; i++) {
            BitSet page = pendingDrainage[i];
            if (page == null) continue;
            for (int bit = page.nextSetBit(0); bit >= 0; bit = page.nextSetBit(bit + 1)) {
                drainage.set(i * PAGE_NODES + bit);
            }
        }
        endEpoch();
    }

    void endEpoch() {
        pendingPassage.clear();
        for (BitSet page : pendingDrainage) if (page != null) page.clear();
        epochOpen = false;
        entry = null;
    }

    /** Channel extraction needs the final basin labels after the epoch transaction has released its entry drainage. */
    void finish(int[] basins) {
        pendingDrainage = null;
        finalBasins = basins;
    }
}
