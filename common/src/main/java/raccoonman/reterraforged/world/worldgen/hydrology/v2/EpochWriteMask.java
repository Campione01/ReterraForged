package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;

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
    private static final int[] NO_SHORE = {};
    // Lake bed that was dry shore until its lake regained it, in ascending order. Empty again once the support is complete.
    private int[] regainedShore = NO_SHORE;
    // Rock failure can release sediment, but grants no rights to incision,
    // valley history, belt planing or optional deposition.
    private final BitSet collapse;
    private final BitSet pendingCollapse;

    EpochWriteMask() { this(0); }

    EpochWriteMask(int nodes) {
        passage = new BitSet(nodes);
        transition = new BitSet(nodes);
        pendingPassage = new BitSet(nodes);
        collapse = new BitSet(nodes);
        pendingCollapse = new BitSet(nodes);
    }

    private static final int MASKS = 10;

    private BitSet[] masks() {
        return new BitSet[] {land, lakeHeads, capture, committed, drainage, passage, transition, pendingPassage, collapse, pendingCollapse};
    }

    /** Heap bytes of the masks. The final basins are a column of the topology. */
    long heldBytes() {
        long bytes = 0;
        for (var mask : masks()) bytes += SolverColumns.bytes(mask);
        if (pendingDrainage != null) for (var page : pendingDrainage) bytes += SolverColumns.bytes(page);
        return bytes + SolverColumns.bytes(regainedShore);
    }

    /** Heap bytes that the masks of so many nodes can still take. */
    long growthBytes(int nodes) {
        long full = (long) Long.BYTES * Math.ceilDiv(nodes, Long.SIZE), bytes = 0;
        for (var mask : masks()) {
            // A set doubles, so it ends below twice its need. One old array can be alive beside its successor.
            if (mask.size() < nodes) bytes = Math.max(bytes, full) + 2 * full - SolverColumns.bytes(mask);
        }
        int pages = Math.ceilDiv(nodes, PAGE_NODES), open = 0;
        if (pendingDrainage != null) for (var page : pendingDrainage) if (page != null) open++;
        return bytes + (long) Long.BYTES * pages + (pages - open) * AdaptiveLeaves.arrayBytes(PAGE_NODES / Byte.SIZE);
    }

    /** {@link #heldBytes()} and {@link #growthBytes} of any such mask together, at most. */
    static long maximumBytes(int nodes) {
        long full = (long) Long.BYTES * Math.ceilDiv(nodes, Long.SIZE), pages = Math.ceilDiv(nodes, PAGE_NODES);
        return (2 * MASKS + 1) * full + pages * (Long.BYTES + AdaptiveLeaves.arrayBytes(PAGE_NODES / Byte.SIZE));
    }

    boolean collapse(int node) { return collapse.get(node); }
    int nextCollapse(int from) { return pendingCollapse.nextSetBit(from); }

    void cancelCollapse(int node) { pendingCollapse.clear(node); }

    void admitCollapse(int node) {
        if (!epochOpen) throw new IllegalStateException("rock failure outside proposal");
        pendingCollapse.set(node);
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

    /** The ground behind these nodes keeps the read support that it has from a dry shore. {@code nodes} ascend and are not copied. */
    void admitRegainedShore(int[] nodes) { regainedShore = nodes; }
    boolean regainedShore(int node) { return Arrays.binarySearch(regainedShore, node) >= 0; }

    // After the last transaction this empty proposal buffer is available
    // for simultaneous transition additions. Never read it as committed.
    BitSet transitionScratch() { return pendingPassage; }

    // A few new repairs at high node IDs should not allocate a grid-wide bitmap.
    private static final int PAGE_NODES = 1024;
    private BitSet[] pendingDrainage;
    private boolean epochOpen;
    private SolveControl epochControl = SolveControl.NONE;
    private final TreeMap<Integer, Double> inletDepths = new TreeMap<>();
    private EpochDrainage entry;
    private int[] finalBasins;

    private static final byte LAND = 1, INLET = 2, DRAINAGE = 3;

    void prepare(ErosionState state, EpochDrainage topology, FlowRouting flow, ErosionParameters p, SolveControl control) {
        prepare(state, topology, flow, p, control, null, null);
    }

    void prepare(ErosionState state, EpochDrainage topology, FlowRouting flow, ErosionParameters p, SolveControl control,
                 RowParallel parallel, LakeEvolution lakes) {
        land.clear();
        lakeHeads.clear();
        capture.clear();
        inletDepths.clear();
        entry = topology;
        double minArea = Math.min(Math.min(p.channelHeadArea, p.areaChannel), Math.min(p.areaHillslopeMax, p.areaFloodplain));
        if (parallel == null || parallel.threads() <= 1 || flow.chunkCount <= 1) {
            collect(state, flow, p, minArea, 0, flow.stackSize, null, null, control);
            return;
        }

        // Each outlet tree belongs to one chunk. Its banks stay in that same tree, so each
        // chunk can list its distinct sites in its own stack-sized slice of lake scratch.
        // Only the coordinator writes the packed masks, sparse pages and inlet map.
        int[] sites = lakes.scratchNodes(), ends = lakes.scratchLengths();
        byte[] marks = lakes.scratchMarks();
        control.check();
        try {
            parallel.forTasks(flow.chunkCount, c -> ends[c] = collect(state, flow, p, minArea,
                flow.chunkStart[c], flow.chunkStart[c + 1], sites, marks, control));
            int processed = 0;
            for (int c = 0; c < flow.chunkCount; c++) {
                for (int at = flow.chunkStart[c]; at < ends[c]; at++) {
                    if ((++processed & 0xffff) == 0) control.check();
                    int node = sites[at];
                    byte kind = marks[node];
                    marks[node] = 0;
                    if (kind == DRAINAGE) {
                        admitDrainage(node);
                    } else {
                        land.set(node);
                        if (kind == INLET) inlet(state, p, node, flow.receiver[node], flow.area[node]);
                    }
                }
            }
        } catch (RuntimeException | Error failure) {
            java.util.Arrays.fill(marks, (byte) 0);
            throw failure;
        }
    }

    // One counter per chunk, including rejected sources and cells in overlapping bank windows.
    private static final class WorkerProbe {
        private final SolveControl control;
        private int visited;

        WorkerProbe(SolveControl control) { this.control = control; }

        void visit() {
            if ((++visited & 0xffff) != 0) return;
            // Ordinary controls belong to the coordinator. Both row executors interrupt cancelled workers.
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("Hydrology parallel work was interrupted");
            // A zero allowance pauses new tasks. This admitted chunk must finish before the coordinator can wait.
            if (control instanceof LiveSolveControl live) live.checkpoint(false);
        }
    }

    private int collect(ErosionState state, FlowRouting flow, ErosionParameters p, double minArea, int start, int end,
                        int[] sites, byte[] marks, SolveControl control) {
        WorkerProbe probe = marks == null ? null : new WorkerProbe(control);
        var shape = FloorShape.of(state, flow, p);
        var sides = shape == null ? null : shape.new Reach();
        int next = start;
        for (int at = start; at < end; at++) {
            if (probe != null) probe.visit();
            else if (control != null && (at & 0xffff) == 0) control.check();
            int node = flow.stack[at];
            if (!state.active(node)) continue;
            if (state.lakeId.get(node) >= 0) {
                // Certified lake beds keep their existing fill, spill and exposed-bed rules.
                if (marks == null) admitDrainage(node);
                else if (!epochOpen || !containsCommitted(node)) {
                    sites[next++] = node;
                    marks[node] = DRAINAGE;
                }
                continue;
            }
            int receiver = flow.receiver[node];
            double area = flow.area[node];
            if (receiver < 0 || area < minArea) continue;
            if (marks == null) land.set(node);
            else if (marks[node] == 0) {
                sites[next++] = node;
                marks[node] = LAND;
            }
            double radius = area >= p.areaHillslopeMax ? p.hillslopeZoneMargin : 0.0;
            if (area >= p.areaFloodplain) {
                double slope = ((double) state.z[node] - state.z[receiver]) * state.lattice.inverseDistance[flow.direction[node]];
                if (slope < p.alluvialSlope) {
                    if (sides == null) {
                        radius = Math.max(radius, LateralPlanation.floorRadius(state.lattice, p, node, area) + p.bluffMarginNodes);
                    } else if (sides.aim(node)) {
                        next = markBanks(state, p, node, sides.farthest(), sides, sites, marks, next, probe);
                    }
                }
            }
            if (radius >= 1.0) next = markBanks(state, p, node, radius, null, sites, marks, next, probe);
            if (state.lakeId.get(receiver) >= 0) {
                // A bank can have been listed before visiting it as a source. Lake heads
                // combine by union and inlet depths by maximum, both independent of order.
                if (marks == null) inlet(state, p, node, receiver, area);
                else marks[node] = INLET;
            }
        }
        return next;
    }

    private void inlet(ErosionState state, ErosionParameters p, int node, int receiver, double area) {
        markLakeHead(state, receiver, Math.max(1, p.hillslopeZoneMargin));
        if (state.placedChannelParameters != null && area >= state.placedChannelParameters.areaChannel
                && sameBasin(node, receiver)) {
            reserveLakeInlet(state, p, node, receiver, area);
        }
    }

    /** Marks the banks within {@code radius} nodes, of these only the ones on the floor and its ramp when {@code sides} is given. */
    private int markBanks(ErosionState state, ErosionParameters p, int source, double radius, FloorShape.Reach sides,
                          int[] sites, byte[] marks, int next, WorkerProbe probe) {
        Lattice grid = state.lattice;
        int[] basin = entry.basinLabels();
        int outlet = basin[source];
        int x = source % grid.width, z = source / grid.width;
        int span = (int) Math.min(radius, Math.max(grid.width, grid.height));
        double relief = p.bluffSlope * grid.spacing;
        double limit = radius * radius;
        for (int row = Math.max(1, z - span); row <= Math.min(grid.height - 2, z + span); row++) {
            for (int col = Math.max(1, x - span); col <= Math.min(grid.width - 2, x + span); col++) {
                if (probe != null) probe.visit();
                int node = row * grid.width + col;
                // Check ownership before even reading a mark another chunk could be writing.
                if (!state.active(node) || state.lakeId.get(node) >= 0 || basin[node] != outlet) continue;
                if (marks == null ? land.get(node) : marks[node] != 0) continue;
                double dx = (double) col - x, dz = (double) row - z;
                double squared = dx * dx + dz * dz;
                if (squared > limit) continue;
                double allowed = p.reachHeight + relief * Math.sqrt(squared);
                if (sides != null) {
                    double over = sides.beyond(node, col - x, row - z);
                    if (over == Double.POSITIVE_INFINITY) continue;
                    allowed += sides.ramp(node, over);
                }
                if (Math.abs((double) state.z[node] - state.z[source]) <= allowed) {
                    if (marks == null) land.set(node);
                    else {
                        sites[next++] = node;
                        marks[node] = LAND;
                    }
                }
            }
        }
        return next;
    }

    private void markLakeHead(ErosionState state, int inlet, int radius) {
        Lattice grid = state.lattice;
        int x = inlet % grid.width, z = inlet / grid.width;
        int span = Math.min(radius, Math.max(grid.width, grid.height));
        int lake = state.lakeId.get(inlet);
        for (int row = Math.max(1, z - span); row <= Math.min(grid.height - 2, z + span); row++) {
            for (int col = Math.max(1, x - span); col <= Math.min(grid.width - 2, x + span); col++) {
                int node = row * grid.width + col;
                if (state.lakeId.get(node) == lake && sameBasin(inlet, node)) lakeHeads.set(node);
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
        int lake = state.lakeId.get(inlet);
        for (double along = 0; along < length; along += step, x += dx, z += dz) {
            if (x < 1 || z < 1 || x >= lattice.width - 1 || z >= lattice.height - 1) break;
            int node = z * lattice.width + x;
            if (!state.active(node) || state.lakeId.get(node) != lake || !sameBasin(inlet, node)) break;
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
        for (var entry : inletDepths.entrySet()) {
            int node = entry.getKey();
            float before = state.lakeBedFill.get(node);
            double capacity = Math.max(0.0, (double) state.lakeLevel[state.lakeId.get(node)] - entry.getValue() - state.bedAt(node));
            float kept = (float) Math.min(before, capacity);
            if (kept < before) {
                state.supply.add(SedimentTransport.passOn(state, node), before - kept);
                state.lakeBedFill.set(node, kept);
            }
        }
    }

    BitSet land() { return land; }
    boolean hasEntryDrainage() { return entry != null; }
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
    boolean containsCommitted(int node) { return containsCommittedLand(node) || drainage.get(node) || collapse(node); }

    boolean containsProposed(int node) {
        if (supportsRead(node)) return true;
        if (!epochOpen) return false;
        if (pendingPassage.get(node) || pendingCollapse.get(node)) return true;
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
        begin(nodes, SolveControl.NONE);
    }

    // The flood writes through this epoch's drainage mask. Its control is
    // borrowed only until the proposal commits or rolls back.
    void begin(int nodes, SolveControl control) {
        if (pendingDrainage == null) pendingDrainage = new BitSet[Math.ceilDiv(nodes, PAGE_NODES)];
        epochControl = control;
        epochOpen = true;
    }

    SolveControl epochControl() { return epochControl; }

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
        collapse.or(pendingCollapse);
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
        pendingCollapse.clear();
        for (BitSet page : pendingDrainage) if (page != null) page.clear();
        epochOpen = false;
        epochControl = SolveControl.NONE;
        entry = null;
    }

    /** Channel extraction needs the final basin labels after the epoch transaction has released its entry drainage. */
    void finish(int[] basins) {
        pendingDrainage = null;
        regainedShore = NO_SHORE;
        finalBasins = basins;
    }

    /** After the landforms nothing asks for a basin any more. The empty column makes a late question fail. */
    void releaseBasins() { if (finalBasins != null) finalBasins = new int[0]; }
}
