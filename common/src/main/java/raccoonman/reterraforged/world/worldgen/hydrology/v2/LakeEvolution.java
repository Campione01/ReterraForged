package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.HashMap;
import java.util.Map;

/**
 * Lakes drain as their rims incise. Every node on a lake's rim (the outlet included) and every lake node gets an incision
 * floor {@code level0 - lakeDrainMax}; the threshold-slope collapse may still undercut it. When any rim node of a lake has
 * dropped below its level, the old lake region is re-flooded locally from its rim. The new surface rises by one float ulp per
 * link ({@code Math.nextUp}) instead of epsilon, so a chain of k nodes rises k ulps (about 3e-5 blocks each), far less than the
 * 0.05-block drop that triggers the update: every region node ends at or below its old value, and rivers graded onto the old
 * lake surface keep a strictly lower receiver. Nodes above the new spill become land; the rest become lakes again or filled
 * basins. With {@code lakeDrainMax = 0} lakes keep their spill level unless a rim collapses.
 * <p>
 * 5b: the re-flood judges lakes on their unfilled bed, exactly as without sediment, so a fill never changes which nodes
 * are lake. Afterwards fill that a lower level would leave less than lakeFillDepth under water, and all fill on nodes that
 * are no longer lake, is washed out: set loose as sediment for the next sediment pass, at the node where it is no longer
 * lake, at the lake's outlet where it still is (it passes on, as the caps' refusals do); so is the share of a re-flooded
 * lake's fill over its caps at the new level ({@link SedimentTransport#capLakes}). Every re-flooded node was lake at the
 * last update, so its depression is judged with the keep margin ({@link ErosionParameters#isLakeKept}): it stays a
 * lake while its depth is at least its class threshold less lakeKeepMargin of it; conditioning judges new ones by isLake.
 */
public final class LakeEvolution {
    private static final float DIRTY_DROP = 0.05f;
    /**
     * An outflow this far above the level is a lifted one (forcing B: the rescale, its pit fill and the step's repair
     * raised the rim above the water); the rescale's own rounding moves a sill by a few ulps only.
     */
    static final float RISE = 1.0e-3f;
    private static final byte IN_REGION = 1;
    private static final byte DONE = 2;
    private static final byte RIM = 3;

    private final Lattice lattice;
    /** The step columns of the epochs, or a private set outside them. */
    final EpochColumns columns;
    // The columns of the pass at hand. A later owner may hold them after it.
    private float[] fill;
    private int[] parent;
    private byte[] mark;
    private final NodeHeap heap = new NodeHeap(1 << 12);
    private int[] region = new int[1024];
    private int[] rim = new int[1024];
    private int[] pit = new int[1024];
    private int[] comp = new int[1024];
    private LakeShape.Scratch shapeScratch;
    LakeControlTrace trace;

    public LakeEvolution(Lattice lattice) {
        this(lattice, null);
    }

    /** {@code columns} is the set that the steps of the epochs share, null for a private one. */
    LakeEvolution(Lattice lattice, EpochColumns columns) {
        this.lattice = lattice;
        this.columns = columns == null ? new EpochColumns(lattice.size, false) : columns;
    }

    private void takeColumns() {
        fill = columns.heights();
        parent = columns.nodes();
        mark = columns.marks();
    }

    // Available between lake passes on this solve. Flood writes every parent and height it reads.
    // Both lake passes and planation leave the mark column clear for the next borrower.
    // Never answer from the fields: the set changes hands with the flow and after the last epoch.
    int[] scratchNodes() { return columns.nodes(); }
    float[] scratchHeights() { return columns.heights(); }
    int[] scratchIds() { return columns.ids(); }
    byte[] scratchMarks() { return columns.marks(); }

    /** Heap bytes of the lists and the heap, beside the step columns. */
    long heldBytes(HeapRegions regions) {
        return heap.heldBytes(regions) + regions.bytes(region) + regions.bytes(rim) + regions.bytes(pit) + regions.bytes(comp);
    }

    // This prefix is free between lake passes. A consumer must finish
    // before update fills the region column or a later pass borrows it.
    int[] scratchLengths() { return region; }

    // Fixed output spans also work when an inline dispatch runs several bands.
    static int bands(int n) { return Math.min(64, Math.ceilDiv(n, 1024)); }
    static int edge(int n, int b, int bands) { return (int) ((long) n * b / bands); }

    static int compact(int[] nodes, int n, int[] lengths, int bands) {
        int size = 0;
        for (int b = 0; b < bands; b++) {
            int from = edge(n, b, bands);
            if (lengths[b] != 0 && size != from) System.arraycopy(nodes, from, nodes, size, lengths[b]);
            size += lengths[b];
        }
        return size;
    }

    record Wet(int size, int dropped) {}

    // A band's two lists grow from opposite ends of its borrowed parent slice.
    // All decisions use the same beds as the original dropAboveLevel.
    private Wet selectWet(RowParallel workers, ErosionState st, boolean[] footprint, int[] nodes) {
        int n = st.lattice.size, bands = bands(n);
        int[] kept = region, dropped = rim;
        var control = st.epochWriteMask == null ? SolveControl.NONE : st.epochWriteMask.epochControl();
        var poll = new RegularPoll(control);
        workers.forTasks(bands, b -> {
            int from = edge(n, b, bands), to = edge(n, b + 1, bands);
            int left = from, right = to;
            for (int i = from; i < to; i++) {
                if ((i & 4095) == 0) poll.check();
                int id = st.lakeId.get(i);
                if (id < 0) continue;
                if (st.bedAt(i) > st.lakeLevel[id]) nodes[--right] = i;
                else nodes[left++] = i;
            }
            kept[b] = left - from;
            dropped[b] = to - right;
        });
        // All workers have joined. The epoch owns rollback of the dropped prefix, including its beds.
        int count = 0;
        for (int b = 0; b < bands; b++) {
            int end = edge(n, b + 1, bands);
            for (int q = 0; q < dropped[b]; q++) {
                if (((count + q) & 4095) == 0) control.check();
                int i = nodes[end - 1 - q];
                if (footprint != null) footprint[i] = true;
                st.flags[i] &= ~NodeFlags.LAKE;
                st.lakeId.set(i, -1);
                st.z[i] = st.bedAt(i);
                st.releaseSubmergedBed(i);
            }
            count += dropped[b];
        }
        if (count > 0) st.lakesChanged = true;
        return new Wet(compact(nodes, n, kept, bands), count);
    }

    // The nodes among the first n of a list that pass the test, in their order.
    private int select(RowParallel workers, int[] list, int n, java.util.function.IntPredicate test, int[] nodes) {
        int bands = bands(n);
        int[] lengths = region;
        workers.forTasks(bands, b -> {
            int from = edge(n, b, bands), at = from;
            for (int q = from, to = edge(n, b + 1, bands); q < to; q++) if (test.test(list[q])) nodes[at++] = list[q];
            lengths[b] = at - from;
        });
        return compact(nodes, n, lengths, bands);
    }

    private boolean onShore(ErosionState st, int node) {
        int lake = st.lakeId.get(node);
        for (int offset : lattice.offset) if (st.lakeId.get(node + offset) != lake) return true;
        return false;
    }

    // Wet cells alone suffice for a split. For alignment also retain every possible
    // new member, including chains whose receivers or lateral neighbours join later.
    // Both joining paths require z < plane == spill. No dry node's z can change
    // before its first claim. Replay both passes over this superset in stack order.
    private int selectStack(RowParallel workers, ErosionState st, EpochDrainage topology, FlowRouting flow, boolean join, int[] nodes) {
        int n = flow.stackSize, bands = bands(n);
        boolean fringe = join && st.alluvium != null && st.lakeBedFill != null;
        int[] lengths = region;
        workers.forTasks(bands, b -> {
            int from = edge(n, b, bands), to = edge(n, b + 1, bands);
            int at = from;
            for (int q = from; q < to; q++) {
                int i = flow.stack[q];
                if (st.lakeId.get(i) >= 0 || (fringe && st.z[i] < topology.spill(i))) nodes[at++] = i;
            }
            lengths[b] = at - from;
        });
        return compact(nodes, n, lengths, bands);
    }

    // Leave the old priority flood and all its downstream sediment sums in their
    // exact input order. A negative entry is the complement of a dirty witness.
    private int selectDirty(RowParallel workers, ErosionState st, float tolerance, boolean[] dirty, int[] nodes) {
        int n = st.lattice.size, bands = bands(n);
        int[] lengths = region, off = st.lattice.offset;
        workers.forTasks(bands, b -> {
            int from = edge(n, b, bands), to = edge(n, b + 1, bands);
            int at = from, known = -1;
            for (int i = from; i < to; i++) {
                int id = st.lakeId.get(i);
                if (id < 0) continue;
                int value = i;
                if (id != known) {
                    float threshold = st.lakeLevel[id] - tolerance;
                    for (int k = 0; k < 8; k++) {
                        int j = i + off[k];
                        if (st.lakeId.get(j) != id && st.active(j) && st.z[j] < threshold) {
                            value = ~i;
                            known = id;
                            break;
                        }
                    }
                }
                nodes[at++] = value;
            }
            lengths[b] = at - from;
        });
        int size = compact(nodes, n, lengths, bands);
        for (int q = 0; q < size; q++) {
            if (nodes[q] < 0) {
                nodes[q] = ~nodes[q];
                if (trace != null && st.lakeId.get(nodes[q]) == LakeControlTrace.LAKE && !dirty[LakeControlTrace.LAKE]) {
                    trace.drain(nodes[q], st.lakeLevel[LakeControlTrace.LAKE] - tolerance);
                }
                dirty[st.lakeId.get(nodes[q])] = true;
            }
        }
        return size;
    }

    /** Sets the incision floor of every lake node and rim node. Called once after conditioning. */
    public static void initFloors(ErosionState st, ErosionParameters p) {
        try (var one = new RowParallel(1)) {
            initFloors(st, p, one);
        }
    }

    static void initFloors(ErosionState st, ErosionParameters p, RowParallel workers) {
        if (st.lakeCount == 0) return;
        Lattice lat = st.lattice;
        st.minElevation = new SparseColumn(lat.size, Float.NEGATIVE_INFINITY);
        for (int i : LatticePasses.matching(lat.size, workers, i -> st.lakeId.get(i) >= 0)) {
            int id = st.lakeId.get(i);
            float floor = (float) (st.lakeLevel[id] - p.lakeDrainMax);
            st.minElevation.set(i, Math.max(st.minElevation.get(i), floor));
            for (int k = 0; k < 8; k++) {
                int j = i + lat.offset[k];
                if (st.active(j) && st.lakeId.get(j) != id) st.minElevation.set(j, Math.max(st.minElevation.get(j), floor));
            }
        }
    }

    /** Re-floods every lake that has a rim node below its level. Returns the number of such lakes. */
    public int update(ErosionState st, ErosionParameters p) {
        return update(st, p, null);
    }

    int update(ErosionState st, ErosionParameters p, boolean[] footprint) {
        return update(st, p, footprint, null);
    }

    int update(ErosionState st, ErosionParameters p, boolean[] footprint, RowParallel workers) {
        takeColumns();
        int lakes = st.lakeCount;
        boolean[] dirty = new boolean[lakes];
        int count = 0;
        int n = lattice.size;
        int[] off = lattice.offset;
        int candidates = n;
        if (workers != null) {
            candidates = lakes == 0 ? 0 : selectDirty(workers, st, DIRTY_DROP, dirty, parent);
            for (boolean changed : dirty) if (changed) count++;
        } else {
            for (int i = 0; i < n; i++) {
                int id = st.lakeId.get(i);
                if (id < 0) continue;
                if (!dirty[id]) {
                    float threshold = st.lakeLevel[id] - DIRTY_DROP;
                    for (int k = 0; k < 8; k++) {
                        int j = i + off[k];
                        if (st.lakeId.get(j) != id && st.active(j) && st.z[j] < threshold) {
                            dirty[id] = true;
                            count++;
                            break;
                        }
                    }
                }
            }
        }
        if (count != 0) reflood(st, p, footprint, workers != null, candidates, dirty);
        return count;
    }

    /**
     * Lowers every lake to the river that runs along its shore below its water. {@link #update} leaves a rim alone that has dropped by
     * DIRTY_DROP or less. A river on such a rim has no way into the lake and would keep beside it, on land narrower than a bank. The
     * lake at the height of its rim is the steepest way for that river. The water that has left the lake by its outlet may lie below
     * it. {@code flow} holds the receivers and areas of the present ground. The drainage has to be rebuilt if any lake was lowered.
     * Returns the number of such lakes.
     */
    int lowerToRivers(ErosionState st, ErosionParameters p, FlowRouting flow, RowParallel workers) {
        if (st.lakeCount == 0) return 0;
        takeColumns();
        boolean[] low = new boolean[st.lakeCount], beside = new boolean[st.lakeCount];
        int wet = selectDirty(workers, st, 0f, low, parent), count = 0;
        for (int at = 0; at < wet; at++) {
            int i = parent[at], id = st.lakeId.get(i);
            if (!low[id] || beside[id]) continue;
            for (int offset : lattice.offset) {
                int j = i + offset;
                if (st.lakeId.get(j) >= 0 || !st.active(j) || !(st.z[j] < st.lakeLevel[id]) || !(flow.area[j] >= p.areaChannel)
                    || leavesLake(st, flow, id, j)) continue;
                beside[id] = true;
                count++;
                break;
            }
        }
        if (count != 0) reflood(st, p, null, true, wet, beside);
        return count;
    }

    /** Whether the water of a lake passes this node on its way from the outlet, before it has left the shore. */
    private boolean leavesLake(ErosionState st, FlowRouting flow, int lake, int node) {
        for (int i = st.lakeOutlet[lake]; i >= 0 && st.active(i); i = flow.receiver[i]) {
            if (i == node) return true;
            boolean shore = false;
            for (int offset : lattice.offset) shore |= st.lakeId.get(i + offset) == lake;
            if (!shore) return false;
        }
        return false;
    }

    /** Floods these lakes again from their rims. {@code candidates} counts the nodes to look at: a prefix of the parent column, or all. */
    private void reflood(ErosionState st, ErosionParameters p, boolean[] footprint, boolean listed, int candidates, boolean[] dirty) {
        int lakes = dirty.length, regionSize = 0;
        for (int at = 0; at < candidates; at++) {
            int i = listed ? parent[at] : at;
            int id = st.lakeId.get(i);
            if (id < 0 || !dirty[id]) continue;
            if (regionSize == region.length) region = java.util.Arrays.copyOf(region, regionSize * 2);
            region[regionSize++] = i;
            if (footprint != null) footprint[i] = true;
        }
        int[] oldId = new int[regionSize];
        for (int q = 0; q < regionSize; q++) {
            int i = region[q];
            oldId[q] = st.lakeId.get(i);
            mark[i] = IN_REGION;
            st.flags[i] &= ~(NodeFlags.LAKE | NodeFlags.FILLED);
            st.lakeId.set(i, -1);
        }
        for (int k = 0; k < lakes; k++) {
            if (!dirty[k]) continue;
            int o = st.lakeOutlet[k];
            if (o >= 0) st.flags[o] &= ~NodeFlags.LAKE_OUTLET;
        }
        int rimSize = flood(st, regionSize);
        classify(st, p, regionSize, oldId, dirty);
        SparseColumn bedFill = st.lakeBedFill;
        if (bedFill != null) {
            for (int q = 0; q < regionSize; q++) {
                int i = region[q];
                float f = bedFill.get(i);
                if (f == 0f) continue;
                float keep = 0f;
                boolean lake = (st.flags[i] & NodeFlags.LAKE) != 0;
                if (lake) keep = (float) Math.max(0.0, Math.min(f, (double) st.lakeLevel[st.lakeId.get(i)] - p.lakeFillDepth - st.bedAt(i)));
                if (keep < f) {
                    st.supply.add(lake ? SedimentTransport.passOn(st, i) : i, f - keep);
                    bedFill.set(i, keep);
                }
            }
            SedimentTransport.capLakes(st, p, region, regionSize);
        }
        st.lakesChanged = true;
        for (int q = 0; q < regionSize; q++) {
            int node = region[q];
            if (st.lakeId.get(node) < 0) st.releaseSubmergedBed(node);
        }
        clearFloors(st, regionSize, rimSize);
        for (int q = 0; q < regionSize; q++) mark[region[q]] = 0;
        for (int q = 0; q < rimSize; q++) mark[rim[q]] = 0;
    }

    /**
     * Forcing B: re-levels every lake whose water would have to flow up to leave it: its lowest rim node (its sill) stands
     * more than {@link #RISE} above its level, or a rim node more than RISE above the level stands below a lake node next to
     * it (an outflow over the side). A rescale raises a lake level by its outlet's base rise while an exit channel cut
     * through higher ground rises more and dams the outlet, which the rounding-pit fill then lifts over it, and the step's
     * repair lifts outlets again where it re-grades the epsilon chains the pit fill flattened; it also raises every lake
     * node by its own base rise, so a lake's routing surface tilts and its shallow side can spill over a rim node above the
     * water. Each such lake gets the level max(level, sill) and the sill as its outlet, and its routing surface is laid
     * again from the sill over the lake's own nodes (breadth first, each node the next float above the one it is reached
     * from, at least its bed), so it drains over the sill only. It keeps its nodes and its level never falls, so no lake
     * test can turn against it (the star fill of {@link #classify} is for lakes that drain; a lake whose sill lies below its
     * level drains at an update as before). Returns the number of such lakes.
     */
    public int relevel(ErosionState st) {
        return relevel(st, null);
    }

    int relevel(ErosionState st, boolean[] footprint) {
        return relevel(st, footprint, null);
    }

    int relevel(ErosionState st, boolean[] footprint, FlowRouting committed) {
        return relevel(st, footprint, committed, null);
    }

    int relevel(ErosionState st, boolean[] footprint, FlowRouting committed, RowParallel workers) {
        lastDropped = 0;
        lastNoOps = 0;
        if (st.lakeCount == 0) return 0;
        takeColumns();
        int candidates = lattice.size;
        if (workers == null) {
            lastDropped = dropAboveLevel(st, footprint);
        } else {
            Wet selected = selectWet(workers, st, footprint, parent);
            lastDropped = selected.dropped();
            candidates = selected.size();
        }
        if (committed != null && lastDropped != 0) splitLakeSpills(st, committed, workers);
        int lakes = st.lakeCount;
        float[] sill = new float[lakes];
        int[] sillNode = new int[lakes];
        java.util.Arrays.fill(sill, Float.POSITIVE_INFINITY);
        java.util.Arrays.fill(sillNode, -1);
        boolean[] dirty = new boolean[lakes];
        int count = 0;
        int n = lattice.size;
        int[] off = lattice.offset;
        float[] z = st.z;
        int[] shore = workers == null ? null : columns.ids();
        int visited = workers == null ? n : select(workers, parent, candidates, node -> onShore(st, node), shore);
        for (int at = 0; at < visited; at++) {
            int i = workers == null ? at : shore[at];
            int id = st.lakeId.get(i);
            if (id < 0) continue;
            float zi = z[i];
            float above = st.lakeLevel[id] + RISE;
            for (int k = 0; k < 8; k++) {
                int j = i + off[k];
                if (st.lakeId.get(j) == id || st.wall(j)) continue;
                float zj = z[j];
                if (zj < sill[id] || (zj == sill[id] && j < sillNode[id])) {
                    sill[id] = zj;
                    sillNode[id] = j;
                }
                if (!dirty[id] && zj > above && zj < zi) {
                    if (trace != null && id == LakeControlTrace.LAKE) trace.event("side", i, j, above);
                    dirty[id] = true;
                    count++;
                }
            }
        }
        for (int k = 0; k < lakes; k++) {
            float level = st.lakeLevel[k];
            if (trace != null && k == LakeControlTrace.LAKE) {
                trace.event(sillNode[k] < 0 ? "noSill" : dirty[k] ? "sideSill" : sill[k] > level + RISE ? "raisedSill" : "stableSill",
                    -1, sillNode[k], level + RISE);
            }
            if (dirty[k] || Float.isNaN(level) || sillNode[k] < 0 || !(sill[k] > level + RISE)) continue;
            dirty[k] = true;
            count++;
        }
        if (count == 0) return 0;
        if (footprint != null) {
            for (int at = 0; at < candidates; at++) {
                int i = workers == null ? at : parent[at];
                int id = st.lakeId.get(i);
                if (id >= 0 && dirty[id] && sillNode[id] >= 0) footprint[i] = true;
            }
        }
        for (int k = 0; k < lakes; k++) {
            if (!dirty[k] || sillNode[k] < 0) continue;
            float level = Math.max(st.lakeLevel[k], sill[k]);
            int o = st.lakeOutlet[k];
            if (o >= 0) st.flags[o] &= ~NodeFlags.LAKE_OUTLET;
            int s = sillNode[k];
            boolean same = level == st.lakeLevel[k] && s == o;
            st.lakeLevel[k] = level;
            st.lakeOutlet[k] = s;
            if (st.active(s)) st.flags[s] |= NodeFlags.LAKE_OUTLET;
            int head = 0;
            int tail = 0;
            for (int d = 0; d < 8; d++) {
                int j = s + off[d];
                if (j < 0 || j >= n || st.lakeId.get(j) != k || mark[j] != 0) continue;
                mark[j] = DONE;
                float v = Math.nextUp(level);
                same &= Float.floatToRawIntBits(z[j]) == Float.floatToRawIntBits(v);
                z[j] = v;
                if (tail == comp.length) comp = java.util.Arrays.copyOf(comp, tail * 2);
                comp[tail++] = j;
            }
            while (head < tail) {
                int c = comp[head++];
                float raised = Math.nextUp(z[c]);
                for (int d = 0; d < 8; d++) {
                    int j = c + off[d];
                    if (st.lakeId.get(j) != k || mark[j] != 0) continue;
                    mark[j] = DONE;
                    same &= Float.floatToRawIntBits(z[j]) == Float.floatToRawIntBits(raised);
                    z[j] = raised;
                    if (tail == comp.length) comp = java.util.Arrays.copyOf(comp, tail * 2);
                    comp[tail++] = j;
                }
            }
            for (int t = 0; t < tail; t++) mark[comp[t]] = 0;
            if (same) lastNoOps++;
        }
        // 5b: levels rose; the sediment pass measures volumes and caps again (no fill to cut back: levels only rise).
        st.lakesChanged = true;
        return count;
    }

    /**
     * Realize the existing lake relevel rule at its certified outlet. Raising the water plane only to
     * the computed minimax label preserves the flood: every route through that lake already pays that
     * level before reaching a terminal. The epsilon grade stays inside the wet solver workspace.
     */
    static int alignEpochSpills(ErosionState st, EpochDrainage topology, FlowRouting routing) {
        return alignEpochSpills(st, topology, routing, st.joinWetFringe);
    }

    static int alignEpochSpills(ErosionState st, EpochDrainage topology, FlowRouting routing, boolean joinFringe) {
        return alignEpochSpills(st, topology, routing, joinFringe, null, null);
    }

    static int alignEpochSpills(ErosionState st, EpochDrainage topology, FlowRouting routing, boolean joinFringe,
                                RowParallel workers, LakeEvolution owner) {
        int raised = 0;
        var trace = owner == null ? null : owner.trace;
        int[] stack = routing.stack;
        int size = routing.stackSize;
        if (owner != null && workers != null && routing.exitScratch == owner.scratchNodes()) {
            if (st.lakeCount == 0) return 0;
            stack = routing.exitScratch;
            size = owner.selectStack(workers, st, topology, routing, joinFringe, stack);
        }
        for (int q = 0; q < size; q++) {
            int i = stack[q];
            int lake = st.lakeId.get(i);
            int receiver = routing.receiver[i];
            if (lake < 0) {
                if (!joinFringe || receiver < 0) continue;
                lake = st.lakeId.get(receiver);
                if (lake < 0 || !joinSubmergedFringe(st, topology, i, lake)) continue;
            }
            if (trace != null && lake == LakeControlTrace.LAKE) trace.wet(i);
            if (st.lakeId.get(receiver) != lake && topology.spill(i) > st.lakeLevel[lake]) {
                if (trace != null && lake == LakeControlTrace.LAKE) {
                    trace.event("align", i, receiver, topology.spill(i));
                    trace.route("align");
                }
                st.lakeLevel[lake] = topology.spill(i);
                raised++;
            }
            st.z[i] = Math.nextUp(Math.max(st.z[receiver], st.lakeLevel[lake]));
        }
        if (joinFringe) closeSubmergedPits(st, topology, routing, stack, size);
        if (raised != 0) st.lakesChanged = true;
        return raised;
    }

    private static void closeSubmergedPits(ErosionState st, EpochDrainage topology, FlowRouting routing,
                                           int[] stack, int size) {
        if (st.alluvium == null) return;
        int[] offsets = st.lattice.offset;
        var fringeReceivers = new HashMap<Integer, Integer>();
        for (int q = 0; q < size; q++) {
            int wet = stack[q];
            int lake = st.lakeId.get(wet);
            if (lake < 0) continue;
            for (int offset : offsets) {
                int node = wet + offset;
                if (!st.active(node) || st.lakeId.get(node) >= 0 || !(st.z[node] < st.lakeLevel[lake])
                    || topology.basinKey(node) != topology.basinKey(wet) || hasRawDescent(st, node, offsets)
                    || !outletRouteAvoids(routing, fringeReceivers, st.lakeOutlet[lake], node)
                    || !joinSubmergedFringe(st, topology, node, lake)) continue;
                fringeReceivers.put(node, wet);
                st.z[node] = Math.nextUp(Math.max(st.z[wet], st.lakeLevel[lake]));
            }
        }
    }

    /** A wet path must pass its registered outlet before it reaches a dry candidate. */
    private static boolean outletRouteAvoids(FlowRouting routing, Map<Integer, Integer> fringeReceivers,
                                             int outlet, int candidate) {
        // A lateral claim replaces just its own certified edge. Earlier claims stay in the forest.
        for (int node = outlet; node >= 0; node = fringeReceivers.getOrDefault(node, routing.receiver[node])) {
            if (node == candidate) return false;
        }
        return true;
    }

    private static boolean hasRawDescent(ErosionState st, int node, int[] offsets) {
        for (int offset : offsets) if (st.z[node + offset] < st.z[node]) return true;
        return false;
    }

    /** Use the certified wet receiver and transfer existing represented cover into the wet bed. */
    private static boolean joinSubmergedFringe(ErosionState st, EpochDrainage topology, int node, int lake) {
        float plane = st.lakeLevel[lake];
        if (st.alluvium == null || st.lakeBedFill == null || st.lakeBedFill.get(node) != 0f
            || (st.flags[node] & NodeFlags.LAKE_OUTLET) != 0 || !(st.z[node] < plane)
            || topology.spill(node) != plane) return false;

        float cover = st.alluvium[node];
        if (!st.preserveSubmergedBed(node, st.z[node], cover)) return false;
        st.lakeId.set(node, lake);
        st.flags[node] = (byte) ((st.flags[node] & ~(NodeFlags.FILLED | NodeFlags.FLOODPLAIN)) | NodeFlags.LAKE);
        st.lakeBedFill.set(node, cover);
        st.alluvium[node] = 0f;
        st.deposited.set(node, 0f);
        st.lakesChanged = true;
        st.fringeChanged = true;
        return true;
    }

    /**
     * A bed rising above the water can cut one lake into several components. The first member of a component
     * in the committed downstream-first stack has a former receiver outside it. That receiver is adjacent and
     * was already connected to a legal outlet. Use it for a detached component's first spill.
     */
    private void splitLakeSpills(ErosionState st, FlowRouting committed, RowParallel workers) {
        int oldCount = st.lakeCount, size = committed.stackSize;
        int[] stack = committed.stack;
        if (workers != null) {
            stack = columns.ids();
            size = select(workers, committed.stack, size, node -> st.lakeId.get(node) >= 0, stack);
        }
        boolean[] visitedLake = new boolean[oldCount];
        for (int at = 0; at < size; at++) {
            int node = stack[at];
            int old = st.lakeId.get(node);
            if (old < 0 || old >= oldCount || mark[node] != 0) continue;
            int outlet = committed.receiver[node];
            int previous = st.lakeOutlet[old];
            int used = 1;
            comp[0] = node;
            mark[node] = DONE;
            boolean touchesPrevious = false;
            for (int q = 0; q < used; q++) {
                int i = comp[q];
                for (int offset : lattice.offset) {
                    int j = i + offset;
                    touchesPrevious |= j == previous;
                    if (st.lakeId.get(j) != old || mark[j] != 0) continue;
                    if (used == comp.length) comp = java.util.Arrays.copyOf(comp, used * 2);
                    mark[j] = DONE;
                    comp[used++] = j;
                }
            }
            if ((visitedLake[old] || !touchesPrevious) &&
                (outlet < 0 || mark[outlet] == DONE && st.lakeId.get(outlet) == old)) {
                throw new IllegalStateException("disconnected lake has no committed receiver");
            }
            if (!visitedLake[old]) {
                visitedLake[old] = true;
                if (!touchesPrevious) {
                    if (previous >= 0 && st.active(previous)) st.flags[previous] &= ~NodeFlags.LAKE_OUTLET;
                    st.lakeOutlet[old] = outlet;
                    if (st.active(outlet)) st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
                }
            } else {
                int fresh = st.addLake(st.lakeLevel[old], outlet);
                for (int q = 0; q < used; q++) st.lakeId.set(comp[q], fresh);
                if (st.active(outlet)) st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
            }
        }
        for (int i = 0; i < size; i++) mark[stack[i]] = 0;
    }

    /** Lake nodes the last {@link #relevel} took out of their lake (bed above the level), and its re-levellings that changed nothing. */
    public int lastDropped;
    public int lastNoOps;

    /**
     * Forcing B, additive form: a rescale lifts each lake node with its own base and the level with its outlet's, so a
     * shallow node with a higher base can end with its bed above the water. Such a node leaves the lake at its bed (the
     * ground it had as lake bed), so no lake node stands above its level; the pit fill that follows re-levelling restores
     * descent around it. Returns the number of nodes taken out.
     */
    static int dropAboveLevel(ErosionState st) {
        return dropAboveLevel(st, null);
    }

    private static int dropAboveLevel(ErosionState st, boolean[] footprint) {
        int dropped = 0;
        for (int i = 0; i < lattice(st).size; i++) {
            int id = st.lakeId.get(i);
            if (id < 0 || !(st.bedAt(i) > st.lakeLevel[id])) continue;
            if (footprint != null) footprint[i] = true;
            st.flags[i] &= ~NodeFlags.LAKE;
            st.lakeId.set(i, -1);
            st.z[i] = st.bedAt(i);
            st.releaseSubmergedBed(i);
            // 5b: such a node holds no bed fill (the rescale cut every fill to level - lakeFillDepth - bed before this).
            dropped++;
        }
        if (dropped > 0) st.lakesChanged = true;
        return dropped;
    }

    private static Lattice lattice(ErosionState st) {
        return st.lattice;
    }

    /** Priority-Flood over the region from its rim with ulp increments. Returns the rim size. */
    private int flood(ErosionState st, int regionSize) {
        float[] z = st.z;
        int[] off = lattice.offset;
        int rimSize = 0;
        for (int q = 0; q < regionSize; q++) {
            int i = region[q];
            for (int k = 0; k < 8; k++) {
                int j = i + off[k];
                if (mark[j] != 0) continue;
                mark[j] = RIM;
                if (rimSize == rim.length) rim = java.util.Arrays.copyOf(rim, rimSize * 2);
                rim[rimSize++] = j;
                fill[j] = z[j];
                heap.push(z[j], j);
            }
        }
        if (pit.length < regionSize) pit = new int[regionSize];
        int pitHead = 0;
        int pitTail = 0;
        // No rim node is on the border: land keeps NodeKindBuilder.clearanceNodes (4 or more) from it, or in a cut frame meets sea there.
        while (pitHead < pitTail || !heap.isEmpty()) {
            int c = pitHead < pitTail ? pit[pitHead++] : heap.pop();
            float level = fill[c];
            float raised = Math.nextUp(z[c]);
            for (int k = 0; k < 8; k++) {
                int j = c + off[k];
                if (mark[j] != IN_REGION) continue;
                mark[j] = DONE;
                parent[j] = c;
                float bed = st.bedAt(j);
                z[j] = Math.max(bed, raised);
                if (bed <= level) {
                    fill[j] = level;
                    pit[pitTail++] = j;
                } else {
                    fill[j] = bed;
                    heap.push(bed, j);
                }
            }
        }
        return rimSize;
    }

    private void classify(ErosionState st, ErosionParameters p, int regionSize, int[] oldId, boolean[] dirty) {
        byte[] flags = st.flags;
        int[] off = lattice.offset;
        double cellArea = lattice.cellArea();
        boolean[] reused = new boolean[dirty.length];
        if (comp.length < regionSize) comp = new int[regionSize];
        for (int q = 0; q < regionSize; q++) {
            int s = region[q];
            if (!(fill[s] > st.bedAt(s)) || st.lakeId.get(s) != -1 || (flags[s] & NodeFlags.FILLED) != 0) continue;
            float level = fill[s];
            int head = 0;
            int tail = 0;
            comp[tail++] = s;
            st.lakeId.set(s, Integer.MAX_VALUE);
            double maxDepth = 0.0;
            while (head < tail) {
                int c = comp[head++];
                maxDepth = Math.max(maxDepth, level - st.bedAt(c));
                for (int k = 0; k < 8; k++) {
                    int j = c + off[k];
                    if (mark[j] != DONE || st.lakeId.get(j) != -1 || (flags[j] & NodeFlags.FILLED) != 0) continue;
                    if (!(fill[j] > st.bedAt(j)) || fill[j] != level) continue;
                    st.lakeId.set(j, Integer.MAX_VALUE);
                    comp[tail++] = j;
                }
            }
            // Every node of the region was lake at the last update: the keep margin holds its status (5b).
            boolean lake = p.isLakeKept(maxDepth, tail, cellArea);
            if (lake && p.lakeMaxArms > 0 && arms(st, tail, level) > p.lakeMaxArms) {
                if (tail * cellArea <= p.starFillMaxArea) {
                    lake = false;
                } else {
                    int kept = trimArms(st, p, tail, level);
                    for (int t = kept; t < tail; t++) {
                        flags[comp[t]] |= NodeFlags.FILLED;
                        st.lakeId.set(comp[t], -1);
                    }
                    tail = kept;
                    double keptDepth = 0.0;
                    for (int t = 0; t < tail; t++) keptDepth = Math.max(keptDepth, level - st.bedAt(comp[t]));
                    lake = p.isLakeKept(keptDepth, tail, cellArea);
                }
            }
            if (lake) {
                int previous = oldId[q];
                int id;
                if (!reused[previous]) {
                    reused[previous] = true;
                    id = previous;
                    st.lakeLevel[id] = level;
                } else {
                    id = st.addLake(level, -1);
                }
                int outlet = comp[0];
                while (outlet >= 0 && mark[outlet] == DONE && st.lakeId.get(outlet) == Integer.MAX_VALUE) outlet = parent[outlet];
                if (trace != null && id == LakeControlTrace.LAKE) trace.event("reflood", comp[0], outlet, level);
                st.lakeOutlet[id] = outlet;
                if (outlet >= 0 && st.active(outlet)) flags[outlet] |= NodeFlags.LAKE_OUTLET;
                for (int t = 0; t < tail; t++) {
                    flags[comp[t]] |= NodeFlags.LAKE;
                    st.lakeId.set(comp[t], id);
                }
            } else {
                for (int t = 0; t < tail; t++) {
                    flags[comp[t]] |= NodeFlags.FILLED;
                    st.lakeId.set(comp[t], -1);
                }
            }
        }
        for (int k = 0; k < dirty.length; k++) {
            if (dirty[k] && !reused[k]) {
                st.lakeLevel[k] = Float.NaN;
                st.lakeOutlet[k] = -1;
            }
        }
    }

    /**
     * Arms (as {@link LakeShape} counts them, check 9) of the lake being classified: comp[0 .. size) marked
     * Integer.MAX_VALUE in lakeId. Conditioning reshapes the lakes it finds; a star that appears later (rim drainage) is
     * handled here: up to starFillMaxArea it becomes a filled basin, a larger one loses its shallowest arms ({@link #trimArms})
     * because filling it whole would leave a wide flat disc over a deep basin.
     */
    private int arms(ErosionState st, int size, float level) {
        int deepest = comp[0];
        for (int t = 1; t < size; t++) if (st.bedAt(comp[t]) < st.bedAt(deepest)) deepest = comp[t];
        if (shapeScratch == null) shapeScratch = new LakeShape.Scratch(lattice.size);
        return LakeShape.measure(lattice, st::bedAt, deepest, level, st.lakeId::get, Integer.MAX_VALUE, shapeScratch).shapingArms;
    }

    /**
     * Removes arms of the lake comp[0 .. size), shallowest first (deepest node below the level, then size), until at most
     * lakeMaxArms remain, with arms defined as in {@link LakeShape} (connected parts farther than half the maximum geodesic
     * distance from the deepest node), measured again after every removal. A deep side basin is kept; filled arms are the
     * shallow fringes. Removed nodes get lakeId -1 and are moved behind the kept ones; returns the kept count.
     */
    private int trimArms(ErosionState st, ErosionParameters p, int size, float level) {
        int kept = size;
        while (kept > 0) {
            int deepest = comp[0];
            for (int t = 1; t < kept; t++) if (st.bedAt(comp[t]) < st.bedAt(deepest)) deepest = comp[t];
            java.util.List<int[]> arms = LakeShape.arms(lattice, st::bedAt, deepest, level, st.lakeId::get, Integer.MAX_VALUE, shapeScratch);
            arms.removeIf(arm -> arm.length < LakeShape.MIN_ARM_NODES);
            if (arms.size() <= p.lakeMaxArms) break;
            arms.sort((a, b) -> {
                float da = level - minBed(st, a);
                float db = level - minBed(st, b);
                if (da != db) return Float.compare(da, db);
                return a.length != b.length ? Integer.compare(a.length, b.length) : Integer.compare(a[0], b[0]);
            });
            for (int a = 0; a < arms.size() - p.lakeMaxArms; a++) for (int node : arms.get(a)) st.lakeId.set(node, -1);
            int w = 0;
            for (int t = 0; t < kept; t++) {
                if (st.lakeId.get(comp[t]) == Integer.MAX_VALUE) {
                    int keep = comp[t];
                    comp[t] = comp[w];
                    comp[w++] = keep;
                }
            }
            kept = w;
        }
        return kept;
    }

    private static float minBed(ErosionState st, int[] nodes) {
        float m = Float.POSITIVE_INFINITY;
        for (int i : nodes) m = Math.min(m, st.bedAt(i));
        return m;
    }

    /** Floors only protect lakes that still exist: in the re-flooded region and its rim keep them next to lakes only. */
    private void clearFloors(ErosionState st, int regionSize, int rimSize) {
        SparseColumn floor = st.minElevation;
        if (floor == null) return;
        int[] off = lattice.offset;
        for (int pass = 0; pass < 2; pass++) {
            int size = pass == 0 ? regionSize : rimSize;
            int[] nodes = pass == 0 ? region : rim;
            for (int q = 0; q < size; q++) {
                int i = nodes[q];
                if (st.lakeId.get(i) >= 0 || !st.active(i)) continue;
                boolean nearLake = false;
                for (int k = 0; k < 8 && !nearLake; k++) nearLake = st.lakeId.get(i + off[k]) >= 0;
                if (!nearLake) floor.set(i, Float.NEGATIVE_INFINITY);
            }
        }
    }
}
