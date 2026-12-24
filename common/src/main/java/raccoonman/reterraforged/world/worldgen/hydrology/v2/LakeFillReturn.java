package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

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
    private int size;

    /** A node before it joined a lake, with its flags and in blocks its height, cover and sediment. {@code fades}: {@link SlopeRetreat#dry}. */
    private record Dry(int node, int lake, byte flags, float height, float cover, float sediment, boolean fades) {}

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
     * node joins, {@code drain} rebuilds it. Should the new shores leave ground without a way out, all lakes get their old ones back: a
     * landmass is never lost because of a shore. {@code drain} says so by an {@link EpochDrainage.InvalidDrainage} of the calling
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
        if (pass.drained(joined -> drain.run()) == 0) return 0;
        st.lakesChanged = true;
        double sediment = 0;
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
     * since. It comes down to the water, but not where a river runs above the lake: that ground is the floor of the river's valley.
     * No node rises, and one that comes down stays above the lake node beside it, so every node keeps a lower neighbour.
     * {@code flow} holds the areas of the present ground, less what the lakes evaporate. {@code riverArea} and {@code lakes} are those
     * of {@link #apply}, and so is {@code drain}, which also gets the number of nodes that have joined. Returns that number.
     */
    public static int applyQuick(ErosionState st, FlowRouting flow, double riverArea, LakeEvolution lakes, IntConsumer drain) {
        if (st.lakeCount == 0) return 0;
        var pass = new LakeFillReturn(st, null, flow, riverArea, lakes.scratchNodes());
        pass.fillQuick();
        return pass.drained(drain);
    }

    private void fillQuick() {
        collect();
        for (int at = 0; at < size; at++) {
            int lake = st.lakeId.get(wet[at]);
            for (int offset : st.lattice.offset) {
                int i = wet[at] + offset;
                if (!filledShore(i, lake)) continue;
                join(i, lake);
                st.z[i] = Math.min(st.z[i], Math.nextUp(st.z[wet[at]]));
            }
        }
    }

    /** Drains the new shores and returns how many nodes joined, 0 if the ground has no way out with them and stays dry. */
    private int drained(IntConsumer drain) {
        if (joined.isEmpty()) return 0;
        try {
            drain.accept(joined.size());
        } catch (EpochDrainage.InvalidDrainage refused) {
            LogManager.getLogger("ReTerraForged").warn("REALISTIC hydrology: the filled lake shores of a landmass stay dry: {}", refused.getMessage());
            takeBack(lake -> true);
            drain.accept(0);
        }
        return joined.size();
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
        if (Arrays.stream(st.lakeOutlet, 0, st.lakeCount).noneMatch(node -> node == old)) st.flags[old] &= ~NodeFlags.LAKE_OUTLET;
        if (st.active(outlet)) st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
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
        for (int offset : st.lattice.offset) {
            int beside = node + offset, other = st.lakeId.get(beside);
            if (other >= 0 ? other != lake : st.z[beside] < level - LEVEL_TOLERANCE_BLOCKS
                || topology == null && riverAbove(beside, level)) return false;
        }
        return true;
    }

    private void join(int node, int lake) {
        float laid = sedimentAt(node);
        joined.add(new Dry(node, lake, st.flags[node], st.z[node], st.alluvium == null ? 0f : st.alluvium[node], laid,
            SlopeRetreat.dry(st, node)));
        if (laid > 0f) {
            st.lakeBedFill.set(node, laid);
            st.deposited.set(node, 0f);
        }
        if (st.alluvium != null) st.alluvium[node] = 0f;
        st.lakeId.set(node, lake);
        st.flags[node] = (byte) ((st.flags[node] & ~(NodeFlags.FILLED | NodeFlags.FLOODPLAIN)) | NodeFlags.LAKE);
        grown[lake] = true;
        wet[size++] = node;
    }
}
