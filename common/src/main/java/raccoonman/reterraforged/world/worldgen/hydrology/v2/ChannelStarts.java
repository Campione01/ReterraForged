package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/** The visible drainage tree after routing. No part of the erosion reads this mask. */
public final class ChannelStarts {
    private static final double MIN_AREA = 90_000, INDEX = 600_000, TRUNK = 650_000;
    private final BitSet marked;
    private final double density;
    private final double originX, originZ;
    private final float[] base, rock;
    private final Environment environment;
    boolean leased;

    /** Terrain IDs use the frozen Drivers table. Only the preparation coordinator samples a site. */
    public interface Climate {
        int terrain(int x, int z);
        boolean snow(int x, int z);
    }

    record Environment(double density, Climate climate, NativeStrata strata) {}

    public static void configure(ChannelNetwork.Parameters network, double density, Climate climate, NativeStrata.Input strata) {
        network.sources = new Environment(density, climate, strata == null ? null : new NativeStrata(strata));
    }

    private ChannelStarts(HydrologyInput in, boolean draw) {
        environment = in.network.sources;
        density = environment == null ? Round6Contracts.Settings.defaults().channelAreaThreshold() / in.network.areaChannel
            : environment.density;
        originX = in.originX;
        originZ = in.originZ;
        base = in.baseElevation;
        rock = in.erodibility;
        marked = new BitSet(draw ? in.width * in.height : 0);
    }

    public static void prepare(HydrologyInput in, ErosionState state, FlowRouting flow) {
        prepare(in, state, flow, false);
    }

    public static void prepare(HydrologyInput in, ErosionState state, FlowRouting flow, boolean pruneDrySinks) {
        if (!RiverPieces.STARTS.on()) return;
        if (state.starts == null) state.starts = new ChannelStarts(in, true);
        // The first selection identifies channels. A diverted reach may lose its last channel donor.
        do {
            state.starts.rebuild(state, flow, in.control, pruneDrySinks, null);
        } while (ChannelCrossings.join(state, flow, state.starts.marked, in.control));
    }

    void reroute(ErosionState state, FlowRouting flow, SolveControl control, BitSet drainage) {
        rebuild(state, flow, control, false, drainage);
        SourceGround.gather(base, state, flow, control, drainage);
    }

    private void rebuild(ErosionState state, FlowRouting flow, SolveControl control, boolean pruneDrySinks, BitSet drainage) {
        if (drainage == null) marked.clear();
        else marked.andNot(drainage);
        if (state.glaciers != null) state.glaciers.emerge(state, flow, marked);
        for (int i = flow.stackSize - 1; i >= 0; i--) {
            if ((i & 65535) == 0) control.check();
            int node = flow.stack[i], next = flow.receiver[node];
            if (next < 0) {
                if (pruneDrySinks && marked.get(node)) prune(state, flow, i, control);
                continue;
            }
            if (NodeFlags.fixed(state.flags[node])) continue;
            if (!marked.get(node)) {
                if (drainage != null && !drainage.get(node)) continue;
                double area = flow.area[node];
                if (area < MIN_AREA / density || area < trunk() && area < threshold(state, node)) continue;
                if (state.glaciers != null && state.glaciers.underneath(node)) continue;
                marked.set(node);
            }
            if (!NodeFlags.fixed(state.flags[next])) marked.set(next);
        }
    }

    /** The reverse walk has marked every non-fixed receiver of every marked donor.
     * Only a marked dry outlet can break that chain. Its tree ends at the next outlet. */
    private void prune(ErosionState state, FlowRouting flow, int first, SolveControl control) {
        drop(flow.stack[first]);
        for (int q = first + 1; q < flow.stackSize; q++) {
            if ((q & 65535) == 0) control.check();
            int node = flow.stack[q], next = flow.receiver[node];
            if (next < 0) break;
            if (marked.get(node) && !NodeFlags.fixed(state.flags[next]) && !marked.get(next)) drop(node);
        }
    }

    int count() { return marked.cardinality(); }

    /** Without a separate river grant, the material handed back to the graph includes this mask. */
    long heldBytes(HeapRegions regions) {
        return leased ? 0L : regions.bytes(SolverColumns.bytes(marked));
    }

    /** Creek terrain is available independently of the channel-start switch. */
    public static ChannelStarts forCreeks(HydrologyInput in, ErosionState state) {
        return state.starts != null ? state.starts : new ChannelStarts(in, false);
    }

    public static double donorArea(ChannelNetwork net, ChannelNetwork.Stream channel) {
        return (channel.sourceArea > 0 ? channel.sourceArea : net.params.areaChannel) / 8.0;
    }

    public boolean drawn(int node) { return marked.get(node); }

    /** The marks themselves. Only {@link SourceGround} adds to them. */
    BitSet nodes() { return marked; }

    public void drop(int node) { marked.clear(node); }

    double trunk() { return TRUNK / density; }

    static boolean eligible(ErosionState state, FlowRouting flow, int i, double threshold) {
        return !NodeFlags.fixed(state.flags[i]) && (state.starts == null ? flow.area[i] >= threshold : state.starts.drawn(i));
    }

    static double threshold(double slope, int type, boolean leaking, double density) {
        double factor = leaking ? 0.35 : switch (type) {
            case 9, 31, 34, 36, 37 -> 2.0;
            case 13, 14, 15, 16, 17, 18 -> 1.3;
            case 8, 10, 28 -> 0.55;
            case 11, 27, 30, 33, 35 -> 0.45;
            default -> 1.0;
        };
        double power = StrictMath.pow(Math.clamp(slope, 0.02, 0.35) / 0.14, 0.9);
        return Math.clamp(INDEX / density / (factor * power), MIN_AREA / density, TRUNK / density);
    }

    double threshold(ErosionState state, int node) {
        return threshold(slope(state, node), terrain(state, node), leaking(state, node), density);
    }

    /** The derivative of the 3 by 3 smoothed ground across a lattice cell. */
    public static double slope(ErosionState state, int node) { return slope(state.z, state.lattice, node); }

    static double slope(float[] h, Lattice lattice, int node) {
        int w = lattice.width;
        double east = 0, south = 0;
        for (int d = -1; d <= 1; d++) {
            east += (double) h[node + d * w + 1] - h[node + d * w - 1];
            south += (double) h[node + w + d] - h[node - w + d];
        }
        return Math.sqrt(east * east + south * south) / (6 * lattice.spacing);
    }

    private int x(ErosionState state, int i) { return (int) Math.round(originX + i % state.lattice.width * state.lattice.spacing); }
    private int z(ErosionState state, int i) { return (int) Math.round(originZ + i / state.lattice.width * state.lattice.spacing); }

    public int terrain(ErosionState state, int node) {
        if (environment != null && environment.climate != null) return environment.climate.terrain(x(state, node), z(state, node));
        // A direct lattice input has only the material groups of Drivers.
        float material = rock[node];
        return material == Drivers.MOUNTAIN ? 13 : material == 2.2f ? 9 : material == 1.3f ? 8 : material == 0.6f ? 11 : 12;
    }

    public boolean snow(ErosionState state, int node) {
        return environment != null && environment.climate != null && environment.climate.snow(x(state, node), z(state, node));
    }

    public boolean leaking(ErosionState state, int node) {
        if (environment == null || environment.strata == null) return false;
        int top = (int) Math.floor(base[node]);
        int bed = (int) Math.floor(state.z[node] - 2);
        return environment.strata.blockAt(x(state, node), z(state, node), top, bed) == NativeStrata.Material.DIORITE;
    }

    static double headLength(double[][] rows, double[] arc, ChannelNetwork.Stream stream, double width) {
        double distance = Math.min(0.5 * arc[arc.length - 1], Math.clamp(40 + 2 * (width - 3), 40, 60));
        int join = stream.junctions.nextSetBit(0);
        if (join >= 0) distance = Math.min(distance, Math.max(0, ChannelNetwork.valueAt(arc, rows[5], join) - 1));
        return distance;
    }
}
