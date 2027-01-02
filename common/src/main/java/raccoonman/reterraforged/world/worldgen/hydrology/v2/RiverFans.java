package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Alluvial fans, where a steep stream comes out onto level ground and drops what it carries. A fan is thick at its top and thin at
 * its rim. The stream runs on it, so its bed is raised too, upstream as far as it lies lower than the top. A fan is laid whole or
 * not at all, and leaves no hollow. The flow has to be routed again afterwards.
 */
public final class RiverFans {
    /**
     * A fan that has been laid.
     *
     * @param node       lattice node of its top, which is a node of the stream
     * @param directionX unit vector from the top along the middle of the fan
     * @param directionZ the same
     * @param radius     blocks from the top to the rim
     * @param height     blocks by which the bed has risen at the top
     */
    public record Fan(int node, double directionX, double directionZ, double radius, double height) { }

    /** Why a place has no fan. */
    public enum Refusal {
        /** Another river, a lake or the sea is too near. */
        NO_ROOM,
        /** The raised bed does not meet the old one before a lake or the stream's head. */
        BED_TOO_LONG,
        /** The ground of a lake, of another river or of another fan would have to rise. */
        OCCUPIED,
        /** A valley beside the fan would be closed. */
        HOLLOW,
        /** The proposed routing sends water to another river, lake or outlet. */
        CHANGED_RECEIVER
    }

    /** What {@link #lay} has done. */
    public static final class Report {
        /** Streams with a break of slope, with a fan or without. */
        public int places;
        public final List<Fan> fans = new ArrayList<>();
        public final EnumMap<Refusal, Integer> refused = new EnumMap<>(Refusal.class);
        public int raisedNodes;
        public double laidCubicBlocks;
        BitSet raised;
        private long bytes;

        /** True for a raised lattice node, including the bed and its apron. */
        public boolean raised(int node) { return raised != null && raised.get(node); }

        /** First raised lattice node at or beyond from, or -1. */
        public int next(int from) { return raised == null ? -1 : raised.nextSetBit(from); }
    }

    /** A stream has a break where it is so steep over the first length and so level over the next. */
    static final double WAY_BLOCKS = 200.0, STEEP = 0.05, LEVEL = 0.015, CONTRAST = 4.0;
    private static final double WIDEST_STREAM_BLOCKS = 24.0;

    /** Least and greatest radius of a fan, and its greatest height, by the width of the stream. Between two rows they run evenly. */
    private static final double[] STREAM_BLOCKS = {3.0, 6.0, 8.0, 20.0};
    private static final double[] LEAST_RADIUS = {24.0, 40.0, 56.0, 100.0}, GREATEST_RADIUS = {40.0, 56.0, 90.0, 130.0};
    private static final double[] GREATEST_HEIGHT = {7.0, 7.0, 8.0, 10.0};
    /** Where other water leaves less room than this there is no fan. */
    private static final double SMALLEST_RADIUS = 24.0, MIN_RADIUS_WIDTHS = 3.5;
    /** Slope of a fan from its top to its rim, as a share of the slope of its stream. */
    private static final double SLOPE_SHARE = 0.8;
    /** Half of the opening, in degrees. */
    private static final double LEAST_HALF_ANGLE = 50.0, GREATEST_HALF_ANGLE = 75.0;
    /** The rim keeps this far from the bank of another river, and a node more, by which its course may leave the lattice. */
    private static final double RIM_GAP_BLOCKS = 4.0;
    /** Shores keep the ground that shapes them. */
    private static final double SHORE_NODES = 2.0;
    /** The rim draws back by up to this share of the radius. */
    private static final double LOBES = 0.2, LOBE_WAVE = 64.0;

    /** The raised bed rises upstream at this share of the old slope until the two meet, within this length. */
    private static final double BED_SHARE = 0.15, LONGEST_BED_BLOCKS = 250.0;
    /** The ground beside the raised bed stands this much over it and falls off at the slope below. */
    private static final double BANK_BLOCKS = 0.4, APRON_SLOPE = 0.35;
    /** A hollow so deep is still filled. */
    private static final double FILLED_BLOCKS = 2.0;
    /** Less is no change. */
    private static final float LEAST_RISE = 0.05f;

    private final ErosionState st;
    private final Lattice lattice;
    private final FlowRouting flow;
    private final ChannelNetwork.Parameters network;
    private final int seed;
    private final ErosionParameters parameters;
    private final double originX, originZ;
    private final float epsilon;
    private final BitSet taken, stream;
    private final FanWorkspace workspace;
    private final boolean full;
    private final Report report = new Report();

    private RiverFans(ErosionState st, FlowRouting flow, ChannelNetwork.Parameters network, ErosionParameters p,
                      double originX, double originZ, FanWorkspace workspace, boolean full) {
        this.full = full;
        this.workspace = workspace;
        this.taken = new BitSet(st.lattice.size);
        this.stream = new BitSet(st.lattice.size);
        this.st = st;
        this.flow = flow;
        this.network = network;
        this.originX = originX;
        this.originZ = originZ;
        lattice = st.lattice;
        seed = p.seed;
        parameters = p;
        epsilon = p.epsilon;
    }

    /**
     * Lays all fans of a landmass. For the thread that solves. When the report names a fan, the flow no longer fits the ground.
     *
     * @param st      the settled ground. Its heights, cover and floor marks change
     * @param flow    the flow over it. Read only
     * @param network what draws the rivers
     * @param originX block of the first column of the lattice
     * @param originZ block of the first row of the lattice
     */
    public static Report lay(ErosionState st, FlowRouting flow, ChannelNetwork.Parameters network, ErosionParameters p,
                             double originX, double originZ, SolveControl control) {
        return lay(st, flow, network, p, originX, originZ, control, false);
    }

    private static Report lay(ErosionState st, FlowRouting flow, ChannelNetwork.Parameters network, ErosionParameters p,
                              double originX, double originZ, SolveControl control, boolean full) {
        try (var work = new FanWorkspace(control, st.lattice)) {
            var fans = new RiverFans(st, flow, network, p, originX, originZ, work, full);
            for (Place place : fans.places(control)) {
                control.check();
                fans.stream.clear();
                var refusal = fans.new Site(place).lay();
                if (refusal != null) fans.report.refused.merge(refusal, 1, Integer::sum);
            }
            var result = fans.report;
            if (result.raisedNodes != 0) {
                result.raised = fans.taken;
                result.bytes = work.keep(result.fans.size());
                st.fans = result;
                ChannelNetwork.courseFans(st, result.fans);
            }
            return result;
        }
    }

    static void beforeNetwork(ErosionSolver.Result solved, ErosionParameters p, HydrologyInput in, boolean pitCheck) {
        var report = lay(solved.state, solved.routing, in.network, p, in.originX, in.originZ, in.control, true);
        if (report.raisedNodes == 0) return;
        if (solved.upliftTouched != null) {
            for (int i = report.next(0); i >= 0; i = report.next(i + 1)) solved.upliftTouched[i] = true;
        }
        PublicationProgress.report(in.control, PublicationProgress.Step.FANS, 1, 2);
        ErosionSolver.routeAfterBelt(solved, p, in, pitCheck);
    }

    /** The last pack has taken the marks. Only the solving thread releases their grant. */
    public static void release(ErosionState state, SolveControl control) {
        if (state.fans != null) {
            long bytes = state.fans.bytes;
            state.fans = null;
            control.riverLease().retire(FanWorkspace.PART, bytes);
        }
    }

    private record Place(int node, double slope, double contrast) { }

    /** One place for each break, the steepest first. */
    private List<Place> places(SolveControl control) {
        var found = new ArrayList<Place>();
        for (int at = 0; at < flow.stackSize; at++) {
            if ((at & 0xffff) == 0) control.check();
            int node = flow.stack[at];
            if (!drawn(node) || network.baseWidth(flow.area[node]) >= WIDEST_STREAM_BLOCKS) continue;
            double above = slope(node, true);
            if (!(above >= STEEP)) continue;
            double below = slope(node, false);
            if (below < LEVEL && below * CONTRAST <= above) {
                workspace.candidate(found.size());
                found.add(new Place(node, above, above - below));
            }
        }
        found.sort(java.util.Comparator.comparingDouble((Place p) -> -p.contrast).thenComparingInt(Place::node));
        // The nodes before and behind a break of slope see it too.
        BitSet same = stream;
        var places = new ArrayList<Place>();
        for (Place place : found) {
            if (same.get(place.node)) continue;
            places.add(place);
            for (boolean up : new boolean[] {true, false}) {
                double way = 0.0;
                for (int node = place.node; node >= 0 && way < 2.0 * WAY_BLOCKS; ) {
                    same.set(node);
                    int next = up ? above(node) : below(node);
                    if (next >= 0) way += distance(node, next);
                    node = next;
                }
            }
        }
        report.places = places.size();
        return places;
    }

    /** Mean slope of the stream's own way above or below a node, NaN where it is too short. */
    private double slope(int node, boolean up) {
        double way = 0.0;
        int at = node;
        while (way < WAY_BLOCKS) {
            int next = up ? above(at) : below(at);
            if (next < 0) return Double.NaN;
            way += distance(at, next);
            at = next;
        }
        return Math.abs((double) st.z[at] - st.z[node]) / way;
    }

    private boolean blocked(int node) { return (st.flags[node] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET)) != 0; }

    private boolean drawn(int node) { return flow.area[node] >= network.areaChannel && !blocked(node); }

    /** The next node up the same stream, or -1 at its head and at a lake. A river keeps to the greater catchment at a join. */
    private int above(int node) {
        int donor = greatestDonor(node);
        return donor >= 0 && drawn(donor) ? donor : -1;
    }

    /** The next node down the same stream, or -1 where it ends in a lake, the sea or a greater river. */
    private int below(int node) {
        int receiver = flow.receiver[node];
        return receiver >= 0 && drawn(receiver) && greatestDonor(receiver) == node ? receiver : -1;
    }

    private int greatestDonor(int node) {
        int donor = -1;
        for (int offset : lattice.offset) {
            int j = node + offset;
            if (flow.receiver[j] == node && (donor < 0 || flow.area[j] > flow.area[donor])) donor = j;
        }
        return donor;
    }

    private double distance(int a, int b) {
        double dx = a % lattice.width - b % lattice.width, dz = a / lattice.width - b / lattice.width;
        return Math.sqrt(dx * dx + dz * dz) * lattice.spacing;
    }

    private double wave(int salt, double x, double z, double blocks) {
        return ValueNoise.at(seed + salt, (originX + x * lattice.spacing) / blocks, (originZ + z * lattice.spacing) / blocks);
    }

    private static double between(double[] values, double width) {
        int last = STREAM_BLOCKS.length - 1;
        if (width <= STREAM_BLOCKS[0]) return values[0];
        if (width >= STREAM_BLOCKS[last]) return values[last];
        int i = 1;
        while (width > STREAM_BLOCKS[i]) i++;
        double t = (width - STREAM_BLOCKS[i - 1]) / (STREAM_BLOCKS[i] - STREAM_BLOCKS[i - 1]);
        return values[i - 1] + (values[i] - values[i - 1]) * t;
    }

    /** One place while it gets its fan. Until everything is checked it writes only to its own window. */
    private final class Site {
        private final int top, topX, topZ;
        private final double steep, width, cosHalf;
        private double radius, height, alongX, alongZ;
        /** The stream from the top down to the rim, and how far each node lies from the top at least, in blocks. */
        private final int[] way;
        private final double[] away;
        /** The stream from the top up to where the raised bed ends, and the new heights. */
        private final List<Integer> bed = new ArrayList<>();
        private final List<Double> levels = new ArrayList<>();
        // A square of nodes around the top, clear of the border of the lattice.
        private int fromX, fromZ, columns, rows;
        private float[] ground;

        Site(Place place) {
            top = place.node;
            topX = top % lattice.width;
            topZ = top / lattice.width;
            steep = place.slope;
            width = network.baseWidth(flow.area[top]);
            radius = between(LEAST_RADIUS, width) * (1.0 - wave(61, topX, topZ, LOBE_WAVE)) + between(GREATEST_RADIUS, width) * wave(61, topX, topZ, LOBE_WAVE);
            double half = LEAST_HALF_ANGLE + (GREATEST_HALF_ANGLE - LEAST_HALF_ANGLE) * wave(67, topX, topZ, LOBE_WAVE);
            cosHalf = StrictMath.cos(Math.toRadians(half));
            int[] nodes = new int[16];
            double[] far = new double[16];
            int count = 0;
            for (int node = top; node >= 0; node = below(node)) {
                if (count == nodes.length) {
                    nodes = Arrays.copyOf(nodes, 2 * count);
                    far = Arrays.copyOf(far, 2 * count);
                }
                nodes[count] = node;
                far[count] = Math.max(count == 0 ? 0.0 : far[count - 1], distance(top, node));
                stream.set(node);
                if (far[count++] >= radius) break;
            }
            way = Arrays.copyOf(nodes, count);
            away = Arrays.copyOf(far, count);
            double above = 0.0;
            for (int node = top; above < LONGEST_BED_BLOCKS; ) {
                int next = above(node);
                if (next < 0) break;
                above += distance(node, next);
                stream.set(node = next);
            }
        }

        Refusal lay() {
            radius = Math.min(radius, away[away.length - 1]);
            direction();
            radius = Math.min(radius, room());
            if (radius < Math.max(SMALLEST_RADIUS, MIN_RADIUS_WIDTHS * width)) return Refusal.NO_ROOM;
            direction();
            height = Math.min(SLOPE_SHARE * steep * radius, between(GREATEST_HEIGHT, width));
            if (!raiseBed()) return Refusal.BED_TOO_LONG;
            openWindow();
            if (!cone() || !banks()) return Refusal.OCCUPIED;
            if (!drains()) return Refusal.HOLLOW;
            var refusal = receivers();
            if (refusal != null) return refusal;
            write();
            return null;
        }

        private float proposed(int node) {
            int x = node % lattice.width - fromX, z = node / lattice.width - fromZ;
            return x < 0 || z < 0 || x >= columns || z >= rows ? st.z[node] : ground[z * columns + x];
        }

        private Refusal receivers() {
            var routes = new FanReceivers(st, flow, parameters, this::proposed, taken, full);
            // Changed links must stay in their original catchments, including runoff off the sides of the fan.
            for (int i = 0; i < ground.length; i++) {
                int node = node(i);
                if (!routes.affected(node)) continue;
                var refused = routes.check(node);
                if (refused != null) return refused;
            }
            // Extend the stream mask beyond the rim. Two different tributaries may end in the very same sea.
            for (int node = below(way[way.length - 1]); node >= 0; node = below(node)) stream.set(node);
            int old = receivingRiver(top, null);
            return receivingRiver(top, routes) == old && receivingRiver(bed.getLast(), routes) == old
                ? null : Refusal.CHANGED_RECEIVER;
        }

        private int receivingRiver(int node, FanReceivers routes) {
            while (node >= 0 && !NodeFlags.fixed(st.flags[node])) {
                if (drawn(node) && !stream.get(node)) {
                    // Joining the same river a little farther along is still the same receiver.
                    for (int next = below(node); next >= 0; next = below(node)) node = next;
                    return node;
                }
                node = routes == null || !routes.affected(node) ? flow.receiver[node] : routes.next(node);
            }
            return -1;
        }

        // The middle of the fan points to where the stream passes half of the radius.
        private void direction() {
            int at = station(0.5 * radius);
            double dx = way[at] % lattice.width - topX, dz = way[at] / lattice.width - topZ, length = Math.sqrt(dx * dx + dz * dz);
            alongX = dx / length;
            alongZ = dz / length;
        }

        /** First node of the way at least so many blocks from the top, and never the top itself. */
        private int station(double blocks) {
            int at = 1;
            while (at < way.length - 1 && away[at] < blocks) at++;
            return at;
        }

        /** Blocks that other water leaves in front of the top. */
        private double room() {
            double room = radius;
            int span = (int) Math.ceil((radius + 0.5 * network.baseWidthLimit() + RIM_GAP_BLOCKS) / lattice.spacing) + 2;
            for (int z = Math.max(0, topZ - span); z <= Math.min(lattice.height - 1, topZ + span); z++) {
                for (int x = Math.max(0, topX - span); x <= Math.min(lattice.width - 1, topX + span); x++) {
                    int node = z * lattice.width + x;
                    boolean water = blocked(node);
                    if (!water && !drawn(node) || stream.get(node)) continue;
                    double dx = x - topX, dz = z - topZ, nodes = Math.sqrt(dx * dx + dz * dz);
                    // Behind the top there is no fan.
                    if (dx * alongX + dz * alongZ < nodes * Math.min(cosHalf, 0.5) - 1.0) continue;
                    double gap = water ? SHORE_NODES * lattice.spacing
                        : lattice.spacing + RIM_GAP_BLOCKS + 0.5 * network.baseWidth(flow.area[node]);
                    room = Math.min(room, nodes * lattice.spacing - gap);
                }
            }
            return room;
        }

        private boolean raiseBed() {
            double level = (double) st.z[top] + height, way = 0.0;
            for (int node = top; st.z[node] < level; ) {
                bed.add(node);
                levels.add(level);
                int next = above(node);
                if (next < 0) return false;
                double step = distance(node, next);
                way += step;
                if (way > LONGEST_BED_BLOCKS) return false;
                level += BED_SHARE * steep * step;
                node = next;
            }
            return true;
        }

        private void openWindow() {
            double farthest = radius;
            farthest += (height + BANK_BLOCKS) / APRON_SLOPE;
            for (int i = 0; i < bed.size(); i++) {
                int node = bed.get(i);
                double rise = levels.get(i) - st.z[node];
                farthest = Math.max(farthest, distance(top, node) + (rise + BANK_BLOCKS) / APRON_SLOPE);
            }
            farthest += 0.5 * width;
            int span = (int) Math.ceil(farthest / lattice.spacing) + 3;
            fromX = Math.max(0, topX - span);
            fromZ = Math.max(0, topZ - span);
            columns = Math.min(lattice.width - 1, topX + span) - fromX + 1;
            rows = Math.min(lattice.height - 1, topZ + span) - fromZ + 1;
            workspace.window(columns * rows);
            ground = new float[columns * rows];
            for (int row = 0; row < rows; row++) System.arraycopy(st.z, (fromZ + row) * lattice.width + fromX, ground, row * columns, columns);
        }

        private int node(int cell) { return (fromZ + cell / columns) * lattice.width + fromX + cell % columns; }

        private int cell(int node) { return (node / lattice.width - fromZ) * columns + node % lattice.width - fromX; }

        /** False when the node cannot rise, though it would have to. */
        private boolean raise(int cell, double level) {
            if (!(level - ground[cell] > LEAST_RISE)) return true;
            int node = node(cell);
            if (blocked(node) || taken.get(node) || drawn(node) && !stream.get(node)) return false;
            ground[cell] = (float) level;
            return true;
        }

        private double thickness(double share) {
            double rest = Math.max(0.0, 1.0 - share);
            return height * rest * Math.sqrt(rest);
        }

        private boolean cone() {
            for (int at = 0; at < way.length && away[at] < radius; at++) {
                if (!raise(cell(way[at]), st.z[way[at]] + thickness(away[at] / radius))) return false;
            }
            for (int cell = 0; cell < ground.length; cell++) {
                int node = node(cell);
                if (stream.get(node)) continue;
                double dx = node % lattice.width - topX, dz = node / lattice.width - topZ;
                double far = Math.sqrt(dx * dx + dz * dz) * lattice.spacing;
                double rim = radius * (1.0 - LOBES * wave(71, dx + topX, dz + topZ, LOBE_WAVE));
                if (far >= rim || dx * alongX + dz * alongZ <= 0.0) continue;
                // The middle bends with the stream.
                int at = station(far);
                double wx = way[at] % lattice.width - topX, wz = way[at] / lattice.width - topZ;
                double cos = (dx * wx + dz * wz) * lattice.spacing / (far * Math.sqrt(wx * wx + wz * wz));
                double side = (1.0 - cos) / (1.0 - cosHalf);
                if (side >= 1.0) continue;
                double thick = thickness(far / rim) * (1.0 - side * side * (3.0 - 2.0 * side));
                double span = away[at] - away[at - 1], t = span > 0.0 ? Math.clamp((far - away[at - 1]) / span, 0.0, 1.0) : 1.0;
                double old = st.z[way[at - 1]] * (1.0 - t) + st.z[way[at]] * t;
                // Ground that falls away beside the stream gets no step at the rim.
                if (!raise(cell, Math.min(old + thick, st.z[node] + 1.5 * thick))) return false;
            }
            return true;
        }

        /** The ground beside the raised bed: a low bank, then an apron down to the old ground. */
        private boolean banks() {
            for (int i = 0; i < bed.size(); i++) if (!raise(cell(bed.get(i)), levels.get(i))) return false;
            for (int i = 0; i < bed.size(); i++) if (!bank(bed.get(i), levels.get(i), 1.0)) return false;
            for (int at = 1; at < way.length && away[at] < radius; at++) {
                double thick = thickness(away[at] / radius);
                if (!bank(way[at], ground[cell(way[at])], Math.min(1.0, thick))) return false;
            }
            return true;
        }

        private boolean bank(int node, double level, double share) {
            double crest = 0.5 * width + 1.5 * lattice.spacing, rise = level - st.z[node];
            int span = (int) Math.ceil((crest + (rise + BANK_BLOCKS) / APRON_SLOPE) / lattice.spacing);
            int x = node % lattice.width, z = node / lattice.width;
            for (int row = Math.max(1, z - span); row <= Math.min(lattice.height - 2, z + span); row++) {
                for (int col = Math.max(1, x - span); col <= Math.min(lattice.width - 2, x + span); col++) {
                    int other = row * lattice.width + col;
                    if (stream.get(other)) continue;
                    double beyond = Math.max(0.0, distance(node, other) - crest);
                    int cell = cell(other);
                    if (!raise(cell, level + share * BANK_BLOCKS - APRON_SLOPE * beyond)) return false;
                }
            }
            return true;
        }

        private record Spill(float level, int cell) { }

        /** Fills shallow hollows. False when a deep one is left, or one that cannot be filled. */
        private boolean drains() {
            var open = new PriorityQueue<Spill>(java.util.Comparator.comparingDouble(Spill::level).thenComparingInt(Spill::cell));
            var seen = new BitSet(ground.length);
            float lowest = Float.POSITIVE_INFINITY;
            for (int cell = 0; cell < ground.length; cell++) {
                float old = st.z[node(cell)];
                if (ground[cell] > old) lowest = Math.min(lowest, old);
            }
            for (int cell = 0; cell < ground.length; cell++) {
                int node = node(cell);
                // An outlet is protected ground, but water still has to get off it.
                if (!NodeFlags.fixed(st.flags[node]) && !(edge(cell) && leaves(node, lowest))) continue;
                seen.set(cell);
                if (!st.wall(node)) open.add(new Spill(ground[cell], cell));
            }
            while (!open.isEmpty()) {
                Spill from = open.poll();
                int col = from.cell % columns, row = from.cell / columns;
                for (int k = 0; k < 8; k++) {
                    int c = col + Lattice.DX[k], r = row + Lattice.DZ[k], cell = r * columns + c;
                    if (c < 0 || r < 0 || c >= columns || r >= rows || seen.get(cell)) continue;
                    seen.set(cell);
                    float least = Math.max(Math.nextUp(from.level), from.level + epsilon);
                    int node = node(cell);
                    if ((st.flags[node] & NodeFlags.LAKE_OUTLET) != 0) {
                        if (!(ground[cell] > from.level)) return false;
                    } else if (ground[cell] < least) {
                        // Beyond the edge of the window nobody looks at what a rise would close.
                        if (least - ground[cell] > FILLED_BLOCKS || edge(cell) || taken.get(node)
                            || drawn(node) && !stream.get(node)) return false;
                        ground[cell] = least;
                    }
                    open.add(new Spill(ground[cell], cell));
                }
            }
            // A node that nothing low has reached has no way out at all.
            return seen.cardinality() == ground.length;
        }

        private boolean edge(int cell) {
            int col = cell % columns, row = cell / columns;
            return col == 0 || row == 0 || col == columns - 1 || row == rows - 1;
        }

        /** Whether the water of a node goes its old way without crossing ground that rises, whose lowest node lay at {@code lowest}. */
        private boolean leaves(int node, float lowest) {
            for (int at = node; at >= 0 && st.z[at] >= lowest; at = flow.receiver[at]) {
                int col = at % lattice.width - fromX, row = at / lattice.width - fromZ;
                if (col >= 0 && row >= 0 && col < columns && row < rows && ground[row * columns + col] > st.z[at]) return false;
            }
            return true;
        }

        private void write() {
            for (int cell = 0; cell < ground.length; cell++) {
                int node = node(cell);
                float rise = ground[cell] - st.z[node];
                if (!(rise > 0f)) continue;
                st.z[node] = ground[cell];
                if (st.alluvium != null) st.alluvium[node] += rise;
                if (st.deposited != null) st.deposited.set(node, st.deposited.get(node) + rise);
                st.flags[node] &= ~NodeFlags.FLOODPLAIN;
                // A floor of the last step is no terrace.
                if (st.floorRecord != null && st.floorRecord.step(node) != 0) {
                    st.floorRecord.put(node, ground[cell], top, st.floorRecord.steps);
                }
                st.admitDrainageWrite(node);
                taken.set(node);
                report.raisedNodes++;
                report.laidCubicBlocks += rise * lattice.cellArea();
            }
            report.fans.add(new Fan(top, alongX, alongZ, radius, height));
        }
    }
}
