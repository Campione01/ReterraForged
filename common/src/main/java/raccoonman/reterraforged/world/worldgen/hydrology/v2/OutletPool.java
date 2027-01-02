package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/**
 * The level of a lake in the head of its river, in every solve. A river bed is cut one block under its ground along its whole length, also
 * on the sill over which its lake spills, so by its course a river would fall inside its lake. But a lake is level as far as its sill, and
 * no river stands lower than a lake that it touches: it falls behind both. A gentle river keeps the level on to its first shallow, where a
 * {@link Riffle} has its room. The lake ends earlier where the ground beside the river no longer carries it.
 */
final class OutletPool {
    /** Blocks beside the water whose ground has to carry it. */
    private static final double BESIDE = 24;
    /** Blocks of a river to be kept clear above a join, in its widths: its water is level there with the one that comes in. */
    private static final double JOIN_WIDTHS = 2;

    private final ChannelNetwork net;
    private final CourseLine.Ground land;
    private final CourseRules rules;
    /** Blocks between a lake and a river that may stand lower. */
    private final double apart;

    private OutletPool(ChannelNetwork net, CourseLine.Ground land, CourseRules rules, double lakeStrip) {
        this.net = net;
        this.land = land;
        this.rules = rules;
        apart = Math.max(CourseRules.BANK_BLOCKS, lakeStrip);
    }

    private static int lake(ChannelNetwork net, Stream river) {
        return river.forkStation < 0 ? net.reaches.get(river.reaches[0]).fromLake : -1;
    }

    /** The first point of a river is a node of its lake. Up a short river the level of the mouth can have reached as far as that. */
    static void heads(ChannelNetwork net, ErosionState state) {
        for (Stream river : net.streams) {
            int lake = lake(net, river);
            if (lake < 0) continue;
            river.bed[0] += state.lakeLevel[lake] - river.water[0];
            river.water[0] = state.lakeLevel[lake];
        }
    }

    /** Lifts water and bed below every lake to the level of its {@link #heads}, before the drops of the rivers are laid. */
    static void fill(ChannelNetwork net, CourseLine.Ground land, CourseRules rules, double lakeStrip, SolveControl control) {
        var pools = new OutletPool(net, land, rules, lakeStrip);
        for (int k = 0; k < net.streams.size(); k++) {
            Stream river = net.streams.get(k);
            if (lake(net, river) < 0) continue;
            control.check();
            int end = pools.end(k);
            if (end > 0) pools.lift(k, 0, end, river.water[0]);
        }
    }

    /** Whether the first drop has the room of a riffle. Ledges, brooks and dry rivers fall behind the sill. */
    private static boolean gentle(Stream river) {
        return river.width[0] >= Riffle.LEAST_WIDTH && !LakeOutletSill.steep(river)
            && (river.kinds == null || river.kinds.typeAt(river.param[0]) != RiverTypes.WADI);
    }

    /** The last station at the level of the lake, 0 where the river falls at once. */
    private int end(int k) {
        Stream s = net.streams.get(k);
        double[] arc = ChannelNetwork.arc(ChannelNetwork.profile(s));
        double level = s.water[0];
        // The river begins on a node of its lake. Its own first node is the one over which the lake spills. On a way so short that this
        // node already stands at the water below, the only bound is the shore.
        int sill = ChannelNetwork.atOrAfter(s.param, 0), goal = gentle(s) ? goal(k, arc, level) : 0, end = 0;
        if (s.water[sill] == s.water[s.mouthVertex]) sill = 0;
        double shore = 0;
        for (int i = 1; i < s.mouthVertex; i++) {
            boolean inside = stands(s, i, 0, level);
            double bank = rules.halfWidth(s.width[i]) + apart;
            if (inside || stands(s, i, -bank, level) || stands(s, i, bank, level)) shore = arc[i];
            boolean full = i > goal || RiverSteps.top(level) - RiverSteps.top(s.water[i]) > 1;
            if (i > sill && full && arc[i - 1] >= shore + apart) break;
            // The lake holds its own shore, here it stands without the river.
            if (!inside && !carries(s, i, level)) break;
            end = i;
        }
        double open = clear(k, arc, level, arc[end]);
        return open < arc[end] ? ChannelNetwork.atOrBefore(arc, Math.max(0, open)) : end;
    }

    /** The station beside the first shallow, 0 where a join leaves no room for it. */
    private int goal(int k, double[] arc, double level) {
        Stream s = net.streams.get(k);
        double last = arc[s.mouthVertex];
        if (s.receivingStream >= 0) last -= JOIN_WIDTHS * s.width[s.mouthVertex];
        double want = Math.min(last, clear(k, arc, level, shallow(s, arc, s.width[0])));
        if (want <= 0) return 0;
        int goal = ChannelNetwork.atOrBefore(arc, want);
        return goal + 1 < s.mouthVertex && arc[goal + 1] - want < want - arc[goal] ? goal + 1 : goal;
    }

    /** Blocks to the crossing beside the place where a riffle has its room, else to the nearest straight place. */
    private static double shallow(Stream s, double[] arc, double width) {
        var crossings = RiverCrossings.of(i -> s.x[i], i -> s.z[i], i -> s.width[i], i -> arc[i], s.mouthVertex);
        double room = Riffle.above(width), play = 0.5 * width;
        for (int c = 0; crossings.at(c) <= room + play; c++) if (crossings.at(c) >= room - play) return crossings.at(c);
        for (double off = 0; off <= play; off += RiverTable.ROW_BLOCKS) {
            if (!crossings.bends(room + off)) return room + off;
            if (!crossings.bends(room - off)) return room - off;
        }
        return room;
    }

    /** Moves the place past the rivers that come in on the way and can rise with the lake, or up before the first one that cannot. */
    private double clear(int k, double[] arc, double level, double want) {
        Stream s = net.streams.get(k);
        for (int from = 0; ; ) {
            int next = Integer.MAX_VALUE;
            for (int j = 0; j < net.streams.size(); j++) {
                Stream side = net.streams.get(j);
                if (side.receivingStream != k) continue;
                if (side.joinStation > from) next = Math.min(next, side.joinStation);
                if (side.forkStation > from) next = Math.min(next, side.forkStation);
            }
            for (var arm : net.relicts) if (arm.stream == k && arm.joinVertex > from) next = Math.min(next, arm.joinVertex);
            if (next == Integer.MAX_VALUE) return want;
            double before = arc[next] - JOIN_WIDTHS * s.width[next];
            if (before >= want) return want;
            if (!follow(k, next, next, level)) return before;
            for (Stream side : net.streams) {
                if (side.receivingStream == k && side.joinStation == next) {
                    want = Math.max(want, arc[next] + 0.5 * side.width[side.mouthVertex] + RiverTable.ROW_BLOCKS);
                }
            }
            from = next;
        }
    }

    /** Whether everything that meets a river between two stations can stand at the level there. */
    private boolean follow(int k, int from, int to, double level) {
        for (var arm : net.relicts) if (arm.stream == k && arm.joinVertex >= from && arm.joinVertex <= to) return false;
        for (int j = 0; j < net.streams.size(); j++) {
            Stream side = net.streams.get(j);
            if (side.receivingStream != k) continue;
            if (side.forkStation >= from && side.forkStation <= to) return false;
            if (side.joinStation < from || side.joinStation > to) continue;
            int first = backwater(side, level);
            if (first < 0) return false;
            double[] arc = ChannelNetwork.arc(ChannelNetwork.profile(side));
            double bank = arc[side.mouthVertex] - rules.halfWidth(net.streams.get(k).width[side.joinStation]);
            for (int i = first; i < side.mouthVertex && arc[i] < bank; i++) {
                if (RiverSteps.top(level) - RiverSteps.top(side.water[i]) > 1 || !carries(side, i, level)) return false;
            }
            if (!follow(j, first, side.mouthVertex, level)) return false;
        }
        return true;
    }

    /** The first station of a river that its receiver dams up at this level, -1 where the whole river lies lower. */
    private static int backwater(Stream side, double level) {
        int i = side.mouthVertex;
        while (i >= 0 && side.water[i] < level) i--;
        return i < 0 ? -1 : Math.min(i + 1, side.mouthVertex);
    }

    private void lift(int k, int from, int to, double level) {
        for (int j = 0; j < net.streams.size(); j++) {
            Stream side = net.streams.get(j);
            if (side.receivingStream != k || side.joinStation < from || side.joinStation > to) continue;
            lift(j, backwater(side, level), side.mouthVertex, level);
            side.joinWater = side.water[side.mouthVertex];
        }
        Stream s = net.streams.get(k);
        for (int i = from; i <= to; i++) {
            if (s.water[i] >= level) continue;
            s.bed[i] += level - s.water[i];
            s.water[i] = level;
        }
    }

    /** Asks the ground at so many blocks from the middle of a river, straight across it. */
    private static double across(Stream s, int i, double aside, java.util.function.DoubleBinaryOperator ground) {
        int a = Math.max(0, i - 1), b = Math.min(s.mouthVertex, i + 1);
        double dx = s.x[b] - s.x[a], dz = s.z[b] - s.z[a], length = Math.hypot(dx, dz);
        if (length == 0) return ground.applyAsDouble(s.x[i], s.z[i]);
        return ground.applyAsDouble(s.x[i] - aside * dz / length, s.z[i] + aside * dx / length);
    }

    private boolean stands(Stream s, int i, double aside, double level) {
        double lake = across(s, i, aside, land::lake);
        return Double.isFinite(lake) && RiverSteps.top(lake) == RiverSteps.top(level);
    }

    // Whether the ground on both sides is as high as the water. A strip of low ground before water of the same level is the shore of both.
    private boolean carries(Stream s, int i, double level) {
        int block = RiverSteps.top(level);
        double half = rules.halfWidth(s.width[i]);
        for (int side = -1; side <= 1; side += 2) {
            boolean low = false;
            for (double aside = CourseRules.BANK_BLOCKS; aside <= BESIDE; aside += RiverTable.ROW_BLOCKS) {
                double lake = across(s, i, side * (half + aside), land::lake);
                if (Double.isFinite(lake)) {
                    low = RiverSteps.top(lake) < block;
                    break;
                }
                // Outside the land there is no height.
                low |= !(across(s, i, side * (half + aside), land::height) >= block);
            }
            if (low) return false;
        }
        return true;
    }
}
