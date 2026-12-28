package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Fit the angle visible over two widths after both rivers have their final bends. */
final class JoinGuide {
    private static final double[] LEADS = {5, 6, 4, 8, 10, 3, 12, 16, 2.5, Double.POSITIVE_INFINITY};
    private static final double[] HEADINGS = {43, 32, 53, 61, 24};
    private static final double[] LAST = {68, 77, 85};

    private final CourseJoins joins;
    private final SolveControl control;
    private final int river, pin, end, top, limit;
    private final double width, side;
    private final double[][] line, trunk, trial;
    private final double[] arc, axis, way;
    private CourseJoins.Refusal refusal;

    static String finish(List<RiverCourses.River> rivers, CourseJoins joins, int[] order, SolveControl control) {
        int guided = 0, moved = 0, last = 0, reverse = 0;
        for (int k : order) {
            var source = rivers.get(k);
            int parent = source.receiver(), pin = joins.join(k);
            if (parent < 0 || pin <= 0) continue;
            double[][] line = joins.rows(k);
            int end = line[X].length - 1;
            double reach = 2 * line[WIDTH][end];
            double angle = CourseAngles.turn(CourseAngles.bearing(line, joins.distances(k), end, reach)
                - CourseAngles.bearing(joins.rows(parent), joins.distances(parent), pin, reach));
            if (!Double.isFinite(angle) || target(Math.abs(angle))) continue;

            control.check();
            int top = Math.max(CourseAngles.lastFixed(source, joins, k),
                ChannelNetwork.atOrAfter(joins.distances(k), joins.distances(k)[end] - CourseApproach.MAX_BLOCKS));
            boolean against = Math.abs(angle) > CourseRules.JOIN_PLAIN_DEGREES;
            if (end - top >= 2) {
                var guide = new JoinGuide(joins, control, k, source, top, angle);
                if (guide.fit(false)) guided++;
                else if (against && guide.fit(true)) last++;
                else if (against) {
                    reverse++;
                    if (RiverCourses.METRICS) System.err.println("RTF_JOIN_LIMIT river=" + k + " x=" + line[X][end]
                        + " z=" + line[Z][end] + " angle=" + angle + " stations=" + (guide.limit - pin)
                        + " reason=" + (guide.refusal == null ? "HEADING" : guide.refusal));
                }
                if (joins.join(k) != pin) moved++;
            } else if (against) reverse++;
        }
        return " guided=" + guided + " downstream=" + moved + " guidedLast=" + last + " stillAgainst=" + reverse;
    }

    private JoinGuide(CourseJoins joins, SolveControl control, int river, RiverCourses.River source, int top, double angle) {
        this.joins = joins;
        this.control = control;
        this.river = river;
        this.top = top;
        line = joins.rows(river);
        arc = joins.distances(river);
        end = arc.length - 1;
        width = line[WIDTH][end];
        side = Math.copySign(1, angle);
        int parent = source.receiver();
        trunk = joins.rows(parent);
        axis = joins.distances(parent);
        pin = joins.join(river);
        limit = source.held().get(source.mouth()) ? pin : joins.lastStation(river);
        trial = line.clone();
        for (int row = X; row <= BED; row++) trial[row] = line[row].clone();
        way = arc.clone();
    }

    private static boolean target(double degrees) {
        return degrees >= CourseRules.JOIN_LEAST_DEGREES && degrees <= CourseRules.JOIN_MOST_DEGREES;
    }

    private boolean fit(boolean last) {
        int to = pin;
        while (true) {
            if (station(to, last)) return true;
            if (to >= limit) return false;
            // Advance half a channel at a time, including the last station on this level.
            double next = axis[to] + 0.5 * width;
            do { to++; } while (to < limit && axis[to] < next);
        }
    }

    private boolean station(int to, boolean last) {
        double bearing = CourseAngles.bearing(trunk, axis, to, 2 * width);
        if (!Double.isFinite(bearing)) return false;
        boolean triedTop = false;
        for (double run : LEADS) {
            int from = Math.max(top, ChannelNetwork.atOrBefore(arc, arc[end] - run * width));
            if (from == top && triedTop || end - from < 2) continue;
            triedTop |= from == top;
            control.check();
            for (int row = X; row <= Z; row++) {
                System.arraycopy(line[row], top, trial[row], top, from - top + 1);
                trial[row][end] = trunk[row][to];
            }
            System.arraycopy(arc, top, way, top, from - top + 1);
            for (double aim : last ? LAST : HEADINGS) {
                double exit = bearing + side * Math.toRadians(aim);
                for (int method = 0; method < 2; method++) {
                    if (!CourseAngles.curve(line, trial, arc, way, from, width, exit, method == 1)) continue;
                    double angle = side * CourseAngles.turn(CourseAngles.bearing(trial, way, end, 2 * width) - bearing);
                    if (last ? !(angle > CourseRules.JOIN_MOST_DEGREES && angle <= CourseRules.JOIN_PLAIN_DEGREES) : !target(angle)) continue;
                    double heading = StrictMath.atan2(trial[Z][end] - trial[Z][end - 1], trial[X][end] - trial[X][end - 1]);
                    double forward = side * CourseAngles.turn(heading - bearing);
                    if (!(forward > 0 && forward < 90)) continue;
                    for (int row = WATER; row <= BED; row++) System.arraycopy(line[row], top, trial[row], top, end + 1 - top);
                    refusal = joins.turn(river, from, trial, to);
                    if (refusal == null) return true;
                }
            }
        }
        return false;
    }
}
