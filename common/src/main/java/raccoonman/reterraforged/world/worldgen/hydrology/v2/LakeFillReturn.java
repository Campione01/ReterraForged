package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;

import org.apache.logging.log4j.LogManager;

/**
 * Gives a lake the filled ground on its shore. The relief grows step by step, and ground that a rising lake drowns is filled up to
 * the water ({@link EpochUnpit}). The same happens to the part of a flooded basin that a drainage cut has parted from its lake
 * ({@link HydrologicalConditioner}). The water then ends at a row of lattice nodes, in front of a dry flat of its own height.
 * After the last change of the lakes such ground becomes lake bed again, at its height before erosion with the sediment laid on it.
 * Ground that stands at the water's height by itself or by erosion stays as it is. So does the level of a lake, unless its new outlet
 * lies higher: the level then rises to it, by {@link #LEVEL_TOLERANCE_BLOCKS} at most. {@link #apply} serves a full solve,
 * {@link #applyQuick} a quick one.
 */
public final class LakeFillReturn {
    /** Ground no further than this from a lake's level, in blocks, is level with the lake. */
    private static final float LEVEL_TOLERANCE_BLOCKS = 0.02f;
    /** New lake bed lies at least one step of the stored heights below the water, in blocks. */
    private static final float LEAST_DEPTH_BLOCKS = (float) StoredForm.Z_QUANTUM;

    private final ErosionState st;
    /** Null in a quick solve. A lake leaves it over its lowest node. */
    private final EpochDrainage topology;
    private final FlowRouting flow;
    private final double riverArea;
    /** The nodes of lakes, of which those that joined come last. */
    private final int[] wet;
    /** Lakes whose outflow runs over a node level with them. As bed of another lake it might lead back into the lake it drains. */
    private final Int2IntOpenHashMap outflows = new Int2IntOpenHashMap();
    private final boolean[] grown;
    /** What {@link #takeBack} needs: the nodes that joined, and the outlets of all lakes before. */
    private final ArrayList<Dry> joined = new ArrayList<>();
    private final int[] outletBefore;
    private int[] exits;
    private Deferred deferred;
    private int size;
    private static final byte REJECTED = 1, ACCEPTED = 2;
    private byte[] cuts;
    private float[] cutLevels;
    private int whole, emptied, returns;
    private double released;

    /** A node before it joined a lake, with its flags and in blocks its height, cover and sediment. {@code fades}: {@link SlopeRetreat#dry}. */
    private record Dry(int node, int lake, byte flags, float height, float cover, float sediment, boolean fades) {}

    /** Reserve for all original joins, plus the shared deferral columns only when a batch needs splitting. */
    @FunctionalInterface
    public interface QuickWorkspace {
        int FIRST_CUT = 16;
        /** Ordinary joins claimed at a time. Doubling instead could ask for more than the drainage behind it does. */
        int SHORE_STEP = 256;

        void reserve(int original, boolean isolating);

        /** The pending shores, one live traversal, and any joins it is about to make. */
        default void search(int joins, int wet, int capacity) {}
    }

    private static final QuickWorkspace UNMETERED = (original, isolating) -> {};

    // Nested splits put aside disjoint sets of lakes. Their rows share one stack and
    // their outlets and levels use the lake's own slot, independent of recursion depth.
    private static final class Deferred {
        final Dry[] rows;
        final float[] heights, levels;
        final int[] outlets;
        final boolean[] held;
        int size;

        Deferred(int original, int lakes) {
            rows = new Dry[original];
            heights = new float[original];
            levels = new float[lakes];
            outlets = new int[lakes];
            held = new boolean[lakes];
        }
    }

    private LakeFillReturn(ErosionState st, EpochDrainage topology, FlowRouting flow, double riverArea, int[] wet) {
        this.st = st;
        this.topology = topology;
        this.flow = flow;
        this.riverArea = riverArea;
        this.wet = wet;
        grown = new boolean[st.lakeCount];
        outletBefore = Arrays.copyOf(st.lakeOutlet, st.lakeCount);
    }

    /**
     * Joins filled shore to the lakes. {@code topology} holds the drainage of the present ground, with the areas in {@code flow}. If any
     * node joins, {@code drain} rebuilds it. A refusal is isolated to the lake whose new shore leaves ground without a way out.
     * {@code drain} says so by an {@link EpochDrainage.InvalidDrainage} of the calling
     * thread, never of a worker, which would close the workers that it needs once more. From {@code riverArea} on, in square blocks,
     * water is a river. {@code lakes} lends its node column. {@code report} moves the sediment of the new lake bed from the land to the
     * lakes. Returns the number of nodes that joined, 0 if no shore is filled.
     */
    static int apply(ErosionState st, EpochDrainage topology, FlowRouting flow, double riverArea, LakeEvolution lakes,
        SedimentTransport.Report report, Runnable drain) {
        if (st.lakeCount == 0) return 0;
        var pass = new LakeFillReturn(st, topology, flow, riverArea, lakes.scratchNodes());
        pass.fill();
        // A lake drains only over an outlet beside it.
        pass.takeBack(lake -> st.lakeOutlet[lake] != pass.outletBefore[lake] && !pass.besideLake(st.lakeOutlet[lake], lake));
        pass.drained(UNMETERED, joined -> drain.run());
        if (pass.joined.isEmpty() && pass.emptied == 0) return 0;
        st.lakesChanged = true;
        double sediment = -pass.released;
        for (var dry : pass.joined) sediment += dry.sediment;
        report.deposited -= sediment;
        report.lakeFill += sediment;
        if (st.epochWriteMask != null) {
            st.epochWriteMask.admitRegainedShore(pass.joined.stream().filter(Dry::fades).mapToInt(Dry::node).sorted().toArray());
        }
        return pass.joined.size();
    }

    /**
     * The same after the last cut of a quick solve. Such a solve fills the ground once, so fill may stand above a lake that has fallen
     * since. A river above the lake keeps its valley unless its own breach has split a submerged bowl.
     * No node rises, and one that comes down stays above the lake node beside it, so every node keeps a lower neighbour.
     * {@code flow} holds the areas of the present ground, less what the lakes evaporate. {@code riverArea} and {@code lakes} are those
     * of {@link #apply}, and so is {@code drain}, which also gets the number of nodes that have joined. Returns that number.
     */
    public static int applyQuick(ErosionState st, FlowRouting flow, double riverArea, LakeEvolution lakes, IntConsumer drain) {
        return applyQuick(st, flow, riverArea, lakes, UNMETERED, drain);
    }

    public static int applyQuick(ErosionState st, FlowRouting flow, double riverArea, LakeEvolution lakes,
                                 QuickWorkspace workspace, IntConsumer drain) {
        if (st.lakeCount == 0) return 0;
        var pass = new LakeFillReturn(st, null, flow, riverArea, lakes.scratchNodes());
        pass.fillQuick(workspace);
        return pass.drained(workspace, drain);
    }

    private void fillQuick(QuickWorkspace workspace) {
        collect();
        int claimed = 0;
        for (int at = 0; at < size; at++) {
            int lake = st.lakeId.get(wet[at]);
            for (int offset : st.lattice.offset) {
                int i = wet[at] + offset;
                if (!filledShore(i, lake)) continue;
                if (joined.size() == claimed) {
                    claimed += QuickWorkspace.SHORE_STEP;
                    workspace.search(claimed, 0, 0);
                }
                join(i, lake);
                st.z[i] = Math.min(st.z[i], Math.nextUp(st.z[wet[at]]));
            }
        }
    }

    /** Commit the new shore only with a verified drainage. A refused cut must not reinstate a perched remnant. */
    private int drained(QuickWorkspace workspace, IntConsumer drain) {
        reunite(workspace);
        if (joined.isEmpty() && emptied == 0) return 0;
        workspace.reserve(joined.size(), false);
        exits = new int[st.lakeCount];
        verify(workspace, drain, 0, st.lakeCount);
        if (whole + emptied > 0 && Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
            System.err.println("RTF_CUT_LAKES whole=" + whole + " drained=" + emptied + " returning=" + returns);
        }
        return joined.size();
    }

    // A failed rebuild can have moved even an unrelated outlet. Restore the proposed exits before
    // isolating the refusal. Successful batches need just one rebuild, including on the Quick path.
    private void verify(QuickWorkspace workspace, IntConsumer drain, int first, int limit) {
        System.arraycopy(st.lakeOutlet, 0, exits, 0, exits.length);
        boolean changed = st.lakesChanged;
        try {
            drain.accept(joined.size());
        } catch (EpochDrainage.InvalidDrainage refused) {
            for (int lake = 0; lake < exits.length; lake++) leaveOver(lake, exits[lake]);
            st.lakesChanged = changed;
            int low = limit, high = -1;
            for (var dry : joined) if (dry.lake >= first && dry.lake < limit) {
                low = Math.min(low, dry.lake);
                high = Math.max(high, dry.lake);
            }
            if (high < 0) throw refused;
            if (low != high) {
                if (deferred == null) {
                    workspace.reserve(joined.size(), true);
                    deferred = new Deferred(joined.size(), st.lakeCount);
                }
                isolate(workspace, drain, low, high);
                return;
            }
            LogManager.getLogger("ReTerraForged").warn("REALISTIC hydrology: shore of lake {} refused: {}", high, refused.getMessage());
            int owner = high;
            if (cuts != null && cuts[owner] == ACCEPTED) {
                empty(owner);
                whole--;
            } else takeBack(lake -> lake == owner);
            drain.accept(joined.size());
        }
    }

    // Keep verified lakes in place. Only the second half of a refused batch is put aside,
    // with its exact Quick grades and any changed spill levels, until the first half drains.
    private void isolate(QuickWorkspace workspace, IntConsumer drain, int low, int high) {
        int middle = low + (high - low) / 2;
        int start = deferred.size;
        for (var dry : joined) if (dry.lake > middle && dry.lake <= high) {
            deferred.rows[deferred.size] = dry;
            deferred.heights[deferred.size++] = st.z[dry.node];
            deferred.held[dry.lake] = true;
        }
        for (int lake = middle + 1; lake <= high; lake++) if (deferred.held[lake]) {
            deferred.outlets[lake] = exits[lake];
            deferred.levels[lake] = st.lakeLevel[lake];
            if (cuts != null && cuts[lake] != 0) st.lakeLevel[lake] = cutLevels[lake];
        }
        takeBack(lake -> lake > middle && lake <= high && deferred.held[lake]);
        verify(workspace, drain, low, middle + 1);
        for (int lake = middle + 1; lake <= high; lake++) if (deferred.held[lake]) {
            leaveOver(lake, deferred.outlets[lake]);
            st.lakeLevel[lake] = deferred.levels[lake];
            deferred.held[lake] = false;
        }
        for (int i = start; i < deferred.size; i++) {
            var dry = deferred.rows[i];
            deferred.rows[i] = null;
            attach(dry);
            st.z[dry.node] = deferred.heights[i];
        }
        deferred.size = start;
        verify(workspace, drain, middle + 1, high + 1);
    }

    private void collect() {
        for (int i = st.lakeId.next(0); i < st.lattice.size; i = st.lakeId.next(i + 1)) wet[size++] = i;
    }

    private void fill() {
        collect();
        for (int lake = 0; lake < st.lakeCount; lake++) {
            for (int i = st.lakeOutlet[lake]; levelLand(i, lake); i = topology.receiver(i)) outflows.addTo(i, 1);
        }
        int at = 0;
        do {
            for (; at < size; at++) {
                int lake = st.lakeId.get(wet[at]);
                for (int offset : st.lattice.offset) {
                    int i = wet[at] + offset;
                    if (filledShore(i, lake) && outflows.get(i) == 0) join(i, lake);
                }
            }
            for (int lake = 0; lake < st.lakeCount; lake++) moveOutlet(lake);
        } while (at < size);
    }

    /** Gives these lakes the shore and the outlet back that they had before this pass. A refused drainage may have moved any outlet. */
    private void takeBack(IntPredicate lakes) {
        boolean[] back = new boolean[grown.length];
        for (int lake = 0; lake < back.length; lake++) back[lake] = lakes.test(lake);
        joined.removeIf(dry -> {
            if (!back[dry.lake]) return false;
            if (dry.sediment > 0f) {
                st.deposited.set(dry.node, dry.sediment);
                st.lakeBedFill.set(dry.node, 0f);
            }
            if (st.alluvium != null) st.alluvium[dry.node] = dry.cover;
            st.z[dry.node] = dry.height;
            st.lakeId.set(dry.node, -1);
            st.flags[dry.node] = dry.flags;
            return true;
        });
        for (int lake = 0; lake < back.length; lake++) if (back[lake]) leaveOver(lake, outletBefore[lake]);
    }

    /** Registers this node as the outlet of the lake. Two lakes may share one. */
    private void leaveOver(int lake, int outlet) {
        int old = st.lakeOutlet[lake];
        if (outlet == old) return;
        st.lakeOutlet[lake] = outlet;
        if (old >= 0 && Arrays.stream(st.lakeOutlet, 0, st.lakeCount).noneMatch(node -> node == old)) st.flags[old] &= ~NodeFlags.LAKE_OUTLET;
        if (outlet >= 0 && st.active(outlet)) st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
    }

    /**
     * A lake that has grown leaves where its level outflow touches it last, else that river would run along its own lake. If the
     * outflow begins on fill, the lake reaches to the end of it. The way to the new outlet is shore like any other. If another river
     * has joined the outflow on ground that stays dry, it would run along the lake without it: then the outlet stays above that place.
     * Beside another lake there is no outlet either, or the river between the two would have no ground of its own. An outlet always
     * touches its lake. The node behind an old one does so only once that has joined.
     */
    private void moveOutlet(int lake) {
        while (true) {
            int old = st.lakeOutlet[lake], outlet = -1;
            boolean joins = joinsBehindOutflow(old, lake);
            if (!joins && !(grown[lake] && levelLand(old, lake))) return;
            int from = old, next = topology.receiver(old);
            double other = flow.area[old] - lakeArea(old, lake);
            for (int i = next; levelLand(i, lake) && (st.flags[i] & NodeFlags.LAKE_OUTLET) == 0; i = topology.receiver(i)) {
                if (joinsBehindOutflow(from, lake)) other = 0;
                else if (other >= riverArea) break;
                other += flow.area[i] - flow.area[from];
                from = i;
                if ((i == next && joins || besideLake(i, lake)) && !besideAnother(i, lake)) outlet = i;
            }
            if (outlet < 0) return;
            leaveOver(lake, outlet);
            for (int i = old; i != outlet; i = topology.receiver(i)) {
                boolean shore = joinsBehindOutflow(i, lake);
                outflows.addTo(i, -1);
                if (shore) join(i, lake);
            }
        }
    }

    /** Whether this node of the outflow becomes lake bed when the lake leaves further down: no other lake needs it to drain. */
    private boolean joinsBehindOutflow(int node, int lake) {
        return filledShore(node, lake) && besideLake(node, lake) && outflows.get(node) == 1;
    }

    /** The area that reaches this outlet through its lake. */
    private double lakeArea(int outlet, int lake) {
        double area = 0;
        for (int offset : st.lattice.offset) {
            int beside = outlet + offset;
            if (st.lakeId.get(beside) == lake && topology.receiver(beside) == outlet) area += flow.area[beside];
        }
        return area;
    }

    private boolean levelLand(int node, int lake) {
        return node >= 0 && st.active(node) && st.lakeId.get(node) < 0
            && Math.abs(st.z[node] - st.lakeLevel[lake]) <= LEVEL_TOLERANCE_BLOCKS;
    }

    /** Whether this node lies as high as the lake, in a quick solve also higher. */
    private boolean atWater(int node, int lake) {
        if (topology != null) return levelLand(node, lake);
        float level = st.lakeLevel[lake];
        return st.active(node) && st.lakeId.get(node) < 0 && st.z[node] >= level - LEVEL_TOLERANCE_BLOCKS && !riverAbove(node, level);
    }

    private boolean riverAbove(int node, float level) {
        return st.active(node) && flow.area[node] >= riverArea && st.z[node] > level + LEVEL_TOLERANCE_BLOCKS;
    }

    private boolean besideLake(int node, int lake) {
        for (int offset : st.lattice.offset) {
            if (st.lakeId.get(node + offset) == lake) return true;
        }
        return false;
    }

    private boolean besideAnother(int node, int lake) {
        for (int offset : st.lattice.offset) {
            int other = st.lakeId.get(node + offset);
            if (other >= 0 && other != lake) return true;
        }
        return false;
    }

    private float sedimentAt(int node) { return st.deposited == null || st.lakeBedFill == null ? 0f : st.deposited.get(node); }

    /**
     * Whether only fill keeps this node beside the lake dry. A node beside lower dry ground or another lake is a rim and stays, in a
     * quick solve also one beside a river above the lake.
     */
    private boolean filledShore(int node, int lake) {
        float level = st.lakeLevel[lake];
        if (!atWater(node, lake) || !(st.bedAt(node) + sedimentAt(node) <= level - LEAST_DEPTH_BLOCKS)) return false;
        return rimHolds(node, lake, topology == null);
    }

    private boolean rimHolds(int node, int lake, boolean keepRiver) {
        float level = st.lakeLevel[lake];
        for (int offset : st.lattice.offset) {
            int beside = node + offset, other = st.lakeId.get(beside);
            if (other >= 0 ? other != lake : st.z[beside] < level - LEVEL_TOLERANCE_BLOCKS
                || keepRiver && riverAbove(beside, level)) return false;
        }
        return true;
    }

    /**
     * A flat outlet shared with another lake can cross a depression below the water on both banks.
     * It must still carry the incoming water, but it need not carry it as a dry strip across a lake.
     * Keep the normal outlet rules until there is an actual piece of drowned ground behind the route.
     */
    private void reunite(QuickWorkspace workspace) {
        // Link the original shores backwards so each search still visits them in wet order.
        // New joins append to wet and cannot become seeds for the next lake.
        int[] first = null, next = null;
        for (int at = size - 1; at >= 0; at--) {
            int from = wet[at], lake = st.lakeId.get(from);
            if (lake < 0) continue;
            for (int offset : st.lattice.offset) {
                int i = from + offset;
                if (!nearCut(i, lake)) continue;
                if (first == null) {
                    workspace.search(joined.size(), size, 0);
                    first = new int[st.lakeCount];
                    Arrays.fill(first, -1);
                    next = new int[size];
                    cuts = new byte[st.lakeCount];
                    cutLevels = Arrays.copyOf(st.lakeLevel, st.lakeCount);
                }
                next[at] = first[lake];
                first[lake] = at;
                break;
            }
        }
        if (first == null) return;
        for (int lake = 0; lake < first.length; lake++) if (first[lake] >= 0) {
            workspace.search(joined.size(), next.length, QuickWorkspace.FIRST_CUT);
            cuts[lake] = new Cut(lake, workspace, next.length).finish(first[lake], next) ? ACCEPTED : REJECTED;
        }
    }

    private boolean nearCut(int i, int lake) {
        return st.lakeId.get(i) < 0 && st.active(i) && (topology != null ? outflows.get(i) > 0 : besideCut(i, lake));
    }

    // Quick also leaves one row of dry bank on the lake side of a river above its water.
    private boolean besideCut(int i, int lake) {
        float level = st.lakeLevel[lake];
        if (st.bedAt(i) + sedimentAt(i) > level - LEAST_DEPTH_BLOCKS) return false;
        if (cutRiver(i, level)) return true;
        for (int offset : st.lattice.offset) if (cutRiver(i + offset, level)) return true;
        return false;
    }

    private boolean cutRiver(int i, float level) {
        return (st.flags[i] & (NodeFlags.FILLED | NodeFlags.BREACHED)) != 0 && riverAbove(i, level);
    }

    private boolean submerged(int node, int lake) {
        float level = st.lakeLevel[lake];
        if (!st.active(node) || st.lakeId.get(node) >= 0 || st.bedAt(node) + sedimentAt(node) > level - LEAST_DEPTH_BLOCKS) return false;
        if (topology == null) {
            if (st.z[node] < level - LEVEL_TOLERANCE_BLOCKS || riverAbove(node, level) && !cutRiver(node, level)) return false;
        } else if (!levelLand(node, lake)) return false;
        return rimHolds(node, lake, false);
    }

    private final class Cut {
        final int lake;
        final QuickWorkspace workspace;
        final int shores;
        int capacity = QuickWorkspace.FIRST_CUT;
        final IntOpenHashSet members = new IntOpenHashSet(capacity);
        final IntArrayList nodes = new IntArrayList(capacity);
        final IntArrayList parents = topology == null ? new IntArrayList(capacity) : null;

        Cut(int lake, QuickWorkspace workspace, int shores) {
            this.lake = lake;
            this.workspace = workspace;
            this.shores = shores;
        }

        void add(int node, int from) {
            if (nodes.size() == capacity) {
                if (members.contains(node)) return;
                capacity *= 2;
                workspace.search(joined.size(), shores, capacity);
                members.ensureCapacity(capacity);
                nodes.ensureCapacity(capacity);
                if (parents != null) parents.ensureCapacity(capacity);
            }
            if (!members.add(node)) return;
            nodes.add(node);
            if (parents != null) parents.add(from);
        }

        boolean finish(int head, int[] nextShore) {
            // Earlier lakes may have taken a seed or reached its rim. Build membership, the
            // traversal and the Quick parents together against the present owners.
            for (int k = head; k >= 0; k = nextShore[k]) {
                int from = wet[k];
                if (st.lakeId.get(from) != lake) continue;
                for (int offset : st.lattice.offset) {
                    int i = from + offset;
                    if (nearCut(i, lake) && submerged(i, lake)) add(i, from);
                }
            }
            boolean river = false, behind = false;
            for (int j = 0; j < nodes.size(); j++) {
                int i = nodes.getInt(j);
                if (topology == null ? cutRiver(i, st.lakeLevel[lake]) : outflows.get(i) > 0) river = true;
                else if (!besideLake(i, lake) && (st.flags[i] & NodeFlags.FILLED) != 0) behind = true;
                for (int offset : st.lattice.offset) {
                    int next = i + offset;
                    if (!members.contains(next) && submerged(next, lake)) add(next, i);
                }
            }
            if (!river || !behind) return false;
            int exit = exit();
            if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) {
                DiagnosticLine.print("RTF_CUT_LAKE lake=", lake + 1, " nodes=", nodes.size(), " from=", st.lakeOutlet[lake],
                    " exit=", exit, " level=", st.lakeLevel[lake]);
            }
            if (exit < 0) {
                empty(lake);
                return false;
            }
            if (exit != st.lakeOutlet[lake]) {
                leaveOver(lake, exit);
                st.lakeLevel[lake] = topology.spill(exit);
            }
            workspace.search(joined.size() + nodes.size(), shores, capacity);
            for (int j = 0; j < nodes.size(); j++) {
                int i = nodes.getInt(j);
                join(i, lake);
                if (topology == null) st.z[i] = Math.min(st.z[i], Math.nextUp(st.z[parents.getInt(j)]));
            }
            whole++;
            return true;
        }

        // The first dry step after the submerged run must drain without the new lake.
        // An entering lake keeps its own outlet and cannot be made to drain uphill.
        int exit() {
            int old = st.lakeOutlet[lake], exit = old;
            while (exit >= 0 && members.contains(exit)) exit = flow.receiver[exit];
            if (exit < 0 || !st.active(exit) || st.lakeId.get(exit) >= 0) return -1;
            for (int i = exit; i >= 0 && st.active(i); i = flow.receiver[i]) {
                if (members.contains(i) || st.lakeId.get(i) == lake) {
                    returns++;
                    return -1;
                }
            }
            float level = st.lakeLevel[lake];
            if (exit != old) {
                if (topology == null || besideAnother(exit, lake)) return -1;
                level = topology.spill(exit);
                if (Math.abs(level - st.lakeLevel[lake]) > LEVEL_TOLERANCE_BLOCKS) return -1;
                for (int at = 0; at < size; at++) {
                    int node = wet[at];
                    if (st.lakeId.get(node) == lake && st.groundAt(node) > level) return -1;
                }
            }
            for (int other = 0; other < st.lakeCount; other++) {
                if (other == lake || st.lakeOutlet[other] < 0) continue;
                int outlet = st.lakeOutlet[other];
                if (members.contains(outlet)) return -1;
                if (st.lakeLevel[other] >= level) continue;
                for (int i = outlet; i >= 0 && st.active(i) && st.lakeId.get(i) < 0; i = flow.receiver[i]) {
                    if (members.contains(i)) return -1;
                }
            }
            return exit;
        }
    }

    /** Keep the drainage surface, return the sediment to land and retire the lake id as in LakeEvolution. */
    private void empty(int lake) {
        takeBack(id -> id == lake);
        for (int i = st.lakeId.next(0); i < st.lattice.size; i = st.lakeId.next(i + 1)) {
            if (st.lakeId.get(i) != lake) continue;
            if (st.lakeBedFill != null && st.deposited != null) {
                float laid = st.lakeBedFill.get(i);
                st.deposited.set(i, laid);
                st.lakeBedFill.set(i, 0f);
                released += laid;
            }
            st.lakeId.set(i, -1);
            st.releaseSubmergedBed(i);
            st.flags[i] = (byte) ((st.flags[i] & ~NodeFlags.LAKE) | NodeFlags.FILLED);
            if (st.alluvium != null) st.alluvium[i] = Math.max(0f, st.z[i] - st.bedAt(i));
        }
        int old = st.lakeOutlet[lake];
        st.lakeOutlet[lake] = -1;
        st.lakeLevel[lake] = Float.NaN;
        if (old >= 0 && Arrays.stream(st.lakeOutlet, 0, st.lakeCount).noneMatch(i -> i == old)) st.flags[old] &= ~NodeFlags.LAKE_OUTLET;
        st.lakesChanged = true;
        emptied++;
    }

    private void join(int node, int lake) {
        attach(new Dry(node, lake, st.flags[node], st.z[node], st.alluvium == null ? 0f : st.alluvium[node], sedimentAt(node),
            SlopeRetreat.dry(st, node)));
        wet[size++] = node;
    }

    private void attach(Dry dry) {
        joined.add(dry);
        int node = dry.node;
        if (dry.sediment > 0f) {
            st.lakeBedFill.set(node, dry.sediment);
            st.deposited.set(node, 0f);
        }
        if (st.alluvium != null) st.alluvium[node] = 0f;
        st.lakeId.set(node, dry.lake);
        st.flags[node] = (byte) ((st.flags[node] & ~(NodeFlags.FILLED | NodeFlags.FLOODPLAIN)) | NodeFlags.LAKE);
        grown[dry.lake] = true;
    }
}
