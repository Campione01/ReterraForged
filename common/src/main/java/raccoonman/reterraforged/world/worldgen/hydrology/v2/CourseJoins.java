package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

/**
 * Leads the tributaries of a network into the finished courses of their receivers. The network stage ends a tributary on a station
 * of the receiver. That station may move with the course, and the last part of the tributary becomes one bend that meets the
 * receiver a little downstream, at an acute angle. Bends are tried from the most natural one to the plainest. Each is judged on
 * the drawn lines: ground, banks, other rivers, one single contact with the receiver, levels, and the certificate of the network
 * stage. Where none passes, the join is refused, and the caller draws both rivers again with the join as it was.
 *
 * <p>Confined to one thread. Receivers come first, tributaries of one receiver in network order.
 */
final class CourseJoins {
    /** What a bend breaks, in the order of the checks. {@code FALL} counts the stations of a receiver above a waterfall, to which one
     * is drawn only if no other passes. A bend that only leaves a thin strip of land beside the receiver is taken when no other one is
     * left. */
    enum Refusal { FALL, SECOND_CONTACT, WATER_LEVEL, FOREIGN_GROUND, HIGH_BANK, LOW_BANK, OTHER_RIVER, CERTIFICATE, THIN_STRIP }

    /** What the network stage guarantees for the approach of a tributary to its receiver. */
    interface Certificate {
        /**
         * Whether the river may run along these rows from vertex {@code from} to the end, with one layer of water shared by all
         * neighbouring columns. Lowers beds in {@code rows} where that is needed for it.
         */
        boolean holds(int river, double[][] rows, int from);
    }

    /** Points on a bend before its stations are laid out, and those at which it is measured. */
    private static final int FINE = 64, MEASURED = 12;
    /** Stations of a tributary, at most, from which bends are tried. */
    private static final int STARTS = 24;

    private final List<RiverCourses.River> rivers;
    private final CourseRules rules;
    private final CourseLine.Ground ground;
    private final Certificate certificate;
    /** Rows of every river as they are now, their length along the line, and the vertex where a bend still has to be drawn. */
    private final double[][][] rows;
    private final double[][] arc;
    private final int[][] index;
    private final int[] open;
    private final double[][] box;
    /** Vertex of the receiver where each river ends, -1 without one, and the vertex where its bend begins, -1 without one. */
    private final int[] joins, bends;
    /** Blocks along each river up to where it meets the water of its receiver, or its mouth. */
    private final double[] alone;
    private final int[] refused;
    private final SolveControl control;
    /** Bends that were tried and refused for each river, by reason. */
    private final int[][] failed;

    /**
     * @param drawn   the courses of all rivers, an entry is null where the stored line stays
     * @param refused counts the bends that are tried and refused, by reason
     * @param control asked before every bend, so that a solve can be cancelled between any two
     */
    CourseJoins(List<RiverCourses.River> rivers, CourseLine.Drawn[] drawn, CourseRules rules, CourseLine.Ground ground,
                Certificate certificate, int[] refused, SolveControl control) {
        this.rivers = rivers;
        this.rules = rules;
        this.ground = ground;
        this.certificate = certificate;
        this.refused = refused;
        this.control = control;
        int count = rivers.size();
        rows = new double[count][][];
        arc = new double[count][];
        index = new int[count][];
        open = new int[count];
        box = new double[count][];
        joins = new int[count];
        bends = new int[count];
        alone = new double[count];
        failed = new int[count][Refusal.values().length];
        for (int k = 0; k < count; k++) {
            var river = rivers.get(k);
            index[k] = drawn[k] == null ? identity(river.rows()[0].length) : drawn[k].index();
            replace(k, drawn[k] == null ? river.rows() : drawn[k].rows());
            open[k] = river.tail() < 0 ? rows[k][0].length : index[k][river.tail()];
            joins[k] = bends[k] = -1;
            alone[k] = arc[k][index[k][river.mouth()]];
        }
    }

    private static int[] identity(int length) {
        int[] result = new int[length];
        for (int i = 0; i < length; i++) result[i] = i;
        return result;
    }

    private void replace(int k, double[][] line) {
        rows[k] = line;
        arc[k] = ChannelNetwork.arc(line);
        double left = Double.POSITIVE_INFINITY, top = left, right = Double.NEGATIVE_INFINITY, bottom = right, half = 0;
        for (int i = 0; i < line[0].length; i++) {
            left = Math.min(left, line[CourseLine.X][i]);
            right = Math.max(right, line[CourseLine.X][i]);
            top = Math.min(top, line[CourseLine.Z][i]);
            bottom = Math.max(bottom, line[CourseLine.Z][i]);
            half = Math.max(half, rules.halfWidth(line[CourseLine.WIDTH][i]));
        }
        box[k] = new double[] {left - half, top - half, right + half, bottom + half};
    }

    /** Draws all bends and returns the rivers whose join is refused. The result of a river is final only if none is. */
    BitSet lead() {
        var result = new BitSet();
        for (int k : receiversFirst()) {
            var river = rivers.get(k);
            int receiver = river.receiver();
            if (receiver < 0 || result.get(receiver)) continue;
            joins[k] = index[receiver][river.join()];
            if (river.tail() < 0) alone[k] -= rules.mouth(rows[receiver][CourseLine.WIDTH][joins[k]]);
            else if (!lead(k)) result.set(k);
        }
        return result;
    }

    private boolean lead(int k) {
        var tail = new Tail(k, false);
        if (tail.lead()) return true;
        if (!rivers.get(k).open()) return false;
        var early = new Tail(k, true);
        // It has no old end to keep, so its last way in may be above a waterfall.
        return early.lead() || tail.leadAboveFall() || early.leadAboveFall();
    }

    /** Bends that were tried and refused for a river, by {@link Refusal}. */
    int[] refused(int river) { return failed[river]; }

    private int[] receiversFirst() {
        int count = rivers.size(), at = 0;
        int[] order = new int[count];
        var placed = new BitSet(count);
        while (at < count) {
            int before = at;
            for (int k = 0; k < count; k++) {
                int receiver = rivers.get(k).receiver();
                if (placed.get(k) || receiver >= 0 && !placed.get(receiver)) continue;
                placed.set(k);
                order[at++] = k;
            }
            if (at == before) throw new IllegalStateException("Rivers receive each other");
        }
        return order;
    }

    /** Rows as in {@link ChannelNetwork#profile}. */
    double[][] rows(int river) { return rows[river]; }

    /** Vertex of every stored vertex. One inside a bend has the nearest vertex downstream. */
    int[] index(int river) { return index[river]; }

    /** Vertex of the receiver at which the river ends, or -1. */
    int join(int river) { return joins[river]; }

    /** First vertex of the certified bend into the receiver, or -1 where the end of the stored line stays. */
    int bend(int river) { return bends[river]; }

    /** The course of a receiver near a join. */
    private final class Receiver {
        final double[][] line;
        final double[] along;
        final int first, last;
        /** Of the place on the axis that is nearest to the last one asked for: how far, and half the width and the water there. */
        double distance, half, water;
        /** Vertex before that place. */
        int before;

        /** From the first to the last vertex within this many blocks of a vertex, so that no arm of the river near it is missing. */
        Receiver(int river, int centre, double blocks) {
            line = rows[river];
            along = arc[river];
            int from = centre, to = centre;
            for (int i = 0; i < along.length; i++) {
                double dx = line[CourseLine.X][i] - line[CourseLine.X][centre], dz = line[CourseLine.Z][i] - line[CourseLine.Z][centre];
                if (length(dx, dz) > blocks) continue;
                from = Math.min(from, i);
                to = Math.max(to, i);
            }
            first = Math.max(0, from - 1);
            last = Math.min(along.length - 1, to + 1);
        }

        void locate(double px, double pz) {
            distance = Double.POSITIVE_INFINITY;
            for (int q = first; q < last; q++) {
                double x = line[CourseLine.X][q], z = line[CourseLine.Z][q];
                double dx = line[CourseLine.X][q + 1] - x, dz = line[CourseLine.Z][q + 1] - z, squared = dx * dx + dz * dz;
                double t = squared == 0 ? 0 : ChannelNetwork.clamp01(((px - x) * dx + (pz - z) * dz) / squared);
                double away = length(x + t * dx - px, z + t * dz - pz);
                if (away >= distance) continue;
                distance = away;
                before = q;
                half = EpochPlanformCorridor.lerp(rules.halfWidth(line[CourseLine.WIDTH][q]), rules.halfWidth(line[CourseLine.WIDTH][q + 1]), t);
                water = EpochPlanformCorridor.lerp(line[CourseLine.WATER][q], line[CourseLine.WATER][q + 1], t);
            }
        }
    }

    /**
     * A bend from a station of the tributary to the bank of its receiver, and from there straight on to a station on its axis.
     *
     * @param curve x and z of the two inner points and of the end of a cubic curve
     * @param cost  how far it is from what a river would do
     */
    private record Bend(int from, int to, double[] curve, double cost) {}

    private static double length(double dx, double dz) {
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** The last part of one tributary. */
    private final class Tail {
        final int river, receiver, first, end, pin;
        final double[][] line;
        final double[] along;
        final Receiver trunk;
        final double width;
        /** Between which places on its receiver the river may end, in blocks along it. */
        final double lowest, uppermost;
        /** Vertex of the receiver beside the beginning of a strip that is longer than the tail, else {@code pin}. */
        final int highest;
        /** What the banks of both rivers already need near the join, in blocks. A cut may always be as deep as elsewhere on a river. */
        double cut, fill = CourseRules.FREE_BANK_BLOCKS;

        /** @param early for an open river: from farther up than its tail */
        Tail(int river, boolean early) {
            this.river = river;
            receiver = rivers.get(river).receiver();
            line = rows[river];
            along = arc[river];
            end = line[0].length - 1;
            pin = joins[river];
            width = rows[receiver][CourseLine.WIDTH][pin];
            // Where a strip is longer than the tail, the tail begins with it, and so does the part of the receiver to meet.
            var whole = new Receiver(receiver, pin, Double.POSITIVE_INFINITY);
            int held = rivers.get(river).held().previousSetBit(rivers.get(river).mouth() - 1), top = held < 0 ? 0 : index[river][held];
            int from = open[river], beside = pin;
            for (; from > top && narrow(gap(whole, line, from), line, from); from--) beside = Math.min(beside, whole.before);
            double way = along[end] - CourseRules.OPEN_JOINS * rules.join(width);
            if (early) from = Math.min(from, Math.max(top, ChannelNetwork.atOrBefore(along, way)));
            first = from;
            highest = beside;
            boolean open = rivers.get(river).open();
            // Above a waterfall it may end as far from the forbidden reach as from its old station elsewhere.
            double[] course = arc[receiver];
            int above = pin, below = pin;
            while (above > 0 && aboveFall(above)) above--;
            while (below < course.length - 1 && aboveFall(below)) below++;
            uppermost = course[above] - width * (open ? CourseRules.OPEN_UPSTREAM_WIDTHS : CourseRules.JOIN_UPSTREAM_WIDTHS);
            lowest = course[below] + width * (open ? CourseRules.OPEN_DOWNSTREAM_WIDTHS : CourseRules.JOIN_DOWNSTREAM_WIDTHS);
            double far = Math.max(lowest - course[pin], course[pin] - uppermost);
            for (int i = first; i <= end; i++) {
                far = Math.max(far, length(line[CourseLine.X][i] - rows[receiver][CourseLine.X][pin],
                    line[CourseLine.Z][i] - rows[receiver][CourseLine.Z][pin]));
            }
            trunk = new Receiver(receiver, pin, far + 2 * width);
        }

        /** Where the whole reach is one cascade, a bend to any place of it is still better than the old end in the same one. */
        boolean lead() {
            surveyBanks();
            return lead(false) || aboveFall(pin) && lead(true);
        }

        /** After {@link #lead()} has failed: to the places above a waterfall if it has not tried them yet. */
        boolean leadAboveFall() { return !aboveFall(pin) && lead(true); }

        private boolean lead(boolean atFalls) {
            Bend spare = null;
            double[][] spareRows = null;
            for (Bend bend : bends(atFalls)) {
                control.check();
                double[][] drawn = laid(bend);
                boolean strip = leavesStrip(drawn);
                Refusal refusal = strip && spare != null ? Refusal.THIN_STRIP : verdict(drawn, bend);
                if (refusal == null && !strip) {
                    finish(drawn, bend);
                    return true;
                }
                if (refusal == null) {
                    spare = bend;
                    spareRows = drawn;
                    refusal = Refusal.THIN_STRIP;
                }
                refuse(refusal);
            }
            if (spare != null) finish(spareRows, spare);
            return spare != null;
        }

        /** Whether the ground between the two rivers is too narrow for too long before they meet. */
        private boolean leavesStrip(double[][] drawn) {
            double[] way = ChannelNetwork.arc(drawn);
            int last = way.length - 1, touch = last;
            while (touch > 0 && gap(drawn, touch - 1) < 0) touch--;
            double most = CourseRules.STRIP_WIDTHS * drawn[CourseLine.WIDTH][touch];
            for (int i = touch - 1; i >= 0 && narrow(gap(drawn, i), drawn, i); i--) if (way[touch] - way[i] > most) return true;
            return false;
        }

        private boolean narrow(double gap, double[][] at, int i) {
            return gap < Math.max(CourseRules.STRIP_BLOCKS, at[CourseLine.WIDTH][i]);
        }

        private double gap(double[][] at, int i) { return gap(trunk, at, i); }

        /** Blocks of ground between the receiver and the water of the tributary at a station, negative where they overlap. */
        private double gap(Receiver trunk, double[][] at, int i) {
            trunk.locate(at[CourseLine.X][i], at[CourseLine.Z][i]);
            return trunk.distance - trunk.half - rules.halfWidth(at[CourseLine.WIDTH][i]);
        }

        private void surveyBanks() {
            for (int i = first; i <= end; i++) surveyBanks(line, i, true);
            for (int i = trunk.first; i <= trunk.last; i++) {
                if (Math.abs(trunk.along[i] - trunk.along[pin]) <= width) surveyBanks(trunk.line, i, false);
            }
        }

        private void surveyBanks(double[][] at, int i, boolean outside) {
            double top = at[CourseLine.WATER][i] + rules.network.freeboard, bank = bank(at, i);
            double[] normal = normal(at, i);
            for (int side = -1; side <= 1; side += 2) {
                double px = at[CourseLine.X][i] + side * bank * normal[0], pz = at[CourseLine.Z][i] + side * bank * normal[1];
                if (outside && inReceiver(px, pz)) continue;
                double above = ground.height(px, pz) - top;
                cut = Math.max(cut, above + CourseRules.BANK_SLACK_BLOCKS);
                fill = Math.max(fill, CourseRules.BANK_SLACK_BLOCKS - above);
            }
        }

        private double bank(double[][] at, int i) {
            return rules.halfWidth(at[CourseLine.WIDTH][i]) + CourseRules.BANK_BLOCKS;
        }

        private double[] normal(double[][] at, int i) {
            int a = Math.max(0, i - 1), b = Math.min(at[0].length - 1, i + 1);
            double dx = at[CourseLine.X][b] - at[CourseLine.X][a], dz = at[CourseLine.Z][b] - at[CourseLine.Z][a], length = length(dx, dz);
            return length > 0 ? new double[] {-dz / length, dx / length} : new double[2];
        }

        private boolean inReceiver(double px, double pz) {
            trunk.locate(px, pz);
            return trunk.distance < trunk.half + CourseRules.BANK_BLOCKS;
        }

        /** Every bend worth a trial, the most natural one first: to the stations above a waterfall, or to all others. */
        private List<Bend> bends(boolean atFalls) {
            int most = first;
            // A bend leaves the tributary before it comes near the receiver.
            for (int i = first + 1; i < end; i++) {
                if (gap(line, i) < CourseRules.GAP_BLOCKS) break;
                most = i;
            }
            double last = Math.max(trunk.along[pin], Math.min(lowest, alone[receiver] - 0.5 * width));
            int down = ChannelNetwork.atOrBefore(trunk.along, last);
            int up = Math.min(highest, ChannelNetwork.atOrAfter(trunk.along, uppermost));
            var result = new ArrayList<Bend>();
            int step = Math.ceilDiv(most - first + 1, STARTS);
            for (int from = most; from >= first; from -= step) {
                for (int to = Math.max(1, up); to <= down; to++) if (aboveFall(to) == atFalls) add(result, from, to);
            }
            for (int to = Math.max(1, up); to <= down && !atFalls; to++) if (aboveFall(to)) refuse(Refusal.FALL);
            result.sort(Comparator.comparingDouble(Bend::cost));
            return result;
        }

        /** Whether the receiver falls too far from where a bend to this station meets it to where its lower water is out of reach. */
        private boolean aboveFall(int to) {
            double[] water = rows[receiver][CourseLine.WATER], way = arc[receiver];
            double before = ChannelNetwork.valueAt(water, way, way[to] - rules.halfWidth(rows[receiver][CourseLine.WIDTH][to]));
            return before - ChannelNetwork.valueAt(water, way, way[to] + rules.sideReach) > CourseRules.JOIN_FALL_BLOCKS;
        }

        private void refuse(Refusal refusal) {
            refused[refusal.ordinal()]++;
            failed[river][refusal.ordinal()]++;
        }

        private void add(List<Bend> result, int from, int to) {
            double x = line[CourseLine.X][from], z = line[CourseLine.Z][from];
            double wayX = trunk.line[CourseLine.X][to] - x, wayZ = trunk.line[CourseLine.Z][to] - z, way = length(wayX, wayZ);
            if (!(way > 0)) return;
            int a = Math.max(0, from - 1), b = from + 1;
            double startX = line[CourseLine.X][b] - line[CourseLine.X][a], startZ = line[CourseLine.Z][b] - line[CourseLine.Z][a];
            double start = length(startX, startZ);
            int c = to - 1, d = Math.min(trunk.line[0].length - 1, to + 1);
            double downX = trunk.line[CourseLine.X][d] - trunk.line[CourseLine.X][c], downZ = trunk.line[CourseLine.Z][d] - trunk.line[CourseLine.Z][c];
            double down = length(downX, downZ);
            if (!(start > 0 && down > 0)) return;
            // Angle of the way to the flow of the receiver, positive when the way comes from its left.
            double angle = StrictMath.atan2((downX * wayZ - downZ * wayX) / (down * way), (downX * wayX + downZ * wayZ) / (down * way));
            double meets = Math.toDegrees(Math.abs(angle)), natural = Math.clamp(meets, CourseRules.JOIN_LEAST_DEGREES, CourseRules.JOIN_MOST_DEGREES);
            addBend(result, from, to, startX / start, startZ / start, downX / down, downZ / down, Math.copySign(natural, angle));
            if (meets > natural) {
                addBend(result, from, to, startX / start, startZ / start, downX / down, downZ / down,
                    Math.copySign(Math.min(meets, CourseRules.JOIN_PLAIN_DEGREES), angle));
            }
        }

        private void addBend(List<Bend> result, int from, int to, double startX, double startZ, double downX, double downZ,
                             double degrees) {
            double sin = StrictMath.sin(Math.toRadians(degrees)), cos = StrictMath.cos(Math.toRadians(degrees));
            double inX = cos * downX - sin * downZ, inZ = cos * downZ + sin * downX;
            double inside = rules.halfWidth(trunk.line[CourseLine.WIDTH][to]) / Math.abs(sin);
            double x = line[CourseLine.X][from], z = line[CourseLine.Z][from];
            double toX = trunk.line[CourseLine.X][to] - inside * inX, toZ = trunk.line[CourseLine.Z][to] - inside * inZ;
            double handle = CourseRules.JOIN_HANDLE * length(toX - x, toZ - z);
            double[] handles = {x + handle * startX, z + handle * startZ, toX - handle * inX, toZ - handle * inZ, toX, toZ};
            double sharpest = 0, turned = 0, beforeX = startX, beforeZ = startZ, before = 1;
            for (int i = 1; i <= MEASURED; i++) {
                double t = (double) i / MEASURED, s = 1 - t;
                double dx = s * s * (handles[0] - x) + 2 * s * t * (handles[2] - handles[0]) + t * t * (toX - handles[2]);
                double dz = s * s * (handles[1] - z) + 2 * s * t * (handles[3] - handles[1]) + t * t * (toZ - handles[3]);
                double ex = s * (handles[2] - 2 * handles[0] + x) + t * (toX - 2 * handles[2] + handles[0]);
                double ez = s * (handles[3] - 2 * handles[1] + z) + t * (toZ - 2 * handles[3] + handles[1]);
                double speed = length(dx, dz);
                if (!(speed > 0)) return;
                sharpest = Math.max(sharpest, Math.abs(dx * ez - dz * ex) * 2 / (3 * speed * speed * speed));
                // The sine is close enough for the small angle from one point to the next.
                turned += Math.abs(beforeX * dz - beforeZ * dx) / (before * speed);
                beforeX = dx;
                beforeZ = dz;
                before = speed;
            }
            double tight = sharpest * Math.max(CourseRules.MIN_RADIUS_WIDTHS * line[CourseLine.BASE_WIDTH][from], rules.node);
            if (tight > CourseRules.JOIN_TIGHTEST) return;
            double shift = (trunk.along[to] - trunk.along[pin]) / width;
            double replaced = (along[end] - along[from]) / (along[end] - along[first]);
            double oblique = Math.max(0, Math.abs(degrees) - CourseRules.JOIN_MOST_DEGREES) / CourseRules.JOIN_MOST_DEGREES;
            result.add(new Bend(from, to, handles, tight * tight + 0.5 * turned + 0.5 * Math.abs(shift) + 0.5 * replaced + 4 * oblique));
        }

        /** The rows of the tributary with this bend at its end. All other values keep their share of the way to the mouth. */
        private double[][] laid(Bend bend) {
            double x = line[CourseLine.X][bend.from], z = line[CourseLine.Z][bend.from];
            double[][] fine = new double[2][FINE + 2];
            for (int i = 0; i <= FINE; i++) {
                double t = (double) i / FINE, s = 1 - t;
                fine[0][i] = s * s * s * x + 3 * s * s * t * bend.curve[0] + 3 * s * t * t * bend.curve[2] + t * t * t * bend.curve[4];
                fine[1][i] = s * s * s * z + 3 * s * s * t * bend.curve[1] + 3 * s * t * t * bend.curve[3] + t * t * t * bend.curve[5];
            }
            for (int r = 0; r < 2; r++) fine[r][FINE + 1] = trunk.line[r][bend.to];
            double[] way = ChannelNetwork.arc(fine);
            int steps = Math.max(2, (int) Math.ceil(way[FINE + 1] / CourseRules.stationStep(line[CourseLine.BASE_WIDTH][bend.from])));
            double[][] result = new double[line.length][];
            for (int r = 0; r < line.length; r++) {
                result[r] = Arrays.copyOf(line[r], bend.from + 1 + steps);
                for (int i = 1; i < steps; i++) {
                    double share = (double) i / steps;
                    result[r][bend.from + i] = r < 2 ? ChannelNetwork.valueAt(fine[r], way, share * way[FINE + 1])
                        : ChannelNetwork.valueAt(line[r], along, EpochPlanformCorridor.lerp(along[bend.from], along[end], share));
                }
                result[r][bend.from + steps] = r < 2 ? trunk.line[r][bend.to] : line[r][end];
            }
            return result;
        }

        private Refusal verdict(double[][] drawn, Bend bend) {
            int last = drawn[0].length - 1, touch = -1;
            double[] receiverWater = new double[last + 1];
            boolean near = false;
            double before = Double.POSITIVE_INFINITY;
            for (int i = first; i <= last; i++) {
                double gap = gap(drawn, i);
                // Once near the receiver, the tributary only comes nearer.
                if (near && trunk.distance > before + CourseRules.JOIN_TOLERANCE_BLOCKS) return Refusal.SECOND_CONTACT;
                near |= gap < CourseRules.GAP_BLOCKS;
                if (touch < 0 && gap < 0) touch = i;
                receiverWater[i] = trunk.water;
                before = trunk.distance;
            }
            if (!grade(drawn, touch, receiverWater, trunk.line[CourseLine.WATER][bend.to])) return Refusal.WATER_LEVEL;
            for (int i = bend.from + 1; i < last; i++) {
                Refusal refusal = across(drawn, i);
                if (refusal != null) return refusal;
            }
            if (meetsOther(drawn, bend.from, last)) return Refusal.OTHER_RIVER;
            return certificate.holds(river, drawn, certified(bend)) ? null : Refusal.CERTIFICATE;
        }

        /** First vertex that needs a certificate. The end of an open river has none before its bend begins either. */
        private int certified(Bend bend) {
            return rivers.get(river).open() ? Math.min(open[river], bend.from) : bend.from;
        }

        /** The fall of the tail ends where the waters touch, on the level of the receiver there. From then on both fall together. */
        private boolean grade(double[][] drawn, int touch, double[] receiverWater, double end) {
            double[] water = drawn[CourseLine.WATER], bed = drawn[CourseLine.BED];
            int last = water.length - 1;
            double top = water[first], stored = water[touch], level = Math.min(top, receiverWater[touch]);
            if (receiverWater[touch] - level > CourseRules.JOIN_LEVEL_BLOCKS || end > top) return false;
            double[] way = touch > first && !(top > stored) ? ChannelNetwork.arc(drawn) : null;
            for (int i = first + 1; i <= last; i++) {
                double depth = water[i] - bed[i];
                if (i <= touch) {
                    double fallen = way == null ? (top - water[i]) / (top - stored) : Planform.smooth((way[i] - way[first]) / (way[touch] - way[first]));
                    water[i] = i == touch ? level : top - fallen * (top - level);
                } else {
                    water[i] = Math.min(water[i - 1], receiverWater[i]);
                }
                water[i] = i == last ? end : Math.max(end, water[i]);
                bed[i] = water[i] - depth;
            }
            return true;
        }

        private Refusal across(double[][] drawn, int i) {
            double x = drawn[CourseLine.X][i], z = drawn[CourseLine.Z][i], bank = bank(drawn, i), top = drawn[CourseLine.WATER][i] + rules.network.freeboard;
            double[] normal = normal(drawn, i);
            int samples = (int) Math.ceil(bank / rules.node);
            for (int k = -samples; k <= samples; k++) {
                double t = bank * k / samples;
                if (ground.refusal(x + t * normal[0], z + t * normal[1]) != null) return Refusal.FOREIGN_GROUND;
            }
            for (int side = -1; side <= 1; side += 2) {
                double px = x + side * bank * normal[0], pz = z + side * bank * normal[1];
                if (inReceiver(px, pz)) continue;
                double above = ground.height(px, pz) - top;
                if (above > Math.max(cut, CourseRules.freeCut(drawn[CourseLine.WIDTH][i]))) return Refusal.HIGH_BANK;
                if (-above > fill) return Refusal.LOW_BANK;
            }
            return null;
        }

        /** Whether the bend comes too near to a third river before it is in the water of the receiver. */
        private boolean meetsOther(double[][] drawn, int from, int last) {
            double left = Double.POSITIVE_INFINITY, top = left, right = Double.NEGATIVE_INFINITY, bottom = right, reach = CourseRules.MAX_GAP_BLOCKS;
            for (int i = from; i <= last; i++) {
                double half = rules.halfWidth(drawn[CourseLine.WIDTH][i]) + reach;
                left = Math.min(left, drawn[CourseLine.X][i] - half);
                right = Math.max(right, drawn[CourseLine.X][i] + half);
                top = Math.min(top, drawn[CourseLine.Z][i] - half);
                bottom = Math.max(bottom, drawn[CourseLine.Z][i] + half);
            }
            for (int other = 0; other < rivers.size(); other++) {
                if (other == river || other == receiver || box[other][0] > right || box[other][2] < left || box[other][1] > bottom
                    || box[other][3] < top) continue;
                BitSet near = within(other, left, top, right, bottom);
                double missing = 0, relief = 0;
                for (int i = from + 1; i <= last && !near.isEmpty(); i++) missing = Math.max(missing, shortfall(drawn, i, other, near));
                if (missing == 0) continue;
                // Tributaries of one receiver end near each other. Between its banks and theirs they still keep their gap.
                if (rivers.get(other).receiver() != receiver) {
                    var all = new BitSet();
                    all.set(0, segments(other));
                    for (int i = first; i <= end; i++) relief = Math.max(relief, shortfall(line, i, other, all));
                }
                if (missing > relief) return true;
            }
            return false;
        }

        /** How many segments of another river are drawn. */
        private int segments(int other) {
            return Math.min(rows[other][0].length, open[other] + 1) - 1;
        }

        /** Those of them whose water reaches into a box. */
        private BitSet within(int other, double left, double top, double right, double bottom) {
            double[] x = rows[other][CourseLine.X], z = rows[other][CourseLine.Z], wide = rows[other][CourseLine.WIDTH];
            var result = new BitSet();
            for (int q = 0; q < segments(other); q++) {
                double half = Math.max(rules.halfWidth(wide[q]), rules.halfWidth(wide[q + 1]));
                if (Math.min(x[q], x[q + 1]) - half <= right && Math.max(x[q], x[q + 1]) + half >= left
                    && Math.min(z[q], z[q + 1]) - half <= bottom && Math.max(z[q], z[q + 1]) + half >= top) result.set(q);
            }
            return result;
        }

        /** Blocks missing between a station and these segments of another river, outside the water of the receiver. */
        private double shortfall(double[][] at, int i, int other, BitSet near) {
            double x = at[CourseLine.X][i], z = at[CourseLine.Z][i], half = rules.halfWidth(at[CourseLine.WIDTH][i]), most = 0;
            trunk.locate(x, z);
            if (trunk.distance <= trunk.half) return 0;
            double[][] third = rows[other];
            for (int q = near.nextSetBit(0); q >= 0; q = near.nextSetBit(q + 1)) {
                double ax = third[CourseLine.X][q], az = third[CourseLine.Z][q];
                double dx = third[CourseLine.X][q + 1] - ax, dz = third[CourseLine.Z][q + 1] - az, squared = dx * dx + dz * dz;
                double t = squared == 0 ? 0 : ChannelNetwork.clamp01(((x - ax) * dx + (z - az) * dz) / squared);
                double otherHalf = rules.halfWidth(EpochPlanformCorridor.lerp(third[CourseLine.WIDTH][q], third[CourseLine.WIDTH][q + 1], t));
                double level = EpochPlanformCorridor.lerp(third[CourseLine.WATER][q], third[CourseLine.WATER][q + 1], t);
                double missing = CourseRules.gap(at[CourseLine.WATER][i] - level) - (length(ax + t * dx - x, az + t * dz - z) - half - otherHalf);
                if (missing <= most) continue;
                trunk.locate(ax + t * dx, az + t * dz);
                if (trunk.distance > trunk.half) most = missing;
            }
            return most;
        }

        private void finish(double[][] drawn, Bend bend) {
            int[] moved = index[river].clone();
            for (int i = 0; i < moved.length; i++) {
                if (moved[i] > bend.from) moved[i] = ChannelNetwork.atOrAfter(drawn[CourseLine.PARAM], line[CourseLine.PARAM][moved[i]]);
            }
            index[river] = moved;
            replace(river, drawn);
            bends[river] = certified(bend);
            open[river] = drawn[0].length;
            joins[river] = bend.to;
            for (int i = first; i < drawn[0].length; i++) {
                trunk.locate(drawn[CourseLine.X][i], drawn[CourseLine.Z][i]);
                if (trunk.distance >= trunk.half + rules.halfWidth(drawn[CourseLine.WIDTH][i])) continue;
                alone[river] = arc[river][i];
                break;
            }
        }
    }
}
