package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;

/**
 * A brook begins at the ground of its source. The erosion cuts every drainage path along its whole length, also where no river
 * runs, and the first river node lay in the middle of that slot. A channel has next to no depth at its head and deepens downstream.
 * The ground beside is the measure, so a valley keeps its depth.
 */
public final class SourceGround {
    private static final String PART = "source-ground";
    /** Depth of the slot at the source, in blocks. The water stands one freeboard lower. */
    static final double HEAD = 0.5;
    // Blocks of depth for each block downstream: on a plain, and more for each unit of slope.
    private static final double PLAIN = 0.06, SLOPE = 0.4;
    // Towards a join or a lake the lift ends within four blocks for each of its own.
    private static final double RETURN = 0.25;
    // A neighbour cut this much deeper than the others lies in a slot of its own and is no bank.
    private static final double BESIDE = 2;
    private static final double LEAST = 0.25;
    // Rise per dry link upstream of a lifted bed, in blocks.
    private static final float DRY_RISE = 0.01f;
    // A hollow this much lower than the ground of the source, this many blocks up the path at most, with this share of its water.
    private static final double BEHIND = 2, NEAR = 300, WATER = 0.4;

    private final ErosionState state;
    private final FlowRouting flow;
    private final Lattice grid;
    private final float[] ground;
    private final BitSet river;
    private final double[] change = new double[8];
    private final IntArrayList open = new IntArrayList();
    // The lowest near place that the last call of open met, and how many sources have moved to one.
    private int hollow, moved;

    private SourceGround(float[] ground, ErosionState state, FlowRouting flow, BitSet river) {
        this.state = state;
        this.flow = flow;
        this.river = river;
        grid = state.lattice;
        this.ground = ground;
    }

    /**
     * Lifts the beds below the sources, and the dry paths that drain into them. Call it once, after the last erosion and
     * {@link ChannelStarts#prepare}. Flow, areas and flags stay. No bed rises downstream and no place upstream loses its way out.
     *
     * @return the river nodes lifted; 0 where the starts are off or no source lies in a slot
     */
    public static int lift(HydrologyInput in, ErosionState state, FlowRouting flow) {
        if (state.starts == null) return 0;
        BitSet river = state.starts.nodes();
        if (river.isEmpty()) return 0;
        var rule = new SourceGround(in.baseElevation, state, flow, river);
        rule.gather(in.control, river);
        int count = river.cardinality();
        var lease = in.control.riverLease();
        long bytes = 8192 + 64L * count;
        lease.reserveRequired(PART, bytes);
        try {
            return rule.lift(count, in.control);
        } finally {
            lease.releaseReserved(PART, bytes);
        }
    }

    /** Reconsider the new heads after a diversion without lifting the settled beds a second time. */
    static void gather(float[] ground, ErosionState state, FlowRouting flow, SolveControl control, BitSet drainage) {
        new SourceGround(ground, state, flow, state.starts.nodes()).gather(control, drainage);
    }

    /**
     * Where a drainage path cuts through a rise, the water gathers in the hollow behind it. A source in the middle of such a cut
     * moves back into the hollow if that is near and already has a good part of the water.
     */
    private void gather(SolveControl control, BitSet drainage) {
        var sources = new IntArrayList();
        for (int node = drainage.nextSetBit(0); node >= 0; node = drainage.nextSetBit(node + 1)) {
            if (!river.get(node)) continue;
            if (!NodeFlags.fixed(state.flags[node]) && flow.receiver[node] >= 0 && source(node) && !held(node)) sources.add(node);
        }
        for (int k = 0; k < sources.size(); k++) {
            control.check();
            int node = sources.getInt(k);
            double want = beside(node) - HEAD;
            if (want < state.z[node] + BEHIND) continue;
            hollow = -1;
            open(node, want);
            if (hollow < 0 || want - Math.max(state.z[hollow], beside(hollow)) < BEHIND) continue;
            for (int at = hollow; at != node; at = flow.receiver[at]) river.set(at);
            moved++;
        }
    }

    private boolean source(int node) {
        for (int offset : grid.offset) if (river.get(node + offset) && flow.receiver[node + offset] == node) return false;
        return true;
    }

    /** Whether a river from here to the source is short, has water and crosses no other one. */
    private boolean near(int from, int source) {
        if (flow.area[from] < WATER * flow.area[source] || held(from)) return false;
        double way = 0;
        for (int at = from; at != source; at = flow.receiver[at]) {
            int direction = flow.direction[at];
            way += grid.distance[direction];
            if (way > NEAR) return false;
            if ((direction & 1) == 0) continue;
            int a = at + grid.offset[direction + 1 & 7], b = at + grid.offset[direction - 1 & 7];
            if (river.get(a) && flow.receiver[a] == b || river.get(b) && flow.receiver[b] == a) return false;
        }
        return true;
    }

    private int lift(int count, SolveControl control) {
        var place = new Int2IntOpenHashMap(count);
        place.defaultReturnValue(-1);
        int[] nodes = new int[count];
        int n = 0;
        for (int q = flow.stackSize - 1; q >= 0; q--) {
            if ((q & 65535) == 0) control.check();
            int node = flow.stack[q];
            if (!river.get(node) || NodeFlags.fixed(state.flags[node])) continue;
            place.put(node, n);
            nodes[n++] = node;
        }
        // Depth of the slot that a river may have here, the greatest of its branches. Infinite below a lake or ice.
        float[] depth = new float[n], limit = new float[n], top = new float[n], raise = new float[n];
        Arrays.fill(limit, Float.POSITIVE_INFINITY);
        // Down from the sources: how high each bed can lie.
        for (int k = 0; k < n; k++) {
            int node = nodes[k];
            if (depth[k] == 0) depth[k] = (float) HEAD;
            if (held(node)) depth[k] = Float.POSITIVE_INFINITY;
            double level = state.z[node];
            if (depth[k] < Float.POSITIVE_INFINITY) {
                double want = Math.min(beside(node) - depth[k], limit[k]);
                if (want >= level + LEAST) want = open(node, want);
                if (want >= level + LEAST) level = want;
            }
            top[k] = (float) level;
            int next = place.get(flow.receiver[node]);
            if (next < 0) continue;
            // A planed belt routes again. Even an uncut brook needs a lower neighbour,
            // so leave one float step below every incoming bed when lifting its receiver.
            limit[next] = Math.min(limit[next], Math.nextDown(top[k]));
            double span = grid.distance[flow.direction[node]];
            // The slope of the land. On the cut ground the slot itself would pass for a steep place.
            double grown = depth[k] + (PLAIN + SLOPE * ChannelStarts.slope(ground, grid, node)) * span;
            depth[next] = Math.max(depth[next], (float) grown);
        }
        // Back up from the mouths: the lift begins gently.
        int lifted = 0;
        for (int k = n - 1; k >= 0; k--) {
            int node = nodes[k], receiver = flow.receiver[node], next = place.get(receiver);
            double before = next < 0 ? 0 : raise[next];
            double most = before + RETURN * grid.distance[flow.direction[node]];
            float level = (float) Math.min(top[k], state.z[node] + most);
            // The forward limit put a raised receiver strictly below top[k].
            if (next >= 0 && raise[next] > 0) level = Math.max(level, Math.nextUp(state.z[receiver]));
            if (level <= state.z[node]) continue;
            raise[k] = level - state.z[node];
            state.z[node] = level;
            lifted++;
            fill(node);
        }
        if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) report(nodes, raise, n, lifted);
        return lifted;
    }

    private void report(int[] nodes, float[] raise, int n, int lifted) {
        int sources = 0, begun = 0;
        float most = 0;
        for (int k = 0; k < n; k++) {
            most = Math.max(most, raise[k]);
            if (!source(nodes[k])) continue;
            sources++;
            if (raise[k] > 0) begun++;
        }
        System.err.println("RTF_SOURCES sources=" + sources + " moved=" + moved + " lifted=" + begun + " nodes=" + lifted + " most=" + most);
    }

    private boolean held(int node) {
        if ((state.flags[node] & NodeFlags.LAKE_OUTLET) != 0) return true;
        for (int offset : grid.offset) {
            int donor = node + offset;
            if (flow.receiver[donor] == node && ((state.flags[donor] & NodeFlags.LAKE) != 0
                || state.glaciers != null && state.glaciers.underneath(donor))) return true;
        }
        return state.glaciers != null && state.glaciers.underneath(node);
    }

    /** Height that the node has if it is cut like the dry ground round it, and not above the bank on either side. */
    private double beside(int node) {
        int n = 0;
        for (int offset : grid.offset) {
            int i = node + offset;
            if (state.active(i) && !NodeFlags.fixed(state.flags[i]) && !river.get(i)) change[n++] = state.z[i] - (double) ground[i];
        }
        if (n < 3) return Double.NEGATIVE_INFINITY;
        Arrays.sort(change, 0, n);
        double usual = (n & 1) == 1 ? change[n / 2] : 0.5 * (change[n / 2 - 1] + change[n / 2]);
        double level = ground[node] + usual;
        for (int turn = -2; turn <= 2; turn += 4) {
            int i = node + grid.offset[flow.direction[node] + turn & 7];
            if (state.active(i) && !NodeFlags.fixed(state.flags[i]) && !river.get(i)
                && state.z[i] - (double) ground[i] >= usual - BESIDE) level = Math.min(level, state.z[i]);
        }
        return level;
    }

    /** The level up to which every dry place that drains through the node still finds its way out. */
    private double open(int node, double want) {
        open.clear();
        open.add(node);
        // Follow the same rising line as fill, even where the ground already stands
        // above the bed. Each stack entry holds the node and its proposed height.
        open.add(Float.floatToRawIntBits((float) want));
        while (!open.isEmpty()) {
            float least = Float.intBitsToFloat(open.popInt()) + DRY_RISE;
            int at = open.popInt();
            for (int offset : grid.offset) {
                int donor = at + offset;
                if (flow.receiver[donor] != at || river.get(donor) || state.z[donor] >= least) continue;
                if ((state.flags[donor] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET)) != 0) {
                    // The sill can be several dry links above the first river node.
                    // Leave room for every rise, rounding towards the lower bed.
                    float ceiling = state.z[donor];
                    for (int i = donor; i != node; i = flow.receiver[i]) ceiling = Math.nextDown(ceiling - DRY_RISE);
                    want = Math.min(want, ceiling);
                    continue;
                }
                double land = Math.max(state.z[donor], beside(donor));
                if (land < want) {
                    want = land;
                    if (near(donor, node)) hollow = donor;
                }
                open.add(donor);
                open.add(Float.floatToRawIntBits(least));
            }
        }
        return want;
    }

    /** No river runs in the path above the bed. Its slot ends where it would lie under the water. */
    private void fill(int node) {
        open.clear();
        open.add(node);
        while (!open.isEmpty()) {
            int at = open.popInt();
            for (int offset : grid.offset) {
                int donor = at + offset;
                if (flow.receiver[donor] != at || river.get(donor) || NodeFlags.fixed(state.flags[donor])) continue;
                float least = state.z[at] + DRY_RISE;
                if (state.z[donor] >= least) continue;
                state.z[donor] = least;
                open.add(donor);
            }
        }
    }
}
