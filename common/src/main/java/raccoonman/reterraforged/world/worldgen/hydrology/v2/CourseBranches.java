package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.DoubleToIntFunction;
import java.util.function.IntToDoubleFunction;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Reach;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Side channels take their levels from the finished river. Only the parent owns catchment nodes. */
final class CourseBranches {
    private static final double MAX_SLOPE = 0.0015;
    private static final double MIN_RAIN = 1.1;
    private static final double MOUTH_WIDTHS = 12;

    record Plain(double x, double z, double step, int columns, int rows, double sea, IntToDoubleFunction elevation,
                 Drivers.RunoffSampler rain, DoubleToIntFunction level) {
        double height(int i, int j) {
            return i < 0 || j < 0 || i >= columns || j >= rows ? Double.NaN : elevation.applyAsDouble(j * columns + i);
        }

        double at(double px, double pz) {
            return height((int) Math.round((px - x) / step), (int) Math.round((pz - z) / step));
        }
    }

    private final ChannelNetwork net;
    private final Plain plain;
    private final SolveControl control;
    private final ReadParameters read;
    private final int originals;
    private BranchIndex index;
    private final BranchBanks banks = new BranchBanks();
    private record Site(int mid, int side, boolean second) {}
    private final java.util.List<Site> placed = new java.util.ArrayList<>();
    private int varied, retained;
    private double length, narrowest = Double.POSITIVE_INFINITY, widest;
    private double largeMin = Double.POSITIVE_INFINITY, largeMax;
    private double shareMin = Double.POSITIVE_INFINITY, shareMax;
    private int candidates, large, medium, slides, second;
    private final int[] refused = new int[BranchCourse.Refusal.values().length];
    private final int[] moved = new int[refused.length];
    private final int[] pairs = new int[refused.length * refused.length];
    private Stream longest;

    private CourseBranches(ChannelNetwork net, Plain plain, ReadParameters read, SolveControl control) {
        this.net = net;
        this.plain = plain;
        this.read = read;
        this.control = control;
        originals = net.streams.size();
    }

    static void lay(HydrologyInput in, ErosionState state, ChannelNetwork net) {
        if (in.climateRunoff == null) return;
        var plain = new Plain(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, i -> {
            if (in.owned[i] == 0 || in.nodeKind[i] != HydrologyInput.LAND || !state.active(i) || state.wall(i)
                    || state.lakeId.get(i) >= 0 || (state.flags[i] & NodeFlags.LAKE_OUTLET) != 0
                    || state.gorges != null && state.gorges.onAxis(i)) return Double.NaN;
            return state.z[i];
        }, in.climateRunoff::weightAt, in.q4Placement == null ? y -> (int) Math.floor(y) : in.q4Placement.gate().quantizer()::waterTopY);
        String report = lay(net, plain, in.read, in.control);
        if (RiverCourses.METRICS) System.err.println("RTF_BRANCHES " + report);
    }

    static String lay(ChannelNetwork net, Plain plain, ReadParameters read, SolveControl control) {
        var work = new CourseBranches(net, plain, read, control);
        int first = work.nextParent(0);
        if (first == work.originals) return work.report();
        var lease = control.riverLease();
        long scratch = BranchIndex.bytes(work.originals);
        if (!lease.reserveIfFree(RiverTable.PART, scratch)) scratch = 0;
        try {
            if (scratch != 0) work.index = new BranchIndex(net);
            for (int k = first; k < work.originals; k = work.nextParent(k + 1)) {
                work.place(k, net.streams.get(k));
            }
            work.finishArms();
            return work.report();
        } finally {
            if (scratch != 0) lease.releaseReserved(RiverTable.PART, scratch);
        }
    }

    private int nextParent(int from) {
        for (int k = from; k < originals; k++) {
            Stream s = net.streams.get(k);
            if (s.kinds == null || s.nodes.length == 0) continue;
            for (int i = 0; i < s.kinds.pieces(); i++) {
                if (s.kinds.pieceType(i) == RiverTypes.ANASTOMOSING) return k;
            }
        }
        return originals;
    }

    // Fit the lobes only after every arm has its place. A change that would cost another arm
    // its clearance, or make a pair too alike in length, leaves the selected course untouched.
    private void finishArms() {
        for (int i = 0; i < placed.size(); i++) {
            Stream arm = net.streams.get(originals + i);
            Site site = placed.get(i);
            Stream partner = site.second ? net.streams.get(originals + i - 1)
                : i + 1 < placed.size() && placed.get(i + 1).second ? net.streams.get(originals + i + 1) : null;
            vary(arm, site, partner);
            length += arm.length;
            if (longest == null || arm.length > longest.length) longest = arm;
        }
    }

    private void vary(Stream arm, Site site, Stream partner) {
        var lease = control.riverLease();
        int n = arm.mouthVertex + 1;
        long scratch = 2048L + 10 * AdaptiveLeaves.arrayBytes(8L * n) + RiverKinds.mostBytes(2);
        lease.reserveRequired(RiverTable.PART, scratch);
        try {
            var widths = new double[n];
            if (BranchLobes.varied(arm, widths)) return;
            Stream parent = net.streams.get(arm.receivingStream);
            var trial = new BranchCourse(parent, arm.forkStation, site.mid, arm.joinStation, n - 1, net.params.seed);
            double seed = ValueNoise.at(net.params.seed + 181, arm.x[0] / 100, arm.z[0] / 100);
            // Start with the gentlest swing. Try both banks of the old line before increasing it.
            for (int wave = 0; wave < 3; wave++) {
                control.check();
                double pitch = 8.25 + 0.5 * wave + 0.3 * seed;
                for (int k = 0; k < 12; k++) {
                    double phase = Math.PI * (2 * seed + (k & 1) + (k / 2) / 6.0);
                    BranchLobes.draw(arm, trial.arm, pitch, phase, 0.32 + 0.06 * wave);
                    if (!trial.reshape(arm, plain, site.side)) continue;
                    if (partner != null && !(site.second ? distinct(partner.length, trial.arm.length)
                        : distinct(trial.arm.length, partner.length))) continue;
                    if (!BranchLobes.varied(trial.arm, widths) || !trial.clear(net, arm, index)) continue;
                    ChannelNetwork.setProfile(arm, ChannelNetwork.profile(trial.arm));
                    arm.length = trial.arm.length;
                    arm.slope = trial.arm.slope;
                    describe(arm, net.reaches.get(arm.reaches[0]));
                    varied++;
                    return;
                }
            }
            retained++;
        } finally {
            lease.releaseReserved(RiverTable.PART, scratch);
        }
    }

    private String report() {
        String site = "";
        if (longest != null) {
            int q = longest.mouthVertex / 2;
            site = " parent=" + longest.receivingStream + " x=" + Math.round(longest.x[q]) + " z=" + Math.round(longest.z[q]);
        }
        return "branches=" + (large + medium) + " medium=" + medium + " large=" + large + " length=" + Math.round(length)
            + banks.report() + " second=" + second
            + " givenLobes=" + varied + " retained=" + retained
            + " widths=" + range(narrowest, widest) + " largeWidths=" + range(largeMin, largeMax)
            + " largeWidthRatio=" + range(shareMin, shareMax)
            + " geometry=" + geometry()
            + " candidates=" + candidates + " slides=" + slides + " refusedSides=" + reasons(refused)
            + " refusedSites=" + sites() + " slideSides=" + reasons(moved) + site;
    }

    private String geometry() {
        var counts = new java.util.StringJoiner(",", "{", "}");
        for (var reason : BranchCourse.Refusal.values()) {
            switch (reason) {
                case FORK_ANGLE, JOIN_ANGLE, TIGHT_BEND, STRAIGHT -> {
                    int i = reason.ordinal();
                    counts.add(reason + "=" + (refused[i] + moved[i]));
                }
                default -> {}
            }
        }
        return counts.toString();
    }

    private static String range(double min, double max) {
        return max == 0 ? "none" : min + ".." + max;
    }

    private String sites() {
        var text = new java.util.StringJoiner(",", "{", "}");
        var codes = BranchCourse.Refusal.values();
        for (int i = 0; i < pairs.length; i++) {
            if (pairs[i] > 0) text.add(codes[i / codes.length] + "/" + codes[i % codes.length] + "=" + pairs[i]);
        }
        return text.toString();
    }

    private static String reasons(int[] counts) {
        var text = new java.util.StringJoiner(",", "{", "}");
        for (var reason : BranchCourse.Refusal.values()) {
            if (counts[reason.ordinal()] != 0) text.add(reason + "=" + counts[reason.ordinal()]);
        }
        return text.toString();
    }

    private void place(int k, Stream s) {
        // One river's float profile, bend runs, cumulative lengths, bank flags and survey bits.
        var lease = control.riverLease();
        long bytes = 2048L + 128L * s.x.length;
        lease.reserveRequired(RiverTable.PART, bytes);
        try {
            int n = s.x.length;
            float[] x = new float[n], z = new float[n], water = new float[n], width = new float[n];
            ChannelVectors.storeActive(ChannelNetwork.profile(s), 0, x, z, water, null, width);
            var runs = StreamBends.bendRuns(read, new int[] {0, n}, x, z, water, width);
            double[] arc = runs.arcAt();
            banks.start(n);
            int start = -1;
            for (int i = 0; i <= s.mouthVertex; i++) {
                boolean wet = s.kinds.typeAt(s.param[i]) == RiverTypes.ANASTOMOSING && !s.kinds.gorgeAt(s.param[i]);
                if (wet && i < s.mouthVertex) banks.survey(plain, s, i, arc[i + 1] - arc[i]);
                // The last whole step leaves a long reach level with the sea. Only its end belongs to the mouth.
                boolean clear = s.water[i] > plain.sea + DeltaColumns.RIVER_ABOVE_SEA
                    || arc[s.mouthVertex] - arc[i] >= MOUTH_WIDTHS * s.width[i];
                if (wet && i > 0 && i < s.mouthVertex && clear) {
                    if (start < 0) start = i;
                } else if (start >= 0) {
                    if (arc[i - 1] - arc[start] >= BranchCourse.MIN_WOOD) reach(k, s, runs, start, i - 1);
                    start = -1;
                }
            }
        } finally {
            banks.finish();
            lease.releaseReserved(RiverTable.PART, bytes);
        }
    }

    private void reach(int k, Stream s, FluvialReader.BendRuns runs, int first, int last) {
        double[] arc = runs.arcAt();
        if (RiverPieces.LONG_ARMS.on()) {
            var bank = banks.longest(arc, s.width, first, last);
            if (bank != null) {
                // The middle can be blocked by a join. Try both long profiles along this bank before splitting it.
                double travel = arc[bank.end()] - arc[bank.start()];
                int side = survey(k, s, runs, bank.start(), bank.end(), travel, bank.side(), Span.LONG, null);
                if (side == 0) side = survey(k, s, runs, bank.start(), bank.end(), travel, bank.side(), Span.ISLAND, null);
                int mid = side == 0 ? ChannelNetwork.atOrAfter(arc, arc[bank.start()] + 0.5 * travel) : placed.getLast().mid();
                double centre = arc[mid];
                if (RiverCourses.METRICS) {
                    System.err.println("RTF_LONG_ARM parent=" + k + " mid=" + s.x[mid] + "," + s.z[mid]
                        + " length=" + (arc[bank.end()] - arc[bank.start()]) + " placed=" + (side != 0));
                }
                if (side != 0) {
                    // Keep the first fork and return together when splitting the rest of this wetland.
                    int lo = Math.max(first, ChannelNetwork.atOrAfter(arc, centre - 300));
                    int hi = Math.min(last, ChannelNetwork.atOrBefore(arc, centre + 300));
                    if (choose(k, s, runs, lo, hi, 200, BranchBanks.BOTH ^ side) != 0) second++;
                    intervals(k, s, runs, first, lo);
                    intervals(k, s, runs, hi, last);
                    return;
                }
            }
        }
        intervals(k, s, runs, first, last);
    }

    private void intervals(int k, Stream s, FluvialReader.BendRuns runs, int first, int last) {
        double[] arc = runs.arcAt();
        double until = arc[last];
        boolean broad = false;
        for (int i = first; i <= last; i++) {
            if (banks.sides(i, BranchBanks.BOTH) != 0) {
                broad = true;
                break;
            }
        }
        for (int from = first; from < last; ) {
            control.check();
            double u = ValueNoise.at(net.params.seed + 113, s.x[from] / 96, s.z[from] / 96);
            double v = ValueNoise.at(net.params.seed + 127, s.x[from] / 96, s.z[from] / 96);
            boolean wide = s.width[from] >= 24;
            double interval = 600 + (wide ? 600 : 400) * u;
            double stop = Math.min(until, arc[from] + interval);
            if (broad && until - stop < 2 * BranchCourse.MIN_WOOD) stop = until;
            int count = wide && v > 0.5 && stop - arc[from] >= 600 ? 2 : 1;
            for (int part = 0; part < count; part++) {
                double a = arc[from] + (stop - arc[from]) * part / count;
                double b = arc[from] + (stop - arc[from]) * (part + 1) / count;
                int lo = ChannelNetwork.atOrAfter(arc, a), hi = ChannelNetwork.atOrBefore(arc, b);
                double travel = interval / (3 * count);
                int side = choose(k, s, runs, lo, hi, travel, broad ? BranchBanks.BOTH : 0);
                if (broad && side != 0 && choose(k, s, runs, lo, hi, travel, BranchBanks.BOTH ^ side) != 0) second++;
            }
            if (stop == until) break;
            from = ChannelNetwork.atOrAfter(arc, stop);
        }
    }

    private enum Span { LONG, ISLAND, SHORT }

    // A short channel at the first centre must not displace a long one farther along the wetland.
    private int choose(int k, Stream s, FluvialReader.BendRuns runs, int lo, int hi, double travel, int wanted) {
        for (Span span : Span.values()) {
            int side = survey(k, s, runs, lo, hi, travel, wanted, span);
            if (side != 0) return side;
            if (wanted == BranchBanks.BOTH) {
                side = survey(k, s, runs, lo, hi, travel, 0, span);
                if (side != 0) return side;
            }
        }
        return 0;
    }

    private int survey(int k, Stream s, FluvialReader.BendRuns runs, int lo, int hi, double travel, int wanted, Span size) {
        Stream first = wanted == BranchBanks.LEFT || wanted == BranchBanks.RIGHT ? net.streams.getLast() : null;
        return survey(k, s, runs, lo, hi, travel, wanted, size, first);
    }

    private int survey(int k, Stream s, FluvialReader.BendRuns runs, int lo, int hi, double travel,
                       int wanted, Span size, Stream first) {
        double[] arc = runs.arcAt();
        if (arc[hi] - arc[lo] < BranchCourse.MIN_WOOD) return 0;
        int mid = lo;
        double high = 0;
        for (int q = lo + 1; q < hi; q++) {
            if (banks.sides(q, wanted) == 0) continue;
            double score = s.kinds.sideChannelAt(s.param[q]) * Math.min(arc[q] - arc[lo], arc[hi] - arc[q]);
            if (first != null) {
                double span = arc[first.joinStation] - arc[first.forkStation];
                double shift = Math.abs(arc[q] - arc[first.forkStation] - 0.5 * span);
                score /= 1 + Math.abs(shift - 0.65 * span) / s.width[q];
            }
            if (s.width[q] >= RiverKinds.SIDE_CHANNEL_LEAST_WIDTH_BLOCKS && score > high) {
                high = score;
                mid = q;
            }
        }
        if (high == 0) return 0;
        double step = Math.max(plain.step, s.width[mid]);
        var tried = new java.util.BitSet(hi - lo + 1);
        for (int j = 0; ; j++) {
            double shift = ((j + 1) / 2) * step;
            if (shift > travel) break;
            double at = arc[mid] + ((j & 1) == 0 ? shift : -shift);
            if (at <= arc[lo] || at >= arc[hi]) continue;
            int q = ChannelNetwork.atOrBefore(arc, at);
            if (Math.abs(arc[q] - arc[mid]) > travel || tried.get(q - lo)) continue;
            tried.set(q - lo);
            int side = fit(k, s, runs, lo, hi, q, wanted, refused, size, first);
            if (side != 0) return side;
        }
        // A single width can straddle the edge of a bank. Slide by actual vertices between survey points.
        int up = mid - 1, down = mid + 1;
        while (up > lo || down < hi) {
            int q = down >= hi || up > lo && arc[mid] - arc[up] <= arc[down] - arc[mid] ? up-- : down++;
            if (Math.abs(arc[q] - arc[mid]) > travel) break;
            if (tried.get(q - lo)) continue;
            int side = fit(k, s, runs, lo, hi, q, wanted, moved, size, first);
            if (side != 0) {
                slides++;
                return side;
            }
        }
        return 0;
    }

    private int fit(int k, Stream s, FluvialReader.BendRuns runs, int lo, int hi, int mid, int wanted, int[] reasons,
                    Span size, Stream first) {
        int sides = banks.sides(mid, wanted);
        if (sides == 0) return 0;
        double[] arc = runs.arcAt();
        double w = s.width[mid];
        if (w < RiverKinds.SIDE_CHANNEL_LEAST_WIDTH_BLOCKS || s.kinds.sideChannelAt(s.param[mid]) <= 0
                || plain.rain.at((int) Math.round(s.x[mid]), (int) Math.round(s.z[mid])) < MIN_RAIN
                || ChannelNetwork.slopeOver(s.water, arc, mid, RiverKindRules.WINDOW_BLOCKS) > MAX_SLOPE) return 0;
        double t = ValueNoise.at(net.params.seed + 137, s.x[mid] / 72, s.z[mid] / 72);
        double reach = (arc[hi] - arc[lo]) * 0.5;
        double natural = Math.min(reach, Math.min(0.5 * BranchCourse.MAX_WOOD + w, (6 + 4 * t) * w));
        double half = switch (size) {
            case LONG -> natural;
            case ISLAND -> Math.min(natural, (0.4 + 0.08 * t) * BranchCourse.MAX_WOOD);
            case SHORT -> Math.min(reach, 0.65 * Math.min((6 + 4 * t) * w, (0.4 + 0.08 * t) * BranchCourse.MAX_WOOD));
        };
        if (size == Span.ISLAND && half == natural) return 0;
        // Allow for the extra distance round the wood when fitting a shorter partner.
        if (size == Span.SHORT && first != null) half = Math.min(half, 0.28 * first.length);
        // Reserve a centred span at the natural length before trying a smaller island.
        if (size == Span.LONG && Math.min(arc[mid] - arc[lo], arc[hi] - arc[mid]) < half - plain.step) return 0;
        return attempt(k, s, runs, lo, hi, mid, reasons, sides, half, size == Span.SHORT, first);
    }

    // Fork and join bound half-open intervals of the parent's stations. Length follows the arm itself.
    static boolean staggered(Stream first, int fork, int join) {
        int shared = Math.min(first.joinStation, join) - Math.max(first.forkStation, fork);
        return shared <= (first.joinStation - first.forkStation) / 2;
    }

    static boolean distinct(double first, double second) {
        return Math.abs(second - first) >= 0.25 * first;
    }

    private boolean hasJoin(int k, int a, int b) {
        if (index != null) return index.hasJoin(net, k, a, b);
        for (int i = 0; i < originals; i++) {
            var tributary = net.streams.get(i);
            if (tributary.receivingStream == k && tributary.joinStation >= a && tributary.joinStation <= b) return true;
        }
        return false;
    }

    private int attempt(int k, Stream s, FluvialReader.BendRuns runs, int lo, int hi, int mid, int[] reasons,
                        int sides, double half, boolean compact, Stream first) {
        double[] arc = runs.arcAt();
        double w = s.width[mid];
        int a = Math.max(lo, ChannelNetwork.atOrAfter(arc, arc[mid] - half));
        int b = Math.min(hi, ChannelNetwork.atOrBefore(arc, arc[mid] + half));
        if (first != null && !staggered(first, a, b)) return 0;
        if (a >= mid || b <= mid || arc[b] - arc[a] < BranchCourse.MIN_WOOD + w
                || s.width[a] < RiverKinds.SIDE_CHANNEL_LEAST_WIDTH_BLOCKS
                || s.kinds.sideChannelAt(s.param[a]) <= 0 || s.kinds.sideChannelAt(s.param[b]) <= 0) return 0;
        double drop = s.water[a] - s.water[b];
        if (drop < 0 || drop > (arc[b] - arc[a]) * MAX_SLOPE || !level(runs, a, b)) return 0;
        if (hasJoin(k, a, b)) return 0;
        candidates++;
        int side = ValueNoise.at(net.params.seed + 151, s.x[mid] / 128, s.z[mid] / 128) < 0.5 ? BranchBanks.LEFT : BranchBanks.RIGHT;
        var lease = control.riverLease();
        int steps = (int) Math.ceil((arc[b] - arc[a]) / RiverTable.ROW_BLOCKS);
        long held = 1024L + 7 * AdaptiveLeaves.arrayBytes(8L * (steps + 1)) + RiverKinds.mostBytes(2);
        long scratch = 1024L + 2 * AdaptiveLeaves.arrayBytes(8L * (steps + 1));
        lease.reserveRequired(RiverTable.PART, scratch + held);
        try {
            var course = new BranchCourse(s, a, mid, b, steps, net.params.seed);
            int other = -1;
            for (int hand : new int[] {side, BranchBanks.BOTH ^ side}) {
                if ((sides & hand) == 0) continue;
                boolean drawn = course.draw(hand == BranchBanks.LEFT ? -1 : 1, plain, compact);
                if (drawn && first != null && !distinct(first.length, course.arm.length)) continue;
                if (!drawn || !course.clear(net, null, index)) {
                    if (other >= 0 && reasons == refused) pairs[other * refused.length + course.refusal.ordinal()]++;
                    other = course.refusal.ordinal();
                    reasons[course.refusal.ordinal()]++;
                    continue;
                }
                publish(course.arm, s, k, a, b);
                placed.add(new Site(mid, hand == BranchBanks.LEFT ? -1 : 1, first != null));
                if (RiverCourses.METRICS) {
                    System.err.println("RTF_ARM parent=" + k + " compact=" + compact + " fork=" + (float) s.x[a] + ","
                        + (float) s.z[a] + " join=" + (float) s.x[b] + "," + (float) s.z[b]);
                }
                lease.allocated(RiverTable.PART, held);
                held = 0;
                banks.bypass(arc, a, b, hand);
                if (w >= 24) large++;
                else medium++;
                for (int i = 0; i <= steps; i++) {
                    double width = course.arm.width[i];
                    narrowest = Math.min(narrowest, width);
                    widest = Math.max(widest, width);
                    double main = Planform.lerp(s.width, a + (double) i / steps * (b - a));
                    if (w >= 24 && main >= 24) {
                        largeMin = Math.min(largeMin, width);
                        largeMax = Math.max(largeMax, width);
                        shareMin = Math.min(shareMin, width / main);
                        shareMax = Math.max(shareMax, width / main);
                    }
                }
                return hand;
            }
            return 0;
        } finally {
            lease.releaseReserved(RiverTable.PART, scratch + held);
        }
    }

    private boolean level(FluvialReader.BendRuns runs, int a, int b) {
        int y = plain.level.applyAsInt(runs.water()[a]);
        return y == plain.level.applyAsInt(runs.water()[b])
            && y == plain.level.applyAsInt(runs.effectiveLevel(0, a, 0))
            && y == plain.level.applyAsInt(runs.effectiveLevel(0, b, 0));
    }

    private void publish(Stream arm, Stream parent, int k, int fork, int join) {
        int station = Math.clamp(Math.round(parent.param[join]), 0, parent.nodes.length - 1);
        int at = station, downstream = parent.reaches[0];
        for (int id : parent.reaches) {
            downstream = id;
            at -= net.reaches.get(id).nodes.length;
            if (at < 0) break;
        }
        var reach = new Reach();
        reach.nodes = arm.nodes = new int[0];
        reach.stream = net.streams.size();
        reach.downstreamReach = downstream;
        reach.endNode = arm.endNode = parent.nodes[station];
        reach.order = arm.order = parent.order;
        arm.receivingStream = k;
        arm.forkStation = fork;
        arm.joinStation = join;
        arm.joinWater = parent.water[join];
        arm.reaches = new int[] {net.reaches.size()};
        describe(arm, reach);
        net.reaches.add(reach);
        net.streams.add(arm);
    }

    private static void describe(Stream arm, Reach reach) {
        reach.length = arm.length;
        byte[] kind = {RiverTypes.ANASTOMOSING, RiverTypes.ANASTOMOSING};
        arm.kinds = new RiverKinds(new double[] {0, 1}, new double[] {0, arm.length},
            new double[] {arm.width[0], arm.width[arm.mouthVertex]}, kind, new byte[2], kind);
    }
}
