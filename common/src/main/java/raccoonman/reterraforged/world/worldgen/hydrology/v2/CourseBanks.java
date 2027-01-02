package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.LongConsumer;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/**
 * The two banks of every river along its finished line, each by itself: what moves them stands in {@link BankCauses}, what lets them
 * move here. Stored as one displaced centre and one wet span. A bank without a cause lies half the width of the catchment from the
 * course.
 *
 * <p>No line is written before the last one is done, and where a tributary meets its receiver nothing moves.
 */
final class CourseBanks {
    /** A bank that cannot go all the way goes these parts of it, and not at all once less than {@link #LEAST_BLOCKS} are left. */
    private static final double PART = 0.25, LEAST_BLOCKS = 0.05;
    /** Blocks by which a bank moves in or out for each block along the river, at most. The current does not follow a steeper side. */
    static final double MOST_SLANT = 0.25;
    /** Most widths by which one bank moves out, on an ordinary river and on one with a gravel band. */
    private static final double MOST_WIDTHS = BankCauses.MOST + BankCauses.UNEVEN, MOST_BAND_WIDTHS = 1.25;

    private final CourseRules rules;
    private final Ground ground;
    private final CourseNeighbours neighbours;

    private CourseBanks(CourseRules rules, Ground ground, CourseNeighbours neighbours) {
        this.rules = rules;
        this.ground = ground;
        this.neighbours = neighbours;
    }

    /** One river, and the stations at which one of its banks has to stay beside a join. */
    private record Reach(RiverCourses.River river, RiverKinds kinds, BitSet left, BitSet right) {
        double most(CourseRules rules, int at) {
            double most = CourseBraids.present(kinds) ? MOST_BAND_WIDTHS : MOST_WIDTHS;
            return Math.max(1, most * river.rows()[BASE_WIDTH][at]);
        }
    }

    /** Draws the banks of all rivers. Returns the bands as they lay before it: a reader adds {@link CourseNeighbours#growth}. */
    static CourseNeighbours finish(List<RiverCourses.River> rivers, Drawn[] drawn, CourseJoins joined, CourseRules rules,
                       Ground ground, RowParallel workers, LongConsumer scratch) {
        int count = rivers.size();
        var lines = new ArrayList<RiverCourses.River>(count);
        for (int k = 0; k < count; k++) {
            var river = rivers.get(k);
            int[] index = joined.index(k);
            int mouth = index[river.mouth()];
            var fixed = new BitSet();
            fixed.set(0);
            fixed.set(mouth, joined.rows(k)[0].length);
            if (joined.bend(k) >= 0) fixed.set(joined.bend(k), mouth + 1);
            for (int i = river.held().nextSetBit(0); i >= 0; i = river.held().nextSetBit(i + 1)) {
                int start = i > 0 && river.held().get(i - 1) ? index[i - 1] : index[i];
                fixed.set(start, index[i] + 1);
            }
            lines.add(new RiverCourses.River(joined.rows(k), mouth, fixed, river.seed(), river.receiver(), joined.join(k)));
        }
        for (var river : lines) if (river.receiver() >= 0) lines.get(river.receiver()).held().set(river.join());
        // This index contains the joined arms. The survey of the original lattice cannot see a returning horseshoe.
        long workspace = bytes(lines, drawn) + RiverWork.bytes(count);
        var banks = new CourseBanks(rules, ground, new CourseNeighbours(lines, rules, true, index -> scratch.accept(workspace + index)));
        var reaches = new ArrayList<Reach>(count);
        for (int k = 0; k < count; k++) reaches.add(new Reach(lines.get(k), rivers.get(k).kinds(), new BitSet(), new BitSet()));
        for (int k = 0; k < count; k++) {
            var arm = reaches.get(k);
            if (arm.river.receiver() < 0) continue;
            var trunk = reaches.get(arm.river.receiver());
            double closer = arm.most(rules, arm.river.mouth()) + trunk.most(rules, arm.river.join());
            joined.hold(k, closer + CourseRules.GAP_BLOCKS, arm.river.held(), trunk.left, trunk.right);
        }
        var moved = new double[count][][];
        RiverWork.longest(workers, workers.threads(), count, i -> lines.get(i).mouth(), (lane, k) -> {
            if (drawn[k] != null && drawn[k].trace() != null) moved[k] = banks.shape(k, reaches.get(k), drawn[k], rivers.get(k));
        });
        int withdrawn = joined.agree(moved);
        for (int k = 0; k < count; k++) if (moved[k] != null) System.arraycopy(moved[k], 0, joined.rows(k), 0, moved[k].length);
        joined.rounding += " withdrawnBanks=" + withdrawn;
        return banks.neighbours;
    }

    /** Original and replaced tails, the actual joined lengths, the two banks, the stations at which one stays and the bends of each river. */
    static long bytes(List<RiverCourses.River> lines, Drawn[] drawn) {
        long bytes = CourseMouthIndex.bytes(lines.size());
        for (int k = 0; k < lines.size(); k++) {
            double[][] rows = lines.get(k).rows();
            double blocks = 0;
            for (int q = 1; q < rows[X].length; q++) blocks += Math.hypot(rows[X][q] - rows[X][q - 1], rows[Z][q] - rows[Z][q - 1]);
            bytes += 22 * AdaptiveLeaves.arrayBytes(8L * rows[0].length) + RiverCrossings.bytes(blocks)
                + 2 * (56 + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(rows[0].length + 1, Long.SIZE)));
            if (drawn[k] != null) {
                if (rows != drawn[k].rows()) bytes += 7 * AdaptiveLeaves.arrayBytes(8L * drawn[k].rows()[0].length);
                var trace = drawn[k].trace();
                if (trace != null) {
                    bytes += AdaptiveLeaves.arrayBytes(4L * trace.swept().length);
                    bytes += 2 * AdaptiveLeaves.arrayBytes(4L * trace.left().length);
                    if (trace.widths() != null) bytes += AdaptiveLeaves.arrayBytes(8L * trace.widths().length);
                    for (var cut : trace.cuts()) bytes += 3 * AdaptiveLeaves.arrayBytes(8L * cut.loopX.length);
                }
            }
        }
        return bytes;
    }

    /** The rows of a river with its banks where they belong. Only coordinates and width are new. */
    private double[][] shape(int k, Reach reach, Drawn drawn, RiverCourses.River source) {
        var river = reach.river;
        double[][] rows = river.rows();
        double[] arc = ChannelNetwork.arc(rows);
        double[][] normal = across(rows, arc);
        double[] left = room(drawn.trace().left(), drawn.rows()[PARAM], rows[PARAM]);
        double[] right = room(drawn.trace().right(), drawn.rows()[PARAM], rows[PARAM]);
        double shore = river.receiver() < 0 ? arc[river.mouth()] : Double.POSITIVE_INFINITY;
        var causes = new BankCauses(rows, arc, normal, river.mouth(), shore, rules, reach.kinds);
        causes.move(left, right);
        boolean gravel = CourseBraids.present(reach.kinds);
        if (gravel) braid(river, reach.kinds, drawn, arc, left, right);
        for (int q = 0; q < arc.length; q++) {
            double w = rows[BASE_WIDTH][q], x = rows[X][q], z = rows[Z][q];
            boolean stays = q == 0 || q >= river.mouth() || river.held().get(q) || rules.valley.besideFan(x, z, w);
            if (stays || gravel && reach.kinds.typeAt(rows[PARAM][q]) == RiverTypes.BRAIDED) causes.leave(q);
            if (stays || reach.left.get(q)) {
                left[q] = 0;
                causes.holdLeft(q);
            }
            if (stays || reach.right.get(q)) {
                right[q] = 0;
                causes.holdRight(q);
            }
            double expansion = Math.max(left[q], right[q]);
            if (expansion <= 0) continue;
            double half = rules.halfWidth(rows[WIDTH][q]);
            var from = new CourseNeighbours.Station(k, arc[q], rules.farArm(w), x, z, rows[WATER][q]);
            double dry = neighbours.free(from, half + 2 * expansion) - half;
            // Two rivers may both advance. Each gets at most its own half of the gap.
            double allowed = Math.clamp(0.5 * dry / expansion, 0, 1);
            left[q] *= allowed;
            right[q] *= allowed;
        }
        settle(source.rows(), rows, normal, arc, left, right);
        causes.pay(left, right);
        settle(source.rows(), rows, normal, arc, left, right);
        double[][] result = rows.clone();
        for (int r : new int[] {X, Z, WIDTH}) result[r] = rows[r].clone();
        for (int q = 1; q < river.mouth(); q++) {
            boolean braid = gravel && reach.kinds.typeAt(rows[PARAM][q]) == RiverTypes.BRAIDED;
            double width = rows[WIDTH][q] + left[q] + right[q];
            result[WIDTH][q] = braid ? Math.min(WidthLaw.MAX_WIDTH_BLOCKS, width) : width;
            result[X][q] += normal[X][q] * 0.5 * (right[q] - left[q]);
            result[Z][q] += normal[Z][q] * 0.5 * (right[q] - left[q]);
        }
        return result;
    }

    /**
     * Unit vector across the river at every station, to the right looking downstream: square to the way it takes over its own width.
     * Square to the links of one station, two that lie close together would change places when both are moved aside.
     */
    private static double[][] across(double[][] rows, double[] arc) {
        double[][] across = new double[2][arc.length];
        for (int q = 0; q < arc.length; q++) {
            double half = 0.5 * rows[BASE_WIDTH][q], from = Math.max(0, arc[q] - half), to = Math.min(arc[arc.length - 1], arc[q] + half);
            double dx = ChannelNetwork.valueAt(rows[X], arc, to) - ChannelNetwork.valueAt(rows[X], arc, from);
            double dz = ChannelNetwork.valueAt(rows[Z], arc, to) - ChannelNetwork.valueAt(rows[Z], arc, from);
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length == 0) continue;
            across[X][q] = -dz / length;
            across[Z][q] = dx / length;
        }
        return across;
    }

    /** The free ground beside the drawn course, at the stations of the finished one. Both are numbered along the nodes of the river. */
    private static double[] room(float[] surveyed, double[] drawn, double[] param) {
        double[] room = new double[param.length];
        for (int q = 0, i = 0, last = surveyed.length - 1; q < room.length; q++) {
            while (i < last && drawn[i + 1] <= param[q]) i++;
            double share = i < last ? ChannelNetwork.clamp01((param[q] - drawn[i]) / (drawn[i + 1] - drawn[i])) : 0;
            room[q] = share == 0 ? surveyed[i] : surveyed[i] + share * ((double) surveyed[i + 1] - surveyed[i]);
        }
        return room;
    }

    /** One wide band across the gravel floor in place of two ordinary banks, as far as both sides have the ground for it. */
    private static void braid(RiverCourses.River river, RiverKinds kinds, Drawn drawn, double[] arc, double[] left, double[] right) {
        double[][] rows = river.rows();
        double[] roomLeft = room(drawn.trace().left(), drawn.rows()[PARAM], rows[PARAM]);
        double[] roomRight = room(drawn.trace().right(), drawn.rows()[PARAM], rows[PARAM]);
        double phase = FlowRouting.ditherHash(river.seed(), 11);
        for (int q = 1; q < river.mouth(); q++) {
            double w = rows[BASE_WIDTH][q];
            phase += (arc[q] - arc[q - 1]) / (w < 24 ? 140 : 8 * w);
            if (river.held().get(q) || kinds.typeAt(rows[PARAM][q]) != RiverTypes.BRAIDED) continue;
            double ordinary = rows[WIDTH][q] + left[q] + right[q];
            double band = CourseBraids.width(kinds, rows[PARAM][q], w, ordinary,
                ChannelNetwork.slopeOver(rows[WATER], arc, q, 4 * w), ValueNoise.along(river.seed() + 61, phase));
            // A pinch may consume one side. Leave the centre shift to the ordinary banks.
            double extra = Math.min(0.5 * (band - ordinary), Math.min(roomLeft[q] - left[q], roomRight[q] - right[q]));
            if (extra > 0) {
                left[q] += extra;
                right[q] += extra;
            }
        }
    }

    /**
     * Cuts the ways of both banks down to what the ground lets them go and to a side that is nowhere steeper than {@link #MOST_SLANT}.
     * Whatever holds one station back is an upper limit for the stations up and down the river too, so none is left standing alone.
     * Ends because every refusal takes a quarter of a way or all of it.
     */
    private void settle(double[][] source, double[][] rows, double[][] normal, double[] arc, double[] left, double[] right) {
        double[] triedLeft = new double[arc.length], triedRight = new double[arc.length];
        for (boolean again = true; again; ) {
            again = false;
            ease(left, arc);
            ease(right, arc);
            for (int q = 1; q < arc.length; q++) {
                if (left[q] == triedLeft[q] && right[q] == triedRight[q]) continue;
                double a = triedLeft[q] = part(rows, normal, q, -1, left[q]);
                double b = triedRight[q] = part(rows, normal, q, 1, right[q]);
                double offset = 0.5 * (b - a);
                double share = CourseCleft.share(source, rows, q, normal[X][q] * offset, normal[Z][q] * offset, rules, ground);
                if (share < 1 - 1.0e-9) {
                    // The course stays in its cleft. Of two banks that go apart or come closer the farther one gives way to the other,
                    // two that go the same way both do, and each is asked again at its new place.
                    if (a * b < 0) {
                        a *= share;
                        b *= share;
                    } else if (Math.abs(a) > Math.abs(b)) a = b - 2 * share * offset;
                    else b = a + 2 * share * offset;
                }
                again |= a != left[q] || b != right[q];
                left[q] = a;
                right[q] = b;
            }
        }
    }

    /**
     * Shortens these ways until none differs from the next by more than {@link #MOST_SLANT} allows. First those away from the water, which
     * have a cause, then those towards it as far as the first leave them room.
     */
    private static void ease(double[] way, double[] arc) {
        for (boolean out : new boolean[] {true, false}) {
            for (int q = 1; q < way.length; q++) way[q] = beside(way[q], way[q - 1], MOST_SLANT * (arc[q] - arc[q - 1]), out);
            for (int q = way.length - 2; q >= 0; q--) way[q] = beside(way[q], way[q + 1], MOST_SLANT * (arc[q + 1] - arc[q]), out);
        }
    }

    private static double beside(double way, double next, double room, boolean out) {
        return out ? Math.min(way, Math.max(0, next) + room) : Math.max(way, Math.min(0, next - room));
    }

    /** The largest part of the way that the ground beside this bank lets it go. */
    private double part(double[][] rows, double[][] normal, int q, int side, double move) {
        if (permitted(rows, normal, q, side, move)) return move;
        for (double part = 1 - PART; part * Math.abs(move) >= LEAST_BLOCKS; part -= PART) {
            if (permitted(rows, normal, q, side, move * part)) return move * part;
        }
        return 0;
    }

    /**
     * Whether one bank may go to its new place. The other one is not asked: a river beside a slope still has its open side. Where the
     * bank already stands high or low the new place need not be better than the old one.
     *
     * @param side -1 for the left bank and 1 for the right one, looking downstream
     * @param move blocks away from the water, below 0 towards it
     */
    private boolean permitted(double[][] rows, double[][] normal, int q, int side, double move) {
        if (move == 0) return true;
        double nx = side * normal[X][q], nz = side * normal[Z][q], width = rows[WIDTH][q];
        double from = rules.halfWidth(width) + CourseRules.BANK_BLOCKS, top = rows[WATER][q] + rules.network.freeboard;
        double x = rows[X][q], z = rows[Z][q];
        int samples = move > 0 ? (int) Math.ceil(move / rules.node) : 0;
        for (int i = 1; i <= samples; i++) {
            double away = from + move * i / samples;
            if (ground.refusal(x + nx * away, z + nz * away) != null) return false;
        }
        double px = x + nx * (from + move), pz = z + nz * (from + move), ox = x + nx * from, oz = z + nz * from;
        if (ground.terrace(px, pz, top) && !ground.terrace(ox, oz, top)) return false;
        double up = ground.height(px, pz) - top;
        if (up <= rules.cut(rows[BASE_WIDTH][q]) && -up <= CourseRules.FREE_BANK_BLOCKS) return true;
        double before = ground.height(ox, oz) - top;
        return up >= 0 ? up <= before + CourseRules.BANK_SLACK_BLOCKS : up >= before - CourseRules.BANK_SLACK_BLOCKS;
    }
}
